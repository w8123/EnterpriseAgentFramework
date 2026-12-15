package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.context.WorkflowOutputAliasWriter;
import com.enterprise.ai.runtime.execution.context.WorkflowVariableNamespaces;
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
        rememberOutputPath(context, "nodeOutput." + node.getId(), output);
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
        if (StringUtils.hasText(outputAlias)
                && WorkflowVariableNamespaces.isValidAlias(outputAlias)
                && !WorkflowVariableNamespaces.isReservedAlias(outputAlias)) {
            WorkflowOutputAliasWriter.writeAlias(context, outputAlias, output);
        }
        if ("INTENT_CLASSIFIER".equals(nodeType) || "IF_ELSE".equals(nodeType)) {
            return;
        }
        Object previousOutput = context.get("lastOutput");
        rememberOutputPath(context, "previousOutput", previousOutput);
        rememberOutputPath(context, "lastOutput", output);
    }

    private static String nodeOutputAlias(GraphSpec.Node node) {
        Map<String, Object> config = node.getConfig() == null ? Map.of() : node.getConfig();
        return firstText(
                text(config.get("outputAlias")),
                text(mapValue(config.get("userInputConfig")) == null
                        ? null : mapValue(config.get("userInputConfig")).get("outputAlias")),
                text(mapValue(config.get("interactionConfig")) == null
                        ? null : mapValue(config.get("interactionConfig")).get("outputAlias")),
                text(mapValue(config.get("pageActionConfig")) == null
                        ? null : mapValue(config.get("pageActionConfig")).get("outputAlias")),
                text(mapValue(config.get("skillConfig")) == null
                        ? null : mapValue(config.get("skillConfig")).get("outputAlias")));
    }

    private static Object structuredOutput(RuntimeGraphSpecExecutionResult result, String answer) {
        if (result.metadata() != null && result.metadata().containsKey("structuredOutput")) {
            return result.metadata().get("structuredOutput");
        }
        return firstText(answer, "");
    }

    private static void rememberOutputPath(Map<String, Object> context, String path, Object output) {
        context.keySet().removeIf(key -> key.startsWith(path + "."));
        context.put(path, output);
        flattenOutputPath(context, path, output);
    }

    private static void flattenOutputPath(Map<String, Object> context, String path, Object output) {
        if (!(output instanceof Map<?, ?> map)) {
            return;
        }
        map.forEach((key, value) -> {
            String childPath = path + "." + key;
            context.put(childPath, value);
            flattenOutputPath(context, childPath, value);
        });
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
