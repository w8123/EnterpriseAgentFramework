package com.enterprise.ai.runtime.execution.market;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Immutable draft/version references. Request presets and sharing rules are resolved from the connection. */
public record MarketBinding(long connectionId, long connectionRevision, long operationId, String sourceRevision) {
    public MarketBinding {
        if (connectionId <= 0 || connectionRevision <= 0 || operationId <= 0
                || sourceRevision == null || !sourceRevision.matches("[a-f0-9]{64}")) {
            throw new IllegalArgumentException("市场操作绑定缺少可信修订");
        }
    }

    public String toolName() { return "market_" + connectionId; }

    public static List<MarketBinding> tools(ObjectMapper json, String config) {
        if (!StringUtils.hasText(config)) return List.of();
        try {
            JsonNode tools = json.readTree(config).get("marketTools");
            if (tools == null) return List.of();
            if (!tools.isArray() || tools.size() > 16) throw new IllegalArgumentException("市场操作最多选择 16 项");
            List<MarketBinding> result = new ArrayList<>();
            Set<Long> ids = new HashSet<>();
            for (JsonNode item : tools) {
                MarketBinding binding = parse(item);
                if (!ids.add(binding.connectionId())) throw new IllegalArgumentException("不可重复绑定同一市场连接");
                result.add(binding);
            }
            return List.copyOf(result);
        } catch (java.io.IOException ex) {
            throw new IllegalArgumentException("无法读取智能体的市场绑定");
        }
    }

    private static MarketBinding parse(JsonNode item) {
        if (item == null || !item.isObject() || item.size() != 4 || !item.path("sourceRevision").isTextual()) {
            throw new IllegalArgumentException("市场操作绑定只接受连接、操作及修订");
        }
        return new MarketBinding(id(item, "connectionId"), id(item, "connectionRevision"),
                id(item, "operationId"), item.get("sourceRevision").textValue());
    }

    private static long id(JsonNode item, String field) {
        JsonNode value = item.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToLong()) throw new IllegalArgumentException("市场操作绑定 ID 无效");
        return value.longValue();
    }

    public static boolean present(Map<String, Object> config) {
        return config != null && (config.containsKey("marketBinding")
                || config.get("httpConfig") instanceof Map<?, ?> nested && nested.containsKey("marketBinding"));
    }

    public static MarketBinding workflow(ObjectMapper json, Map<String, Object> config) {
        if (!(config.get("httpConfig") instanceof Map<?, ?> nested) || !nested.containsKey("marketBinding")
                || nested.containsKey("pathParams") && !(nested.get("pathParams") instanceof Map<?, ?>)
                || nested.containsKey("queryParams") && !(nested.get("queryParams") instanceof Map<?, ?>)
                || !Set.of("marketBinding", "pathParams", "queryParams").containsAll(nested.keySet())
                || config.keySet().stream().anyMatch(Set.of("marketBinding", "url", "method", "headers", "body",
                        "credentialRef", "pathParams", "queryParams", "marketRef")::contains)) {
            throw new IllegalArgumentException("市场操作节点仅允许选择已授权的连接并填写路径和查询参数");
        }
        return parse(json.valueToTree(nested.get("marketBinding")));
    }
}
