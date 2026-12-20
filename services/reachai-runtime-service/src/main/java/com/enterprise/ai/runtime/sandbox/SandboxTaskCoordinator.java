package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.EnvironmentConfig;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.PolicyConfig;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.SandboxConfigSnapshot;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.TaskStatusView;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ExecutionRequest;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ExecutionResult;
import com.enterprise.ai.runtime.sandbox.SkillSandboxWorkerRegistry.WorkerDefinition;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;

/**
 * Runtime execution coordinator enforcing immutable configuration snapshot binding,
 * trusted-identity per-user and per-environment concurrency limits, bounded queue waiting,
 * guaranteed {@code finally} permit release, deployment runtime ceilings, required component checks,
 * and redacted active/completed task tracking.
 */
@Component
public class SandboxTaskCoordinator {

    public static final int MAX_COMPLETED_TASKS = 50;
    public static final int MAX_VISIBLE_TASKS = 50;
    private static final long CANCEL_POLL_INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(200L);

    private final SandboxAdminConfigStore configStore;
    private final SkillSandboxWorkerRegistry workerRegistry;
    private final Clock clock;

    private final ReentrantLock concurrencyLock = new ReentrantLock(true);
    private final Condition slotAvailable = concurrencyLock.newCondition();
    private final Map<String, Integer> activeByEnvironment = new HashMap<>();
    private final Map<String, Integer> activeByWorker = new HashMap<>();
    private final Map<String, Integer> activeByUser = new HashMap<>();

    private final Object taskHistoryLock = new Object();
    private final Map<String, ActiveTaskEntry> activeTasks = new HashMap<>();
    private final Deque<TaskStatusView> completedTasks = new LinkedList<>();
    private final AtomicLong taskSequence = new AtomicLong();

    @Autowired
    public SandboxTaskCoordinator(SandboxAdminConfigStore configStore,
                                  SkillSandboxWorkerRegistry workerRegistry) {
        this(configStore, workerRegistry, configStore.clock());
    }

    public SandboxTaskCoordinator(SandboxAdminConfigStore configStore,
                                  SkillSandboxWorkerRegistry workerRegistry,
                                  Clock clock) {
        this.configStore = Objects.requireNonNull(configStore, "configStore");
        this.workerRegistry = Objects.requireNonNull(workerRegistry, "workerRegistry");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public SandboxAdminConfigStore configStore() {
        return configStore;
    }

    public SkillSandboxWorkerRegistry workerRegistry() {
        return workerRegistry;
    }

    public String backendName() {
        SkillSandboxExecutor defaultExec = workerRegistry.executor(SandboxAdminModels.DEFAULT_WORKER_ID);
        if (defaultExec != null) {
            return defaultExec.backendName();
        }
        return switch (workerRegistry.baseProperties().backend()) {
            case "sidecar" -> "SIDECAR";
            case "opensandbox" -> "OPENSANDBOX";
            default -> "DISABLED";
        };
    }

    public boolean available() {
        return workerRegistry.anyExecutorAvailable();
    }

    /**
     * Captures the latest validated configuration snapshot for a newly starting task and resolves
     * the target environment and deployment worker. In-flight tasks keep their own bound snapshot.
     */
    public BoundTaskPlan bindNewTask(String skillIdentity) {
        return bindNewTask(skillIdentity, null);
    }

    public BoundTaskPlan bindNewTask(String skillIdentity, String environmentId) {
        SandboxConfigSnapshot snapshot = configStore.currentSnapshot();
        EnvironmentConfig env = environmentId == null || environmentId.isBlank()
                ? snapshot.resolveForSkill(skillIdentity) : snapshot.environmentsById().get(environmentId.trim());
        if (env == null) throw SandboxAdminException.badRequest("指定的沙箱环境不存在，请检查配置");
        WorkerDefinition workerDef = env == null ? null : workerRegistry.worker(env.worker());
        SkillSandboxExecutor executor = env == null ? null : workerRegistry.executor(env.worker());
        return new BoundTaskPlan(snapshot, env, workerDef, executor);
    }

    /**
     * Returns true only if the runtime is permitted by the bound environment, the target worker's
     * deployment configuration, AND the global Runtime deployment ceiling.
     */
    public boolean allowsRuntime(BoundTaskPlan plan, String runtime) {
        if (plan == null || plan.environment() == null || plan.workerDefinition() == null) {
            return false;
        }
        return plan.environment().allowsRuntime(runtime)
                && plan.workerDefinition().allowsRuntime(runtime)
                && workerRegistry.baseProperties().allowsRuntime(runtime);
    }

    /**
     * Executes a single governed Skill script invocation under its bound configuration snapshot.
     */
    public ExecutionResult execute(
            BoundTaskPlan plan,
            WorkflowExecutionIdentity trustedIdentity,
            String skillIdentity,
            String normalizedScriptPath,
            String runtime,
            Runnable cancellationCheck,
            BiFunction<Integer, Integer, ExecutionRequest> requestFactory) {
        return execute(plan, trustedIdentity, skillIdentity, normalizedScriptPath, runtime, cancellationCheck, requestFactory, null);
    }

    ExecutionResult execute(BoundTaskPlan plan, WorkflowExecutionIdentity trustedIdentity, String skillIdentity,
                            String normalizedScriptPath, String runtime, Runnable cancellationCheck,
                            BiFunction<Integer, Integer, ExecutionRequest> requestFactory, String program) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(requestFactory, "requestFactory");

        EnvironmentConfig env = plan.environment();
        PolicyConfig policy = plan.snapshot().policy();
        String effectiveBackend = plan.executor() != null ? plan.executor().backendName() : backendName();
        ResolvedCaller caller = ResolvedCaller.from(trustedIdentity);

        long startedAtMillis = clock.millis();
        long startedNs = System.nanoTime();
        String taskId = "sbx-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        if (env == null || plan.workerDefinition() == null || plan.executor() == null || !plan.executor().available()) {
            ExecutionResult unavail = ExecutionResult.failure(
                    effectiveBackend,
                    runtime,
                    normalizedScriptPath,
                    "SKILL_SANDBOX_MISCONFIGURED",
                    "目标沙箱环境关联的 Worker 未就绪或未在部署中预置",
                    0L);
            recordImmediateTerminalTask(
                    taskId,
                    env == null ? SandboxAdminModels.DEFAULT_ENV_ID : env.id(),
                    env == null ? 1 : env.version(),
                    skillIdentity,
                    caller,
                    normalizedScriptPath,
                    startedAtMillis,
                    0L,
                    "FAILED",
                    unavail.errorCode());
            return unavail;
        }

        if (!allowsRuntime(plan, runtime)) {
            ExecutionResult denied = ExecutionResult.failure(
                    effectiveBackend,
                    runtime,
                    normalizedScriptPath,
                    "SANDBOX_RUNTIME_DISABLED",
                    "脚本语言 " + runtime + " 未被当前环境或部署策略允许",
                    0L);
            recordImmediateTerminalTask(
                    taskId, env.id(), env.version(), skillIdentity, caller,
                    normalizedScriptPath, startedAtMillis, 0L, "FAILED", denied.errorCode());
            return denied;
        }

        if ("opensandbox".equals(workerRegistry.baseProperties().backend())
                && StringUtils.hasText(env.image())
                && !workerRegistry.allowsOpenSandboxImage(env.image())) {
            ExecutionResult badImg = ExecutionResult.failure(
                    effectiveBackend,
                    runtime,
                    normalizedScriptPath,
                    "SANDBOX_IMAGE_NOT_ALLOWED",
                    "沙箱环境「" + env.name() + "」配置的容器镜像不在部署允许的前缀白名单内",
                    0L);
            recordImmediateTerminalTask(
                    taskId, env.id(), env.version(), skillIdentity, caller,
                    normalizedScriptPath, startedAtMillis, 0L, "FAILED", badImg.errorCode());
            return badImg;
        }

        if (!env.required().isEmpty() || "opensandbox".equals(effectiveBackend)) {
            List<String> needed = new java.util.ArrayList<>(env.required());
            if ("opensandbox".equals(effectiveBackend)) needed.add(runtime);
            List<String> missing;
            try {
                missing = workerRegistry.findMissingRequiredComponents(env.worker(), env.image(), needed);
            } catch (SandboxAdminException failure) {
                recordImmediateTerminalTask(taskId, env.id(), env.version(), skillIdentity, caller,
                        normalizedScriptPath, startedAtMillis, elapsedMillis(startedNs), "FAILED", "SANDBOX_IMAGE_UNVERIFIED");
                return ExecutionResult.failure(effectiveBackend, runtime, normalizedScriptPath,
                        "SANDBOX_IMAGE_UNVERIFIED", failure.getMessage(), elapsedMillis(startedNs));
            }
            if (!missing.isEmpty()) {
                long elapsed = elapsedMillis(startedNs);
                ExecutionResult missingComp = ExecutionResult.failure(
                        effectiveBackend,
                        runtime,
                        normalizedScriptPath,
                        "SANDBOX_REQUIRED_COMPONENT_MISSING",
                        "沙箱环境「" + env.name() + "」在 Worker " + env.worker() + " 上缺少必需组件："
                                + String.join(", ", missing),
                        elapsed);
                recordImmediateTerminalTask(
                        taskId, env.id(), env.version(), skillIdentity, caller,
                        normalizedScriptPath, startedAtMillis, elapsed, "FAILED", missingComp.errorCode());
                return missingComp;
            }
        }

        ActiveTaskEntry activeEntry = registerActiveTask(
                taskId, env.id(), env.version(), skillIdentity, caller,
                normalizedScriptPath, startedAtMillis, "QUEUED");

        PermitLease lease = null;
        boolean finalized = false;
        try {
            AcquireOutcome acquire = acquirePermits(
                    env, policy, caller.concurrencyKey(), activeEntry, cancellationCheck, startedNs, effectiveBackend, runtime, normalizedScriptPath);
            if (acquire.failureResult() != null) {
                ExecutionResult failure = acquire.failureResult();
                String terminalState = "SANDBOX_QUEUE_TIMEOUT".equals(failure.errorCode()) ? "TIMEOUT" : "FAILED";
                finalizeTask(activeEntry, elapsedMillis(startedNs), terminalState, failure.errorCode());
                finalized = true;
                return failure;
            }
            lease = acquire.lease();

            if (cancellationCheck != null) {
                cancellationCheck.run();
            }

            int timeoutMs = Math.min(plan.workerDefinition().maxTimeoutMs(), Math.max(1_000, env.timeout() * 1_000));
            int maxOutputBytes = Math.min(plan.workerDefinition().maxOutputBytes(), Math.max(1_024, env.out() * 1_024));
            ExecutionRequest rawRequest = requestFactory.apply(timeoutMs, maxOutputBytes);
            String effectiveImageOverride = "opensandbox".equals(workerRegistry.baseProperties().backend())
                    ? env.image()
                    : "";
            ExecutionRequest request = StringUtils.hasText(effectiveImageOverride)
                    ? new ExecutionRequest(
                            rawRequest.skillIdentity(),
                            rawRequest.packageSha256(),
                            rawRequest.contentTreeSha256(),
                            rawRequest.materializedSkillRoot(),
                            rawRequest.manifestFiles(),
                            rawRequest.scriptPath(),
                            rawRequest.runtime(),
                            rawRequest.args(),
                            rawRequest.stdin(),
                            rawRequest.env(),
                            rawRequest.timeoutMs(),
                            rawRequest.maxOutputBytes(),
                            rawRequest.workspace(),
                            effectiveImageOverride)
                    : rawRequest;
            ExecutionResult result = program == null
                    ? plan.executor().execute(request)
                    : plan.executor().executeCode(request, program);

            long totalDurationMs = Math.max(result.durationMs(), elapsedMillis(startedNs));
            if (result.ok()) {
                finalizeTask(activeEntry, totalDurationMs, "SUCCESS", null);
            } else if (result.timedOut() || "SANDBOX_EXECUTION_TIMEOUT".equals(result.errorCode())) {
                String code = StringUtils.hasText(result.errorCode()) ? result.errorCode() : "SANDBOX_EXECUTION_TIMEOUT";
                finalizeTask(activeEntry, totalDurationMs, "TIMEOUT", code);
            } else {
                String code = StringUtils.hasText(result.errorCode()) ? result.errorCode() : "SANDBOX_EXECUTION_FAILED";
                finalizeTask(activeEntry, totalDurationMs, "FAILED", code);
            }
            finalized = true;
            return result;
        } catch (RuntimeException ex) {
            long elapsed = elapsedMillis(startedNs);
            finalizeTask(activeEntry, elapsed, "FAILED", "SKILL_SANDBOX_EXCEPTION");
            finalized = true;
            throw ex;
        } finally {
            if (lease != null) {
                lease.release();
            }
            if (!finalized) {
                finalizeTask(activeEntry, elapsedMillis(startedNs), "FAILED", "SKILL_SANDBOX_ABORTED");
            }
        }
    }

    public List<TaskStatusView> recentTasks() {
        long now = clock.millis();
        synchronized (taskHistoryLock) {
            List<ActiveTaskEntry> activeSnapshot = new ArrayList<>(activeTasks.values());
            activeSnapshot.sort(Comparator.comparingLong(ActiveTaskEntry::sequence).reversed());

            List<TaskStatusView> combined = new ArrayList<>(
                    Math.min(MAX_VISIBLE_TASKS, activeSnapshot.size() + completedTasks.size()));
            for (ActiveTaskEntry entry : activeSnapshot) {
                if (combined.size() >= MAX_VISIBLE_TASKS) {
                    break;
                }
                combined.add(new TaskStatusView(
                        entry.id,
                        entry.envId,
                        entry.version,
                        entry.name,
                        entry.user,
                        entry.source,
                        entry.file,
                        entry.startedAt,
                        Math.max(0L, now - entry.startedAt),
                        entry.state,
                        null));
            }
            for (TaskStatusView completed : completedTasks) {
                if (combined.size() >= MAX_VISIBLE_TASKS) {
                    break;
                }
                combined.add(completed);
            }
            return List.copyOf(combined);
        }
    }

    public int activeCountForEnvironment(String envId) {
        concurrencyLock.lock();
        try {
            return activeByEnvironment.getOrDefault(envId, 0);
        } finally {
            concurrencyLock.unlock();
        }
    }

    public int activeCountForUserKey(String concurrencyKey) {
        concurrencyLock.lock();
        try {
            return activeByUser.getOrDefault(concurrencyKey, 0);
        } finally {
            concurrencyLock.unlock();
        }
    }

    private AcquireOutcome acquirePermits(EnvironmentConfig env,
                                          PolicyConfig policy,
                                          String userKey,
                                          ActiveTaskEntry taskEntry,
                                          Runnable cancellationCheck,
                                          long startedNs,
                                          String backendName,
                                          String runtime,
                                          String scriptPath) {
        String envId = env.id();
        int workerMax = workerRegistry.capacity(env.worker());
        int envMax = Math.max(1, env.max());
        int userLimit = Math.max(1, policy.limit());
        boolean queueEnabled = policy.queue() && policy.waitSeconds() > 0;
        long deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(Math.max(0, policy.waitSeconds()));

        try {
            concurrencyLock.lockInterruptibly();
            try {
                while (true) {
                    int currentEnvActive = activeByEnvironment.getOrDefault(envId, 0);
                    int currentUserActive = activeByUser.getOrDefault(userKey, 0);
                    int workerActive = activeByWorker.getOrDefault(env.worker(), 0);
                    if (currentEnvActive < envMax && currentUserActive < userLimit && workerActive < workerMax) {
                        activeByWorker.put(env.worker(), workerActive + 1);
                        activeByEnvironment.put(envId, currentEnvActive + 1);
                        activeByUser.put(userKey, currentUserActive + 1);
                        updateActiveTaskState(taskEntry, "RUNNING");
                        return new AcquireOutcome(new PermitLease(envId, userKey, env.worker()), null);
                    }

                    if (!queueEnabled) {
                        String reason = currentUserActive >= userLimit
                                ? "当前用户沙箱脚本并发数已达上限（" + userLimit + "）"
                                : workerActive >= workerMax ? "共享 Worker 并发数已达上限（" + workerMax + "）"
                                : "沙箱环境「" + env.name() + "」并发数已达上限（" + envMax + "）";
                        return new AcquireOutcome(
                                null,
                                ExecutionResult.failure(
                                        backendName, runtime, scriptPath,
                                        "SANDBOX_CONCURRENCY_LIMIT", reason, elapsedMillis(startedNs)));
                    }

                    if (cancellationCheck != null) {
                        cancellationCheck.run();
                    }
                    long remainingNs = deadlineNs - System.nanoTime();
                    if (remainingNs <= 0L) {
                        return new AcquireOutcome(
                                null,
                                ExecutionResult.failure(
                                        backendName, runtime, scriptPath,
                                        "SANDBOX_QUEUE_TIMEOUT",
                                        "沙箱并发排队等待超时（" + policy.waitSeconds() + " 秒）",
                                        elapsedMillis(startedNs)));
                    }
                    long waitSliceNs = Math.min(remainingNs, CANCEL_POLL_INTERVAL_NANOS);
                    slotAvailable.awaitNanos(waitSliceNs);
                }
            } finally {
                concurrencyLock.unlock();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new AcquireOutcome(
                    null,
                    ExecutionResult.failure(
                            backendName, runtime, scriptPath,
                            "SKILL_SANDBOX_INTERRUPTED",
                            "沙箱排队等待被中断",
                            elapsedMillis(startedNs)));
        }
    }

    private ActiveTaskEntry registerActiveTask(String id,
                                               String envId,
                                               int version,
                                               String name,
                                               ResolvedCaller caller,
                                               String file,
                                               long startedAt,
                                               String initialState) {
        ActiveTaskEntry entry = new ActiveTaskEntry(
                taskSequence.incrementAndGet(),
                id,
                envId,
                version,
                name,
                caller.displayUser(),
                caller.source(),
                file,
                startedAt,
                initialState);
        synchronized (taskHistoryLock) {
            activeTasks.put(id, entry);
        }
        return entry;
    }

    private void updateActiveTaskState(ActiveTaskEntry entry, String nextState) {
        synchronized (taskHistoryLock) {
            entry.state = nextState;
        }
    }

    private void finalizeTask(ActiveTaskEntry entry, long durationMs, String terminalState, String errorCode) {
        TaskStatusView completed = new TaskStatusView(
                entry.id,
                entry.envId,
                entry.version,
                entry.name,
                entry.user,
                entry.source,
                entry.file,
                entry.startedAt,
                Math.max(0L, durationMs),
                terminalState,
                StringUtils.hasText(errorCode) ? errorCode : null);
        synchronized (taskHistoryLock) {
            activeTasks.remove(entry.id);
            completedTasks.addFirst(completed);
            while (completedTasks.size() > MAX_COMPLETED_TASKS) {
                completedTasks.removeLast();
            }
        }
    }

    private void recordImmediateTerminalTask(String id,
                                             String envId,
                                             int version,
                                             String name,
                                             ResolvedCaller caller,
                                             String file,
                                             long startedAt,
                                             long durationMs,
                                             String state,
                                             String errorCode) {
        TaskStatusView completed = new TaskStatusView(
                id,
                envId,
                version,
                name,
                caller.displayUser(),
                caller.source(),
                file,
                startedAt,
                Math.max(0L, durationMs),
                state,
                StringUtils.hasText(errorCode) ? errorCode : null);
        synchronized (taskHistoryLock) {
            completedTasks.addFirst(completed);
            while (completedTasks.size() > MAX_COMPLETED_TASKS) {
                completedTasks.removeLast();
            }
        }
    }

    private static long elapsedMillis(long startedNs) {
        return Math.max(0L, (System.nanoTime() - startedNs) / 1_000_000L);
    }

    public record BoundTaskPlan(
            SandboxConfigSnapshot snapshot,
            EnvironmentConfig environment,
            WorkerDefinition workerDefinition,
            SkillSandboxExecutor executor) {
    }

    public record ResolvedCaller(String source, String displayUser, String concurrencyKey) {

        public static ResolvedCaller from(WorkflowExecutionIdentity identity) {
            if (identity == null) {
                return new ResolvedCaller("DEBUG_UNTRUSTED", "anonymous", "DEBUG_UNTRUSTED|anonymous");
            }
            String src = identity.source() == null ? "DEBUG_UNTRUSTED" : identity.source().name();
            String tenant = StringUtils.hasText(identity.tenantId()) ? identity.tenantId().trim() : "default";
            String project = StringUtils.hasText(identity.projectCode()) ? identity.projectCode().trim() : "-";

            if (StringUtils.hasText(identity.userId())) {
                String rawUser = identity.userId().trim();
                String safeDisplay = redactPrincipalIfCredentialHash(rawUser);
                String bucketKey = src + "|" + tenant + "|" + project + "|" + rawUser;
                return new ResolvedCaller(src, safeDisplay, bucketKey);
            }
            if (identity.projectTrusted() && StringUtils.hasText(identity.projectCode())) {
                String proj = identity.projectCode().trim();
                return new ResolvedCaller(src, "project:" + proj, src + "|" + tenant + "|" + proj + "|_project_");
            }
            return new ResolvedCaller(src, "anonymous", "DEBUG_UNTRUSTED|anonymous");
        }

        private static String redactPrincipalIfCredentialHash(String rawUser) {
            if (rawUser.startsWith("ai-coding-") && rawUser.length() > 24) {
                return rawUser.substring(0, 18) + "...";
            }
            if (rawUser.length() > 64) {
                return rawUser.substring(0, 61) + "...";
            }
            return rawUser;
        }
    }

    private final class PermitLease {
        private final String envId;
        private final String userKey;
        private final AtomicBoolean released = new AtomicBoolean(false);

        private final String workerId;

        private PermitLease(String envId, String userKey, String workerId) {
            this.workerId = workerId;
            this.envId = envId;
            this.userKey = userKey;
        }

        void release() {
            if (!released.compareAndSet(false, true)) {
                return;
            }
            concurrencyLock.lock();
            try {
                activeByWorker.computeIfPresent(workerId, (id, count) -> count <= 1 ? null : count - 1);
                int envNext = activeByEnvironment.getOrDefault(envId, 1) - 1;
                if (envNext <= 0) {
                    activeByEnvironment.remove(envId);
                } else {
                    activeByEnvironment.put(envId, envNext);
                }
                int userNext = activeByUser.getOrDefault(userKey, 1) - 1;
                if (userNext <= 0) {
                    activeByUser.remove(userKey);
                } else {
                    activeByUser.put(userKey, userNext);
                }
                slotAvailable.signalAll();
            } finally {
                concurrencyLock.unlock();
            }
        }
    }

    private record AcquireOutcome(PermitLease lease, ExecutionResult failureResult) {
    }

    private static final class ActiveTaskEntry {
        final long sequence;
        final String id;
        final String envId;
        final int version;
        final String name;
        final String user;
        final String source;
        final String file;
        final long startedAt;
        volatile String state;

        private ActiveTaskEntry(long sequence,
                                String id,
                                String envId,
                                int version,
                                String name,
                                String user,
                                String source,
                                String file,
                                long startedAt,
                                String state) {
            this.sequence = sequence;
            this.id = id;
            this.envId = envId;
            this.version = version;
            this.name = name;
            this.user = user;
            this.source = source;
            this.file = file;
            this.startedAt = startedAt;
            this.state = state;
        }

        long sequence() {
            return sequence;
        }
    }
}
