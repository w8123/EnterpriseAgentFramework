package com.enterprise.ai.model.runtime;

import com.enterprise.ai.model.service.ChatResponse;
import com.enterprise.ai.model.service.ModelStreamEvent;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.function.Consumer;

/**
 * OpenAI 兼容 SSE chunk 解析。可单测，不含 HTTP / 凭证逻辑。
 */
public final class OpenAiCompatibleStreamParser {

    private final OpenAiToolCallStreamAggregator toolCalls = new OpenAiToolCallStreamAggregator();
    private String finishReason;
    private boolean usageSeen;

    boolean usageSeen() {
        return usageSeen;
    }

    public String finishReason() {
        return finishReason;
    }

    public void acceptChunk(JsonNode root, Consumer<ModelStreamEvent> sink) {
        JsonNode choice = root.path("choices").path(0);
        JsonNode delta = choice.path("delta");
        if (delta.hasNonNull("reasoning_content")) {
            String reasoning = delta.get("reasoning_content").asText("");
            if (!reasoning.isEmpty()) {
                sink.accept(ModelStreamEvent.reasoningDelta(reasoning));
            }
        }
        if (delta.hasNonNull("content")) {
            String content = delta.get("content").asText("");
            if (!content.isEmpty()) {
                sink.accept(ModelStreamEvent.contentDelta(content));
            }
        }
        JsonNode toolCallNodes = delta.path("tool_calls");
        if (toolCallNodes.isArray()) {
            for (JsonNode toolCallNode : toolCallNodes) {
                ModelStreamEvent.ToolCallDelta toolDelta = toolCalls.accept(toolCallNode);
                if (toolDelta != null) {
                    sink.accept(ModelStreamEvent.toolCallDelta(toolDelta));
                }
            }
        }
        if (choice.hasNonNull("finish_reason")) {
            String reason = choice.get("finish_reason").asText();
            if (reason != null && !reason.isBlank()) {
                finishReason = reason.trim();
            }
        }
        var usage = parseUsage(root);
        if (usage != null) {
            usageSeen = true;
            sink.accept(ModelStreamEvent.usage(usage));
        }
    }

    private static Integer cachedInputTokens(JsonNode usage) {
        var cached = usage.path("prompt_tokens_details").path("cached_tokens");
        if (cached.isMissingNode()) cached = usage.path("input_tokens_details").path("cached_tokens");
        if (!cached.isIntegralNumber() || !cached.canConvertToInt() || cached.intValue() < 0) return null;
        return cached.intValue();
    }

    public static ChatResponse.Usage parseUsage(JsonNode root) {
        JsonNode usage = root.path("usage");
        // An absent or incomplete bill cannot be recorded as zero consumption.
        for (String field : List.of("prompt_tokens", "completion_tokens")) {
            JsonNode count = usage.path(field);
            if (!count.isIntegralNumber() || !count.canConvertToInt() || count.intValue() < 0) return null;
        }
        Integer reasoningTokens = null;
        JsonNode details = usage.path("completion_tokens_details");
        if (details.has("reasoning_tokens") && !details.get("reasoning_tokens").isNull()) {
            reasoningTokens = details.get("reasoning_tokens").asInt();
        } else if (usage.has("reasoning_tokens") && !usage.get("reasoning_tokens").isNull()) {
            reasoningTokens = usage.get("reasoning_tokens").asInt();
        }
        return ChatResponse.Usage.builder()
                .promptTokens(usage.path("prompt_tokens").intValue())
                .completionTokens(usage.path("completion_tokens").intValue())
                .totalTokens(usage.path("total_tokens").asInt(0))
                .reasoningTokens(reasoningTokens)
                .cachedInputTokens(cachedInputTokens(usage))
                .build();
    }

}
