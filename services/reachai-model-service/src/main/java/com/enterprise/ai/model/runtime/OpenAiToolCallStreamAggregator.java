package com.enterprise.ai.model.runtime;

import com.enterprise.ai.model.service.ModelStreamEvent;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 聚合 OpenAI-compatible tool_calls 流式增量（按 index）。
 */
public final class OpenAiToolCallStreamAggregator {

    private final Map<Integer, PartialToolCall> byIndex = new LinkedHashMap<>();

    public ModelStreamEvent.ToolCallDelta accept(JsonNode toolCallNode) {
        if (toolCallNode == null || toolCallNode.isNull()) {
            return null;
        }
        int index = toolCallNode.path("index").asInt(byIndex.size());
        PartialToolCall partial = byIndex.computeIfAbsent(index, ignored -> new PartialToolCall());
        if (toolCallNode.hasNonNull("id")) {
            partial.id = toolCallNode.get("id").asText();
        }
        if (toolCallNode.hasNonNull("type")) {
            partial.type = toolCallNode.get("type").asText();
        }
        JsonNode function = toolCallNode.path("function");
        String nameDelta = null;
        String argsDelta = null;
        if (function.hasNonNull("name")) {
            nameDelta = function.get("name").asText();
        }
        if (function.hasNonNull("arguments")) {
            argsDelta = function.get("arguments").asText();
        }
        return ModelStreamEvent.ToolCallDelta.builder()
                .index(index)
                .id(partial.id)
                .type(partial.type == null ? "function" : partial.type)
                .name(nameDelta)
                .arguments(argsDelta)
                .build();
    }

    private static final class PartialToolCall {
        private String id;
        private String type;
    }
}
