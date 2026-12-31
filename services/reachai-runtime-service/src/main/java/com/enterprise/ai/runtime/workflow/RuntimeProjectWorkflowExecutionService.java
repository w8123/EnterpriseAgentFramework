package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeStepExecutionObserver;
import com.enterprise.ai.runtime.execution.RuntimeInteractionResumeService;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowApprovalService;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.execution.WorkflowExternalDecisionResumePort;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter;
import com.enterprise.ai.runtime.trace.RuntimeTraceRootService;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowRunTraceRecorder.RunTraceHandle;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.DEFAULT_TIMEOUT_MS;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.MAX_TIMEOUT_MS;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.castMap;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.externalApiIdentity;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.firstNonBlank;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.newExecutionId;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.newTraceId;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.projectIdentity;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.requireExecutionId;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.requireProjectCode;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.requireWorkflowId;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.resolveTimeoutMs;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.runningView;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.sendSse;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.text;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.toExternalRunRequest;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.ttlSeconds;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.viewFromDurableSession;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.viewFromResumeResponse;

/**
 * Governed Runtime execution & signal/resume service for published project Workflows.
 *
 * <p>Executes only immutable published snapshots belonging to the Control-verified project,
 * supports sync, real-time SSE token streaming, async start + polling, durable suspension on
 * HUMAN_APPROVAL / INTERACTION, idempotent signal/resume, and hard in-flight cancellation.</p>
 */
@Service
public class RuntimeProjectWorkflowExecutionService implements WorkflowExternalDecisionResumePort {

    private static final Logger log = LoggerFactory.getLogger(RuntimeProjectWorkflowExecutionService.class);
    private static final long STREAM_TIMEOUT_MS = 600_000L;
    private static final int MAX_CALLBACK_CONFIGS = 2_000;

    private final RuntimeWorkflowDefinitionMapper workflowMapper;
    private final RuntimeWorkflowVersionMapper versionMapper;
    private final RuntimePublishedWorkflowSnapshotQuery snapshotQuery;
    private final RuntimeGraphSpecExecutor graphSpecExecutor;
    private final RuntimeWorkflowInteractionSessionService interactionSessionService;
    private final RuntimeInteractionResumeService interactionResumeService;
    private final ObjectMapper objectMapper;
    private final RuntimeProjectWorkflowExecutionStore executionStore;
    private final RuntimeWorkflowWebhookDispatcher webhookDispatcher;
    private final RuntimeWorkflowOtelTraceExporter otelTraceExporter;
    private volatile RuntimeTraceRootService rootSpans;
    private volatile RuntimeTraceEvidenceWriter traceEvidence;
    private volatile RuntimeRunLifecycleService runLifecycleService;
    private volatile RuntimeWorkflowConversationService conversationService;
    private volatile RuntimeWorkflowCheckpointService checkpointService;

    private final Map<String, RuntimeWorkflowWebhookDispatcher.CallbackConfig> callbackConfigs =
            Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, RuntimeWorkflowWebhookDispatcher.CallbackConfig> eldest) {
                    return size() > MAX_CALLBACK_CONFIGS;
                }
            });
    private final ConcurrentHashMap<String, RuntimeGraphSpecExecutionCancellation> activeCancellations =
            new ConcurrentHashMap<>();

    @Autowired
    public RuntimeProjectWorkflowExecutionService(
            RuntimeWorkflowDefinitionMapper workflowMapper,
            RuntimeWorkflowVersionMapper versionMapper,
            RuntimePublishedWorkflowSnapshotQuery snapshotQuery,
            RuntimeGraphSpecExecutor graphSpecExecutor,
            RuntimeWorkflowInteractionSessionService interactionSessionService,
            RuntimeInteractionResumeService interactionResumeService,
            ObjectMapper objectMapper,
            RuntimeProjectWorkflowExecutionStore executionStore,
            RuntimeWorkflowWebhookDispatcher webhookDispatcher,
            RuntimeWorkflowOtelTraceExporter otelTraceExporter) {
        this.workflowMapper = workflowMapper;
        this.versionMapper = versionMapper;
        this.snapshotQuery = snapshotQuery;
        this.graphSpecExecutor = graphSpecExecutor;
        this.interactionSessionService = interactionSessionService;
        this.interactionResumeService = interactionResumeService;
        this.objectMapper = objectMapper;
        this.executionStore = java.util.Objects.requireNonNull(executionStore, "executionStore");
        this.webhookDispatcher = webhookDispatcher;
        this.otelTraceExporter = otelTraceExporter;
    }

    @Autowired(required = false)
    public void setRootSpans(RuntimeTraceRootService rootSpans) {
        this.rootSpans = rootSpans;
    }

    @Autowired(required = false)
    public void setTraceEvidence(RuntimeTraceEvidenceWriter traceEvidence) {
        this.traceEvidence = traceEvidence;
    }

    @Autowired(required = false)
    public void setRunLifecycleService(RuntimeRunLifecycleService runLifecycleService) {
        this.runLifecycleService = runLifecycleService;
    }

    @Autowired(required = false)
    public void setConversationService(RuntimeWorkflowConversationService conversationService) {
        this.conversationService = conversationService;
    }

    @Autowired(required = false)
    public void setCheckpointService(RuntimeWorkflowCheckpointService checkpointService) {
        this.checkpointService = checkpointService;
    }

    private final AtomicInteger asyncThreadSeq = new AtomicInteger(1);
    private final ExecutorService asyncExecutor = new ThreadPoolExecutor(
            4, 32, 60L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(256),
            runnable -> {
                Thread thread = new Thread(runnable, "reachai-project-wf-exec-" + asyncThreadSeq.getAndIncrement());
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());
    private final ScheduledExecutorService timeoutScheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "reachai-project-wf-timeout");
        thread.setDaemon(true);
        return thread;
    });

    @PreDestroy
    void shutdownExecutors() {
        asyncExecutor.shutdown();
        timeoutScheduler.shutdown();
    }

    public record RunRequest(
            Long projectId,
            String projectCode,
            String workflowCode,
            String workflowId,
            Long versionId,
            String message,
            Map<String, Object> inputs,
            Long timeoutMs,
            String actorId,
            String idempotencyKey,
            String businessKey,
            String callbackUrl,
            String callbackSecret,
            String webhookFormat,
            String conversationId,
            List<String> interruptBefore,
            List<String> interruptAfter) {
        public RunRequest(Long projectId, String projectCode, String workflowCode, String workflowId,
                          Long versionId, String message, Map<String, Object> inputs, Long timeoutMs,
                          String actorId) {
            this(projectId, projectCode, workflowCode, workflowId, versionId, message, inputs, timeoutMs, actorId,
                    null, null, null, null, null, null, null, null);
        }
        public RunRequest(Long projectId, String projectCode, String workflowCode, String workflowId,
                          Long versionId, String message, Map<String, Object> inputs, Long timeoutMs,
                          String actorId, String idempotencyKey, String businessKey,
                          String callbackUrl, String callbackSecret, String webhookFormat, String conversationId) {
            this(projectId, projectCode, workflowCode, workflowId, versionId, message, inputs, timeoutMs, actorId,
                    idempotencyKey, businessKey, callbackUrl, callbackSecret, webhookFormat, conversationId, null, null);
        }
    }

    public record SignalRequest(
            Long projectId,
            String projectCode,
            String action,
            Map<String, Object> values,
            String message,
            String idempotencyKey,
            String actorId) {
    }

    public record ExternalRunRequest(
            Long versionId,
            String message,
            Map<String, Object> inputs,
            Long timeoutMs,
            String idempotencyKey,
            String businessKey,
            String callbackUrl,
            String callbackSecret,
            String webhookFormat,
            String conversationId) {
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public record ExecutionView(
            String executionId,
            String traceId,
            String projectCode,
            String workflowId,
            String workflowCode,
            Long versionId,
            String status,
            boolean success,
            boolean waiting,
            String code,
            String answer,
            Object structuredOutput,
            String nodeId,
            String nodeType,
            String interactionId,
            Object uiRequest,
            String errorMessage,
            String startedAt,
            String updatedAt,
            String idempotencyKey,
            String businessKey,
            String conversationId,
            Map<String, Object> conversationVariables) {
        public ExecutionView(String executionId, String traceId, String projectCode, String workflowId,
                             String workflowCode, Long versionId, String status, boolean success, boolean waiting,
                             String code, String answer, Object structuredOutput, String nodeId, String nodeType,
                             String interactionId, Object uiRequest, String errorMessage,
                             String startedAt, String updatedAt) {
            this(executionId, traceId, projectCode, workflowId, workflowCode, versionId, status, success, waiting,
                    code, answer, structuredOutput, nodeId, nodeType, interactionId, uiRequest, errorMessage,
                    startedAt, updatedAt, null, null, null, null);
        }

        public ExecutionView(String executionId, String traceId, String projectCode, String workflowId,
                             String workflowCode, Long versionId, String status, boolean success, boolean waiting,
                             String code, String answer, Object structuredOutput, String nodeId, String nodeType,
                             String interactionId, Object uiRequest, String errorMessage,
                             String startedAt, String updatedAt, String idempotencyKey, String businessKey) {
            this(executionId, traceId, projectCode, workflowId, workflowCode, versionId, status, success, waiting,
                    code, answer, structuredOutput, nodeId, nodeType, interactionId, uiRequest, errorMessage,
                    startedAt, updatedAt, idempotencyKey, businessKey, null, null);
        }
    }

    public ExecutionView run(RunRequest request) {
        ResolvedTarget target = resolvePublishedTarget(request);
        return executeSync(target, target.projectCode(),
                projectIdentity(target.projectId(), target.projectCode()), request);
    }

    /** Only the signed personal entry can supply this user. Never assign the user a project identity. */
    public ExecutionView runPersonal(String user, String workflowId, String message, Map<String,Object> input) {
        if (user == null || !user.matches("platform-user:[1-9][0-9]{0,18}") || workflowId == null
                || !workflowId.matches("[A-Za-z0-9_-]{1,32}")) {
            throw new ExecutionException(403,"PERSONAL_APP_DENIED","应用不可用");
        }
        var workflow = workflowMapper.selectById(workflowId);
        if (workflow == null || !workflowId.equals(workflow.getId()) || !"ACTIVE".equals(workflow.getStatus())
                || workflow.getProjectId() != null || StringUtils.hasText(workflow.getProjectCode())) {
            throw new ExecutionException(403,"PERSONAL_APP_DENIED","应用不可用");
        }
        ResolvedTarget target = resolveExternalPublishedTarget(workflowId, null);
        if (!workflowId.equals(target.workflowId()) || target.projectId() != null || StringUtils.hasText(target.projectCode())) {
            throw new ExecutionException(403,"PERSONAL_APP_DENIED","应用不可用");
        }
        var risk = RuntimeWorkflowPersonalRisk.inspect(target.snapshot().graphSpecJson(), versionMapper);
        if (risk.mounted() && !risk.readOnly()) {
            throw new ExecutionException(403, "PERSONAL_APP_EGRESS_DENIED", "无法确认全部流程依赖均为已授权的只读查询");
        }
        var identity = WorkflowExecutionIdentity.personal(user, workflowId, target.versionId());
        var command = new RunRequest(null,null,target.workflowCode(),workflowId,target.versionId(),
                message,input == null ? Map.of() : input,null,user);
        return executeSync(target, "personal:" + user + ":" + workflowId, identity, command);
    }

    public ExecutionView runExternal(String verifiedWorkflowId, ExternalRunRequest request) {
        ResolvedTarget target = resolveExternalPublishedTarget(verifiedWorkflowId, request);
        RunRequest normalized = toExternalRunRequest(target, request);
        return executeSync(target, RuntimeProjectWorkflowExecutionStore.externalWorkflowScope(target.workflowId()),
                externalApiIdentity(target), normalized);
    }

    private ExecutionView executeSync(ResolvedTarget target,
                                      String storageScope,
                                      WorkflowExecutionIdentity identity,
                                      RunRequest request) {
        RuntimeWorkflowWebhookDispatcher.CallbackConfig callback = validateAndBuildCallback(request, identity);
        String idempotencyKey = text(request.idempotencyKey());
        String businessKey = text(request.businessKey());
        String executionId = newExecutionId();
        String traceId = newTraceId();
        String startedAt = Instant.now().toString();
        ExecutionView initial = runningView(executionId, traceId, target, startedAt, idempotencyKey, businessKey);
        String fingerprint = requestFingerprint(target, request);
        ExecutionView existing = claimOrResolveIdempotent(target, storageScope, fingerprint, initial);
        if (existing != null) return existing;
        registerCallback(executionId, callback);
        RuntimeGraphSpecExecutionCancellation cancellation = RuntimeGraphSpecExecutionCancellation.withDispatchGuard(
                () -> executionStore.stopBeforeDispatch(storageScope, executionId));
        activeCancellations.put(executionId, cancellation);
        ScheduledFuture<?> timeoutTask = scheduleTimeout(cancellation, resolveTimeoutMs(request.timeoutMs()));
        try {
            return executeAndPersist(executionId, traceId, startedAt, target, storageScope, identity, request,
                    fingerprint, callback, RuntimeGraphSpecExecutionEventSink.NOOP, cancellation);
        } catch (RuntimeException ex) {
            failIfRunning(target, storageScope, initial, callback, "WORKFLOW_EXECUTION_FAILED");
            throw ex;
        } finally {
            timeoutTask.cancel(false);
            activeCancellations.remove(executionId, cancellation);
        }
    }

    public ExecutionView start(RunRequest request) {
        ResolvedTarget target = resolvePublishedTarget(request);
        return executeAsync(target, target.projectCode(),
                projectIdentity(target.projectId(), target.projectCode()), request);
    }

    public ExecutionView startExternal(String verifiedWorkflowId, ExternalRunRequest request) {
        ResolvedTarget target = resolveExternalPublishedTarget(verifiedWorkflowId, request);
        RunRequest normalized = toExternalRunRequest(target, request);
        return executeAsync(target, RuntimeProjectWorkflowExecutionStore.externalWorkflowScope(target.workflowId()),
                externalApiIdentity(target), normalized);
    }

    private ExecutionView executeAsync(ResolvedTarget target,
                                       String storageScope,
                                       WorkflowExecutionIdentity identity,
                                       RunRequest request) {
        RuntimeWorkflowWebhookDispatcher.CallbackConfig callback = validateAndBuildCallback(request, identity);
        String idempotencyKey = text(request.idempotencyKey());
        String businessKey = text(request.businessKey());
        String executionId = newExecutionId();
        String traceId = newTraceId();
        String startedAt = Instant.now().toString();
        ExecutionView initial = runningView(executionId, traceId, target, startedAt, idempotencyKey, businessKey);
        String fingerprint = requestFingerprint(target, request);
        ExecutionView existing = claimOrResolveIdempotent(target, storageScope, fingerprint, initial);
        if (existing != null) return existing;
        registerCallback(executionId, callback);
        RuntimeGraphSpecExecutionCancellation cancellation = RuntimeGraphSpecExecutionCancellation.withDispatchGuard(
                () -> executionStore.stopBeforeDispatch(storageScope, executionId));
        activeCancellations.put(executionId, cancellation);
        ScheduledFuture<?> timeoutTask = scheduleTimeout(cancellation, resolveTimeoutMs(request.timeoutMs()));
        try {
            CompletableFuture.runAsync(() -> {
                try {
                    executeAndPersist(executionId, traceId, startedAt, target, storageScope, identity, request,
                            fingerprint, callback, RuntimeGraphSpecExecutionEventSink.NOOP, cancellation);
                } catch (RuntimeException ex) {
                    failIfRunning(target, storageScope, initial, callback, "WORKFLOW_EXECUTION_FAILED");
                } finally {
                    timeoutTask.cancel(false);
                    activeCancellations.remove(executionId, cancellation);
                }
            }, asyncExecutor);
        } catch (RejectedExecutionException overloaded) {
            timeoutTask.cancel(false);
            activeCancellations.remove(executionId, cancellation);
            callbackConfigs.remove(executionId);
            failIfRunning(target, storageScope, initial, callback, "WORKFLOW_EXECUTION_OVERLOADED");
            throw new ExecutionException(429, "WORKFLOW_EXECUTION_OVERLOADED", "工作流异步执行队列已满，请稍后重试");
        }
        return initial;
    }

    public SseEmitter stream(RunRequest request) {
        ResolvedTarget target = resolvePublishedTarget(request);
        return executeStream(target, target.projectCode(),
                projectIdentity(target.projectId(), target.projectCode()), request);
    }

    public SseEmitter streamExternal(String verifiedWorkflowId, ExternalRunRequest request) {
        ResolvedTarget target = resolveExternalPublishedTarget(verifiedWorkflowId, request);
        RunRequest normalized = toExternalRunRequest(target, request);
        return executeStream(target, RuntimeProjectWorkflowExecutionStore.externalWorkflowScope(target.workflowId()),
                externalApiIdentity(target), normalized);
    }

    private SseEmitter executeStream(ResolvedTarget target,
                                     String storageScope,
                                     WorkflowExecutionIdentity identity,
                                     RunRequest request) {
        RuntimeWorkflowWebhookDispatcher.CallbackConfig callback = validateAndBuildCallback(request, identity);
        String executionId = newExecutionId();
        String traceId = newTraceId();
        String startedAt = Instant.now().toString();
        ExecutionView initial = runningView(executionId, traceId, target, startedAt,
                text(request.idempotencyKey()), text(request.businessKey()));
        String fingerprint = requestFingerprint(target, request);
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);
        ExecutionView existing = claimOrResolveIdempotent(target, storageScope, fingerprint, initial);
        if (existing != null) {
            sendSse(objectMapper, emitter, streamEvent(existing.status()), existing);
            emitter.complete();
            return emitter;
        }
        registerCallback(executionId, callback);
        RuntimeGraphSpecExecutionCancellation cancellation = RuntimeGraphSpecExecutionCancellation.withDispatchGuard(
                () -> executionStore.stopBeforeDispatch(storageScope, executionId));
        activeCancellations.put(executionId, cancellation);
        AtomicBoolean finished = new AtomicBoolean(false);
        Runnable onDisconnect = () -> {
            if (!finished.get()) {
                cancellation.cancel();
            }
        };
        emitter.onCompletion(() -> {
            finished.set(true);
            activeCancellations.remove(executionId, cancellation);
        });
        emitter.onTimeout(() -> {
            onDisconnect.run();
            emitter.complete();
        });
        emitter.onError(error -> onDisconnect.run());

        ScheduledFuture<?> timeoutTask = scheduleTimeout(cancellation, resolveTimeoutMs(request.timeoutMs()));
        Runnable streamTask = () -> {
            boolean resultStored = false;
            try {
                Map<String, Object> startedPayload = new LinkedHashMap<>();
                startedPayload.put("executionId", executionId);
                startedPayload.put("traceId", traceId);
                if (StringUtils.hasText(target.projectCode())) {
                    startedPayload.put("projectCode", target.projectCode());
                }
                startedPayload.put("workflowId", target.workflowId());
                startedPayload.put("workflowCode", target.workflowCode());
                startedPayload.put("versionId", target.versionId());
                sendSse(objectMapper, emitter, "execution.started", startedPayload);
                RuntimeGraphSpecExecutionEventSink sink =
                        RuntimeProjectWorkflowExecutionSupport.buildSseEventSink(objectMapper, emitter, executionId);
                ExecutionView result = executeAndPersist(executionId, traceId, startedAt, target, storageScope,
                        identity, request, fingerprint, callback, sink, cancellation);
                resultStored = true;
                sendSse(objectMapper, emitter, streamEvent(result.status()), result);
                finished.set(true);
                emitter.complete();
            } catch (Exception ex) {
                finished.set(true);
                // The emitter may close after the terminal write and callback. Never replay either.
                if (!resultStored) failIfRunning(target, storageScope, initial, callback, "WORKFLOW_EXECUTION_STREAM_FAILED");
                if (!cancellation.isCancelled()) {
                    try {
                        sendSse(objectMapper, emitter, "execution.error", Map.of(
                                "executionId", executionId,
                                "code", "WORKFLOW_EXECUTION_STREAM_FAILED",
                                "message", ex.getMessage() == null ? "Workflow execution failed" : ex.getMessage()));
                    } catch (Exception ignored) {
                        // Emitter already closed.
                    }
                }
                emitter.complete();
            } finally {
                timeoutTask.cancel(false);
                activeCancellations.remove(executionId, cancellation);
            }
        };
        try {
            asyncExecutor.execute(streamTask);
        } catch (RejectedExecutionException overloaded) {
            timeoutTask.cancel(false);
            activeCancellations.remove(executionId, cancellation);
            failIfRunning(target, storageScope, initial, callback, "WORKFLOW_EXECUTION_OVERLOADED");
            throw new ExecutionException(429, "WORKFLOW_EXECUTION_OVERLOADED", "工作流异步执行队列已满，请稍后重试");
        }
        return emitter;
    }

    private static String streamEvent(String status) {
        return switch (status) {
            case "COMPLETED" -> "execution.completed";
            case "WAITING_INPUT" -> "execution.waiting";
            case "CANCELLED" -> "execution.cancelled";
            case "RUNNING", "CANCELLING" -> "execution.snapshot";
            default -> "execution.failed";
        };
    }

    private void failIfRunning(ResolvedTarget target, String scope, ExecutionView initial,
                               RuntimeWorkflowWebhookDispatcher.CallbackConfig callback, String code) {
        var failed = new ExecutionView(initial.executionId(), initial.traceId(), initial.projectCode(),
                initial.workflowId(), initial.workflowCode(), initial.versionId(), "FAILED", false, false, code,
                null, null, null, null, null, null, "Execution interrupted. Verify any external effects before retrying.",
                initial.startedAt(), Instant.now().toString(), initial.idempotencyKey(), initial.businessKey());
        try {
            // A stream can disconnect after a successful write. Only transition a still-running record.
            var saved = executionStore.finishRunning(target.projectId(), scope, failed, null);
            if (saved == failed || ("CANCELLED".equals(saved.status()) && callbackConfigs.containsKey(initial.executionId()))) {
                dispatchWebhook(initial.executionId(), callback, saved);
            }
        } catch (RuntimeException persistenceError) {
            log.error("Unable to record interrupted workflow {}", initial.executionId(), persistenceError);
        }
    }

    public ExecutionView get(String projectCode, String executionId) {
        String code = requireProjectCode(projectCode);
        String id = requireExecutionId(executionId);
        Optional<ExecutionView> stored = executionStore.findById(code, id);
        if (stored.isPresent()) {
            ExecutionView current = stored.get();
            if ("WAITING_INPUT".equals(current.status())
                    && StringUtils.hasText(current.interactionId())
                    && interactionSessionService.hasPendingExternalDecision(current.interactionId())) {
                ExecutionView reconciled = reconcileExternalDecisionSafely(
                        code, id, current.interactionId(), "POLL_RECONCILIATION");
                if (reconciled != null) {
                    return reconciled;
                }
            }
            return current;
        }
        Optional<RuntimeWorkflowInteractionSessionService.WaitingSessionSummary> durable =
                interactionSessionService.findLatestByRunId(id, code);
        if (durable.isEmpty()) {
            throw new ExecutionException(404, "WORKFLOW_EXECUTION_NOT_FOUND", "Workflow execution not found");
        }
        if ("WAITING_USER".equalsIgnoreCase(durable.get().status())
                && interactionSessionService.hasPendingExternalDecision(durable.get().interactionId())) {
            ExecutionView reconciled = reconcileExternalDecisionSafely(
                    code, id, durable.get().interactionId(), "POLL_RECONCILIATION");
            if (reconciled != null) {
                return reconciled;
            }
        }
        return viewFromDurableSession(id, code, durable.get());
    }

    @Override
    public void onExternalDecisionRecorded(String projectCode,
                                           String runId,
                                           String interactionId,
                                           String decisionSource) {
        if (!StringUtils.hasText(projectCode) || !StringUtils.hasText(runId) || !StringUtils.hasText(interactionId)) {
            return;
        }
        reconcileExternalDecisionSafely(projectCode.trim(), runId.trim(), interactionId.trim(), decisionSource);
    }

    private ExecutionView reconcileExternalDecisionSafely(String projectCode,
                                                          String executionId,
                                                          String interactionId,
                                                          String decisionSource) {
        try {
            Optional<ExecutionView> stored = executionStore.findById(projectCode, executionId);
            if (stored.isEmpty()) {
                return null;
            }
            if (!"WAITING_INPUT".equals(stored.get().status())) {
                return stored.get();
            }
            String actor = StringUtils.hasText(decisionSource) ? decisionSource.trim() : "external-approval";
            return signal(projectCode, null, executionId, new SignalRequest(
                    null, projectCode, "submit", Map.of(), null,
                    "auto-resume:" + interactionId, actor));
        } catch (RuntimeException ex) {
            log.debug("Auto-resume skipped or already handled for executionId={}: {}", executionId, ex.getMessage());
            return executionStore.findById(projectCode, executionId).orElse(null);
        }
    }

    public ExecutionView getExternal(String verifiedWorkflowId, String executionId) {
        String wfId = requireWorkflowId(verifiedWorkflowId);
        String id = requireExecutionId(executionId);
        String scope = RuntimeProjectWorkflowExecutionStore.externalWorkflowScope(wfId);
        ExecutionView stored = executionStore.findByWorkflowId(scope, wfId, id)
                .orElseThrow(() -> new ExecutionException(404, "WORKFLOW_EXECUTION_NOT_FOUND",
                        "Workflow execution not found"));
        return RuntimeProjectWorkflowExecutionSupport.withResolvedProjectCode(workflowMapper, stored, wfId);
    }

    public Map<String, Object> getExternalParameters(String verifiedWorkflowId) {
        ResolvedTarget target = resolveExternalPublishedTarget(verifiedWorkflowId, null);
        return RuntimeProjectWorkflowExecutionSupport.buildExternalParameters(target, workflowMapper, objectMapper);
    }

    public Map<String, Object> getExternalExecutionTrace(String verifiedWorkflowId, String executionId) {
        String wfId = requireWorkflowId(verifiedWorkflowId);
        String id = requireExecutionId(executionId);
        String scope = RuntimeProjectWorkflowExecutionStore.externalWorkflowScope(wfId);
        ExecutionView view = getExternal(wfId, id);
        Map<String, Object> otlp = executionStore.findOtelTrace(scope, id)
                .orElseGet(() -> otelTraceExporter.buildOtlpTrace(view, null));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("executionId", view.executionId());
        out.put("traceId", view.traceId());
        out.put("workflowId", view.workflowId());
        out.put("versionId", view.versionId());
        out.put("status", view.status());
        out.put("success", view.success());
        out.put("startedAt", view.startedAt());
        out.put("updatedAt", view.updatedAt());
        out.put("otlp", otlp);
        return out;
    }

    public ExecutionView cancelExternal(String verifiedWorkflowId, String executionId) {
        String wfId = requireWorkflowId(verifiedWorkflowId);
        String id = requireExecutionId(executionId);
        String scope = RuntimeProjectWorkflowExecutionStore.externalWorkflowScope(wfId);
        ExecutionView prev = executionStore.findByWorkflowId(scope, wfId, id)
                .orElseThrow(() -> new ExecutionException(404, "WORKFLOW_EXECUTION_NOT_FOUND",
                        "Workflow execution not found"));
        if ("RUNNING".equals(prev.status())) {
            var workflow = workflowMapper.selectById(wfId);
            prev = requestStop(workflow == null ? null : workflow.getProjectId(), scope, prev);
        }
        return RuntimeProjectWorkflowExecutionSupport.withResolvedProjectCode(workflowMapper, prev, wfId);
    }

    private ExecutionView requestStop(Long projectId, String scope, ExecutionView prev) {
        ExecutionView requested = executionStore.requestCancellation(projectId, scope, prev);
        if ("CANCELLING".equals(requested.status())) {
            var active = activeCancellations.get(prev.executionId());
            if (active != null) active.cancel();
        }
        return requested;
    }

    public List<ExecutionView> listByBusinessKey(String projectCode, String businessKey, int limit) {
        String code = requireProjectCode(projectCode);
        String biz = text(businessKey);
        if (biz == null || biz.length() > 128) {
            throw new ExecutionException(400, "BUSINESS_KEY_INVALID", "businessKey is required (max 128 chars)");
        }
        return executionStore.listByBusinessKey(code, biz, limit);
    }

    public Map<String, Object> getOtelTrace(String projectCode, String executionId) {
        String code = requireProjectCode(projectCode);
        String id = requireExecutionId(executionId);
        Optional<Map<String, Object>> trace = executionStore.findOtelTrace(code, id);
        if (trace.isPresent()) {
            return trace.get();
        }
        ExecutionView view = get(code, id);
        return otelTraceExporter.buildOtlpTrace(view, null);
    }

    public ExecutionView signal(String projectCode, Long projectId, String executionId, SignalRequest request) {
        String code = requireProjectCode(projectCode);
        String id = requireExecutionId(executionId);
        ExecutionView tracked = executionStore.findById(code, id).orElse(null);
        if (tracked != null && ("CANCELLED".equals(tracked.status()) || "CANCELLING".equals(tracked.status())
                || "RUNNING".equals(tracked.status()))) {
            throw new ExecutionException(409, "WORKFLOW_EXECUTION_NOT_WAITING",
                    "Workflow execution cannot accept an interaction in its current state");
        }
        RuntimeWorkflowCheckpointService currentCp = this.checkpointService;
        if (tracked != null && "WORKFLOW_BREAKPOINT_PAUSED".equals(tracked.code()) && currentCp != null) {
            String act = request == null || !StringUtils.hasText(request.action())
                    ? "continue" : request.action().trim().toLowerCase(Locale.ROOT);
            if (!"cancel".equals(act)) {
                return currentCp.recover(code, projectId, id, null);
            }
        }
        String interactionId = tracked == null ? null : tracked.interactionId();
        RuntimeWorkflowInteractionSessionService.WaitingSessionSummary durable = null;
        if (!StringUtils.hasText(interactionId)) {
            durable = interactionSessionService.findLatestByRunId(id, code).orElse(null);
            if (durable != null) {
                interactionId = durable.interactionId();
            }
        }
        if (!StringUtils.hasText(interactionId)) {
            throw new ExecutionException(409, "WORKFLOW_EXECUTION_NOT_WAITING",
                    "Workflow execution has no waiting interaction to signal");
        }

        WorkflowExecutionIdentity identity = projectIdentity(projectId, code);
        RuntimeInteractionResumeService.Ownership ownership = new RuntimeInteractionResumeService.Ownership(
                code, id, identity);
        Map<String, Object> resumeRequest = new LinkedHashMap<>();
        String action = request == null || !StringUtils.hasText(request.action())
                ? "submit" : request.action().trim().toLowerCase(Locale.ROOT);
        resumeRequest.put("action", action);
        if (request != null && request.values() != null) {
            resumeRequest.put("values", request.values());
        }
        if (request != null && StringUtils.hasText(request.message())) {
            resumeRequest.put("message", request.message());
        }
        if (request != null && StringUtils.hasText(request.idempotencyKey())) {
            resumeRequest.put("idempotencyKey", request.idempotencyKey().trim());
        }
        if (request != null && StringUtils.hasText(request.actorId())) {
            resumeRequest.put("operatorId", "project:" + code + ":" + request.actorId().trim());
        }

        Map<String, Object> resumed = interactionResumeService.resume(interactionId, resumeRequest, ownership);
        if (Boolean.TRUE.equals(resumed.get("idempotentReplay"))) {
            ExecutionView replayBase = tracked != null ? tracked
                    : (durable != null ? viewFromDurableSession(id, code, durable) : null);
            return viewFromResumeResponse(id, code, replayBase, resumed);
        }
        String resumedCode = text(resumed.get("code"));
        if (!Boolean.TRUE.equals(resumed.get("success")) && !Boolean.TRUE.equals(resumed.get("waiting"))
                && resumedCode != null) {
            if ("RUNTIME_INTERACTION_CONFLICT".equals(resumedCode)
                    || "RUNTIME_INTERACTION_NOT_WAITING".equals(resumedCode)) {
                throw new ExecutionException(409, resumedCode,
                        firstNonBlank(text(resumed.get("answer")), "Interaction state conflict"));
            }
            if ("RUNTIME_INTERACTION_FORBIDDEN".equals(resumedCode)) {
                throw new ExecutionException(403, resumedCode,
                        firstNonBlank(text(resumed.get("answer")), "Interaction forbidden"));
            }
            if ("RUNTIME_INTERACTION_EXPIRED".equals(resumedCode)) {
                throw new ExecutionException(410, resumedCode,
                        firstNonBlank(text(resumed.get("answer")), "Interaction expired"));
            }
        }
        ExecutionView base = tracked != null ? tracked
                : (durable != null ? viewFromDurableSession(id, code, durable) : null);
        ExecutionView updated = viewFromResumeResponse(id, code, base, resumed);
        RuntimeWorkflowConversationService currentConvService = this.conversationService;
        if ("COMPLETED".equals(updated.status()) && currentConvService != null) {
            Map<String, Object> cont = resumed.get("continuation") instanceof Map<?, ?> m ? castMap(m) : Map.of();
            String convId = firstNonBlank(text(cont.get("conversationId")), base == null ? null : base.conversationId());
            if (StringUtils.hasText(convId)) {
                Map<String, Object> extracted = resumed.get("conversationVariables") instanceof Map<?, ?> cv
                        ? castMap(cv) : Map.of();
                String initialUserMsg = text(cont.get("initialUserMessage"));
                RuntimeWorkflowConversationService.ConversationState saved = currentConvService.recordTurn(
                        code, updated.workflowId(), convId, extracted, initialUserMsg, updated.answer());
                Map<String, Object> updatedConvVars = saved.variables().isEmpty() ? null : saved.variables();
                updated = new ExecutionView(
                        updated.executionId(), updated.traceId(), updated.projectCode(), updated.workflowId(),
                        updated.workflowCode(), updated.versionId(), updated.status(), updated.success(),
                        updated.waiting(), updated.code(), updated.answer(), updated.structuredOutput(),
                        updated.nodeId(), updated.nodeType(), updated.interactionId(), updated.uiRequest(),
                        updated.errorMessage(), updated.startedAt(), updated.updatedAt(),
                        updated.idempotencyKey(), updated.businessKey(), convId, updatedConvVars);
            }
        }
        Map<String, Object> otlp = otelTraceExporter.buildOtlpTrace(updated, null);
        String traceJson = otelTraceExporter.serializeOtlpTrace(otlp);
        if (tracked == null) {
            executionStore.save(projectId, code, updated, null, traceJson);
        } else if (!executionStore.transition(projectId, code, "WAITING_INPUT", updated, traceJson)) {
            throw new ExecutionException(409, "WORKFLOW_EXECUTION_NOT_WAITING",
                    "Workflow execution changed while resuming");
        }
        RuntimeProjectWorkflowRunTraceRecorder.finishResumedRunTrace(
                objectMapper, rootSpans, runLifecycleService, updated, resumed);
        otelTraceExporter.exportAsyncIfConfigured(otlp);
        dispatchWebhook(id, callbackConfigs.get(id), updated);
        return updated;
    }

    public ExecutionView cancel(String projectCode, Long projectId, String executionId) {
        String code = requireProjectCode(projectCode);
        String id = requireExecutionId(executionId);
        ExecutionView prev = executionStore.findById(code, id).orElse(null);
        // Verify ownership before touching local cancellation tokens. A peer can only request
        // cancellation. The worker acknowledges it after any in-flight attempt returns.
        if (prev != null && "RUNNING".equals(prev.status())) {
            prev = requestStop(projectId, code, prev);
        }
        if (prev != null && !"WAITING_INPUT".equals(prev.status())) return prev;
        if (prev != null && "WORKFLOW_BREAKPOINT_PAUSED".equals(prev.code())) {
            var cancelled = requestStop(projectId, code, prev);
            if ("CANCELLED".equals(cancelled.status())) {
                RuntimeProjectWorkflowRunTraceRecorder.finishCancelledRunTrace(
                        rootSpans, runLifecycleService, cancelled, "PROJECT_WORKFLOW_API");
                dispatchWebhook(id, callbackConfigs.get(id), cancelled);
            }
            return cancelled;
        }
        String interactionId = prev == null ? null : prev.interactionId();
        if (!StringUtils.hasText(interactionId)) {
            interactionId = interactionSessionService.findLatestByRunId(id, code)
                    .map(RuntimeWorkflowInteractionSessionService.WaitingSessionSummary::interactionId)
                    .orElse(null);
        }
        if (StringUtils.hasText(interactionId)) {
            return signal(code, projectId, id, new SignalRequest(
                    projectId, code, "cancel", Map.of(), "Cancelled by project caller",
                    "cancel:" + id + ":" + interactionId, null));
        }
        if (prev == null) {
            throw new ExecutionException(404, "WORKFLOW_EXECUTION_NOT_FOUND", "Workflow execution not found");
        }
        throw new ExecutionException(409, "WORKFLOW_EXECUTION_NOT_WAITING",
                "Workflow execution has no waiting interaction to cancel");
    }

    private ExecutionView executeAndPersist(String executionId,
                                            String traceId,
                                            String startedAt,
                                            ResolvedTarget target,
                                            String storageScope,
                                            WorkflowExecutionIdentity identity,
                                            RunRequest request,
                                            String fingerprint,
                                            RuntimeWorkflowWebhookDispatcher.CallbackConfig callback,
                                            RuntimeGraphSpecExecutionEventSink sink,
                                            RuntimeGraphSpecExecutionCancellation cancellation) {
        Map<String, Object> inputMap = new LinkedHashMap<>(target.snapshot().executionInput(request.inputs()));
        if (StringUtils.hasText(request.message())) {
            inputMap.putIfAbsent("message", request.message().trim());
            inputMap.putIfAbsent("input", request.message().trim());
        }
        inputMap.put("runId", executionId);
        inputMap.put("traceId", traceId);
        inputMap.put("workflowId", target.workflowId());
        inputMap.put("workflowVersionId", target.versionId());
        if (StringUtils.hasText(target.projectCode())) {
            inputMap.put("projectCode", target.projectCode());
        }
        String idempotencyKey = text(request.idempotencyKey());
        String businessKey = text(request.businessKey());
        String requestedConversationId = text(request.conversationId());
        RuntimeWorkflowConversationService currentConvService = this.conversationService;
        RuntimeWorkflowConversationService.ConversationState activeConversation = null;
        if (currentConvService != null && StringUtils.hasText(requestedConversationId)) {
            try {
                activeConversation = currentConvService.load(storageScope, target.workflowId(), requestedConversationId);
            } catch (IllegalArgumentException invalidConv) {
                throw new ExecutionException(400, "CONVERSATION_ID_INVALID", invalidConv.getMessage());
            }
            currentConvService.applyToContext(inputMap, activeConversation);
        }
        if (businessKey != null) {
            inputMap.put("businessKey", businessKey);
            Map<String, Object> sysMap = inputMap.get("sys") instanceof Map<?, ?> existingSys
                    ? castMap(existingSys)
                    : new LinkedHashMap<>();
            sysMap.put("businessKey", businessKey);
            inputMap.put("sys", sysMap);
        }

        RunTraceHandle runTrace = RuntimeProjectWorkflowRunTraceRecorder.beginRunTrace(
                objectMapper, rootSpans, runLifecycleService, traceId, executionId, target, identity,
                identity.isPersonal() ? Map.of() : inputMap, businessKey);
        RuntimeWorkflowCheckpointService currentCp = identity.isPersonal() ? null : this.checkpointService;
        RuntimeStepExecutionObserver stepObserver = currentCp != null
                && identity.source() != WorkflowExecutionIdentity.Source.WORKFLOW_EXTERNAL_API
                ? currentCp.createObserver(
                        storageScope, executionId, target.workflowId(), target.versionId(),
                        target.snapshot().graphSpecJson(), 0, null,
                        request.interruptBefore(), request.interruptAfter(), null)
                : null;
        RuntimeGraphSpecExecutionResult result;
        try {
            result = graphSpecExecutor.execute(
                    target.snapshot().graphSpecJson(), inputMap, sink, cancellation, identity.forWorkflow(target.workflowId()),
                    com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext.none(), stepObserver);
        } catch (RuntimeException ex) {
            RuntimeProjectWorkflowRunTraceRecorder.finishRunTraceFailure(
                    rootSpans, runLifecycleService, runTrace, "WORKFLOW_EXECUTION_FAILED", identity.isPersonal() ? "个人应用执行失败" : ex.getMessage());
            throw ex;
        }

        ExecutionView view;
        if (cancellation.stopBeforeDispatch() || (result != null && "RUNTIME_GRAPH_CANCELLED".equals(result.code()))) {
            view = new ExecutionView(
                    executionId, traceId, target.projectCode(), target.workflowId(), target.workflowCode(),
                    target.versionId(), "CANCELLED", false, false, "RUNTIME_GRAPH_CANCELLED",
                    null, null, result == null ? null : result.nodeId(), result == null ? null : result.nodeType(), null, null,
                    "Workflow execution cancelled", startedAt, Instant.now().toString(), idempotencyKey, businessKey);
        } else if (result == null) {
            view = new ExecutionView(
                    executionId, traceId, target.projectCode(), target.workflowId(), target.workflowCode(),
                    target.versionId(), "FAILED", false, false, "WORKFLOW_EXECUTION_EMPTY",
                    null, null, null, null, null, null, "Workflow returned no result",
                    startedAt, Instant.now().toString(), idempotencyKey, businessKey);
        } else if (result.isWaitingUser()
                && result.metadata() != null
                && "BREAKPOINT".equals(result.metadata().get("interactionType"))) {
            String waitingConvId = activeConversation == null ? null : activeConversation.conversationId();
            view = new ExecutionView(
                    executionId, traceId, target.projectCode(), target.workflowId(), target.workflowCode(),
                    target.versionId(), "WAITING_INPUT", true, true, "WORKFLOW_BREAKPOINT_PAUSED",
                    result.answer(), null, result.nodeId(), result.nodeType(),
                    result.interactionId(), result.uiRequest(), null,
                    startedAt, Instant.now().toString(), idempotencyKey, businessKey,
                    waitingConvId, null);
        } else if (result.isWaitingUser()) {
            boolean personal = identity.independentWorkflow() && identity.source() == WorkflowExecutionIdentity.Source.AGENT;
            if (personal || identity.source() == WorkflowExecutionIdentity.Source.WORKFLOW_EXTERNAL_API) {
                view = new ExecutionView(
                        executionId, traceId, target.projectCode(), target.workflowId(), target.workflowCode(),
                        target.versionId(), "FAILED", false, false, personal
                                ? "PERSONAL_APP_INTERACTION_UNSUPPORTED" : "WORKFLOW_EXTERNAL_API_INTERACTION_UNSUPPORTED",
                        null, null, result.nodeId(), result.nodeType(), null, null,
                        personal ? "个人应用同步运行不支持挂起" : "外部 API 调用不支持人工交互/审批挂起", startedAt, Instant.now().toString(),
                        idempotencyKey, businessKey);
            } else {
                String interactionId = StringUtils.hasText(result.interactionId())
                        ? result.interactionId().trim()
                        : WorkflowInteractionCodes.ID_PREFIX + UUID.randomUUID().toString().replace("-", "");
                String interactionType = result.metadata() != null && result.metadata().get("interactionType") != null
                        ? String.valueOf(result.metadata().get("interactionType"))
                        : ("HUMAN_APPROVAL".equals(result.nodeType()) ? "HUMAN_APPROVAL" : "COLLECT_INPUT");
                Map<String, Object> checkpoint = new LinkedHashMap<>(
                        result.resumeCheckpoint() == null ? Map.of() : result.resumeCheckpoint());
                Map<String, Object> baseContinuation = new LinkedHashMap<>();
                baseContinuation.put("workflowCode", target.workflowCode());
                String waitingConvId = activeConversation == null ? null : activeConversation.conversationId();
                Map<String, Object> waitingConvVars = null;
                if (activeConversation != null) {
                    baseContinuation.put("conversationId", activeConversation.conversationId());
                    String initialMsg = firstNonBlank(text(request.message()), text(inputMap.get("message")));
                    if (StringUtils.hasText(initialMsg)) {
                        baseContinuation.put("initialUserMessage", initialMsg);
                    }
                    Map<String, Object> prePauseVars =
                            RuntimeWorkflowConversationService.extractConversationVariables(result, inputMap);
                    waitingConvVars = prePauseVars.isEmpty()
                            ? (activeConversation.variables().isEmpty() ? null : activeConversation.variables())
                            : prePauseVars;
                }
                RuntimeWorkflowInteractionSessionService.CreateRequest baseCreate =
                        new RuntimeWorkflowInteractionSessionService.CreateRequest(
                                interactionId, "WORKFLOW", executionId, traceId,
                                target.workflowId(), target.versionId(), target.snapshot().graphSpecJson(),
                                result.nodeId(), interactionType, checkpoint, result.uiRequest(),
                                baseContinuation, target.projectCode(), target.projectCode(),
                                executionId, identity.userId(), ttlSeconds(result.uiRequest()));
                RuntimeWorkflowInteractionSessionService.CreateRequest effectiveCreate =
                        RuntimeWorkflowApprovalService.assign(
                                baseCreate, result.metadata(),
                                Map.of("userId", identity.userId(), "displayName", target.projectCode()),
                                Map.of("workflowName", target.workflowName()));
                interactionSessionService.createWaitingSession(effectiveCreate);
                view = new ExecutionView(
                        executionId, traceId, target.projectCode(), target.workflowId(), target.workflowCode(),
                        target.versionId(), "WAITING_INPUT", true, true, result.code(),
                        result.answer(), null, result.nodeId(), result.nodeType(),
                        interactionId, effectiveCreate.uiRequest(), null,
                        startedAt, Instant.now().toString(), idempotencyKey, businessKey,
                        waitingConvId, waitingConvVars);
            }
        } else if (result.success()) {
            Object structuredOutput = result.metadata() == null ? null : result.metadata().get("structuredOutput");
            String resolvedConvId = activeConversation == null ? null : activeConversation.conversationId();
            Map<String, Object> updatedConvVars = null;
            if (currentConvService != null && activeConversation != null) {
                Map<String, Object> extracted = RuntimeWorkflowConversationService.extractConversationVariables(result, inputMap);
                String userMsg = firstNonBlank(text(request.message()), text(inputMap.get("message")));
                RuntimeWorkflowConversationService.ConversationState saved = currentConvService.recordTurn(
                        storageScope, target.workflowId(), activeConversation.conversationId(),
                        extracted, userMsg, result.answer());
                updatedConvVars = saved.variables().isEmpty() ? null : saved.variables();
            }
            view = new ExecutionView(
                    executionId, traceId, target.projectCode(), target.workflowId(), target.workflowCode(),
                    target.versionId(), "COMPLETED", true, false, result.code(),
                    result.answer(), structuredOutput, result.nodeId(), result.nodeType(),
                    null, null, null, startedAt, Instant.now().toString(), idempotencyKey, businessKey,
                    resolvedConvId, updatedConvVars);
        } else {
            view = new ExecutionView(
                    executionId, traceId, target.projectCode(), target.workflowId(), target.workflowCode(),
                    target.versionId(), "FAILED", false, false, result.code(),
                    null, null, result.nodeId(), result.nodeType(),
                    null, null, result.answer(), startedAt, Instant.now().toString(), idempotencyKey, businessKey);
        }
        if (identity.isPersonal()) {
            // Keep the run status, never a replayable copy of an employee's answer or node data.
            var audit = new ExecutionView(executionId, traceId, null, target.workflowId(), target.workflowCode(),
                    target.versionId(), view.status(), view.success(), false, view.code(), null, null,
                    view.nodeId(), view.nodeType(), null, null, null, startedAt, view.updatedAt(), null, null);
            executionStore.save(null, storageScope, audit, fingerprint, null);
            RuntimeProjectWorkflowRunTraceRecorder.finishRunTrace(
                    objectMapper, rootSpans, null, runLifecycleService, runTrace, audit, null);
            return view;
        }
        Map<String, Object> otlp = otelTraceExporter.buildOtlpTrace(view, result);
        var saved = executionStore.finishRunning(target.projectId(), storageScope, view,
                otelTraceExporter.serializeOtlpTrace(otlp), interactionSessionService);
        if (saved != view) {
            view = saved;
            otlp = otelTraceExporter.buildOtlpTrace(view, null);
        }
        RuntimeProjectWorkflowRunTraceRecorder.finishRunTrace(
                objectMapper, rootSpans, traceEvidence, runLifecycleService, runTrace, view, result);
        otelTraceExporter.exportAsyncIfConfigured(otlp);
        dispatchWebhook(executionId, callback, view);
        return view;
    }

    private ResolvedTarget resolvePublishedTarget(RunRequest request) {
        return RuntimeProjectWorkflowExecutionSupport.resolvePublishedTarget(
                workflowMapper, versionMapper, snapshotQuery, request);
    }

    private ResolvedTarget resolveExternalPublishedTarget(String verifiedWorkflowId, ExternalRunRequest request) {
        return RuntimeProjectWorkflowExecutionSupport.resolveExternalPublishedTarget(
                workflowMapper, versionMapper, snapshotQuery, verifiedWorkflowId, request);
    }

    private RuntimeWorkflowWebhookDispatcher.CallbackConfig validateAndBuildCallback(
            RunRequest request, WorkflowExecutionIdentity identity) {
        return RuntimeProjectWorkflowExecutionSupport.validateAndBuildCallback(webhookDispatcher, request, identity);
    }

    private void registerCallback(String executionId, RuntimeWorkflowWebhookDispatcher.CallbackConfig callback) {
        if (callback != null) {
            callbackConfigs.put(executionId, callback);
        }
    }

    private void dispatchWebhook(String executionId,
                                 RuntimeWorkflowWebhookDispatcher.CallbackConfig callback,
                                 ExecutionView view) {
        if (callback == null || view == null) return;
        webhookDispatcher.dispatchAsync(callback, RuntimeWorkflowWebhookDispatcher.eventNameForStatus(view), view);
        if ("COMPLETED".equals(view.status()) || "FAILED".equals(view.status()) || "CANCELLED".equals(view.status())) {
            callbackConfigs.remove(executionId);
        }
    }

    private ExecutionView claimOrResolveIdempotent(ResolvedTarget target,
                                                   String storageScope,
                                                   String fingerprint,
                                                   ExecutionView initialView) {
        String idempotencyKey = initialView.idempotencyKey();
        if (idempotencyKey == null) {
            executionStore.save(target.projectId(), storageScope, initialView, fingerprint, null);
            return null;
        }
        RuntimeProjectWorkflowExecutionStore.ClaimOutcome outcome = executionStore.claimIdempotent(
                target.projectId(), storageScope, idempotencyKey, fingerprint, initialView);
        if (outcome.conflict()) {
            throw new ExecutionException(409, "WORKFLOW_IDEMPOTENCY_CONFLICT",
                    "idempotencyKey already used for a different workflow request");
        }
        return outcome.claimed() ? null : outcome.existingView();
    }

    private String requestFingerprint(ResolvedTarget target, RunRequest request) {
        if (StringUtils.hasText(request.conversationId())) {
            try {
                RuntimeWorkflowConversationService.validateId(request.conversationId().trim());
            } catch (IllegalArgumentException invalid) {
                throw new ExecutionException(400, "CONVERSATION_ID_INVALID", invalid.getMessage());
            }
        }
        return RuntimeProjectWorkflowExecutionSupport.requestFingerprint(objectMapper, target, request);
    }

    private ScheduledFuture<?> scheduleTimeout(RuntimeGraphSpecExecutionCancellation cancellation, long timeoutMs) {
        return timeoutScheduler.schedule(cancellation::cancel, timeoutMs, TimeUnit.MILLISECONDS);
    }

    record ResolvedTarget(
            Long projectId,
            String projectCode,
            String workflowId,
            String workflowCode,
            String workflowName,
            Long versionId,
            String versionLabel,
            String executionEngine,
            RuntimePublishedWorkflowSnapshot snapshot) {
    }

    public static final class ExecutionException extends RuntimeException {
        private final int status;
        private final String code;

        public ExecutionException(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }
    }
}
