package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Governed "Skeleton-Locked + Parameter Hot-Tuning" support for SDK-defined Workflows.
 *
 * <p>Allows platform operators to tune non-structural, non-privilege parameters (e.g. LLM prompts,
 * temperature, retrieval topK, template text, approval prompts) without modifying or redeploying
 * Java code, while strictly forbidding changes to graph topology, node types, capability refs,
 * HTTP targets, code bodies, or governed model/knowledge resource bindings.</p>
 */
public final class RuntimeSdkWorkflowHotTuneSupport {

    public static final String EXTRA_KEY = "sdkParamOverrides";
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };

    private static final Map<String, Set<String>> ALLOWED_FIELDS_BY_TYPE = Map.of(
            "LLM", Set.of("systemPrompt", "userPrompt", "temperature", "topP", "maxTokens", "outputFormat"),
            "KNOWLEDGE_RETRIEVAL", Set.of("topK", "scoreThreshold", "query"),
            "TEMPLATE", Set.of("template"),
            "ANSWER", Set.of("template"),
            "INTENT_CLASSIFIER", Set.of("instruction", "categories"),
            "HUMAN_APPROVAL", Set.of("title", "prompt")
    );

    private RuntimeSdkWorkflowHotTuneSupport() {
    }

    public static Map<String, Set<String>> allowedFieldsByType() {
        return ALLOWED_FIELDS_BY_TYPE;
    }

    /**
     * Validates every override against the SDK workflow skeleton and returns a canonical merged GraphSpec JSON.
     */
    public static String validateAndApply(String baseGraphSpecJson,
                                          Map<String, Map<String, Object>> overrides,
                                          ObjectMapper objectMapper) {
        if (!StringUtils.hasText(baseGraphSpecJson)) {
            throw new IllegalArgumentException("Base GraphSpec JSON is required");
        }
        GraphSpec spec;
        try {
            spec = objectMapper.readValue(baseGraphSpecJson, GraphSpec.class);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid base GraphSpec JSON", ex);
        }
        if (overrides == null || overrides.isEmpty()) {
            return baseGraphSpecJson;
        }
        Map<String, GraphSpec.Node> nodesById = indexNodes(spec);
        for (Map.Entry<String, Map<String, Object>> entry : overrides.entrySet()) {
            String nodeId = entry.getKey() == null ? "" : entry.getKey().trim();
            GraphSpec.Node node = nodesById.get(nodeId);
            if (node == null) {
                throw new RuntimeWorkflowEditingException("SDK_HOT_TUNE_NODE_NOT_FOUND",
                        "SDK Workflow 骨架中不存在节点: " + nodeId);
            }
            String nodeType = AgentGraphNodeType.normalize(node.getType());
            Set<String> allowedKeys = ALLOWED_FIELDS_BY_TYPE.get(nodeType);
            if (allowedKeys == null) {
                throw new RuntimeWorkflowEditingException("SDK_HOT_TUNE_NODE_FORBIDDEN",
                        "节点类型 " + nodeType + " 仅允许由代码维护，不支持平台热调参数");
            }
            Map<String, Object> patch = entry.getValue();
            if (patch == null || patch.isEmpty()) continue;
            Map<String, Object> config = node.getConfig() == null
                    ? new LinkedHashMap<>() : new LinkedHashMap<>(node.getConfig());
            for (Map.Entry<String, Object> field : patch.entrySet()) {
                String key = field.getKey() == null ? "" : field.getKey().trim();
                if (!allowedKeys.contains(key)) {
                    throw new RuntimeWorkflowEditingException("SDK_HOT_TUNE_FIELD_FORBIDDEN",
                            "节点 " + nodeId + " (" + nodeType + ") 不允许热调受保护字段: " + key);
                }
                if (field.getValue() == null) {
                    config.remove(key);
                } else {
                    config.put(key, field.getValue());
                }
            }
            node.setConfig(config);
        }
        try {
            return objectMapper.writeValueAsString(spec);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Failed to serialize hot-tuned GraphSpec", ex);
        }
    }

    /**
     * Re-applies previously saved safe overrides onto a freshly SDK-synced GraphSpec, dropping
     * entries whose node was removed or changed type in the new code revision.
     */
    public static ReapplyResult reapplySurvivingOverrides(String syncedGraphSpecJson,
                                                          Map<String, Map<String, Object>> existingOverrides,
                                                          ObjectMapper objectMapper) {
        if (existingOverrides == null || existingOverrides.isEmpty() || !StringUtils.hasText(syncedGraphSpecJson)) {
            return new ReapplyResult(syncedGraphSpecJson, Map.of());
        }
        GraphSpec spec;
        try {
            spec = objectMapper.readValue(syncedGraphSpecJson, GraphSpec.class);
        } catch (Exception ignored) {
            return new ReapplyResult(syncedGraphSpecJson, Map.of());
        }
        Map<String, GraphSpec.Node> nodesById = indexNodes(spec);
        Map<String, Map<String, Object>> surviving = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry : existingOverrides.entrySet()) {
            GraphSpec.Node node = nodesById.get(entry.getKey());
            if (node == null || entry.getValue() == null) continue;
            String nodeType = AgentGraphNodeType.normalize(node.getType());
            Set<String> allowed = ALLOWED_FIELDS_BY_TYPE.get(nodeType);
            if (allowed == null) continue;
            Map<String, Object> safePatch = new LinkedHashMap<>();
            for (Map.Entry<String, Object> kv : entry.getValue().entrySet()) {
                if (allowed.contains(kv.getKey()) && kv.getValue() != null) {
                    safePatch.put(kv.getKey(), kv.getValue());
                }
            }
            if (!safePatch.isEmpty()) {
                surviving.put(entry.getKey(), safePatch);
            }
        }
        if (surviving.isEmpty()) {
            return new ReapplyResult(syncedGraphSpecJson, Map.of());
        }
        String merged = validateAndApply(syncedGraphSpecJson, surviving, objectMapper);
        return new ReapplyResult(merged, surviving);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Map<String, Object>> extractOverrides(Map<String, Object> extra) {
        if (extra == null || !(extra.get(EXTRA_KEY) instanceof Map<?, ?> raw)) {
            return Map.of();
        }
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        raw.forEach((nodeId, val) -> {
            if (nodeId != null && val instanceof Map<?, ?> fields) {
                Map<String, Object> map = new LinkedHashMap<>();
                fields.forEach((k, v) -> {
                    if (k != null) map.put(String.valueOf(k), v);
                });
                if (!map.isEmpty()) {
                    out.put(String.valueOf(nodeId), map);
                }
            }
        });
        return out;
    }

    public static Map<String, Object> parseExtra(String extraJson, ObjectMapper objectMapper) {
        if (!StringUtils.hasText(extraJson)) return new LinkedHashMap<>();
        try {
            Map<String, Object> map = objectMapper.readValue(extraJson, MAP_TYPE);
            return map == null ? new LinkedHashMap<>() : new LinkedHashMap<>(map);
        } catch (Exception ignored) {
            return new LinkedHashMap<>();
        }
    }

    private static Map<String, GraphSpec.Node> indexNodes(GraphSpec spec) {
        Map<String, GraphSpec.Node> byId = new LinkedHashMap<>();
        if (spec != null && spec.getNodes() != null) {
            for (GraphSpec.Node node : spec.getNodes()) {
                if (node != null && StringUtils.hasText(node.getId())) {
                    byId.put(node.getId().trim(), node);
                }
            }
        }
        return byId;
    }

    public record ReapplyResult(String effectiveGraphSpecJson, Map<String, Map<String, Object>> survivingOverrides) { }
}
