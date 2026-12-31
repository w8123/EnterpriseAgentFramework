package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Shared result shape for ordinary graph nodes. Branch and recovery policies stay with their handlers. */
final class RuntimeNodeResults {
    private RuntimeNodeResults() {
    }

    static RuntimeGraphSpecExecutionResult success(GraphSpec.Node node, String nodeType, String answer,
                                                    Map<String, Object> metadata) {
        return success(node, nodeType, answer, metadata, "execute-node");
    }

    static RuntimeGraphSpecExecutionResult success(GraphSpec.Node node, String nodeType, String answer,
                                                    Map<String, Object> metadata, String stepName) {
        return new RuntimeGraphSpecExecutionResult(
                true, "RUNTIME_GRAPH_EXECUTED", answer, node.getId(), nodeType,
                List.of(step(stepName, node.getId())), metadata);
    }

    static RuntimeGraphSpecExecutionResult cancelled(String nodeId, String nodeType) {
        return failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled", nodeId, nodeType);
    }

    static RuntimeGraphSpecExecutionResult failure(String code, String answer, String nodeId, String nodeType) {
        return failure(code, answer, nodeId, nodeType, false);
    }

    static RuntimeGraphSpecExecutionResult failure(String code, String answer, String nodeId, String nodeType,
                                                    boolean retryableFailure) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (StringUtils.hasText(nodeId)) metadata.put("nodeId", nodeId);
        if (StringUtils.hasText(nodeType)) metadata.put("nodeType", nodeType);
        if (retryableFailure) metadata.put("retryableFailure", true);
        return new RuntimeGraphSpecExecutionResult(false, code, answer, nodeId, nodeType, List.of(), metadata);
    }

    static RuntimeGraphSpecExecutionResult evalSideEffectBlocked(GraphSpec.Node node,
                                                                  String nodeType,
                                                                  String message,
                                                                  RuntimeEvalExecutionContext evaluation) {
        Map<String, Object> metadata = nodeMetadata(node, nodeType);
        metadata.put("evalMode", evaluation.mode().name());
        putIfPresent(metadata, "experimentId", evaluation.experimentId());
        putIfPresent(metadata, "itemId", evaluation.itemId());
        return new RuntimeGraphSpecExecutionResult(
                false, "EVAL_SIDE_EFFECT_BLOCKED", message, node.getId(), nodeType,
                List.of(step("eval-side-effect-blocked", node.getId())), metadata);
    }

    static Map<String, Object> nodeMetadata(GraphSpec.Node node, String nodeType) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("nodeId", node.getId());
        metadata.put("nodeType", nodeType);
        return metadata;
    }

    static Map<String, Object> step(String name, String detail) {
        Map<String, Object> step = new LinkedHashMap<>();
        step.put("name", name);
        step.put("detail", detail);
        return step;
    }

    static void putIfPresent(Map<String, Object> target, String key, Object value) {
        if (value != null) target.put(key, value);
    }
}
