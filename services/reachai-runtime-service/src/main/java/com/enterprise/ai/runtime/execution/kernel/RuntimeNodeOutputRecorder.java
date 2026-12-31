package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.context.WorkflowOutputAliasWriter;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Records completed node outputs into {@code nodeOutput.*}, {@code lastOutput}, {@code previousOutput},
 * page action state, and configured output aliases.
 */
final class RuntimeNodeOutputRecorder {

    private RuntimeNodeOutputRecorder() {
    }

    static void rememberNodeOutput(Map<String, Object> context,
                                   GraphSpec.Node node,
                                   RuntimeGraphSpecExecutionResult result) {
        String answer = result.answer();
        String nodeType = AgentGraphNodeType.normalize(node.getType());
        Object output = structuredOutput(result, answer);
        WorkflowOutputAliasWriter.writeFlatPath(context, "nodeOutput." + node.getId(), output);
        Map<String, Object> existingNodeOutputs = mapValue(context.get("nodeOutput"));
        Map<String, Object> nodeOutputs = existingNodeOutputs == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(existingNodeOutputs);
        nodeOutputs.put(node.getId(), output);
        context.put("nodeOutput", nodeOutputs);
        if ("PAGE_ACTION".equals(nodeType)) {
            RuntimePageActionResults.rememberPageActionResult(context, result);
        }
        String outputAlias = nodeOutputAlias(node);
        WorkflowOutputAliasWriter.writeAlias(context, outputAlias, output);
        if ("INTENT_CLASSIFIER".equals(nodeType) || "IF_ELSE".equals(nodeType)) {
            return;
        }
        Object previousOutput = context.get("lastOutput");
        WorkflowOutputAliasWriter.writeFlatPath(context, "previousOutput", previousOutput);
        WorkflowOutputAliasWriter.writeFlatPath(context, "lastOutput", output);
    }

    private static String nodeOutputAlias(GraphSpec.Node node) {
        return text(node.configOrEmpty().get("outputAlias"));
    }

    private static Object structuredOutput(RuntimeGraphSpecExecutionResult result, String answer) {
        if (result.metadata() != null && result.metadata().containsKey("structuredOutput")) {
            return result.metadata().get("structuredOutput");
        }
        return firstText(answer, "");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapValue(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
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
