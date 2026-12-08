package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeInteractionResumeService;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowApprovalService;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.execution.WorkflowExternalDecisionResumePort;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.runops.RuntimeRunSnapshots;
import com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter;
import com.enterprise.ai.runtime.trace.RuntimeTraceRootService;
import com.enterprise.ai.runtime.trace.WorkflowTraceSanitizer;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.HexFormat;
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
import jakarta.annotation.PreDestroy;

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
    private static final long DEFAULT_TIMEOUT_MS = 120_000L;
    private static final long MAX_TIMEOUT_MS = 300_000L;
    private static final long STREAM_TIMEOUT_MS = 600_000L;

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

    private static final int MAX_CALLBACK_CONFIGS = 2_000;
    private final Map<String, RuntimeWorkflowWebhookDispatcher.CallbackConfig> callbackConfigs =
            Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, RuntimeWorkflowWebhookDispatcher.CallbackConfig> eldest) {
                    return size() > MAX_CALLBACK_CONFIGS;
                }
            });
    private final ConcurrentHashMap<String, RuntimeGraphSpecExecutionCancellation> activeCancellations =
            new ConcurrentHashMap<>();

    public RuntimeProjectWorkflowExecutionService(
            RuntimeWorkflowDefinitionMapper workflowMapper,
            RuntimeWorkflowVersionMapper versionMapper,
            RuntimePublishedWorkflowSnapshotQuery snapshotQuery,
            RuntimeGraphSpecExecutor graphSpecExecutor,
            RuntimeWorkflowInteractionSessionService interactionSessionService,
            RuntimeInteractionResumeService interactionResumeService,
            ObjectMapper objectMapper) {
        this(workflowMapper, versionMapper, snapshotQuery, graphSpecExecutor,
                interactionSessionService, interactionResumeService, objectMapper,
                new RuntimeProjectWorkflowExecutionStore(null, objectMapper),
                new RuntimeWorkflowWebhookDispatcher(objectMapper),
                new RuntimeWorkflowOtelTraceExporter(objectMapper, "", ""));
    }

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
        this.executionStore = executionStore;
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
            String conversationId) {
        public RunRequest(Long projectId,
                          String projectCode,
                          String workflowCode,
                          String workflowId,
                          Long versionId,
                          String message,
                          Map<String, Object> inputs,
                          Long timeoutMs,
                          String actorId) {
            this(projectId, projectCode, workflowCode, workflowId, versionId, message, inputs, timeoutMs, actorId,
                    null, null, null, null, null, null);
        }

        public RunRequest(Long projectId,
                          String projectCode,
                          String workflowCode,
                          String workflowId,
                          Long versionId,
                          String message,
                          Map<String, Object> inputs,
                          Long timeoutMs,
                          String actorId,
                          String idempotencyKey,
                          String businessKey) {
            this(projectId, projectCode, workflowCode, workflowId, versionId, message, inputs, timeoutMs, actorId,
                    idempotencyKey, businessKey, null, null, null, null);
        }

        public RunRequest(Long projectId,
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
                          String webhookFormat) {
            this(projectId, projectCode, workflowCode, workflowId, versionId, message, inputs, timeoutMs, actorId,
                    idempotencyKey, businessKey, callbackUrl, callbackSecret, webhookFormat, null);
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
        public ExternalRunRequest(Long versionId,
                                  String message,
                                  Map<String, Object> inputs,
                                  Long timeoutMs,
                                  String idempotencyKey,
                                  String businessKey,
                                  String callbackUrl,
                                  String callbackSecret,
                                  String webhookFormat) {
            this(versionId, message, inputs, timeoutMs, idempotencyKey, businessKey,
                    callbackUrl, callbackSecret, webhookFormat, null);
        }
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
        public ExecutionView(String executionId,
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
                             String updatedAt) {
            this(executionId, traceId, projectCode, workflowId, workflowCode, versionId, status, success, waiting,
                    code, answer, structuredOutput, nodeId, nodeType, interactionId, uiRequest, errorMessage,
                    startedAt, updatedAt, null, null, null, null);
        }

        public ExecutionView(String executionId,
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
                             String businessKey) {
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
        if (idempotencyKey != null) {
            ExecutionView existing = claimOrResolveIdempotent(target, storageScope, fingerprint, idempotencyKey, initial);
            if (existing != null) {
                return existing;
            }
        } else {
            executionStore.save(target.projectId(), storageScope, initial, fingerprint, null);
        }
        registerCallback(executionId, callback);
        RuntimeGraphSpecExecutionCancellation cancellation = new RuntimeGraphSpecExecutionCancellation();
        activeCancellations.put(executionId, cancellation);
        ScheduledFuture<?> timeoutTask = scheduleTimeout(cancellation, resolveTimeoutMs(request.timeoutMs()));
        try {
            return executeAndPersist(executionId, traceId, startedAt, target, storageScope, identity, request,
                    fingerprint, callback, RuntimeGraphSpecExecutionEventSink.NOOP, cancellation);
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
        if (idempotencyKey != null) {
            ExecutionView existing = claimOrResolveIdempotent(target, storageScope, fingerprint, idempotencyKey, initial);
            if (existing != null) {
                return existing;
            }
        } else {
            executionStore.save(target.projectId(), storageScope, initial, fingerprint, null);
        }
        registerCallback(executionId, callback);
        RuntimeGraphSpecExecutionCancellation cancellation = new RuntimeGraphSpecExecutionCancellation();
        activeCancellations.put(executionId, cancellation);
        ScheduledFuture<?> timeoutTask = scheduleTimeout(cancellation, resolveTimeoutMs(request.timeoutMs()));
        try {
            CompletableFuture.runAsync(() -> {
                try {
                    executeAndPersist(executionId, traceId, startedAt, target, storageScope, identity, request,
                            fingerprint, callback, RuntimeGraphSpecExecutionEventSink.NOOP, cancellation);
                } catch (RuntimeException ex) {
                    ExecutionView failed = new ExecutionView(
                            executionId, traceId, target.projectCode(), target.workflowId(), target.workflowCode(),
                            target.versionId(), "FAILED", false, false, "WORKFLOW_EXECUTION_FAILED",
                            null, null, null, null, null, null, ex.getMessage(), startedAt, Instant.now().toString(),
                            idempotencyKey, businessKey);
                    executionStore.save(target.projectId(), storageScope, failed, fingerprint, null);
                    dispatchWebhook(executionId, callback, failed);
                } finally {
                    timeoutTask.cancel(false);
                    activeCancellations.remove(executionId, cancellation);
                }
            }, asyncExecutor);
        } catch (RejectedExecutionException overloaded) {
            timeoutTask.cancel(false);
            activeCancellations.remove(executionId, cancellation);
            callbackConfigs.remove(executionId);
            ExecutionView failed = new ExecutionView(
                    executionId, traceId, target.projectCode(), target.workflowId(), target.workflowCode(),
                    target.versionId(), "FAILED", false, false, "WORKFLOW_EXECUTION_OVERLOADED",
                    null, null, null, null, null, null, "工作流异步执行队列已满，请稍后重试",
                    startedAt, Instant.now().toString(), idempotencyKey, businessKey);
            executionStore.save(target.projectId(), storageScope, failed, fingerprint, null);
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
        executionStore.save(target.projectId(), storageScope, initial, fingerprint, null);
        registerCallback(executionId, callback);

        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);
        RuntimeGraphSpecExecutionCancellation cancellation = new RuntimeGraphSpecExecutionCancellation();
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
        CompletableFuture.runAsync(() -> {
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
                sendSse(emitter, "execution.started", startedPayload);
                RuntimeGraphSpecExecutionEventSink sink = new RuntimeGraphSpecExecutionEventSink() {
                    @Override
                    public void onNodeStarted(String nodeId, String nodeType, String nodeName, Map<String, Object> safePayload) {
                        sendSse(emitter, "node.started", safePayload == null ? Map.of("nodeId", nodeId, "nodeType", nodeType) : safePayload);
                    }

                    @Override
                    public void onNodeDelta(String nodeId, String nodeType, String text, Map<String, Object> safePayload) {
                        if (text == null || text.isEmpty()) {
                            return;
                        }
                        Map<String, Object> payload = new LinkedHashMap<>(safePayload == null ? Map.of() : safePayload);
                        payload.put("nodeId", nodeId);
                        payload.put("nodeType", nodeType);
                        payload.put("text", text);
                        sendSse(emitter, "node.output.delta", payload);
                        if (Boolean.TRUE.equals(payload.get("publicUserOutput"))) {
                            sendSse(emitter, "message.delta", Map.of(
                                    "executionId", executionId,
                                    "nodeId", nodeId,
                                    "nodeType", nodeType,
                                    "text", text));
                        }
                    }

                    @Override
                    public void onNodeCompleted(String nodeId, String nodeType, String nodeName, Map<String, Object> safePayload) {
                        sendSse(emitter, "node.completed", safePayload == null ? Map.of("nodeId", nodeId, "nodeType", nodeType) : safePayload);
                    }

                    @Override
                    public void onNodeWaiting(String nodeId, String nodeType, String nodeName, Map<String, Object> safePayload) {
                        sendSse(emitter, "node.waiting", safePayload == null ? Map.of("nodeId", nodeId, "nodeType", nodeType) : safePayload);
                    }

                    @Override
                    public void onNodeFailed(String nodeId, String nodeType, String nodeName, Map<String, Object> safePayload) {
                        sendSse(emitter, "node.failed", safePayload == null ? Map.of("nodeId", nodeId, "nodeType", nodeType) : safePayload);
                    }
                };
                ExecutionView result = executeAndPersist(executionId, traceId, startedAt, target, storageScope,
                        identity, request, fingerprint, callback, sink, cancellation);
                String terminalEvent = switch (result.status()) {
                    case "COMPLETED" -> "execution.completed";
                    case "WAITING_INPUT" -> "execution.waiting";
                    case "CANCELLED" -> "execution.cancelled";
                    default -> "execution.failed";
                };
                sendSse(emitter, terminalEvent, result);
                finished.set(true);
                emitter.complete();
            } catch (Exception ex) {
                finished.set(true);
                if (!cancellation.isCancelled()) {
                    try {
                        sendSse(emitter, "execution.error", Map.of(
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
        }, asyncExecutor);
        return emitter;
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

    public ExecutionView getExecution(String projectCode, String executionId) {
        return get(projectCode, executionId);
    }

    public ExecutionView awaitCompletion(String projectCode, String executionId, long timeoutMs) {
        long boundedTimeout = Math.max(50L, Math.min(timeoutMs <= 0 ? DEFAULT_TIMEOUT_MS : timeoutMs, MAX_TIMEOUT_MS));
        long deadline = System.currentTimeMillis() + boundedTimeout;
        ExecutionView latest = get(projectCode, executionId);
        while (("RUNNING".equals(latest.status()) || "WAITING_INPUT".equals(latest.status()))
                && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(Math.min(100L, Math.max(10L, deadline - System.currentTimeMillis())));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
            latest = get(projectCode, executionId);
        }
        return latest;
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
        return withResolvedProjectCode(stored, wfId);
    }

    public Map<String, Object> getExternalParameters(String verifiedWorkflowId) {
        ResolvedTarget target = resolveExternalPublishedTarget(verifiedWorkflowId, null);
        RuntimeWorkflowDefinitionEntity workflow = workflowMapper.selectById(target.workflowId());
        List<Map<String, Object>> fieldDescriptors = new java.util.ArrayList<>();
        List<com.enterprise.ai.agent.graph.GraphSpecUserInputContract.InputField> contractFields = new java.util.ArrayList<>();
        String graphJson = target.snapshot() == null ? null : target.snapshot().graphSpecJson();
        if (StringUtils.hasText(graphJson)) {
            try {
                com.enterprise.ai.agent.graph.GraphSpec graph = objectMapper.readValue(
                        graphJson, com.enterprise.ai.agent.graph.GraphSpec.class);
                if (graph != null && graph.getNodes() != null) {
                    for (com.enterprise.ai.agent.graph.GraphSpec.Node node : graph.getNodes()) {
                        if (node == null || !"USER_INPUT".equalsIgnoreCase(node.getType())) {
                            continue;
                        }
                        List<com.enterprise.ai.agent.graph.GraphSpecUserInputContract.InputField> parsed =
                                com.enterprise.ai.agent.graph.GraphSpecUserInputContract.inputFields(node);
                        contractFields.addAll(parsed);
                        Map<String, Object> flatConfig =
                                com.enterprise.ai.agent.graph.GraphSpecUserInputContract.config(node);
                        List<?> rawFields = flatConfig.get("fields") instanceof List<?> list ? list : List.of();
                        for (int i = 0; i < parsed.size(); i++) {
                            var field = parsed.get(i);
                            if (!StringUtils.hasText(field.name())) continue;
                            Map<String, Object> rawMap = i < rawFields.size() && rawFields.get(i) instanceof Map<?, ?> m
                                    ? copyStringKeyMap(m) : Map.of();
                            Map<String, Object> descriptor = new LinkedHashMap<>();
                            descriptor.put("name", field.name());
                            descriptor.put("type", field.type());
                            descriptor.put("required", field.required());
                            if (rawMap.get("description") != null && StringUtils.hasText(String.valueOf(rawMap.get("description")))) {
                                descriptor.put("description", String.valueOf(rawMap.get("description")).trim());
                            }
                            if (field.defaultValue() != null && StringUtils.hasText(String.valueOf(field.defaultValue()))) {
                                descriptor.put("defaultValue", field.defaultValue());
                            }
                            if (rawMap.get("options") instanceof List<?> opts && !opts.isEmpty()) {
                                descriptor.put("options", opts);
                            }
                            fieldDescriptors.add(descriptor);
                        }
                    }
                }
            } catch (Exception ignored) {
                // Fall back to empty fields when graph snapshot cannot be parsed.
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("workflowId", target.workflowId());
        out.put("workflowCode", target.workflowCode());
        out.put("workflowName", target.workflowName());
        if (workflow != null && StringUtils.hasText(workflow.getDescription())) {
            out.put("description", workflow.getDescription());
        }
        if (StringUtils.hasText(target.projectCode())) {
            out.put("projectCode", target.projectCode());
        }
        out.put("versionId", target.versionId());
        out.put("version", target.versionLabel());
        out.put("inputSchema", com.enterprise.ai.agent.graph.GraphSpecUserInputContract.inputSchema(contractFields));
        out.put("fields", fieldDescriptors);
        List<Map<String, Object>> convVars = extractDeclaredConversationVariables(target.snapshot().graphSpecJson());
        if (!convVars.isEmpty()) {
            out.put("conversationEnabled", true);
            out.put("conversationVariables", convVars);
        } else {
            out.put("conversationEnabled", hasMemoryEnabledLlm(target.snapshot().graphSpecJson()));
        }
        return out;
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

    private static Map<String, Object> copyStringKeyMap(Map<?, ?> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        source.forEach((k, v) -> {
            if (k != null) copy.put(String.valueOf(k), v);
        });
        return copy;
    }

    public ExecutionView cancelExternal(String verifiedWorkflowId, String executionId) {
        String wfId = requireWorkflowId(verifiedWorkflowId);
        String id = requireExecutionId(executionId);
        String scope = RuntimeProjectWorkflowExecutionStore.externalWorkflowScope(wfId);
        ExecutionView prev = executionStore.findByWorkflowId(scope, wfId, id)
                .orElseThrow(() -> new ExecutionException(404, "WORKFLOW_EXECUTION_NOT_FOUND",
                        "Workflow execution not found"));
        RuntimeGraphSpecExecutionCancellation active = activeCancellations.remove(id);
        if (active != null) {
            active.cancel();
        }
        if ("COMPLETED".equals(prev.status()) || "FAILED".equals(prev.status()) || "CANCELLED".equals(prev.status())) {
            return withResolvedProjectCode(prev, wfId);
        }
        RuntimeWorkflowDefinitionEntity wf = workflowMapper.selectById(wfId);
        Long projectId = wf == null ? null : wf.getProjectId();
        String projectCode = wf == null ? prev.projectCode() : wf.getProjectCode();
        ExecutionView cancelled = new ExecutionView(
                prev.executionId(), prev.traceId(), projectCode, prev.workflowId(), prev.workflowCode(),
                prev.versionId(), "CANCELLED", false, false, "RUNTIME_GRAPH_CANCELLED",
                null, null, prev.nodeId(), prev.nodeType(), null, null,
                "Workflow execution cancelled", prev.startedAt(), Instant.now().toString(),
                prev.idempotencyKey(), prev.businessKey());
        executionStore.save(projectId, scope, cancelled, null, null);
        finishCancelledRunTrace(cancelled, "WORKFLOW_EXTERNAL_API");
        dispatchWebhook(id, callbackConfigs.get(id), cancelled);
        return cancelled;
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
        executionStore.save(projectId, code, updated, null, otelTraceExporter.serializeOtlpTrace(otlp));
        finishResumedRunTrace(updated, resumed);
        otelTraceExporter.exportAsyncIfConfigured(otlp);
        dispatchWebhook(id, callbackConfigs.get(id), updated);
        return updated;
    }

    public ExecutionView cancel(String projectCode, Long projectId, String executionId) {
        String code = requireProjectCode(projectCode);
        String id = requireExecutionId(executionId);
        ExecutionView prev = executionStore.findById(code, id).orElse(null);
        RuntimeGraphSpecExecutionCancellation active = activeCancellations.remove(id);
        if (active != null) {
            active.cancel();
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
        if ("COMPLETED".equals(prev.status()) || "FAILED".equals(prev.status()) || "CANCELLED".equals(prev.status())) {
            return prev;
        }
        ExecutionView cancelled = new ExecutionView(
                prev.executionId(), prev.traceId(), prev.projectCode(), prev.workflowId(), prev.workflowCode(),
                prev.versionId(), "CANCELLED", false, false, "RUNTIME_GRAPH_CANCELLED",
                null, null, prev.nodeId(), prev.nodeType(), null, null,
                "Workflow execution cancelled", prev.startedAt(), Instant.now().toString(),
                prev.idempotencyKey(), prev.businessKey());
        executionStore.save(projectId, code, cancelled, null, null);
        finishCancelledRunTrace(cancelled, "PROJECT_WORKFLOW_API");
        dispatchWebhook(id, callbackConfigs.get(id), cancelled);
        return cancelled;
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

        RunTraceHandle runTrace = beginRunTrace(traceId, executionId, target, identity, inputMap, businessKey);
        RuntimeGraphSpecExecutionResult result;
        try {
            result = graphSpecExecutor.execute(
                    target.snapshot().graphSpecJson(), inputMap, sink, cancellation, identity);
        } catch (RuntimeException ex) {
            finishRunTraceFailure(runTrace, "WORKFLOW_EXECUTION_FAILED", ex.getMessage());
            throw ex;
        }

        ExecutionView view;
        if (result == null) {
            view = new ExecutionView(
                    executionId, traceId, target.projectCode(), target.workflowId(), target.workflowCode(),
                    target.versionId(), "FAILED", false, false, "WORKFLOW_EXECUTION_EMPTY",
                    null, null, null, null, null, null, "Workflow returned no result",
                    startedAt, Instant.now().toString(), idempotencyKey, businessKey);
        } else if (result.isWaitingUser()) {
            if (identity.source() == WorkflowExecutionIdentity.Source.WORKFLOW_EXTERNAL_API) {
                view = new ExecutionView(
                        executionId, traceId, target.projectCode(), target.workflowId(), target.workflowCode(),
                        target.versionId(), "FAILED", false, false, "WORKFLOW_EXTERNAL_API_INTERACTION_UNSUPPORTED",
                        null, null, result.nodeId(), result.nodeType(), null, null,
                        "外部 API 调用不支持人工交互/审批挂起", startedAt, Instant.now().toString(),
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
                                interactionId,
                                "WORKFLOW",
                                executionId,
                                traceId,
                                target.workflowId(),
                                target.versionId(),
                                target.snapshot().graphSpecJson(),
                                result.nodeId(),
                                interactionType,
                                checkpoint,
                                result.uiRequest(),
                                baseContinuation,
                                target.projectCode(),
                                target.projectCode(),
                                executionId,
                                identity.userId(),
                                ttlSeconds(result.uiRequest()));
                RuntimeWorkflowInteractionSessionService.CreateRequest effectiveCreate =
                        RuntimeWorkflowApprovalService.assign(
                                baseCreate,
                                result.metadata(),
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
        } else if ("RUNTIME_GRAPH_CANCELLED".equals(result.code()) || cancellation.isCancelled()) {
            view = new ExecutionView(
                    executionId, traceId, target.projectCode(), target.workflowId(), target.workflowCode(),
                    target.versionId(), "CANCELLED", false, false, "RUNTIME_GRAPH_CANCELLED",
                    null, null, result.nodeId(), result.nodeType(), null, null,
                    "Workflow execution cancelled", startedAt, Instant.now().toString(), idempotencyKey, businessKey);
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
        Map<String, Object> otlp = otelTraceExporter.buildOtlpTrace(view, result);
        executionStore.save(target.projectId(), storageScope, view, fingerprint,
                otelTraceExporter.serializeOtlpTrace(otlp));
        finishRunTrace(runTrace, view, result);
        otelTraceExporter.exportAsyncIfConfigured(otlp);
        dispatchWebhook(executionId, callback, view);
        return view;
    }

    private ResolvedTarget resolvePublishedTarget(RunRequest request) {
        if (request == null) {
            throw new ExecutionException(400, "WORKFLOW_EXECUTION_INVALID", "Execution request is required");
        }
        String projectCode = requireProjectCode(request.projectCode());
        RuntimeWorkflowDefinitionEntity workflow = null;
        if (StringUtils.hasText(request.workflowId())) {
            workflow = workflowMapper.selectById(request.workflowId().trim());
        } else if (StringUtils.hasText(request.workflowCode())) {
            String code = request.workflowCode().trim();
            workflow = workflowMapper.selectOne(Wrappers.<RuntimeWorkflowDefinitionEntity>lambdaQuery()
                    .eq(RuntimeWorkflowDefinitionEntity::getProjectCode, projectCode)
                    .eq(RuntimeWorkflowDefinitionEntity::getKeySlug, code)
                    .last("LIMIT 1"));
        } else {
            throw new ExecutionException(400, "WORKFLOW_TARGET_REQUIRED", "workflowCode or workflowId is required");
        }
        if (workflow == null || !projectCode.equals(workflow.getProjectCode())) {
            throw new ExecutionException(404, "WORKFLOW_NOT_FOUND", "Published workflow not found for project");
        }
        if (request.projectId() != null && workflow.getProjectId() != null
                && !request.projectId().equals(workflow.getProjectId())) {
            throw new ExecutionException(403, "WORKFLOW_PROJECT_MISMATCH", "Workflow does not belong to calling project");
        }
        Long versionId = request.versionId();
        String versionLabel = null;
        if (versionId == null || versionId <= 0) {
            List<RuntimeWorkflowVersionEntity> active = versionMapper.listActive(workflow.getId());
            if (active == null || active.isEmpty()) {
                throw new ExecutionException(409, "WORKFLOW_NOT_PUBLISHED",
                        "Workflow has no ACTIVE published version");
            }
            versionId = active.get(0).getId();
            versionLabel = text(active.get(0).getVersion());
        } else {
            RuntimeWorkflowVersionEntity selected = versionMapper.selectById(versionId);
            if (selected != null) {
                versionLabel = text(selected.getVersion());
            }
        }
        RuntimePublishedWorkflowSnapshot snapshot;
        try {
            snapshot = snapshotQuery.resolve(workflow.getId(), versionId);
        } catch (RuntimeException ex) {
            throw new ExecutionException(404, "WORKFLOW_VERSION_NOT_FOUND", ex.getMessage());
        }
        if (StringUtils.hasText(snapshot.projectCode()) && !projectCode.equals(snapshot.projectCode())) {
            throw new ExecutionException(403, "WORKFLOW_PROJECT_MISMATCH", "Published snapshot project mismatch");
        }
        Long resolvedProjectId = request.projectId() != null ? request.projectId()
                : (workflow.getProjectId() != null ? workflow.getProjectId() : snapshot.projectId());
        String workflowCode = StringUtils.hasText(workflow.getKeySlug()) ? workflow.getKeySlug() : workflow.getId();
        String workflowName = StringUtils.hasText(workflow.getName()) ? workflow.getName() : workflowCode;
        String executionEngine = WorkflowSemanticValues.normalizeExecutionEngine(
                StringUtils.hasText(workflow.getExecutionEngine())
                        ? workflow.getExecutionEngine() : WorkflowSemanticValues.ENGINE_GRAPH_SPEC);
        return new ResolvedTarget(resolvedProjectId, projectCode, workflow.getId(), workflowCode, workflowName,
                versionId, firstNonBlank(versionLabel, "v" + versionId), executionEngine, snapshot);
    }

    private ResolvedTarget resolveExternalPublishedTarget(String verifiedWorkflowId, ExternalRunRequest request) {
        String wfId = requireWorkflowId(verifiedWorkflowId);
        RuntimeWorkflowDefinitionEntity workflow = workflowMapper.selectById(wfId);
        if (workflow == null) {
            throw new ExecutionException(404, "WORKFLOW_NOT_FOUND", "Workflow not found");
        }
        Long versionId = request == null ? null : request.versionId();
        String versionLabel = null;
        if (versionId == null || versionId <= 0) {
            List<RuntimeWorkflowVersionEntity> active = versionMapper.listActive(workflow.getId());
            if (active == null || active.isEmpty()) {
                throw new ExecutionException(409, "WORKFLOW_NOT_PUBLISHED",
                        "Workflow has no ACTIVE published version");
            }
            versionId = active.get(0).getId();
            versionLabel = text(active.get(0).getVersion());
        } else {
            RuntimeWorkflowVersionEntity selected = versionMapper.selectById(versionId);
            if (selected != null) {
                versionLabel = text(selected.getVersion());
            }
        }
        RuntimePublishedWorkflowSnapshot snapshot;
        try {
            snapshot = snapshotQuery.resolve(workflow.getId(), versionId);
        } catch (RuntimeException ex) {
            throw new ExecutionException(404, "WORKFLOW_VERSION_NOT_FOUND", ex.getMessage());
        }
        Long resolvedProjectId = workflow.getProjectId() != null ? workflow.getProjectId() : snapshot.projectId();
        String resolvedProjectCode = firstNonBlank(text(workflow.getProjectCode()), text(snapshot.projectCode()));
        String workflowCode = StringUtils.hasText(workflow.getKeySlug()) ? workflow.getKeySlug() : workflow.getId();
        String workflowName = StringUtils.hasText(workflow.getName()) ? workflow.getName() : workflowCode;
        String executionEngine = WorkflowSemanticValues.normalizeExecutionEngine(
                StringUtils.hasText(workflow.getExecutionEngine())
                        ? workflow.getExecutionEngine() : WorkflowSemanticValues.ENGINE_GRAPH_SPEC);
        return new ResolvedTarget(resolvedProjectId, resolvedProjectCode, workflow.getId(), workflowCode,
                workflowName, versionId, firstNonBlank(versionLabel, "v" + versionId), executionEngine, snapshot);
    }

    private static RunRequest toExternalRunRequest(ResolvedTarget target, ExternalRunRequest request) {
        if (request == null) {
            return new RunRequest(target.projectId(), target.projectCode(), target.workflowCode(), target.workflowId(),
                    target.versionId(), null, null, null, null, null, null, null, null, null, null);
        }
        return new RunRequest(target.projectId(), target.projectCode(), target.workflowCode(), target.workflowId(),
                request.versionId(), request.message(), request.inputs(), request.timeoutMs(), null,
                request.idempotencyKey(), request.businessKey(),
                request.callbackUrl(), request.callbackSecret(), request.webhookFormat(), request.conversationId());
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> extractDeclaredConversationVariables(String graphSpecJson) {
        if (!StringUtils.hasText(graphSpecJson)) return List.of();
        try {
            Map<String, Object> parsed = objectMapper.readValue(graphSpecJson, Map.class);
            if (parsed.get("conversationVariables") instanceof List<?> rawList) {
                List<Map<String, Object>> out = new java.util.ArrayList<>();
                for (Object item : rawList) {
                    if (item instanceof Map<?, ?> m) out.add(copyStringKeyMap(m));
                }
                return out;
            }
        } catch (Exception ignored) { }
        return List.of();
    }

    @SuppressWarnings("unchecked")
    private boolean hasMemoryEnabledLlm(String graphSpecJson) {
        if (!StringUtils.hasText(graphSpecJson)) return false;
        try {
            Map<String, Object> parsed = objectMapper.readValue(graphSpecJson, Map.class);
            if (parsed.get("nodes") instanceof List<?> nodes) {
                for (Object item : nodes) {
                    if (item instanceof Map<?, ?> node && node.get("config") instanceof Map<?, ?> cfg) {
                        Object mem = cfg.get("memoryEnabled");
                        if (Boolean.TRUE.equals(mem) || "true".equalsIgnoreCase(String.valueOf(mem))) {
                            return true;
                        }
                    }
                }
            }
        } catch (Exception ignored) { }
        return false;
    }

    private ExecutionView withResolvedProjectCode(ExecutionView view, String workflowId) {
        if (view == null || StringUtils.hasText(view.projectCode())) {
            return view;
        }
        RuntimeWorkflowDefinitionEntity wf = workflowMapper.selectById(workflowId);
        if (wf == null || !StringUtils.hasText(wf.getProjectCode())) {
            return view;
        }
        return new ExecutionView(
                view.executionId(), view.traceId(), wf.getProjectCode(), view.workflowId(), view.workflowCode(),
                view.versionId(), view.status(), view.success(), view.waiting(), view.code(), view.answer(),
                view.structuredOutput(), view.nodeId(), view.nodeType(), view.interactionId(), view.uiRequest(),
                view.errorMessage(), view.startedAt(), view.updatedAt(), view.idempotencyKey(), view.businessKey());
    }

    private ExecutionView viewFromDurableSession(String executionId,
                                                 String projectCode,
                                                 RuntimeWorkflowInteractionSessionService.WaitingSessionSummary summary) {
        String status = switch (String.valueOf(summary.status()).toUpperCase(Locale.ROOT)) {
            case "WAITING_USER", "RESUMING" -> "WAITING_INPUT";
            case "COMPLETED" -> "COMPLETED";
            case "CANCELLED" -> "CANCELLED";
            default -> "FAILED";
        };
        boolean waiting = "WAITING_INPUT".equals(status);
        Map<String, Object> savedResponse = summary.result() != null
                && summary.result().get("response") instanceof Map<?, ?> map
                ? castMap(map) : Map.of();
        String answer = text(savedResponse.get("answer"));
        String code = text(savedResponse.get("code"));
        Object structuredOutput = savedResponse.get("metadata") instanceof Map<?, ?> md ? md.get("structuredOutput") : null;
        return new ExecutionView(
                executionId,
                summary.traceId(),
                projectCode,
                summary.workflowId(),
                null,
                summary.workflowVersionId(),
                status,
                "COMPLETED".equals(status) || waiting,
                waiting,
                code,
                answer,
                structuredOutput,
                summary.nodeId(),
                null,
                waiting ? summary.interactionId() : null,
                waiting ? summary.uiRequest() : null,
                "FAILED".equals(status) ? answer : null,
                null,
                Instant.now().toString());
    }

    private ExecutionView viewFromResumeResponse(String executionId,
                                                 String projectCode,
                                                 ExecutionView base,
                                                 Map<String, Object> resumed) {
        boolean waiting = Boolean.TRUE.equals(resumed.get("waiting"));
        boolean success = Boolean.TRUE.equals(resumed.get("success"));
        String rawStatus = text(resumed.get("status"));
        String status;
        if (waiting || "WAITING_USER".equalsIgnoreCase(rawStatus)) {
            status = "WAITING_INPUT";
        } else if ("CANCELLED".equalsIgnoreCase(rawStatus) || "RUNTIME_GRAPH_CANCELLED".equals(text(resumed.get("code")))) {
            status = "CANCELLED";
        } else if (success && ("COMPLETED".equalsIgnoreCase(rawStatus) || rawStatus == null)) {
            status = "COMPLETED";
        } else {
            status = "FAILED";
        }
        Object metadata = resumed.get("metadata");
        Object structuredOutput = metadata instanceof Map<?, ?> md ? md.get("structuredOutput") : null;
        String nextInteractionId = waiting ? text(resumed.get("interactionId")) : null;
        return new ExecutionView(
                executionId,
                firstNonBlank(text(resumed.get("traceId")), base == null ? null : base.traceId()),
                projectCode,
                firstNonBlank(text(resumed.get("workflowId")), base == null ? null : base.workflowId()),
                base == null ? null : base.workflowCode(),
                resumed.get("workflowVersionId") instanceof Number n ? n.longValue()
                        : (base == null ? null : base.versionId()),
                status,
                success,
                waiting,
                text(resumed.get("code")),
                "FAILED".equals(status) ? null : text(resumed.get("answer")),
                structuredOutput,
                firstNonBlank(text(resumed.get("nodeId")), base == null ? null : base.nodeId()),
                text(resumed.get("nodeType")),
                nextInteractionId,
                waiting ? resumed.get("uiRequest") : null,
                "FAILED".equals(status) ? text(resumed.get("answer")) : null,
                base == null ? null : base.startedAt(),
                Instant.now().toString(),
                base == null ? null : base.idempotencyKey(),
                base == null ? null : base.businessKey(),
                base == null ? null : base.conversationId(),
                waiting && base != null ? base.conversationVariables() : null);
    }

    private static WorkflowExecutionIdentity projectIdentity(Long projectId, String projectCode) {
        return WorkflowExecutionIdentity.fromProjectWorkflowApi(
                projectCode, projectId, projectCode, "project:" + projectCode);
    }

    private static WorkflowExecutionIdentity externalApiIdentity(ResolvedTarget target) {
        String tenant = StringUtils.hasText(target.projectCode()) ? target.projectCode() : "__global__";
        return WorkflowExecutionIdentity.fromWorkflowExternalApi(
                tenant, target.projectId(), target.projectCode(), "wf-api:" + target.workflowId());
    }

    private ExecutionView runningView(String executionId,
                                      String traceId,
                                      ResolvedTarget target,
                                      String startedAt,
                                      String idempotencyKey,
                                      String businessKey) {
        return new ExecutionView(
                executionId, traceId, target.projectCode(), target.workflowId(), target.workflowCode(),
                target.versionId(), "RUNNING", true, false, "WORKFLOW_EXECUTION_RUNNING",
                null, null, null, null, null, null, null, startedAt, startedAt, idempotencyKey, businessKey);
    }

    private RuntimeWorkflowWebhookDispatcher.CallbackConfig validateAndBuildCallback(
            RunRequest request,
            WorkflowExecutionIdentity identity) {
        String callbackUrl = text(request.callbackUrl());
        String format = RuntimeWorkflowWebhookDispatcher.normalizeFormat(request.webhookFormat());
        if (callbackUrl == null) {
            return null;
        }
        boolean untrustedExternal = identity != null
                && identity.source() == WorkflowExecutionIdentity.Source.WORKFLOW_EXTERNAL_API;
        String callerProjectCode = untrustedExternal ? null : request.projectCode();
        webhookDispatcher.validateCallbackUrl(callbackUrl, callerProjectCode);
        return new RuntimeWorkflowWebhookDispatcher.CallbackConfig(
                callbackUrl, text(request.callbackSecret()), format, callerProjectCode, untrustedExternal);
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
                                                   String idempotencyKey,
                                                   ExecutionView initialView) {
        RuntimeProjectWorkflowExecutionStore.ClaimOutcome outcome = executionStore.claimIdempotent(
                target.projectId(), storageScope, idempotencyKey, fingerprint, initialView);
        if (outcome.conflict()) {
            throw new ExecutionException(409, "WORKFLOW_IDEMPOTENCY_CONFLICT",
                    "idempotencyKey already used for a different workflow request");
        }
        return outcome.claimed() ? null : outcome.existingView();
    }

    private String requestFingerprint(ResolvedTarget target, RunRequest request) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("workflowId", target.workflowId());
            payload.put("versionId", target.versionId());
            payload.put("message", text(request.message()));
            payload.put("inputs", request.inputs() == null ? Map.of() : request.inputs());
            byte[] bytes = objectMapper.writer()
                    .with(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .writeValueAsBytes(payload);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception ex) {
            return target.workflowId() + ":" + target.versionId() + ":" + String.valueOf(request.message());
        }
    }

    private ScheduledFuture<?> scheduleTimeout(RuntimeGraphSpecExecutionCancellation cancellation, long timeoutMs) {
        return timeoutScheduler.schedule(cancellation::cancel, timeoutMs, TimeUnit.MILLISECONDS);
    }

    private static long resolveTimeoutMs(Long requested) {
        if (requested == null || requested <= 0) {
            return DEFAULT_TIMEOUT_MS;
        }
        return Math.min(requested, MAX_TIMEOUT_MS);
    }

    private void sendSse(SseEmitter emitter, String eventName, Object data) {
        try {
            emitter.send(SseEmitter.event()
                    .name(eventName)
                    .data(objectMapper.writeValueAsString(data)));
        } catch (IOException ex) {
            throw new IllegalStateException("SSE send failed for event " + eventName, ex);
        }
    }

    private static Integer ttlSeconds(Object uiRequest) {
        if (uiRequest instanceof Map<?, ?> map && map.get("ttlSeconds") instanceof Number n) {
            return n.intValue();
        }
        return 3600;
    }

    private static String requireProjectCode(String projectCode) {
        if (!StringUtils.hasText(projectCode) || !projectCode.trim().matches("[a-z0-9][a-z0-9_-]{0,95}")) {
            throw new ExecutionException(400, "PROJECT_CODE_INVALID", "Invalid projectCode");
        }
        return projectCode.trim();
    }

    private static String requireWorkflowId(String workflowId) {
        if (!StringUtils.hasText(workflowId) || !workflowId.trim().matches("[A-Za-z0-9._:-]{1,96}")) {
            throw new ExecutionException(400, "WORKFLOW_ID_INVALID", "Invalid workflowId");
        }
        return workflowId.trim();
    }

    private static String requireExecutionId(String executionId) {
        if (!StringUtils.hasText(executionId) || !executionId.trim().matches("[A-Za-z0-9_-]{4,96}")) {
            throw new ExecutionException(400, "EXECUTION_ID_INVALID", "Invalid executionId");
        }
        return executionId.trim();
    }

    private static String newExecutionId() {
        return "wfe_" + UUID.randomUUID().toString().replace("-", "");
    }

    private static String newTraceId() {
        return "trace_" + UUID.randomUUID().toString().replace("-", "");
    }

    private static String text(Object value) {
        if (value == null) return null;
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }

    private static String firstNonBlank(String first, String fallback) {
        return StringUtils.hasText(first) ? first : fallback;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Map<?, ?> raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        raw.forEach((k, v) -> {
            if (k != null) out.put(String.valueOf(k), v);
        });
        return out;
    }

    private RunTraceHandle beginRunTrace(String traceId,
                                         String executionId,
                                         ResolvedTarget target,
                                         WorkflowExecutionIdentity identity,
                                         Map<String, Object> inputMap,
                                         String businessKey) {
        String sourceType = identity != null && identity.source() == WorkflowExecutionIdentity.Source.WORKFLOW_EXTERNAL_API
                ? "WORKFLOW_EXTERNAL_API"
                : "PROJECT_WORKFLOW_API";
        String spanId = "span_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        LocalDateTime now = LocalDateTime.now(Clock.systemUTC());
        RuntimeTraceRootService.Handle root = null;
        RuntimeTraceRootService currentRoots = rootSpans;
        if (currentRoots != null) {
            Map<String, Object> startMeta = new LinkedHashMap<>();
            startMeta.put("sourceType", sourceType);
            startMeta.put("executionId", executionId);
            startMeta.put("workflowId", target.workflowId());
            startMeta.put("workflowCode", target.workflowCode());
            startMeta.put("workflowVersionId", target.versionId());
            startMeta.put("workflowVersion", target.versionLabel());
            if (StringUtils.hasText(businessKey)) {
                startMeta.put("businessKey", businessKey);
            }
            root = currentRoots.startBestEffort(RuntimeTraceRootService.Start.builder()
                    .traceId(traceId)
                    .spanId(spanId)
                    .spanType("WORKFLOW")
                    .runtimeType(target.executionEngine())
                    .agentId(target.workflowId())
                    .agentName(target.workflowName())
                    .nodeId(target.workflowId())
                    .projectCode(target.projectCode())
                    .tenantId(identity == null ? null : identity.tenantId())
                    .appId(target.projectCode())
                    .input(inputMap)
                    .metadataJson(safeJson(startMeta))
                    .startedAt(now)
                    .build());
        }
        RuntimeRunLifecycleService currentLifecycle = runLifecycleService;
        if (currentLifecycle != null) {
            currentLifecycle.beginPublishedWorkflow(
                    traceId,
                    spanId,
                    "API",
                    new RuntimeRunSnapshots.PublishedWorkflow(
                            target.workflowId(),
                            target.workflowCode(),
                            target.workflowName(),
                            target.projectId(),
                            target.projectCode(),
                            target.executionEngine(),
                            target.versionId(),
                            target.versionLabel(),
                            target.snapshot().graphSpecJson()),
                    inputMap,
                    identity);
        }
        return new RunTraceHandle(root, traceId, spanId, now, sourceType, executionId, businessKey, target,
                identity == null ? null : identity.tenantId());
    }

    private void finishRunTrace(RunTraceHandle trace,
                                ExecutionView view,
                                RuntimeGraphSpecExecutionResult result) {
        if (trace == null || view == null) {
            return;
        }
        LocalDateTime ended = LocalDateTime.now(Clock.systemUTC());
        String spanStatus = spanStatusForView(view);
        boolean runSuccess = "COMPLETED".equals(view.status());
        String runCode = runCodeForView(view);
        String runAnswer = "FAILED".equals(view.status()) || "CANCELLED".equals(view.status())
                ? firstNonBlank(view.errorMessage(), view.answer())
                : view.answer();
        Map<String, Object> rawMeta = result == null || result.metadata() == null ? Map.of() : result.metadata();

        RuntimeTraceRootService currentRoots = rootSpans;
        boolean rootUpdated = true;
        if (currentRoots != null && trace.root() != null) {
            Map<String, Object> finishMeta = new LinkedHashMap<>();
            finishMeta.put("workflowResult", WorkflowTraceSanitizer.sanitizeWorkflowResult(rawMeta));
            finishMeta.put("sourceType", trace.sourceType());
            finishMeta.put("executionId", trace.executionId());
            if (StringUtils.hasText(trace.businessKey())) {
                finishMeta.put("businessKey", trace.businessKey());
            }
            rootUpdated = currentRoots.finishBestEffort(trace.root(),
                    new RuntimeTraceRootService.Completion(spanStatus, runCode, runAnswer, ended, safeJson(finishMeta)));
        }
        if (!rootUpdated) {
            return;
        }
        int nodeCount = recordWorkflowNodeEvidence(trace, rawMeta, runAnswer, ended);
        RuntimeRunLifecycleService currentLifecycle = runLifecycleService;
        if (currentLifecycle != null) {
            Map<String, Object> runMeta = new LinkedHashMap<>(rawMeta);
            runMeta.put("sourceType", trace.sourceType());
            runMeta.put("executionId", trace.executionId());
            runMeta.put("workflowId", trace.target().workflowId());
            runMeta.put("workflowVersionId", trace.target().versionId());
            runMeta.put("workflowVersion", trace.target().versionLabel());
            if (StringUtils.hasText(trace.businessKey())) {
                runMeta.put("businessKey", trace.businessKey());
            }
            if (StringUtils.hasText(view.interactionId())) {
                runMeta.put("interactionId", view.interactionId());
            }
            int resolvedNodes = nodeCount > 0 ? nodeCount : (result != null && result.steps() != null ? result.steps().size() : 0);
            currentLifecycle.finishWorkflow(trace.traceId(), runSuccess, runCode, runAnswer, resolvedNodes, runMeta);
        }
    }

    private void finishRunTraceFailure(RunTraceHandle trace, String code, String message) {
        if (trace == null) {
            return;
        }
        LocalDateTime ended = LocalDateTime.now(Clock.systemUTC());
        RuntimeTraceRootService currentRoots = rootSpans;
        if (currentRoots != null && trace.root() != null) {
            currentRoots.finishBestEffort(trace.root(),
                    new RuntimeTraceRootService.Completion("FAILED", code, message, ended, null));
        }
        RuntimeRunLifecycleService currentLifecycle = runLifecycleService;
        if (currentLifecycle != null) {
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("sourceType", trace.sourceType());
            meta.put("executionId", trace.executionId());
            currentLifecycle.finishWorkflow(trace.traceId(), false, code, message, 0, meta);
        }
    }

    private void finishResumedRunTrace(ExecutionView updated, Map<String, Object> resumed) {
        if (updated == null || !StringUtils.hasText(updated.traceId())) {
            return;
        }
        LocalDateTime ended = LocalDateTime.now(Clock.systemUTC());
        String spanStatus = spanStatusForView(updated);
        boolean runSuccess = "COMPLETED".equals(updated.status());
        String runCode = runCodeForView(updated);
        String runAnswer = "FAILED".equals(updated.status()) || "CANCELLED".equals(updated.status())
                ? firstNonBlank(updated.errorMessage(), updated.answer())
                : updated.answer();
        Map<String, Object> resumedMeta = resumed != null && resumed.get("metadata") instanceof Map<?, ?> raw
                ? castMap(raw) : Map.of();

        RuntimeTraceRootService currentRoots = rootSpans;
        if (currentRoots != null) {
            try {
                RuntimeTraceRootService.Handle resumedRoot = currentRoots.resumeWorkflow(updated.traceId());
                if (resumedRoot != null) {
                    currentRoots.finishBestEffort(resumedRoot, new RuntimeTraceRootService.Completion(
                            spanStatus, runCode, runAnswer, ended,
                            safeJson(Map.of("workflowResult", WorkflowTraceSanitizer.sanitizeWorkflowResult(resumedMeta)))));
                }
            } catch (RuntimeException ex) {
                log.warn("Cannot update resumed workflow root span for traceId={}: {}",
                        updated.traceId(), ex.getMessage());
            }
        }
        RuntimeRunLifecycleService currentLifecycle = runLifecycleService;
        if (currentLifecycle != null) {
            Map<String, Object> runMeta = new LinkedHashMap<>(resumedMeta);
            runMeta.put("sourceType", "PROJECT_WORKFLOW_API");
            runMeta.put("executionId", updated.executionId());
            if (StringUtils.hasText(updated.businessKey())) {
                runMeta.put("businessKey", updated.businessKey());
            }
            int steps = resumedMeta.get("workflowNodeTraces") instanceof List<?> list ? list.size() : 0;
            currentLifecycle.finishWorkflow(updated.traceId(), runSuccess, runCode, runAnswer, steps, runMeta);
        }
    }

    private void finishCancelledRunTrace(ExecutionView cancelled, String sourceType) {
        if (cancelled == null || !StringUtils.hasText(cancelled.traceId())) {
            return;
        }
        LocalDateTime ended = LocalDateTime.now(Clock.systemUTC());
        RuntimeTraceRootService currentRoots = rootSpans;
        if (currentRoots != null) {
            try {
                RuntimeTraceRootService.Handle root = currentRoots.resumeWorkflow(cancelled.traceId());
                if (root != null) {
                    currentRoots.finishBestEffort(root, new RuntimeTraceRootService.Completion(
                            "CANCELLED", "RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", ended, null));
                }
            } catch (RuntimeException ex) {
                log.warn("Cannot cancel workflow root span for traceId={}: {}", cancelled.traceId(), ex.getMessage());
            }
        }
        RuntimeRunLifecycleService currentLifecycle = runLifecycleService;
        if (currentLifecycle != null) {
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("sourceType", sourceType);
            meta.put("executionId", cancelled.executionId());
            currentLifecycle.finishWorkflow(cancelled.traceId(), false, "RUNTIME_GRAPH_CANCELLED",
                    "Workflow execution cancelled", 0, meta);
        }
    }

    private int recordWorkflowNodeEvidence(RunTraceHandle trace,
                                           Map<String, Object> rawMeta,
                                           String runAnswer,
                                           LocalDateTime ended) {
        RuntimeTraceEvidenceWriter evidence = traceEvidence;
        if (evidence == null || rawMeta == null) {
            return 0;
        }
        Object projected = rawMeta.get("workflowNodeTraces");
        if (!(projected instanceof List<?> nodes)) {
            return 0;
        }
        int recorded = 0;
        for (Object value : nodes) {
            if (!(value instanceof Map<?, ?> raw)) {
                continue;
            }
            Map<String, Object> node = WorkflowTraceSanitizer.sanitizeNodeTrace(raw);
            String nodeId = text(node.get("nodeId"));
            if (!StringUtils.hasText(nodeId)) {
                continue;
            }
            recorded++;
            String status = firstNonBlank(text(node.get("status")), "SUCCESS");
            String toolName = text(node.get("qualifiedName"));
            String failureCode = text(node.get("failureCode"));
            Map<String, Object> metadata = new LinkedHashMap<>(node);
            metadata.put("sourceType", trace.sourceType());
            metadata.put("executionId", trace.executionId());
            metadata.put("workflowId", trace.target().workflowId());
            metadata.put("workflowVersionId", trace.target().versionId());
            metadata.put("workflowVersion", trace.target().versionLabel());
            int latency = node.get("latencyMs") instanceof Number n
                    ? (int) Math.min(Integer.MAX_VALUE, Math.max(0, n.longValue())) : 0;
            try {
                evidence.appendChild(RuntimeTraceEvidenceWriter.ChildSpan.builder()
                        .traceId(trace.traceId())
                        .spanId("span_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20))
                        .parentSpanId(trace.rootSpanId())
                        .spanType("WORKFLOW_NODE")
                        .runtimeType(trace.target().executionEngine())
                        .agentId(trace.target().workflowId())
                        .agentName(trace.target().workflowName())
                        .nodeId(nodeId)
                        .toolName(toolName)
                        .projectCode(trace.target().projectCode())
                        .tenantId(trace.tenantId())
                        .appId(trace.target().projectCode())
                        .status(status)
                        .metadataJson(safeJson(metadata))
                        .errorCode(failureCode)
                        .latencyMs(latency)
                        .startedAt(nodeTime(node.get("startedAt"), ended))
                        .endedAt("WAITING_USER".equals(status) ? null : nodeTime(node.get("endedAt"), ended))
                        .createdAt(ended)
                        .build());
                if ("TOOL".equals(node.get("nodeType")) && StringUtils.hasText(toolName)) {
                    evidence.appendToolCall(RuntimeTraceEvidenceWriter.ToolCall.builder()
                            .traceId(trace.traceId())
                            .agentName(trace.target().workflowName())
                            .intentType(trace.sourceType() + "_NODE")
                            .projectId(trace.target().projectId())
                            .projectCode(trace.target().projectCode())
                            .tenantId(trace.tenantId())
                            .origin(trace.sourceType())
                            .toolName(toolName)
                            .argsJson("{}")
                            .resultSummary(WorkflowTraceSanitizer.sanitizeAnswer(runAnswer))
                            .success("SUCCESS".equals(status) || "BUSINESS_TERMINAL".equals(status))
                            .errorCode(failureCode)
                            .elapsedMs(latency)
                            .retrievalTraceJson(safeJson(metadata))
                            .createTime(ended)
                            .build());
                }
            } catch (RuntimeException ex) {
                log.warn("Cannot persist API/SDK workflow node evidence for traceId={}: {}",
                        trace.traceId(), ex.getClass().getSimpleName());
            }
        }
        return recorded;
    }

    private static String spanStatusForView(ExecutionView view) {
        return switch (view.status()) {
            case "COMPLETED" -> "SUCCESS";
            case "WAITING_INPUT" -> "WAITING_USER";
            case "CANCELLED" -> "CANCELLED";
            default -> "FAILED";
        };
    }

    private static String runCodeForView(ExecutionView view) {
        return switch (view.status()) {
            case "COMPLETED" -> firstNonBlank(view.code(), "RUNTIME_GRAPH_EXECUTED");
            case "WAITING_INPUT" -> WorkflowInteractionCodes.WAITING;
            case "CANCELLED" -> "RUNTIME_GRAPH_CANCELLED";
            default -> firstNonBlank(view.code(), "WORKFLOW_EXECUTION_FAILED");
        };
    }

    private static LocalDateTime nodeTime(Object value, LocalDateTime fallback) {
        return value instanceof Number n
                ? LocalDateTime.ofInstant(Instant.ofEpochMilli(n.longValue()), ZoneOffset.UTC)
                : fallback;
    }

    private String safeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (Exception ignored) {
            return "{}";
        }
    }

    private record RunTraceHandle(
            RuntimeTraceRootService.Handle root,
            String traceId,
            String rootSpanId,
            LocalDateTime startedAt,
            String sourceType,
            String executionId,
            String businessKey,
            ResolvedTarget target,
            String tenantId) {
    }

    private record ResolvedTarget(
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
