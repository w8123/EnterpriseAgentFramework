package com.enterprise.ai.reach.sdk.client;

import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestSigner;
import com.enterprise.ai.reach.sdk.capability.ReachBusinessRefusal;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflow;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflowCall;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflowResult;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.function.Supplier;

/**
 * Thread-safe Java 8 client for driving published ReachAI Workflows directly from business code.
 *
 * <p>Uses project-scoped exact-body HMAC signing ({@link ReachAiProjectRequestSigner}) against
 * Control's {@code /api/project-workflows/{projectCode}/...} endpoints. Supports synchronous runs,
 * real-time SSE token streaming, asynchronous start + polling, durable suspend/signal/resume
 * (including human approval callbacks), and cancellation.</p>
 */
public final class ReachWorkflowClient {

    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;

    private final Supplier<ReachAiClientConfig> configuration;
    private final Transport transport;
    private final StreamTransport streamTransport;
    private final ObjectMapper json = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public ReachWorkflowClient(ReachAiClientConfig config) {
        this(() -> config, ReachWorkflowClient::defaultExchange, ReachWorkflowClient::defaultStream);
    }

    public ReachWorkflowClient(Supplier<ReachAiClientConfig> configuration,
                               Transport transport,
                               StreamTransport streamTransport) {
        this.configuration = Objects.requireNonNull(configuration, "configuration");
        this.transport = Objects.requireNonNull(transport, "transport");
        this.streamTransport = streamTransport == null ? ReachWorkflowClient::defaultStream : streamTransport;
    }

    public WorkflowExecutionResult run(String workflowCode, Map<String, Object> inputs) {
        return run(workflowCode, inputs, RunOptions.defaults());
    }

    public WorkflowExecutionResult run(String workflowCode, Map<String, Object> inputs, RunOptions options) {
        Map<String, Object> body = buildRunBody(workflowCode, inputs, options);
        return parseResult(invokeJson("POST", "/run", body));
    }

    @SuppressWarnings("unchecked")
    public <I, O> WorkflowExecutionResult run(ReachWorkflow<I, O> workflow, I input) {
        return run(workflow, input, RunOptions.defaults());
    }

    @SuppressWarnings("unchecked")
    public <I, O> WorkflowExecutionResult run(ReachWorkflow<I, O> workflow, I input, RunOptions options) {
        Objects.requireNonNull(workflow, "workflow");
        Map<String, Object> inputMap = toWorkflowInputMap(workflow, input);
        return run(workflow.getCode(), inputMap, options);
    }

    /**
     * Executes a code-declared {@link ReachWorkflow} and maps the published execution outcome into
     * a strongly typed {@link ReachWorkflowResult}, preserving waiting/approval states and
     * {@link ReachBusinessRefusal} public messages consistently with {@link ReachAiPublishedTools#bind}.
     */
    public <I, O> ReachWorkflowResult<O> runTyped(ReachWorkflow<I, O> workflow, I input) {
        return runTyped(workflow, input, RunOptions.defaults());
    }

    public <I, O> ReachWorkflowResult<O> runTyped(ReachWorkflow<I, O> workflow, I input, RunOptions options) {
        Objects.requireNonNull(workflow, "workflow");
        WorkflowExecutionResult raw;
        try {
            raw = run(workflow, input, options);
        } catch (RuntimeException failure) {
            return ReachWorkflowResult.failure("WORKFLOW_TRANSPORT_ERROR", null, null, failure);
        }
        String runId = raw.getExecutionId();
        String traceId = raw.getTraceId();
        if (raw.isBusinessRefused()) {
            return ReachWorkflowResult.refused(new ReachBusinessRefusal(raw.getPublicMessage()), runId, traceId);
        }
        if (raw.isWaiting()) {
            String waitingId = firstText(raw.getInteractionId(), runId);
            if (waitingId != null) {
                return ReachWorkflowResult.pending(waitingId, runId, traceId);
            }
            return ReachWorkflowResult.failure("WORKFLOW_WAITING_ID_MISSING", runId, traceId, null);
        }
        if (!raw.isSuccess()) {
            String code = firstText(raw.getCode(), "WORKFLOW_EXECUTION_FAILED");
            Exception cause = raw.getErrorMessage() == null ? null : new IllegalStateException(raw.getErrorMessage());
            return ReachWorkflowResult.failure(code, runId, traceId, cause);
        }
        Class<O> outputType = workflow.getOutputType();
        if (raw.getStructuredOutput() != null) {
            try {
                return ReachWorkflowResult.success(raw.structuredOutputAs(outputType), runId, traceId);
            } catch (RuntimeException mismatch) {
                return ReachWorkflowResult.failure("WORKFLOW_OUTPUT_CONTRACT_MISMATCH", runId, traceId, mismatch);
            }
        }
        if (outputType == String.class) {
            @SuppressWarnings("unchecked")
            O textOutput = (O) raw.getAnswer();
            return ReachWorkflowResult.success(textOutput, runId, traceId);
        }
        return ReachWorkflowResult.failure("WORKFLOW_OUTPUT_MISSING", runId, traceId, null);
    }

    /** Binds a code-declared {@link ReachWorkflow} to a reusable typed {@link ReachWorkflowCall}. */
    public <I, O> ReachWorkflowCall<I, O> bind(ReachWorkflow<I, O> workflow) {
        return bind(workflow, RunOptions.defaults());
    }

    public <I, O> ReachWorkflowCall<I, O> bind(ReachWorkflow<I, O> workflow, RunOptions baseOptions) {
        Objects.requireNonNull(workflow, "workflow");
        final RunOptions effective = baseOptions == null ? RunOptions.defaults() : baseOptions;
        return input -> runTyped(workflow, input, effective);
    }

    @SuppressWarnings("unchecked")
    private <I, O> Map<String, Object> toWorkflowInputMap(ReachWorkflow<I, O> workflow, I input) {
        if (input == null) {
            return Collections.<String, Object>emptyMap();
        }
        if (workflow.isInputWrapped() && workflow.getInputName() != null) {
            return Collections.<String, Object>singletonMap(workflow.getInputName(), input);
        }
        return json.convertValue(input, Map.class);
    }

    public WorkflowExecutionResult start(String workflowCode, Map<String, Object> inputs) {
        return start(workflowCode, inputs, RunOptions.defaults());
    }

    public WorkflowExecutionResult start(String workflowCode, Map<String, Object> inputs, RunOptions options) {
        Map<String, Object> body = buildRunBody(workflowCode, inputs, options);
        return parseResult(invokeJson("POST", "/start", body));
    }

    public void stream(String workflowCode, Map<String, Object> inputs, StreamListener listener) {
        stream(workflowCode, inputs, RunOptions.defaults(), listener);
    }

    public void stream(String workflowCode, Map<String, Object> inputs, RunOptions options, StreamListener listener) {
        Objects.requireNonNull(listener, "listener");
        ReachAiClientConfig config = requireConfig();
        String path = basePath(config) + "/stream";
        Map<String, Object> payload = buildRunBody(workflowCode, inputs, options);
        try {
            byte[] body = json.writeValueAsBytes(payload);
            Map<String, String> headers = ReachAiProjectRequestSigner.sign(
                    config.getAppKey(), config.getAppSecret(), config.getProjectCode(), "POST", path, body)
                    .toHttpHeaders();
            streamTransport.stream(config.getEndpoint() + path, headers, body, (eventName, data) ->
                    dispatchStreamEvent(eventName, data, listener));
        } catch (IOException ex) {
            throw new IllegalStateException("ReachAI workflow stream failed", ex);
        }
    }

    public WorkflowExecutionResult getExecution(String executionId) {
        String id = requireExecutionId(executionId);
        return parseResult(invokeJson("GET", "/executions/" + id, null));
    }

    public WorkflowExecutionResult signal(String executionId,
                                          String action,
                                          Map<String, Object> values,
                                          String idempotencyKey) {
        return signal(executionId, action, values, null, idempotencyKey, null);
    }

    public WorkflowExecutionResult signal(String executionId,
                                          String action,
                                          Map<String, Object> values,
                                          String message,
                                          String idempotencyKey,
                                          String actorId) {
        String id = requireExecutionId(executionId);
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        if (action != null && !action.trim().isEmpty()) {
            body.put("action", action.trim());
        }
        if (values != null) {
            body.put("values", values);
        }
        if (message != null && !message.trim().isEmpty()) {
            body.put("message", message.trim());
        }
        if (idempotencyKey != null && !idempotencyKey.trim().isEmpty()) {
            body.put("idempotencyKey", idempotencyKey.trim());
        }
        if (actorId != null && !actorId.trim().isEmpty()) {
            body.put("actorId", actorId.trim());
        }
        return parseResult(invokeJson("POST", "/executions/" + id + "/signal", body));
    }

    public WorkflowExecutionResult approve(String executionId, String comment, String idempotencyKey) {
        Map<String, Object> values = new LinkedHashMap<String, Object>();
        if (comment != null && !comment.trim().isEmpty()) {
            values.put("comment", comment.trim());
        }
        return signal(executionId, "approved", values, comment, idempotencyKey, null);
    }

    public WorkflowExecutionResult reject(String executionId, String comment, String idempotencyKey) {
        Map<String, Object> values = new LinkedHashMap<String, Object>();
        if (comment != null && !comment.trim().isEmpty()) {
            values.put("comment", comment.trim());
        }
        return signal(executionId, "rejected", values, comment, idempotencyKey, null);
    }

    public WorkflowExecutionResult cancel(String executionId) {
        String id = requireExecutionId(executionId);
        return parseResult(invokeJson("POST", "/executions/" + id + "/cancel", Collections.<String, Object>emptyMap()));
    }

    /**
     * Polls an async workflow execution until it leaves {@code RUNNING} (reaching {@code COMPLETED},
     * {@code WAITING_INPUT}, {@code FAILED}, or {@code CANCELLED}) or until {@code timeoutMs} elapses.
     */
    public WorkflowExecutionResult awaitCompletion(String executionId, long pollIntervalMs, long timeoutMs) {
        String id = requireExecutionId(executionId);
        long interval = pollIntervalMs < 50L ? 50L : pollIntervalMs;
        long deadline = System.currentTimeMillis() + (timeoutMs <= 0L ? 120_000L : timeoutMs);
        while (true) {
            WorkflowExecutionResult current = getExecution(id);
            if (!"RUNNING".equalsIgnoreCase(current.getStatus())) {
                return current;
            }
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0L) {
                throw new IllegalStateException("Timed out waiting for workflow execution: " + id);
            }
            try {
                Thread.sleep(Math.min(interval, remaining));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for workflow execution: " + id, ex);
            }
        }
    }

    /**
     * Executes a batch of workflow inputs with bounded concurrency (1..16), preserving input order and isolating
     * per-item failures. When {@code baseOptions} specifies an {@code idempotencyKey}, each item derives
     * {@code <baseKey>#<index>} so retries remain deduplicated per item.
     */
    public List<BatchItemResult> runBatch(String workflowCode,
                                          List<Map<String, Object>> batchInputs,
                                          int maxConcurrency,
                                          RunOptions baseOptions) {
        if (batchInputs == null || batchInputs.isEmpty()) {
            return Collections.emptyList();
        }
        int concurrency = Math.max(1, Math.min(16, Math.min(maxConcurrency, batchInputs.size())));
        ExecutorService pool = Executors.newFixedThreadPool(concurrency, new ThreadFactory() {
            private int seq = 1;

            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "reachai-wf-batch-" + (seq++));
                t.setDaemon(true);
                return t;
            }
        });
        try {
            List<Future<BatchItemResult>> futures = new ArrayList<Future<BatchItemResult>>(batchInputs.size());
            for (int i = 0; i < batchInputs.size(); i++) {
                final int index = i;
                final Map<String, Object> itemInput = batchInputs.get(i);
                final RunOptions itemOptions = deriveBatchItemOptions(baseOptions, index);
                futures.add(pool.submit(new Callable<BatchItemResult>() {
                    @Override
                    public BatchItemResult call() {
                        try {
                            WorkflowExecutionResult res = run(workflowCode, itemInput, itemOptions);
                            return new BatchItemResult(index, res.isSuccess(), res, res.getErrorMessage());
                        } catch (RuntimeException ex) {
                            return new BatchItemResult(index, false, null, ex.getMessage());
                        }
                    }
                }));
            }
            List<BatchItemResult> results = new ArrayList<BatchItemResult>(batchInputs.size());
            boolean interrupted = false;
            for (int i = 0; i < futures.size(); i++) {
                if (interrupted) {
                    futures.get(i).cancel(true);
                    results.add(new BatchItemResult(i, false, null, "Batch execution interrupted"));
                    continue;
                }
                try {
                    results.add(futures.get(i).get());
                } catch (InterruptedException ex) {
                    interrupted = true;
                    Thread.currentThread().interrupt();
                    futures.get(i).cancel(true);
                    results.add(new BatchItemResult(i, false, null, "Batch execution interrupted"));
                } catch (Exception ex) {
                    results.add(new BatchItemResult(i, false, null, ex.getMessage()));
                }
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    public List<WorkflowExecutionResult> listByBusinessKey(String businessKey) {
        return listByBusinessKey(businessKey, 20);
    }

    public List<WorkflowExecutionResult> listByBusinessKey(String businessKey, int limit) {
        if (businessKey == null || businessKey.trim().isEmpty()) {
            throw new IllegalArgumentException("businessKey is required");
        }
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("businessKey", businessKey.trim());
        body.put("limit", Integer.valueOf(Math.max(1, Math.min(100, limit))));
        JsonNode data = invokeJson("POST", "/executions/query", body);
        JsonNode items = data.get("items");
        if (items == null || !items.isArray()) {
            return Collections.emptyList();
        }
        List<WorkflowExecutionResult> results = new ArrayList<WorkflowExecutionResult>(items.size());
        for (int i = 0; i < items.size(); i++) {
            results.add(parseResult(items.get(i)));
        }
        return results;
    }

    public JsonNode getTrace(String executionId) {
        if (executionId == null || executionId.trim().isEmpty()) {
            throw new IllegalArgumentException("executionId is required");
        }
        return invokeJson("GET", "/executions/" + executionId.trim() + "/trace", null);
    }

    /** Lists step-level checkpoints recorded for a workflow execution (for Time-Travel & Recovery). */
    public List<CheckpointSummary> listCheckpoints(String executionId) {
        String id = requireExecutionId(executionId);
        JsonNode data = invokeJson("GET", "/executions/" + id + "/checkpoints", null);
        JsonNode items = data.isArray() ? data : data.get("items");
        if (items == null || !items.isArray()) {
            return Collections.emptyList();
        }
        List<CheckpointSummary> list = new ArrayList<CheckpointSummary>(items.size());
        for (int i = 0; i < items.size(); i++) {
            try {
                list.add(json.treeToValue(items.get(i), CheckpointSummary.class));
            } catch (IOException ex) {
                throw new IllegalStateException("Invalid checkpoint item JSON", ex);
            }
        }
        return list;
    }

    /** Loads a single step checkpoint with its snapshot context. */
    public CheckpointDetail getCheckpoint(String executionId, String checkpointId) {
        String id = requireExecutionId(executionId);
        String cpId = requireExecutionId(checkpointId);
        JsonNode data = invokeJson("GET", "/executions/" + id + "/checkpoints/" + cpId, null);
        try {
            return json.treeToValue(data, CheckpointDetail.class);
        } catch (IOException ex) {
            throw new IllegalStateException("Invalid checkpoint detail JSON", ex);
        }
    }

    /** Patches state at a checkpoint (Time-Travel update_state) and optionally forks & resumes a new run. */
    public StateUpdateResult updateState(String executionId, StateUpdateOptions options) {
        String id = requireExecutionId(executionId);
        Objects.requireNonNull(options, "options");
        Map<String, Object> body = options.toBodyMap();
        JsonNode data = invokeJson("POST", "/executions/" + id + "/state", body);
        CheckpointDetail patched = null;
        if (data.has("checkpoint") && data.get("checkpoint").isObject()) {
            try {
                patched = json.treeToValue(data.get("checkpoint"), CheckpointDetail.class);
            } catch (IOException ex) {
                throw new IllegalStateException("Invalid patched checkpoint JSON", ex);
            }
        }
        WorkflowExecutionResult forked = null;
        if (data.has("forkedExecution") && data.get("forkedExecution").isObject()) {
            forked = parseResult(data.get("forkedExecution"));
        }
        return new StateUpdateResult(patched, forked);
    }

    /** Recovers and resumes a failed or paused workflow execution from a step checkpoint. */
    public WorkflowExecutionResult recover(String executionId, RecoverOptions options) {
        String id = requireExecutionId(executionId);
        Map<String, Object> body = options == null ? Collections.<String, Object>emptyMap() : options.toBodyMap();
        return parseResult(invokeJson("POST", "/executions/" + id + "/recover", body));
    }

    /** Submits developer, user, or CI evaluation feedback on an execution. */
    public FeedbackRecord submitFeedback(String executionId, FeedbackSubmission submission) {
        String id = requireExecutionId(executionId);
        Objects.requireNonNull(submission, "submission");
        JsonNode data = invokeJson("POST", "/executions/" + id + "/feedback", submission.toBodyMap());
        try {
            return json.treeToValue(data, FeedbackRecord.class);
        } catch (IOException ex) {
            throw new IllegalStateException("Invalid feedback response JSON", ex);
        }
    }

    /** Lists all recorded feedback items on an execution. */
    public List<FeedbackRecord> listFeedback(String executionId) {
        String id = requireExecutionId(executionId);
        JsonNode data = invokeJson("GET", "/executions/" + id + "/feedback", null);
        JsonNode items = data.isArray() ? data : data.get("items");
        if (items == null || !items.isArray()) {
            return Collections.emptyList();
        }
        List<FeedbackRecord> out = new ArrayList<FeedbackRecord>(items.size());
        for (int i = 0; i < items.size(); i++) {
            try {
                out.add(json.treeToValue(items.get(i), FeedbackRecord.class));
            } catch (IOException ex) {
                throw new IllegalStateException("Invalid feedback item JSON", ex);
            }
        }
        return out;
    }

    /** Appends OTLP-compatible client child spans onto an execution trace. */
    public JsonNode appendClientSpans(String executionId, List<Map<String, Object>> spans) {
        String id = requireExecutionId(executionId);
        if (spans == null || spans.isEmpty() || spans.size() > 64) {
            throw new IllegalArgumentException("spans must contain 1..64 items");
        }
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("spans", spans);
        return invokeJson("POST", "/executions/" + id + "/spans", body);
    }

    /**
     * Verifies the {@code X-ReachAI-Webhook-Signature} header sent by ReachAI workflow webhooks
     * in constant time ({@code sha256=HMAC_SHA256(secret, timestamp + "\n" + rawBody)}).
     */
    public static boolean verifyWebhookSignature(String secret,
                                                 String timestamp,
                                                 String rawBody,
                                                 String signatureHeader) {
        if (secret == null || secret.isEmpty() || timestamp == null || rawBody == null || signatureHeader == null) {
            return false;
        }
        String trimmed = signatureHeader.trim();
        String expectedPrefix = "sha256=";
        if (!trimmed.startsWith(expectedPrefix)) {
            return false;
        }
        String providedHex = trimmed.substring(expectedPrefix.length()).toLowerCase();
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal((timestamp + "\n" + rawBody).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (int i = 0; i < digest.length; i++) {
                int v = digest[i] & 0xFF;
                if (v < 16) hex.append('0');
                hex.append(Integer.toHexString(v));
            }
            return MessageDigest.isEqual(
                    hex.toString().getBytes(StandardCharsets.UTF_8),
                    providedHex.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            return false;
        }
    }

    private static RunOptions deriveBatchItemOptions(RunOptions base, int index) {
        if (base == null) {
            return RunOptions.defaults();
        }
        RunOptions copy = RunOptions.defaults()
                .versionId(base.getVersionId())
                .message(base.getMessage())
                .timeoutMs(base.getTimeoutMs())
                .actorId(base.getActorId())
                .callbackUrl(base.getCallbackUrl())
                .callbackSecret(base.getCallbackSecret())
                .webhookFormat(base.getWebhookFormat());
        if (base.getConversationId() != null && !base.getConversationId().trim().isEmpty()) {
            copy.conversationId(base.getConversationId().trim() + "#" + index);
        }
        if (base.getIdempotencyKey() != null && !base.getIdempotencyKey().trim().isEmpty()) {
            copy.idempotencyKey(base.getIdempotencyKey().trim() + "#" + index);
        }
        if (base.getBusinessKey() != null && !base.getBusinessKey().trim().isEmpty()) {
            copy.businessKey(base.getBusinessKey().trim() + "#" + index);
        }
        if (base.getInterruptBefore() != null && !base.getInterruptBefore().isEmpty()) {
            copy.interruptBefore(base.getInterruptBefore().toArray(new String[0]));
        }
        if (base.getInterruptAfter() != null && !base.getInterruptAfter().isEmpty()) {
            copy.interruptAfter(base.getInterruptAfter().toArray(new String[0]));
        }
        return copy;
    }

    private void dispatchStreamEvent(String eventName, String rawData, StreamListener listener) {
        if (rawData == null || rawData.trim().isEmpty()) {
            return;
        }
        try {
            JsonNode node = json.readTree(rawData);
            if ("message.delta".equals(eventName)) {
                listener.onDelta(textOrEmpty(node, "text"));
            } else if ("node.started".equals(eventName)) {
                listener.onNodeStarted(textOrNull(node, "nodeId"), textOrNull(node, "nodeType"));
            } else if ("node.reasoning.delta".equals(eventName)) {
                listener.onReasoningDelta(textOrNull(node, "nodeId"), textOrEmpty(node, "text"));
            } else if ("node.progress".equals(eventName)) {
                @SuppressWarnings("unchecked")
                Map<String, Object> progressMap = json.convertValue(node, Map.class);
                listener.onProgress(textOrNull(node, "nodeId"), textOrNull(node, "nodeType"), progressMap);
            } else if ("node.completed".equals(eventName)) {
                listener.onNodeCompleted(textOrNull(node, "nodeId"), textOrNull(node, "nodeType"));
            } else if ("execution.completed".equals(eventName)) {
                listener.onCompleted(parseResult(node));
            } else if ("execution.waiting".equals(eventName)) {
                listener.onWaiting(parseResult(node));
            } else if ("execution.cancelled".equals(eventName)) {
                listener.onCancelled(parseResult(node));
            } else if ("execution.failed".equals(eventName) || "execution.error".equals(eventName)) {
                listener.onError(textOrNull(node, "code"),
                        firstText(textOrNull(node, "errorMessage"), textOrNull(node, "message")));
            }
        } catch (IOException ex) {
            listener.onError("STREAM_PARSE_ERROR", ex.getMessage());
        }
    }

    private Map<String, Object> buildRunBody(String workflowCode, Map<String, Object> inputs, RunOptions options) {
        if (workflowCode == null || workflowCode.trim().isEmpty()) {
            throw new IllegalArgumentException("workflowCode is required");
        }
        RunOptions effective = options == null ? RunOptions.defaults() : options;
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("workflowCode", workflowCode.trim());
        if (effective.getVersionId() != null) {
            body.put("versionId", effective.getVersionId());
        }
        if (effective.getMessage() != null && !effective.getMessage().trim().isEmpty()) {
            body.put("message", effective.getMessage().trim());
        }
        if (inputs != null) {
            body.put("inputs", inputs);
        }
        if (effective.getTimeoutMs() != null) {
            body.put("timeoutMs", effective.getTimeoutMs());
        }
        if (effective.getActorId() != null && !effective.getActorId().trim().isEmpty()) {
            body.put("actorId", effective.getActorId().trim());
        }
        if (effective.getIdempotencyKey() != null && !effective.getIdempotencyKey().trim().isEmpty()) {
            body.put("idempotencyKey", effective.getIdempotencyKey().trim());
        }
        if (effective.getBusinessKey() != null && !effective.getBusinessKey().trim().isEmpty()) {
            body.put("businessKey", effective.getBusinessKey().trim());
        }
        if (effective.getCallbackUrl() != null && !effective.getCallbackUrl().trim().isEmpty()) {
            body.put("callbackUrl", effective.getCallbackUrl().trim());
        }
        if (effective.getCallbackSecret() != null && !effective.getCallbackSecret().trim().isEmpty()) {
            body.put("callbackSecret", effective.getCallbackSecret().trim());
        }
        if (effective.getWebhookFormat() != null && !effective.getWebhookFormat().trim().isEmpty()) {
            body.put("webhookFormat", effective.getWebhookFormat().trim());
        }
        if (effective.getConversationId() != null && !effective.getConversationId().trim().isEmpty()) {
            body.put("conversationId", effective.getConversationId().trim());
        }
        if (effective.getInterruptBefore() != null && !effective.getInterruptBefore().isEmpty()) {
            body.put("interruptBefore", effective.getInterruptBefore());
        }
        if (effective.getInterruptAfter() != null && !effective.getInterruptAfter().isEmpty()) {
            body.put("interruptAfter", effective.getInterruptAfter());
        }
        return body;
    }

    private JsonNode invokeJson(String method, String suffix, Map<String, Object> payload) {
        ReachAiClientConfig config = requireConfig();
        String path = basePath(config) + suffix;
        try {
            byte[] body = "GET".equals(method) ? new byte[0] : json.writeValueAsBytes(payload == null ? Collections.emptyMap() : payload);
            Map<String, String> headers = ReachAiProjectRequestSigner.sign(
                    config.getAppKey(), config.getAppSecret(), config.getProjectCode(), method, path, body)
                    .toHttpHeaders();
            String raw = transport.exchange(method, config.getEndpoint() + path, headers, body);
            JsonNode envelope = json.readTree(raw);
            if (envelope == null || !envelope.path("code").isInt() || envelope.path("code").intValue() != 200
                    || !envelope.hasNonNull("data")) {
                String msg = envelope == null ? "empty response" : envelope.path("message").asText("workflow request failed");
                throw new IllegalStateException("ReachAI workflow request failed: " + msg);
            }
            return envelope.get("data");
        } catch (IOException ex) {
            throw new IllegalStateException("ReachAI workflow request failed", ex);
        }
    }

    private WorkflowExecutionResult parseResult(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw new IllegalStateException("Expected workflow execution JSON object");
        }
        return new WorkflowExecutionResult(
                textOrNull(node, "executionId"),
                textOrNull(node, "traceId"),
                textOrNull(node, "projectCode"),
                textOrNull(node, "workflowId"),
                textOrNull(node, "workflowCode"),
                node.hasNonNull("versionId") ? Long.valueOf(node.get("versionId").asLong()) : null,
                textOrNull(node, "status"),
                node.path("success").asBoolean(false),
                node.path("waiting").asBoolean(false),
                textOrNull(node, "code"),
                textOrNull(node, "answer"),
                node.has("structuredOutput") && !node.get("structuredOutput").isNull() ? node.get("structuredOutput") : null,
                textOrNull(node, "nodeId"),
                textOrNull(node, "nodeType"),
                textOrNull(node, "interactionId"),
                node.has("uiRequest") && !node.get("uiRequest").isNull() ? node.get("uiRequest") : null,
                textOrNull(node, "errorMessage"),
                textOrNull(node, "idempotencyKey"),
                textOrNull(node, "businessKey"),
                textOrNull(node, "conversationId"),
                node.has("conversationVariables") && node.get("conversationVariables").isObject()
                        ? node.get("conversationVariables") : null,
                json);
    }

    private ReachAiClientConfig requireConfig() {
        ReachAiClientConfig config = Objects.requireNonNull(configuration.get(), "ReachAI configuration");
        if (!config.getProjectCode().matches("[a-z0-9][a-z0-9_-]{0,95}")) {
            throw new IllegalArgumentException("Invalid ReachAI project code");
        }
        return config;
    }

    private static String basePath(ReachAiClientConfig config) {
        return "/api/project-workflows/" + config.getProjectCode();
    }

    private static String requireExecutionId(String executionId) {
        if (executionId == null || !executionId.trim().matches("[A-Za-z0-9_-]{4,96}")) {
            throw new IllegalArgumentException("Invalid executionId");
        }
        return executionId.trim();
    }

    private static String textOrNull(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asText() : null;
    }

    private static String textOrEmpty(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asText() : "";
    }

    private static String firstText(String first, String second) {
        return (first != null && !first.trim().isEmpty()) ? first : second;
    }

    @FunctionalInterface
    public interface Transport {
        String exchange(String method, String url, Map<String, String> headers, byte[] body) throws IOException;
    }

    @FunctionalInterface
    public interface SseEventConsumer {
        void onEvent(String eventName, String data);
    }

    @FunctionalInterface
    public interface StreamTransport {
        void stream(String url, Map<String, String> headers, byte[] body, SseEventConsumer consumer) throws IOException;
    }

    public interface StreamListener {
        default void onDelta(String text) { }
        default void onReasoningDelta(String nodeId, String text) { }
        default void onProgress(String nodeId, String nodeType, Map<String, Object> progress) { }
        default void onNodeStarted(String nodeId, String nodeType) { }
        default void onNodeCompleted(String nodeId, String nodeType) { }
        default void onCompleted(WorkflowExecutionResult result) { }
        default void onWaiting(WorkflowExecutionResult result) { }
        default void onCancelled(WorkflowExecutionResult result) { }
        default void onError(String code, String message) { }
    }

    private static String defaultExchange(String method, String url, Map<String, String> headers, byte[] body)
            throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(300000);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Accept", "application/json");
            headers.forEach(connection::setRequestProperty);
            if (!"GET".equals(method)) {
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(body.length);
                connection.setRequestProperty("Content-Type", "application/json");
                try (OutputStream stream = connection.getOutputStream()) {
                    stream.write(body);
                }
            }
            int status = connection.getResponseCode();
            InputStream stream = status >= 200 && status < 300
                    ? connection.getInputStream()
                    : connection.getErrorStream();
            String responseText = readBounded(stream);
            if (status < 200 || status >= 300) {
                throw new IOException("ReachAI workflow request returned HTTP " + status + ": " + responseText);
            }
            return responseText;
        } finally {
            connection.disconnect();
        }
    }

    private static void defaultStream(String url, Map<String, String> headers, byte[] body, SseEventConsumer consumer)
            throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(600000);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "text/event-stream");
            headers.forEach(connection::setRequestProperty);
            try (OutputStream stream = connection.getOutputStream()) {
                stream.write(body);
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                String errorText = readBounded(connection.getErrorStream());
                String detail = errorText == null || errorText.trim().isEmpty() ? "" : ": " + truncateError(errorText);
                throw new IOException("ReachAI workflow stream returned HTTP " + status + detail);
            }
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                String eventName = "message";
                StringBuilder data = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty()) {
                        if (data.length() > 0) {
                            consumer.onEvent(eventName, data.toString());
                            data.setLength(0);
                        }
                        eventName = "message";
                        continue;
                    }
                    if (line.startsWith(":")) {
                        continue;
                    }
                    if (line.startsWith("event:")) {
                        eventName = line.substring(6).trim();
                    } else if (line.startsWith("data:")) {
                        if (data.length() > 0) {
                            data.append('\n');
                        }
                        String piece = line.substring(5);
                        if (piece.startsWith(" ")) {
                            piece = piece.substring(1);
                        }
                        data.append(piece);
                    }
                }
                if (data.length() > 0) {
                    consumer.onEvent(eventName, data.toString());
                }
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String readBounded(InputStream stream) throws IOException {
        if (stream == null) {
            return "";
        }
        try (InputStream in = stream) {
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) != -1) {
                if (result.size() + count > MAX_RESPONSE_BYTES) {
                    throw new IOException("Workflow response too large");
                }
                result.write(buffer, 0, count);
            }
            return new String(result.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String truncateError(String raw) {
        String singleLine = raw.replace('\r', ' ').replace('\n', ' ').trim();
        return singleLine.length() > 512 ? singleLine.substring(0, 512) + "..." : singleLine;
    }

    public static final class RunOptions {
        private Long versionId;
        private String message;
        private Long timeoutMs;
        private String actorId;
        private String idempotencyKey;
        private String businessKey;
        private String callbackUrl;
        private String callbackSecret;
        private String webhookFormat;
        private String conversationId;
        private List<String> interruptBefore;
        private List<String> interruptAfter;

        public static RunOptions defaults() {
            return new RunOptions();
        }

        public RunOptions versionId(Long versionId) {
            this.versionId = versionId;
            return this;
        }

        public RunOptions message(String message) {
            this.message = message;
            return this;
        }

        public RunOptions timeoutMs(Long timeoutMs) {
            this.timeoutMs = timeoutMs;
            return this;
        }

        public RunOptions actorId(String actorId) {
            this.actorId = actorId;
            return this;
        }

        public RunOptions idempotencyKey(String idempotencyKey) {
            this.idempotencyKey = idempotencyKey;
            return this;
        }

        public RunOptions businessKey(String businessKey) {
            this.businessKey = businessKey;
            return this;
        }

        public RunOptions callbackUrl(String callbackUrl) {
            this.callbackUrl = callbackUrl;
            return this;
        }

        public RunOptions callbackSecret(String callbackSecret) {
            this.callbackSecret = callbackSecret;
            return this;
        }

        public RunOptions webhookFormat(String webhookFormat) {
            this.webhookFormat = webhookFormat;
            return this;
        }

        public RunOptions conversationId(String conversationId) {
            this.conversationId = conversationId;
            return this;
        }

        public RunOptions interruptBefore(String... nodeIds) {
            this.interruptBefore = nonBlankStrings(nodeIds);
            return this;
        }

        public RunOptions interruptAfter(String... nodeIds) {
            this.interruptAfter = nonBlankStrings(nodeIds);
            return this;
        }

        private static List<String> nonBlankStrings(String[] items) {
            if (items == null || items.length == 0) return null;
            List<String> list = new ArrayList<String>(items.length);
            for (String item : items) {
                if (item != null && !item.trim().isEmpty()) {
                    list.add(item.trim());
                }
            }
            return list.isEmpty() ? null : list;
        }

        public Long getVersionId() { return versionId; }
        public String getMessage() { return message; }
        public Long getTimeoutMs() { return timeoutMs; }
        public String getActorId() { return actorId; }
        public String getIdempotencyKey() { return idempotencyKey; }
        public String getBusinessKey() { return businessKey; }
        public String getCallbackUrl() { return callbackUrl; }
        public String getCallbackSecret() { return callbackSecret; }
        public String getWebhookFormat() { return webhookFormat; }
        public String getConversationId() { return conversationId; }
        public List<String> getInterruptBefore() { return interruptBefore; }
        public List<String> getInterruptAfter() { return interruptAfter; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class CheckpointSummary {
        @JsonAlias({"checkpointId"})
        private String id;
        private String executionId;
        private String parentCheckpointId;
        private Integer stepIndex;
        private String nodeId;
        private String nodeType;
        private String phase;
        private String nextNodeId;
        private String status;
        private boolean sideEffectCommitted;
        private String checkpointSource;
        private Map<String, Object> variables;
        private Map<String, Object> conversationVariables;
        private Object nodeOutput;
        private String createdAt;

        public String getId() { return id; }
        public String getCheckpointId() { return id; }
        public String getExecutionId() { return executionId; }
        public String getParentCheckpointId() { return parentCheckpointId; }
        public Integer getStepIndex() { return stepIndex; }
        public String getNodeId() { return nodeId; }
        public String getNodeType() { return nodeType; }
        public String getPhase() { return phase; }
        public String getNextNodeId() { return nextNodeId; }
        public String getStatus() { return status; }
        public boolean isSideEffectCommitted() { return sideEffectCommitted; }
        public String getCheckpointSource() { return checkpointSource; }
        public Map<String, Object> getVariables() { return variables; }
        public Map<String, Object> getConversationVariables() { return conversationVariables; }
        public Object getNodeOutput() { return nodeOutput; }
        public String getCreatedAt() { return createdAt; }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class CheckpointDetail {
        @JsonAlias({"checkpointId"})
        private String id;
        private String executionId;
        private String parentCheckpointId;
        private String projectCode;
        private String workflowId;
        private Long versionId;
        private Integer stepIndex;
        private String nodeId;
        private String nodeType;
        private String phase;
        private String nextNodeId;
        private String status;
        private boolean sideEffectCommitted;
        private String checkpointSource;
        private Map<String, Object> context;
        private Map<String, Object> variables;
        private Map<String, Object> params;
        private Map<String, Object> conversationVariables;
        private Map<String, Object> nodeOutputs;
        private Object nodeOutput;
        private Object lastOutput;
        private String createdAt;

        public String getId() { return id; }
        public String getCheckpointId() { return id; }
        public String getExecutionId() { return executionId; }
        public String getParentCheckpointId() { return parentCheckpointId; }
        public String getProjectCode() { return projectCode; }
        public String getWorkflowId() { return workflowId; }
        public Long getVersionId() { return versionId; }
        public Integer getStepIndex() { return stepIndex; }
        public String getNodeId() { return nodeId; }
        public String getNodeType() { return nodeType; }
        public String getPhase() { return phase; }
        public String getNextNodeId() { return nextNodeId; }
        public String getStatus() { return status; }
        public boolean isSideEffectCommitted() { return sideEffectCommitted; }
        public String getCheckpointSource() { return checkpointSource; }
        public Map<String, Object> getVariables() { return variables; }
        public Map<String, Object> getParams() { return params; }
        public Map<String, Object> getConversationVariables() { return conversationVariables; }
        public Map<String, Object> getNodeOutputs() { return nodeOutputs; }
        public Object getNodeOutput() { return nodeOutput; }
        public Object getLastOutput() { return lastOutput; }
        public Map<String, Object> getContext() {
            if (context != null) {
                return context;
            }
            Map<String, Object> aggregated = new LinkedHashMap<String, Object>();
            if (variables != null) {
                aggregated.put("variables", variables);
            }
            if (params != null) {
                aggregated.put("params", params);
            }
            if (conversationVariables != null) {
                aggregated.put("conversationVariables", conversationVariables);
            }
            if (nodeOutputs != null) {
                aggregated.put("nodeOutputs", nodeOutputs);
            }
            return aggregated.isEmpty() ? null : Collections.unmodifiableMap(aggregated);
        }
        public String getCreatedAt() { return createdAt; }
    }

    public static final class StateUpdateOptions {
        private String checkpointId;
        private String asNode;
        private String resumeNodeId;
        private String actorId;
        private Map<String, Object> values;
        private Map<String, Object> conversationVariables;
        private Map<String, Object> nodeOutputs;
        private boolean forkAndRun;
        private boolean allowSideEffectReplay;
        private List<String> interruptBefore;
        private List<String> interruptAfter;

        public static StateUpdateOptions create() { return new StateUpdateOptions(); }
        public StateUpdateOptions checkpointId(String checkpointId) { this.checkpointId = checkpointId; return this; }
        public StateUpdateOptions asNode(String asNode) { this.asNode = asNode; return this; }
        public StateUpdateOptions resumeNodeId(String resumeNodeId) { this.resumeNodeId = resumeNodeId; return this; }
        public StateUpdateOptions actorId(String actorId) { this.actorId = actorId; return this; }
        public StateUpdateOptions values(Map<String, Object> values) { this.values = values; return this; }
        public StateUpdateOptions conversationVariables(Map<String, Object> conversationVariables) {
            this.conversationVariables = conversationVariables;
            return this;
        }
        public StateUpdateOptions nodeOutputs(Map<String, Object> nodeOutputs) { this.nodeOutputs = nodeOutputs; return this; }
        public StateUpdateOptions forkAndRun(boolean forkAndRun) { this.forkAndRun = forkAndRun; return this; }
        public StateUpdateOptions allowSideEffectReplay(boolean allow) { this.allowSideEffectReplay = allow; return this; }
        public StateUpdateOptions interruptBefore(List<String> nodeIds) { this.interruptBefore = nodeIds; return this; }
        public StateUpdateOptions interruptAfter(List<String> nodeIds) { this.interruptAfter = nodeIds; return this; }

        Map<String, Object> toBodyMap() {
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            if (checkpointId != null) body.put("checkpointId", checkpointId);
            if (asNode != null) body.put("asNode", asNode);
            if (resumeNodeId != null) body.put("resumeNodeId", resumeNodeId);
            if (actorId != null) body.put("actorId", actorId);
            if (values != null) body.put("values", values);
            if (conversationVariables != null) body.put("conversationVariables", conversationVariables);
            if (nodeOutputs != null) body.put("nodeOutputs", nodeOutputs);
            body.put("forkAndRun", Boolean.valueOf(forkAndRun));
            body.put("allowSideEffectReplay", Boolean.valueOf(allowSideEffectReplay));
            if (interruptBefore != null) body.put("interruptBefore", interruptBefore);
            if (interruptAfter != null) body.put("interruptAfter", interruptAfter);
            return body;
        }
    }

    public static final class StateUpdateResult {
        private final CheckpointDetail checkpoint;
        private final WorkflowExecutionResult forkedExecution;

        StateUpdateResult(CheckpointDetail checkpoint, WorkflowExecutionResult forkedExecution) {
            this.checkpoint = checkpoint;
            this.forkedExecution = forkedExecution;
        }

        public CheckpointDetail getCheckpoint() { return checkpoint; }
        public WorkflowExecutionResult getForkedExecution() { return forkedExecution; }
    }

    public static final class RecoverOptions {
        private String checkpointId;
        private String actorId;
        private boolean allowSideEffectReplay;
        private List<String> interruptBefore;
        private List<String> interruptAfter;

        public static RecoverOptions create() { return new RecoverOptions(); }
        public RecoverOptions checkpointId(String checkpointId) { this.checkpointId = checkpointId; return this; }
        public RecoverOptions actorId(String actorId) { this.actorId = actorId; return this; }
        public RecoverOptions allowSideEffectReplay(boolean allow) { this.allowSideEffectReplay = allow; return this; }
        public RecoverOptions interruptBefore(List<String> nodeIds) { this.interruptBefore = nodeIds; return this; }
        public RecoverOptions interruptAfter(List<String> nodeIds) { this.interruptAfter = nodeIds; return this; }

        Map<String, Object> toBodyMap() {
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            if (checkpointId != null) body.put("checkpointId", checkpointId);
            if (actorId != null) body.put("actorId", actorId);
            body.put("allowSideEffectReplay", Boolean.valueOf(allowSideEffectReplay));
            if (interruptBefore != null) body.put("interruptBefore", interruptBefore);
            if (interruptAfter != null) body.put("interruptAfter", interruptAfter);
            return body;
        }
    }

    public static final class FeedbackSubmission {
        private final String key;
        private Double score;
        private String value;
        private String comment;
        private String source;
        private String actorId;
        private Map<String, Object> correction;

        public FeedbackSubmission(String key) {
            if (key == null || key.trim().isEmpty()) {
                throw new IllegalArgumentException("feedback key is required");
            }
            this.key = key.trim();
        }

        public static FeedbackSubmission of(String key) { return new FeedbackSubmission(key); }
        public FeedbackSubmission score(double score) { this.score = Double.valueOf(score); return this; }
        public FeedbackSubmission value(String value) { this.value = value; return this; }
        public FeedbackSubmission comment(String comment) { this.comment = comment; return this; }
        public FeedbackSubmission source(String source) { this.source = source; return this; }
        public FeedbackSubmission actorId(String actorId) { this.actorId = actorId; return this; }
        public FeedbackSubmission correction(Map<String, Object> correction) { this.correction = correction; return this; }

        Map<String, Object> toBodyMap() {
            Map<String, Object> body = new LinkedHashMap<String, Object>();
            body.put("key", key);
            if (score != null) body.put("score", score);
            if (value != null) body.put("value", value);
            if (comment != null) body.put("comment", comment);
            if (source != null) body.put("source", source);
            if (actorId != null) body.put("actorId", actorId);
            if (correction != null) body.put("correction", correction);
            return body;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class FeedbackRecord {
        @JsonAlias({"feedbackId"})
        private String id;
        private String executionId;
        private String traceId;
        private String projectCode;
        private String workflowId;
        private String key;
        private Double score;
        private String value;
        private String comment;
        private String source;
        private String actorId;
        private Map<String, Object> correction;
        private String createdAt;

        public String getId() { return id; }
        public String getFeedbackId() { return id; }
        public String getExecutionId() { return executionId; }
        public String getTraceId() { return traceId; }
        public String getProjectCode() { return projectCode; }
        public String getWorkflowId() { return workflowId; }
        public String getKey() { return key; }
        public Double getScore() { return score; }
        public String getValue() { return value; }
        public String getComment() { return comment; }
        public String getSource() { return source; }
        public String getActorId() { return actorId; }
        public Map<String, Object> getCorrection() { return correction; }
        public String getCreatedAt() { return createdAt; }
    }

    public static final class BatchItemResult {
        private final int index;
        private final boolean success;
        private final WorkflowExecutionResult result;
        private final String errorMessage;

        BatchItemResult(int index, boolean success, WorkflowExecutionResult result, String errorMessage) {
            this.index = index;
            this.success = success;
            this.result = result;
            this.errorMessage = errorMessage;
        }

        public int getIndex() { return index; }
        public boolean isSuccess() { return success; }
        public WorkflowExecutionResult getResult() { return result; }
        public String getErrorMessage() { return errorMessage; }
    }

    public static final class WorkflowExecutionResult {
        private final String executionId;
        private final String traceId;
        private final String projectCode;
        private final String workflowId;
        private final String workflowCode;
        private final Long versionId;
        private final String status;
        private final boolean success;
        private final boolean waiting;
        private final String code;
        private final String answer;
        private final JsonNode structuredOutput;
        private final String nodeId;
        private final String nodeType;
        private final String interactionId;
        private final JsonNode uiRequest;
        private final String errorMessage;
        private final String idempotencyKey;
        private final String businessKey;
        private final String conversationId;
        private final JsonNode conversationVariables;
        private final ObjectMapper mapper;

        WorkflowExecutionResult(String executionId,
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
                                JsonNode structuredOutput,
                                String nodeId,
                                String nodeType,
                                String interactionId,
                                JsonNode uiRequest,
                                String errorMessage,
                                String idempotencyKey,
                                String businessKey,
                                String conversationId,
                                JsonNode conversationVariables,
                                ObjectMapper mapper) {
            this.executionId = executionId;
            this.traceId = traceId;
            this.projectCode = projectCode;
            this.workflowId = workflowId;
            this.workflowCode = workflowCode;
            this.versionId = versionId;
            this.status = status;
            this.success = success;
            this.waiting = waiting;
            this.code = code;
            this.answer = answer;
            this.structuredOutput = structuredOutput;
            this.nodeId = nodeId;
            this.nodeType = nodeType;
            this.interactionId = interactionId;
            this.uiRequest = uiRequest;
            this.errorMessage = errorMessage;
            this.idempotencyKey = idempotencyKey;
            this.businessKey = businessKey;
            this.conversationId = conversationId;
            this.conversationVariables = conversationVariables;
            this.mapper = mapper;
        }

        public String getExecutionId() { return executionId; }
        public String getTraceId() { return traceId; }
        public String getProjectCode() { return projectCode; }
        public String getWorkflowId() { return workflowId; }
        public String getWorkflowCode() { return workflowCode; }
        public Long getVersionId() { return versionId; }
        public String getStatus() { return status; }
        public boolean isSuccess() { return success; }
        public boolean isWaiting() { return waiting; }
        public String getCode() { return code; }
        public String getAnswer() { return answer; }
        public JsonNode getStructuredOutput() { return structuredOutput; }
        public String getNodeId() { return nodeId; }
        public String getNodeType() { return nodeType; }
        public String getInteractionId() { return interactionId; }
        public JsonNode getUiRequest() { return uiRequest; }
        public String getErrorMessage() { return errorMessage; }
        public String getIdempotencyKey() { return idempotencyKey; }
        public String getBusinessKey() { return businessKey; }
        public String getConversationId() { return conversationId; }
        public JsonNode getConversationVariables() { return conversationVariables; }

        public boolean isBusinessRefused() {
            return !success && ReachBusinessRefusal.CODE.equals(code) && getPublicMessage() != null;
        }

        public String getPublicMessage() {
            if (success || !ReachBusinessRefusal.CODE.equals(code)) {
                return null;
            }
            String candidate = firstText(errorMessage, answer);
            return ReachBusinessRefusal.isPublicMessage(candidate) ? candidate.trim() : null;
        }

        public <T> T structuredOutputAs(Class<T> type) {
            Objects.requireNonNull(type, "type");
            if (structuredOutput == null) {
                return null;
            }
            try {
                return mapper.treeToValue(structuredOutput, type);
            } catch (IOException ex) {
                throw new IllegalStateException("Workflow structuredOutput does not match " + type.getName(), ex);
            }
        }
    }
}
