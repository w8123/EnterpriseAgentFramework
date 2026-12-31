package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.runtime.execution.kernel.RuntimeNodeObservability.withSteps;

import static com.enterprise.ai.runtime.execution.kernel.RuntimeNodeResults.cancelled;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeNodeResults.failure;

/**
 * Drives nested subgraphs owned by PARALLEL branches and LOOP bodies with unified error routing,
 * node-event emission, and trace collection.
 */
final class RuntimeSubgraphRunner {

    private static final int MAX_LINEAR_STEPS = 64;

    interface StepDelegate {
        RuntimeGraphSpecExecutionResult executeNodeWithPolicies(GraphSpec.Node node,
                                                                Map<String, Object> context,
                                                                GraphSpec graph,
                                                                RuntimeGraphSpecExecutionEventSink eventSink,
                                                                RuntimeGraphSpecExecutionCancellation cancel,
                                                                Map<String, GraphSpec.Node> nodesById);

        void rememberNodeOutput(Map<String, Object> context,
                                GraphSpec.Node node,
                                RuntimeGraphSpecExecutionResult result);

        String forcedNextNodeId(RuntimeGraphSpecExecutionResult result);

        String resolveNextNodeId(GraphSpec graph, String nodeId, RuntimeGraphSpecExecutionResult result);
    }

    private final StepDelegate delegate;

    RuntimeSubgraphRunner(StepDelegate delegate) {
        this.delegate = delegate;
    }

    /**
     * Drives one PARALLEL branch on its own variables until it reaches the join node. Every branch node emits the
     * normal node events (tagged with the branch) so Debug and RunOps show what ran.
     */
    RuntimeGraphSpecExecutionResult executeParallelBranch(GraphSpec graph,
                                                          Map<String, GraphSpec.Node> nodesById,
                                                          Set<String> branchNodeIds,
                                                          String branchEntry,
                                                          String joinNodeId,
                                                          Map<String, Object> context,
                                                          RuntimeGraphSpecExecutionEventSink eventSink,
                                                          RuntimeGraphSpecExecutionCancellation cancel) {
        List<Map<String, Object>> steps = new ArrayList<>();
        List<Map<String, Object>> traces = new ArrayList<>();
        var effects = new RuntimeNodeEffects();
        String current = branchEntry;
        RuntimeGraphSpecExecutionResult last = null;
        for (int guard = 0; guard < MAX_LINEAR_STEPS; guard++) {
            if (!StringUtils.hasText(current) || current.equals(joinNodeId)) {
                RuntimeGraphSpecExecutionResult done = last == null
                        ? new RuntimeGraphSpecExecutionResult(true, "RUNTIME_GRAPH_EXECUTED", "",
                                null, "PARALLEL", List.of(), new LinkedHashMap<>())
                        : last;
                return effects.finish(withSteps(done, steps, traces));
            }
            if (cancel.isCancelled()) {
                return effects.finish(withSteps(cancelled(current, null), steps, traces));
            }
            if (!branchNodeIds.contains(current)) {
                return effects.finish(withSteps(failure("RUNTIME_GRAPH_PARALLEL_BRANCH_ESCAPE",
                        "PARALLEL branch left its nodes at " + current, current, null), steps, traces));
            }
            GraphSpec.Node branchNode = nodesById.get(current);
            if (branchNode == null) {
                return effects.finish(withSteps(failure("RUNTIME_GRAPH_NEXT_NODE_INVALID",
                        "PARALLEL branch node missing: " + current, current, null), steps, traces));
            }
            String nodeType = AgentGraphNodeType.normalize(branchNode.getType());
            String nodeName = firstText(branchNode.getName(), branchNode.getId());
            long startedAt = System.currentTimeMillis();
            eventSink.onNodeStarted(branchNode.getId(), nodeType, nodeName, safeNodePayload(branchNode, nodeType, null));
            RuntimeGraphSpecExecutionResult nodeResult = delegate.executeNodeWithPolicies(
                    branchNode, context, graph, eventSink, cancel, nodesById);
            effects.record(nodeType, nodeResult);
            long endedAt = System.currentTimeMillis();
            long elapsed = Math.max(0L, endedAt - startedAt);
            appendNodeSteps(steps, branchNode.getId(), nodeResult);
            Map<String, Object> trace = RuntimeNodeObservability.buildInternalNodeTrace(
                    branchNode, nodeType, nodeResult, startedAt, endedAt, elapsed);
            trace.put("parallelBranch", true);
            traces.add(trace);
            if (cancel.isCancelled() || "RUNTIME_GRAPH_CANCELLED".equals(nodeResult.code())) {
                return effects.finish(withSteps(cancelled(branchNode.getId(), nodeType), steps, traces));
            }
            if (!nodeResult.success()) {
                emitFailed(eventSink, branchNode, nodeType, nodeName, elapsed, nodeResult);
                return effects.finish(withSteps(nodeResult, steps, traces));
            }
            delegate.rememberNodeOutput(context, branchNode, nodeResult);
            String forced = delegate.forcedNextNodeId(nodeResult);
            String nextNodeId = StringUtils.hasText(forced)
                    ? forced
                    : delegate.resolveNextNodeId(graph, branchNode.getId(), nodeResult);
            emitCompleted(eventSink, branchNode, nodeType, nodeName, elapsed, nodeResult, nextNodeId);
            last = nodeResult;
            if (!StringUtils.hasText(nextNodeId)) {
                if (!StringUtils.hasText(joinNodeId)) {
                    return effects.finish(withSteps(last, steps, traces));
                }
                return effects.finish(withSteps(failure("RUNTIME_GRAPH_PARALLEL_BRANCH_DEAD_END",
                        "PARALLEL branch ended before reaching the join: " + branchNode.getId(),
                        branchNode.getId(), nodeType), steps, traces));
            }
            current = nextNodeId;
        }
        return effects.finish(withSteps(failure("RUNTIME_GRAPH_STEP_LIMIT_EXCEEDED",
                "PARALLEL branch exceeded step limit: " + MAX_LINEAR_STEPS, current, null), steps, traces));
    }

    /**
     * Drives one LOOP body iteration from {@code bodyEntry} to {@code bodyExit}, respecting error edges and
     * FALLBACK policies inside the body while emitting node events and traces with real latency.
     */
    RuntimeGraphSpecExecutionResult executeLoopBody(GraphSpec graph,
                                                    Map<String, GraphSpec.Node> nodesById,
                                                    Set<String> bodyNodeIds,
                                                    String bodyEntry,
                                                    String bodyExit,
                                                    Map<String, Object> context,
                                                    RuntimeGraphSpecExecutionEventSink eventSink,
                                                    RuntimeGraphSpecExecutionCancellation cancel) {
        List<Map<String, Object>> steps = new ArrayList<>();
        List<Map<String, Object>> traces = new ArrayList<>();
        var effects = new RuntimeNodeEffects();
        String current = bodyEntry;
        for (int guard = 0; guard < MAX_LINEAR_STEPS && StringUtils.hasText(current); guard++) {
            if (cancel.isCancelled()) {
                return effects.finish(withSteps(cancelled(current, "LOOP"), steps, traces));
            }
            if (!bodyNodeIds.contains(current)) {
                return effects.finish(withSteps(failure("RUNTIME_GRAPH_LOOP_BODY_ESCAPE",
                        "LOOP body attempted to leave bodyNodeIds at " + current, current, null), steps, traces));
            }
            GraphSpec.Node bodyNode = nodesById.get(current);
            if (bodyNode == null) {
                return effects.finish(withSteps(failure("RUNTIME_GRAPH_NEXT_NODE_INVALID",
                        "LOOP body node missing: " + current, current, null), steps, traces));
            }
            String nodeType = AgentGraphNodeType.normalize(bodyNode.getType());
            String nodeName = firstText(bodyNode.getName(), bodyNode.getId());
            long startedAt = System.currentTimeMillis();
            eventSink.onNodeStarted(bodyNode.getId(), nodeType, nodeName, safeNodePayload(bodyNode, nodeType, null));
            RuntimeGraphSpecExecutionResult nodeResult = delegate.executeNodeWithPolicies(
                    bodyNode, context, graph, eventSink, cancel, nodesById);
            effects.record(nodeType, nodeResult);
            long endedAt = System.currentTimeMillis();
            long elapsed = Math.max(0L, endedAt - startedAt);
            appendNodeSteps(steps, bodyNode.getId(), nodeResult);
            Map<String, Object> trace = RuntimeNodeObservability.buildInternalNodeTrace(
                    bodyNode, nodeType, nodeResult, startedAt, endedAt, elapsed);
            trace.put("loopBody", true);
            traces.add(trace);
            if (cancel.isCancelled() || "RUNTIME_GRAPH_CANCELLED".equals(nodeResult.code())) {
                return effects.finish(withSteps(cancelled(bodyNode.getId(), nodeType), steps, traces));
            }
            if (!nodeResult.success()) {
                emitFailed(eventSink, bodyNode, nodeType, nodeName, elapsed, nodeResult);
                return effects.finish(withSteps(nodeResult, steps, traces));
            }
            delegate.rememberNodeOutput(context, bodyNode, nodeResult);
            String forced = delegate.forcedNextNodeId(nodeResult);
            if (!StringUtils.hasText(forced) && bodyExit.equals(bodyNode.getId())) {
                emitCompleted(eventSink, bodyNode, nodeType, nodeName, elapsed, nodeResult, null);
                return effects.finish(withSteps(nodeResult, steps, traces));
            }
            String nextNodeId = StringUtils.hasText(forced)
                    ? forced
                    : delegate.resolveNextNodeId(graph, bodyNode.getId(), nodeResult);
            emitCompleted(eventSink, bodyNode, nodeType, nodeName, elapsed, nodeResult, nextNodeId);
            if (!StringUtils.hasText(nextNodeId)) {
                return effects.finish(withSteps(failure("RUNTIME_GRAPH_LOOP_BODY_EXIT",
                        "LOOP body ended before bodyExit: " + bodyExit, bodyNode.getId(), nodeType), steps, traces));
            }
            if (!bodyNodeIds.contains(nextNodeId)) {
                return effects.finish(withSteps(failure("RUNTIME_GRAPH_LOOP_BODY_ESCAPE",
                        "LOOP body edge escapes bodyNodeIds: " + nextNodeId,
                        bodyNode.getId(), nodeType), steps, traces));
            }
            current = nextNodeId;
        }
        return effects.finish(withSteps(failure("RUNTIME_GRAPH_STEP_LIMIT_EXCEEDED",
                "LOOP body exceeded step limit", current, "LOOP"), steps, traces));
    }

    private void appendNodeSteps(List<Map<String, Object>> steps,
                                 String nodeId,
                                 RuntimeGraphSpecExecutionResult nodeResult) {
        if (nodeResult.steps() != null && !nodeResult.steps().isEmpty()) {
            steps.addAll(nodeResult.steps());
        } else if (!nodeResult.success() && !"RUNTIME_GRAPH_CANCELLED".equals(nodeResult.code())) {
            Map<String, Object> failedStep = new LinkedHashMap<>();
            failedStep.put("name", "execute-node");
            failedStep.put("detail", nodeId);
            failedStep.put("status", "ERROR");
            failedStep.put("errorCode", nodeResult.code());
            failedStep.put("errorMessage", nodeResult.answer());
            steps.add(failedStep);
        }
    }

    private void emitFailed(RuntimeGraphSpecExecutionEventSink eventSink,
                            GraphSpec.Node node,
                            String nodeType,
                            String nodeName,
                            long elapsed,
                            RuntimeGraphSpecExecutionResult nodeResult) {
        Map<String, Object> failedPayload = safeNodePayload(node, nodeType, elapsed);
        failedPayload.put("status", "FAILED");
        failedPayload.put("code", nodeResult.code());
        failedPayload.put("summary", safeSummary(nodeResult.answer()));
        RuntimeNodeObservability.putAttemptObservability(failedPayload, nodeResult);
        eventSink.onNodeFailed(node.getId(), nodeType, nodeName, failedPayload);
    }

    private void emitCompleted(RuntimeGraphSpecExecutionEventSink eventSink,
                               GraphSpec.Node node,
                               String nodeType,
                               String nodeName,
                               long elapsed,
                               RuntimeGraphSpecExecutionResult nodeResult,
                               String nextNodeId) {
        Map<String, Object> completedPayload = safeNodePayload(node, nodeType, elapsed);
        completedPayload.put("status", "SUCCESS");
        completedPayload.put("summary", safeSummary(nodeResult.answer()));
        RuntimeNodeObservability.putAttemptObservability(completedPayload, nodeResult);
        if (StringUtils.hasText(nextNodeId)) {
            completedPayload.put("nextNodeId", nextNodeId);
        }
        if (nodeResult.metadata() != null && Boolean.TRUE.equals(nodeResult.metadata().get("pinned"))) {
            completedPayload.put("pinned", true);
        }
        eventSink.onNodeCompleted(node.getId(), nodeType, nodeName, completedPayload);
    }

    private static Map<String, Object> safeNodePayload(GraphSpec.Node node, String nodeType, Long elapsedMs) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("nodeId", node.getId());
        payload.put("nodeType", nodeType);
        payload.put("nodeName", firstText(node.getName(), node.getId()));
        if (elapsedMs != null) {
            payload.put("elapsedMs", elapsedMs);
        }
        return payload;
    }

    private static String safeSummary(String answer) {
        if (!StringUtils.hasText(answer)) return "";
        String trimmed = answer.trim();
        return trimmed.length() <= 240 ? trimmed : trimmed.substring(0, 240);
    }

    private static String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) return value.trim();
        }
        return null;
    }
}
