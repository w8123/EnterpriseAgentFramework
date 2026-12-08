package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeBusinessIndexResolutionPort;
import com.enterprise.ai.runtime.execution.RuntimeBusinessIndexResolutionPort.HydrationBatch;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Wraps single-node execution with debug-pin short-circuiting, timeout isolation, bounded retry
 * backoff, business-index hydration, and node error-policy routing.
 */
final class RuntimeNodePolicyExecutor {

    @FunctionalInterface
    interface NodeAttemptInvoker {
        RuntimeGraphSpecExecutionResult execute(GraphSpec.Node node,
                                                Map<String, Object> context,
                                                GraphSpec graph,
                                                RuntimeGraphSpecExecutionEventSink eventSink,
                                                RuntimeGraphSpecExecutionCancellation cancel);
    }

    private static final int MAX_RETRY_ATTEMPTS = 5;
    private static final long MAX_RETRY_BACKOFF_MS = 10_000L;
    /** Node types whose attempt may run under a timeout; pausing and page nodes keep their own lifecycle. */
    private static final Set<String> TIMEOUT_EXCLUDED_TYPES = Set.of(
            "USER_INPUT", "INTERACTION", "HUMAN_APPROVAL", "PAGE_ACTION", "ANSWER");
    /** Business calls whose outcome is unknown after a timeout: never continue, retry or fall back. */
    private static final Set<String> TIMEOUT_UNKNOWN_OUTCOME_TYPES = Set.of(
            "TOOL", "HTTP_REQUEST", "MCP_CALL", "KNOWLEDGE_WRITE", "SUB_WORKFLOW");
    static final long MIN_NODE_TIMEOUT_MS = 1_000L;
    static final long MAX_NODE_TIMEOUT_MS = 600_000L;

    private final ObjectMapper objectMapper;
    private final RuntimeNodeRetryPolicy retryPolicy;
    private final RuntimeConcurrentNodeRunner concurrentRunner;
    private final RuntimeBusinessIndexResolutionPort businessIndexResolutionPort;
    private final NodeAttemptInvoker attemptInvoker;

    RuntimeNodePolicyExecutor(ObjectMapper objectMapper,
                              RuntimeNodeRetryPolicy retryPolicy,
                              RuntimeConcurrentNodeRunner concurrentRunner,
                              RuntimeBusinessIndexResolutionPort businessIndexResolutionPort,
                              NodeAttemptInvoker attemptInvoker) {
        this.objectMapper = objectMapper;
        this.retryPolicy = retryPolicy;
        this.concurrentRunner = concurrentRunner;
        this.businessIndexResolutionPort = businessIndexResolutionPort;
        this.attemptInvoker = attemptInvoker;
    }

    RuntimeGraphSpecExecutionResult executeNodeWithPolicies(GraphSpec.Node node,
                                                            Map<String, Object> context,
                                                            GraphSpec graph,
                                                            RuntimeGraphSpecExecutionEventSink eventSink,
                                                            RuntimeGraphSpecExecutionCancellation cancel,
                                                            Map<String, GraphSpec.Node> nodesById) {
        RuntimeGraphSpecExecutionResult pinnedResult =
                RuntimeDebugPinSupport.resolvePinnedResult(node, context, objectMapper);
        if (pinnedResult != null) {
            return pinnedResult;
        }
        String nodeType = node.getType();
        GraphSpec.RetryPolicy retry = node.getRetry();
        boolean retryEnabled = retry != null && Boolean.TRUE.equals(retry.getEnabled());
        int maxAttempts = 1;
        if (retryEnabled) {
            int configured = retry.getMaxAttempts() == null ? 1 : retry.getMaxAttempts();
            maxAttempts = Math.max(1, Math.min(MAX_RETRY_ATTEMPTS, configured));
        }
        long backoffMs = retry == null || retry.getBackoffMs() == null
                ? 0L
                : Math.max(0L, Math.min(MAX_RETRY_BACKOFF_MS, retry.getBackoffMs()));
        RuntimeGraphSpecExecutionResult last = null;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            if (cancel.isCancelled()) {
                return cancelled(node.getId(), nodeType);
            }
            if (attempt > 1) {
                if (!retryPolicy.allowsRetry(node, nodeType, last)) {
                    break;
                }
                long delayMs = computeRetryBackoffMs(backoffMs, attempt - 1,
                        ThreadLocalRandom.current().nextDouble());
                if (!sleepRetryBackoff(delayMs, cancel)) {
                    return cancelled(node.getId(), nodeType);
                }
                if (cancel.isCancelled()) {
                    return cancelled(node.getId(), nodeType);
                }
            }
            last = executeNodeWithTimeout(node, context, graph, eventSink, cancel);
            last = withAttemptMetadata(last, attempt, maxAttempts, attempt > 1 ? "retry" : "initial");
            if (last.success()) {
                last = resolveBusinessIndexReferences(last, context);
            }
            if (last.success()
                    || last.isWaitingUser()
                    || WorkflowInteractionCodes.WAITING.equals(last.code())
                    || "RUNTIME_GRAPH_CANCELLED".equals(last.code())) {
                return last;
            }
            if (attempt < maxAttempts && !retryPolicy.allowsRetry(node, nodeType, last)) {
                break;
            }
        }
        return applyErrorPolicy(node, nodeType, last, graph, nodesById, context);
    }

    /**
     * Bounded exponential backoff with +/-20% jitter: {@code base * 2^(retryNumber - 1)} clamped to
     * {@link #MAX_RETRY_BACKOFF_MS}. Returns {@code 0} when {@code baseBackoffMs <= 0}.
     */
    static long computeRetryBackoffMs(long baseBackoffMs, int retryNumber, double randomUnit) {
        if (baseBackoffMs <= 0L) {
            return 0L;
        }
        int shift = Math.max(0, Math.min(10, retryNumber - 1));
        long exp;
        try {
            exp = Math.multiplyExact(baseBackoffMs, 1L << shift);
        } catch (ArithmeticException overflow) {
            exp = MAX_RETRY_BACKOFF_MS;
        }
        long capped = Math.min(MAX_RETRY_BACKOFF_MS, exp);
        double clampedUnit = Math.max(0.0D, Math.min(1.0D, randomUnit));
        double jitterFactor = 0.8D + (0.4D * clampedUnit);
        long jittered = Math.round(capped * jitterFactor);
        return Math.max(1L, Math.min(MAX_RETRY_BACKOFF_MS, jittered));
    }

    static Long nodeTimeoutMs(GraphSpec.Node node) {
        GraphSpec.ErrorPolicy policy = node == null ? null : node.getErrorPolicy();
        Long timeout = policy == null ? null : policy.getTimeoutMs();
        if (timeout == null || timeout <= 0) {
            return null;
        }
        return Math.max(MIN_NODE_TIMEOUT_MS, Math.min(MAX_NODE_TIMEOUT_MS, timeout));
    }

    private static boolean sleepRetryBackoff(long delayMs, RuntimeGraphSpecExecutionCancellation cancel) {
        if (delayMs <= 0L) {
            return !cancel.isCancelled();
        }
        Thread current = Thread.currentThread();
        try (AutoCloseable ignored = cancel.onCancel(current::interrupt)) {
            if (cancel.isCancelled()) {
                return false;
            }
            Thread.sleep(delayMs);
            return !cancel.isCancelled();
        } catch (InterruptedException ex) {
            if (cancel.isCancelled()) {
                Thread.interrupted();
                return false;
            }
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception ex) {
            return !cancel.isCancelled();
        }
    }

    private RuntimeGraphSpecExecutionResult executeNodeWithTimeout(GraphSpec.Node node,
                                                                   Map<String, Object> context,
                                                                   GraphSpec graph,
                                                                   RuntimeGraphSpecExecutionEventSink eventSink,
                                                                   RuntimeGraphSpecExecutionCancellation cancel) {
        String nodeType = AgentGraphNodeType.normalize(node.getType());
        Long timeoutMs = nodeTimeoutMs(node);
        if (timeoutMs == null || TIMEOUT_EXCLUDED_TYPES.contains(nodeType)) {
            return attemptInvoker.execute(node, context, graph, eventSink, cancel);
        }
        // The attempt works on its own copy; an abandoned (timed-out) worker can never touch live variables.
        Map<String, Object> attemptContext = RuntimeContextCopies.copy(context);
        RuntimeConcurrentNodeRunner.GuardedEventSink guarded =
                new RuntimeConcurrentNodeRunner.GuardedEventSink(eventSink, Map.of(), new Object());
        RuntimeGraphSpecExecutionResult result = concurrentRunner.runWithTimeout(
                () -> attemptInvoker.execute(node, attemptContext, graph, guarded, cancel),
                timeoutMs,
                () -> null);
        guarded.close();
        if (result == null) {
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("nodeId", node.getId());
            metadata.put("nodeType", nodeType);
            metadata.put("timeoutMs", timeoutMs);
            metadata.put("retryableFailure", false);
            metadata.put("failureCategory", "TIMEOUT");
            if (TIMEOUT_UNKNOWN_OUTCOME_TYPES.contains(nodeType)
                    || RuntimeNodeTimeoutSafety.containerMayWrite(node, graph)) {
                // The call may still complete remotely; treat it like an unknown write and stop here.
                metadata.put("nonRecoverableWrite", true);
                metadata.put("dispatchStage", "UNKNOWN");
            }
            return new RuntimeGraphSpecExecutionResult(false, "RUNTIME_GRAPH_NODE_TIMEOUT",
                    "Node did not finish within " + timeoutMs + " ms", node.getId(), nodeType, List.of(), metadata);
        }
        context.clear();
        context.putAll(attemptContext);
        return result;
    }

    private RuntimeGraphSpecExecutionResult resolveBusinessIndexReferences(
            RuntimeGraphSpecExecutionResult result,
            Map<String, Object> context) {
        if (businessIndexResolutionPort == null || result == null || !result.success()) {
            return result;
        }
        Object structured = result.metadata() == null
                ? null : result.metadata().get("structuredOutput");
        if (structured == null && StringUtils.hasText(result.answer())) {
            String answer = result.answer().trim();
            if (answer.startsWith("{") || answer.startsWith("[")) {
                try {
                    structured = objectMapper.readValue(answer, Object.class);
                } catch (Exception ignored) {
                    return result;
                }
            }
        }
        if (structured == null) {
            return result;
        }
        HydrationBatch batch = businessIndexResolutionPort.hydrate(
                structured, RuntimeTrustedExecutionContexts.identity(context), context);
        if (!batch.detected()) {
            return result;
        }

        Map<String, Object> metadata = result.metadata() == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(result.metadata());
        Object safeOutput = batch.output();
        String safeAnswer;
        try {
            safeAnswer = objectMapper.writeValueAsString(safeOutput);
        } catch (Exception serializationFailure) {
            safeOutput = Map.of(
                    "authoritative", false,
                    "hydrationRequired", true,
                    "hydrationStatus", "SAFE_SERIALIZATION_FAILED");
            try {
                safeAnswer = objectMapper.writeValueAsString(safeOutput);
            } catch (Exception impossible) {
                safeAnswer = "{\"authoritative\":false,\"hydrationRequired\":true,"
                        + "\"hydrationStatus\":\"SAFE_SERIALIZATION_FAILED\"}";
            }
        }
        metadata.put("structuredOutput", safeOutput);
        metadata.put("businessIndexResolution", Map.of(
                "referenceCount", batch.referenceCount(),
                "resolvedCount", batch.resolvedCount(),
                "blockedCount", batch.blockedCount(),
                "versionChangedCount", batch.versionChangedCount()));
        return new RuntimeGraphSpecExecutionResult(
                result.success(), result.code(), safeAnswer, result.nodeId(), result.nodeType(),
                result.steps(), metadata, result.resumeCheckpoint());
    }

    private RuntimeGraphSpecExecutionResult applyErrorPolicy(GraphSpec.Node node,
                                                             String nodeType,
                                                             RuntimeGraphSpecExecutionResult failed,
                                                             GraphSpec graph,
                                                             Map<String, GraphSpec.Node> nodesById,
                                                             Map<String, Object> context) {
        GraphSpec.ErrorPolicy policy = node.getErrorPolicy();
        String strategy = policy == null
                ? "TERMINATE"
                : firstText(text(policy.getStrategy()), "TERMINATE").toUpperCase(Locale.ROOT);
        RuntimeGraphSpecExecutionResult base = failed == null
                ? failure("RUNTIME_GRAPH_NODE_FAILED", "Node execution failed", node.getId(), nodeType)
                : failed;
        if (base.metadata() != null && Boolean.TRUE.equals(base.metadata().get("nonRecoverableWrite"))) {
            Map<String, Object> metadata = new LinkedHashMap<>(base.metadata());
            metadata.put("errorPolicyDecision", "TERMINATE_WRITE");
            return base.withMetadata(metadata);
        }
        if ("TERMINATE".equals(strategy)) {
            RuntimeGraphSpecExecutionResult routed = routeFailureAlongEdge(node, nodeType, base, graph, context);
            if (routed != null) {
                return routed;
            }
        }
        if ("CONTINUE".equals(strategy)) {
            Object defaultOutput = policy == null ? null : policy.getDefaultOutput();
            String answer = defaultOutput == null ? "" : String.valueOf(defaultOutput);
            Map<String, Object> metadata = new LinkedHashMap<>(base.metadata() == null ? Map.of() : base.metadata());
            metadata.put("errorPolicyDecision", "CONTINUE");
            metadata.put("structuredOutput", defaultOutput == null ? Map.of() : defaultOutput);
            metadata.put("recoveredFromCode", base.code());
            return new RuntimeGraphSpecExecutionResult(
                    true,
                    "RUNTIME_GRAPH_ERROR_CONTINUED",
                    answer,
                    node.getId(),
                    nodeType,
                    base.steps(),
                    metadata,
                    base.resumeCheckpoint());
        }
        if ("FALLBACK".equals(strategy)) {
            String fallbackNodeId = policy == null ? null : text(policy.getFallbackNodeId());
            if (!StringUtils.hasText(fallbackNodeId) || !nodesById.containsKey(fallbackNodeId)) {
                return withPolicyDecision(base, "FALLBACK_INVALID",
                        "RUNTIME_GRAPH_FALLBACK_INVALID",
                        "ErrorPolicy FALLBACK target is missing or invalid");
            }
            if (fallbackNodeId.equals(node.getId())) {
                return withPolicyDecision(base, "FALLBACK_SELF",
                        "RUNTIME_GRAPH_FALLBACK_SELF",
                        "ErrorPolicy FALLBACK must not point to the same node");
            }
            @SuppressWarnings("unchecked")
            List<String> trail = context.get("__fallbackTrail") instanceof List<?> list
                    ? new ArrayList<>((List<String>) list)
                    : new ArrayList<>();
            String hop = node.getId() + "->" + fallbackNodeId;
            if (trail.contains(hop) || trail.size() >= 8) {
                return withPolicyDecision(base, "FALLBACK_CYCLE",
                        "RUNTIME_GRAPH_FALLBACK_CYCLE",
                        "ErrorPolicy FALLBACK cycle detected");
            }
            trail.add(hop);
            context.put("__fallbackTrail", trail);
            Map<String, Object> metadata = new LinkedHashMap<>(base.metadata() == null ? Map.of() : base.metadata());
            metadata.put("errorPolicyDecision", "FALLBACK");
            metadata.put("forceNextNodeId", fallbackNodeId);
            metadata.put("fallbackNodeId", fallbackNodeId);
            metadata.put("recoveredFromCode", base.code());
            metadata.put("structuredOutput", policy.getDefaultOutput() == null
                    ? Map.of("fallback", true, "fromNodeId", node.getId())
                    : policy.getDefaultOutput());
            String answer = policy.getDefaultOutput() == null
                    ? firstText(base.answer(), "fallback:" + fallbackNodeId)
                    : String.valueOf(policy.getDefaultOutput());
            return new RuntimeGraphSpecExecutionResult(
                    true,
                    "RUNTIME_GRAPH_ERROR_FALLBACK",
                    answer,
                    node.getId(),
                    nodeType,
                    base.steps(),
                    metadata,
                    base.resumeCheckpoint());
        }
        return withPolicyDecision(base, "TERMINATE", base.code(), base.answer());
    }

    /**
     * A failed node follows an explicit outgoing "error" edge instead of ending the run. A missing required
     * parameter counts as "nothing found" and prefers an "empty" edge. The failure stays visible through
     * {@code recoveredFromCode} and the {@code lastError} variable so a downstream ANSWER can explain it.
     */
    private RuntimeGraphSpecExecutionResult routeFailureAlongEdge(GraphSpec.Node node,
                                                                  String nodeType,
                                                                  RuntimeGraphSpecExecutionResult base,
                                                                  GraphSpec graph,
                                                                  Map<String, Object> context) {
        if (graph == null || graph.getEdges() == null) {
            return null;
        }
        String target = null;
        String decision = null;
        if ("RUNTIME_GRAPH_PARAMETER_REQUIRED".equals(base.code())) {
            target = conditionEdgeTarget(graph, node.getId(), EdgeConditions.EMPTY);
            decision = "EMPTY_EDGE";
        }
        if (!StringUtils.hasText(target)) {
            target = conditionEdgeTarget(graph, node.getId(), EdgeConditions.ERROR);
            decision = "ERROR_EDGE";
        }
        if (!StringUtils.hasText(target)) {
            return null;
        }
        Map<String, Object> lastError = new LinkedHashMap<>();
        lastError.put("nodeId", node.getId());
        lastError.put("nodeName", firstText(node.getName(), node.getId()));
        lastError.put("code", firstText(base.code(), "RUNTIME_GRAPH_NODE_FAILED"));
        // Only the fixed Chinese reason is exposed; raw upstream messages stay in the trace.
        lastError.put("message", firstText(
                RuntimeNodeFailureReasons.safeReason(base.code(), base.answer()), "节点执行失败"));
        context.put("lastError", lastError);
        Map<String, Object> metadata = new LinkedHashMap<>(base.metadata() == null ? Map.of() : base.metadata());
        metadata.put("errorPolicyDecision", decision);
        metadata.put("forceNextNodeId", target);
        metadata.put("recoveredFromCode", base.code());
        metadata.put("structuredOutput", Map.copyOf(lastError));
        // A failed node carries no step of its own; record one so traces and trials show the routed node.
        List<Map<String, Object>> steps = base.steps() == null || base.steps().isEmpty()
                ? new ArrayList<>(List.of(step("execute-node", node.getId())))
                : new ArrayList<>(base.steps());
        Map<String, Object> routedStep = new LinkedHashMap<>(steps.get(steps.size() - 1));
        routedStep.put("route", "EMPTY_EDGE".equals(decision) ? "empty" : "error");
        steps.set(steps.size() - 1, routedStep);
        return new RuntimeGraphSpecExecutionResult(
                true,
                "EMPTY_EDGE".equals(decision) ? "RUNTIME_GRAPH_EMPTY_ROUTED" : "RUNTIME_GRAPH_ERROR_ROUTED",
                firstText(base.answer(), ""),
                node.getId(),
                nodeType,
                steps,
                metadata,
                base.resumeCheckpoint());
    }

    private String conditionEdgeTarget(GraphSpec graph, String nodeId, Set<String> conditions) {
        return graph.getEdges().stream()
                .filter(edge -> edge != null && nodeId.equals(text(edge.getFrom())))
                .filter(edge -> EdgeConditions.matches(edge.getCondition(), conditions))
                .sorted(Comparator.comparing(edge -> edge.getPriority() == null ? Integer.MAX_VALUE : edge.getPriority()))
                .map(GraphSpec.Edge::getTo)
                .filter(StringUtils::hasText)
                .findFirst()
                .orElse(null);
    }

    private RuntimeGraphSpecExecutionResult withPolicyDecision(RuntimeGraphSpecExecutionResult base,
                                                               String decision,
                                                               String code,
                                                               String answer) {
        Map<String, Object> metadata = new LinkedHashMap<>(base.metadata() == null ? Map.of() : base.metadata());
        metadata.put("errorPolicyDecision", decision);
        return new RuntimeGraphSpecExecutionResult(
                base.success(),
                code,
                answer,
                base.nodeId(),
                base.nodeType(),
                base.steps(),
                metadata,
                base.resumeCheckpoint());
    }

    private RuntimeGraphSpecExecutionResult withAttemptMetadata(RuntimeGraphSpecExecutionResult result,
                                                                int attempt,
                                                                int maxAttempts,
                                                                String reason) {
        Map<String, Object> metadata = new LinkedHashMap<>(result.metadata() == null ? Map.of() : result.metadata());
        metadata.put("attempt", attempt);
        metadata.put("attemptCount", attempt);
        metadata.put("maxAttempts", maxAttempts);
        metadata.put("attemptReason", reason);
        return result.withMetadata(metadata);
    }

    private static RuntimeGraphSpecExecutionResult cancelled(String nodeId, String nodeType) {
        return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", nodeId, nodeType);
    }

    private static RuntimeGraphSpecExecutionResult failure(String code, String answer, String nodeId, String nodeType) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (StringUtils.hasText(nodeId)) {
            metadata.put("nodeId", nodeId);
        }
        if (StringUtils.hasText(nodeType)) {
            metadata.put("nodeType", nodeType);
        }
        return new RuntimeGraphSpecExecutionResult(false, code, answer, nodeId, nodeType, List.of(), metadata);
    }

    private static Map<String, Object> step(String name, String detail) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("name", name);
        step.put("detail", detail);
        return step;
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return StringUtils.hasText(text) ? text.trim() : null;
    }

    private static String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }
}
