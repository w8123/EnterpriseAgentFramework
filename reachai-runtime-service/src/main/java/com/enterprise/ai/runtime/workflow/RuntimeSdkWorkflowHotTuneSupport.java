package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
    public static final String BASE_GRAPH_KEY = "sdkBaseGraphSpecJson";
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };

    private static final Map<String, Set<String>> ALLOWED_FIELDS_BY_TYPE = Map.of(
            "LLM", Set.of("systemPrompt", "userPrompt", "temperature", "topP", "maxTokens", "outputFormat"),
            "KNOWLEDGE_RETRIEVAL", Set.of("topK", "similarityThreshold", "scoreThreshold", "query"),
            "TEMPLATE", Set.of("template"),
            "ANSWER", Set.of("template"),
            "INTENT_CLASSIFIER", Set.of("instruction", "categories"),
            "HUMAN_APPROVAL", Set.of("title", "prompt")
    );

    private static final Map<String, String> NESTED_CONFIG_KEY_BY_TYPE = Map.of(
            "LLM", "llmConfig",
            "KNOWLEDGE_RETRIEVAL", "knowledgeConfig",
            "ANSWER", "answerConfig",
            "INTENT_CLASSIFIER", "classifierConfig"
    );

    private RuntimeSdkWorkflowHotTuneSupport() {
    }

    public static Map<String, Set<String>> allowedFieldsByType() {
        return ALLOWED_FIELDS_BY_TYPE;
    }

    /**
     * Normalizes an override map by trimming keys, normalizing alias fields (e.g. scoreThreshold -> similarityThreshold),
     * and dropping empty node patches or explicit null field removals.
     */
    public static Map<String, Map<String, Object>> normalizeOverrides(Map<String, Map<String, Object>> overrides) {
        if (overrides == null || overrides.isEmpty()) {
            return Map.of();
        }
        Map<String, Map<String, Object>> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, Object>> entry : overrides.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) continue;
            String nodeId = entry.getKey().trim();
            if (nodeId.isEmpty()) continue;
            Map<String, Object> fields = new LinkedHashMap<>();
            for (Map.Entry<String, Object> field : entry.getValue().entrySet()) {
                if (field.getKey() == null || field.getValue() == null) continue;
                String key = field.getKey().trim();
                if (key.isEmpty()) continue;
                if ("scoreThreshold".equals(key)) {
                    fields.put("similarityThreshold", field.getValue());
                } else {
                    fields.put(key, field.getValue());
                }
            }
            if (!fields.isEmpty()) {
                normalized.put(nodeId, fields);
            }
        }
        return normalized;
    }

    /**
     * Validates every override against the SDK workflow skeleton and returns a canonical merged GraphSpec JSON.
     */
    @SuppressWarnings("unchecked")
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
            String nestedKey = NESTED_CONFIG_KEY_BY_TYPE.get(nodeType);
            Map<String, Object> nested = nestedKey != null && config.get(nestedKey) instanceof Map<?, ?> rawNested
                    ? new LinkedHashMap<>((Map<String, Object>) rawNested) : null;
            for (Map.Entry<String, Object> field : patch.entrySet()) {
                String rawKey = field.getKey() == null ? "" : field.getKey().trim();
                if (!allowedKeys.contains(rawKey)) {
                    throw new RuntimeWorkflowEditingException("SDK_HOT_TUNE_FIELD_FORBIDDEN",
                            "节点 " + nodeId + " (" + nodeType + ") 不允许热调受保护字段: " + rawKey);
                }
                String canonicalKey = "KNOWLEDGE_RETRIEVAL".equals(nodeType) && "scoreThreshold".equals(rawKey)
                        ? "similarityThreshold" : rawKey;
                Object value = field.getValue();
                if (value == null) {
                    config.remove(canonicalKey);
                    if ("similarityThreshold".equals(canonicalKey)) {
                        config.remove("scoreThreshold");
                    }
                    if (nested != null) {
                        nested.remove(canonicalKey);
                    }
                } else {
                    Object validated = validateFieldValue(spec, nodeId, nodeType, canonicalKey, value);
                    config.put(canonicalKey, validated);
                    if (nested != null && (nested.containsKey(canonicalKey) || "KNOWLEDGE_RETRIEVAL".equals(nodeType))) {
                        nested.put(canonicalKey, validated);
                    }
                }
            }
            if (nested != null && nestedKey != null) {
                config.put(nestedKey, nested);
            }
            node.setConfig(config);
        }
        try {
            return objectMapper.writeValueAsString(spec);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Failed to serialize hot-tuned GraphSpec", ex);
        }
    }

    private static Object validateFieldValue(GraphSpec spec,
                                             String nodeId,
                                             String nodeType,
                                             String key,
                                             Object value) {
        return switch (key) {
            case "temperature" -> {
                double n = requireNumber(nodeId, key, value);
                if (n < 0.0 || n > 2.0) {
                    throw invalidValue(nodeId, key, "必须在 0 到 2 之间");
                }
                yield n;
            }
            case "topP" -> {
                double n = requireNumber(nodeId, key, value);
                if (n <= 0.0 || n > 1.0) {
                    throw invalidValue(nodeId, key, "必须在 (0, 1] 之间");
                }
                yield n;
            }
            case "maxTokens" -> {
                int n = requireInteger(nodeId, key, value);
                if (n < 1 || n > 131072) {
                    throw invalidValue(nodeId, key, "必须为 1 到 131072 之间的整数");
                }
                yield n;
            }
            case "outputFormat" -> {
                String text = requireString(nodeId, key, value, 32).toLowerCase(Locale.ROOT);
                if (!text.isEmpty() && !Set.of("text", "json").contains(text)) {
                    throw invalidValue(nodeId, key, "仅支持 text 或 json");
                }
                yield text;
            }
            case "topK" -> {
                int n = requireInteger(nodeId, key, value);
                if (n < 1 || n > 50) {
                    throw invalidValue(nodeId, key, "必须为 1 到 50 之间的整数");
                }
                yield n;
            }
            case "similarityThreshold" -> {
                double n = requireNumber(nodeId, key, value);
                if (n < 0.0 || n > 1.0) {
                    throw invalidValue(nodeId, key, "必须在 0 到 1 之间");
                }
                yield n;
            }
            case "title" -> requireString(nodeId, key, value, 256);
            case "query" -> requireString(nodeId, key, value, 4000);
            case "prompt" -> requireString(nodeId, key, value, 8000);
            case "systemPrompt", "userPrompt", "instruction" -> requireString(nodeId, key, value, 32768);
            case "template" -> requireString(nodeId, key, value, 65536);
            case "categories" -> validateClassifierCategories(spec, nodeId, value);
            default -> value;
        };
    }

    private static List<?> validateClassifierCategories(GraphSpec spec, String nodeId, Object value) {
        if (!(value instanceof List<?> list) || list.isEmpty() || list.size() > 32) {
            throw invalidValue(nodeId, "categories", "必须包含 1 到 32 个分类项");
        }
        Set<String> providedIds = new LinkedHashSet<>();
        for (Object item : list) {
            if (item instanceof String text && StringUtils.hasText(text)) {
                providedIds.add(text.trim());
            } else if (item instanceof Map<?, ?> map) {
                Object id = map.get("id") != null ? map.get("id") : map.get("name");
                if (id == null || !StringUtils.hasText(String.valueOf(id))) {
                    throw invalidValue(nodeId, "categories", "每个分类项必须包含非空 id 或 name");
                }
                providedIds.add(String.valueOf(id).trim());
            } else {
                throw invalidValue(nodeId, "categories", "分类项格式无效");
            }
        }
        if (spec.getEdges() != null) {
            for (GraphSpec.Edge edge : spec.getEdges()) {
                if (edge == null || !nodeId.equals(edge.getFrom()) || edge.getCondition() == null) continue;
                String cond = edge.getCondition().trim();
                if (cond.startsWith("route:")) {
                    String routeId = cond.substring("route:".length()).trim();
                    if (!routeId.isEmpty() && !"fallback".equalsIgnoreCase(routeId)
                            && !"default".equalsIgnoreCase(routeId) && !providedIds.contains(routeId)) {
                        throw invalidValue(nodeId, "categories",
                                "不能删除已被骨架连线引用的分类路由: " + routeId);
                    }
                }
            }
        }
        return list;
    }

    private static double requireNumber(String nodeId, String key, Object value) {
        double parsed;
        if (value instanceof Number n) {
            parsed = n.doubleValue();
        } else if (value instanceof String s && StringUtils.hasText(s)) {
            try {
                parsed = Double.parseDouble(s.trim());
            } catch (NumberFormatException ex) {
                throw invalidValue(nodeId, key, "必须为合法数值");
            }
        } else {
            throw invalidValue(nodeId, key, "必须为合法数值");
        }
        if (Double.isNaN(parsed) || Double.isInfinite(parsed)) {
            throw invalidValue(nodeId, key, "必须为有限数值");
        }
        return parsed;
    }

    private static int requireInteger(String nodeId, String key, Object value) {
        double parsed = requireNumber(nodeId, key, value);
        if (parsed != Math.floor(parsed) || parsed < Integer.MIN_VALUE || parsed > Integer.MAX_VALUE) {
            throw invalidValue(nodeId, key, "必须为整数");
        }
        return (int) parsed;
    }

    private static String requireString(String nodeId, String key, Object value, int maxLen) {
        if (!(value instanceof String text)) {
            throw invalidValue(nodeId, key, "必须为文本");
        }
        if (text.length() > maxLen) {
            throw invalidValue(nodeId, key, "长度不能超过 " + maxLen);
        }
        return text;
    }

    private static RuntimeWorkflowEditingException invalidValue(String nodeId, String key, String detail) {
        return new RuntimeWorkflowEditingException("SDK_HOT_TUNE_VALUE_INVALID",
                "节点 " + nodeId + " 的热调字段 " + key + " 无效：" + detail);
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
