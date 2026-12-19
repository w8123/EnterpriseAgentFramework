package com.enterprise.ai.common.agent;

import com.enterprise.ai.common.page.AssistantPageContract.Candidate;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

/** Bounded tool descriptions. This is a byte budget for the catalog, not a model context size. */
public record AgentCapabilityLoading(String strategy, int threshold) {
    public static final int MAX_ITEMS = 64;
    public static final int MAX_BYTES = 16 * 1024;
    public static final int DEFAULT_THRESHOLD = 12;

    public AgentCapabilityLoading {
        if (strategy == null || !Set.of("AUTO", "FULL", "SEARCH").contains(strategy)
                || threshold < 1 || threshold > MAX_ITEMS)
            throw new IllegalArgumentException("businessDiscovery 加载策略或全量加载上限无效");
    }

    public static AgentCapabilityLoading read(JsonNode config) {
        JsonNode threshold = config.path("threshold");
        if (!threshold.isMissingNode() && (!threshold.isIntegralNumber() || !threshold.canConvertToInt()))
            throw new IllegalArgumentException("businessDiscovery.threshold 必须为整数");
        return new AgentCapabilityLoading(config.has("strategy") ? config.get("strategy").textValue() : "SEARCH",
                threshold.asInt(DEFAULT_THRESHOLD));
    }

    public int maxItems() { return "FULL".equals(strategy) ? MAX_ITEMS : threshold; }

    public String decide(int count, long bytes) {
        if (count == 0) return "EMPTY";
        if ("SEARCH".equals(strategy)) return "SEARCH";
        if (count > MAX_ITEMS || bytes > MAX_BYTES) return "BUDGET";
        return count > maxItems() ? "THRESHOLD" : "FULL";
    }

    public static Map<String, Object> pageView(Candidate item, boolean navigation, String ref) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("ref", ref);
        view.put("pageKey", item.pin().pageKey());
        view.put("pageName", item.pageName());
        if (!navigation) {
            view.put("title", item.title());
            view.put("actionKey", item.pin().actionKey());
            view.put("effect", item.effect());
            view.put("targetAlias", item.targetAlias());
            view.put("fieldLabels", item.fieldLabels());
            view.put("inputSchema", item.inputSchema());
        }
        return view;
    }

    public static int bytes(ObjectMapper mapper, Map<String, Object> item) {
        try { return mapper.writeValueAsBytes(item).length + 1; }
        catch (Exception invalid) { throw new IllegalArgumentException("能力描述无法序列化", invalid); }
    }
}
