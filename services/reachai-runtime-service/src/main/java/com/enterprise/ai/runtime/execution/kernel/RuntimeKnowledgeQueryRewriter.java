package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Expands a primary knowledge retrieval query with explicit template variants,
 * optional LLM query rewriting, and deterministic clause decomposition fallback.
 */
final class RuntimeKnowledgeQueryRewriter {

    private RuntimeKnowledgeQueryRewriter() {
    }

    static List<String> expand(String primaryQuery,
                               Map<String, Object> config,
                               Map<String, Object> context,
                               RuntimeNodeValueResolver valueResolver,
                               RuntimeModelUsageTap modelUsage,
                               ObjectMapper objectMapper) {
        LinkedHashSet<String> deduplicated = new LinkedHashSet<>();
        String normPrimary = primaryQuery.trim().toLowerCase(Locale.ROOT);
        for (String variantExpr : stringList(config.get("queryVariants"))) {
            if (!StringUtils.hasText(variantExpr)) {
                continue;
            }
            String rendered = valueResolver.renderTemplate(variantExpr, context);
            addQueryVariant(deduplicated, normPrimary, rendered, 4);
        }
        boolean rewriteEnabled = Boolean.TRUE.equals(config.get("queryRewriteEnabled"));
        if (!rewriteEnabled || deduplicated.size() >= 4) {
            return List.copyOf(deduplicated);
        }
        int maxRewrites = Math.max(1, Math.min(4, intValue(config.get("maxRewriteQueries"), 3)));
        String rewriteModelId = firstText(
                text(config.get("queryRewriteModelInstanceId")),
                text(context.get("workflowDefaultModelInstanceId")));
        if (modelUsage != null && StringUtils.hasText(rewriteModelId)) {
            try {
                ModelChatResult chatRes = modelUsage.chat(context, ModelChatRequest.builder()
                        .modelInstanceId(rewriteModelId)
                        .messages(List.of(
                                ModelChatRequest.ChatMessage.builder()
                                        .role("system")
                                        .content("Rewrite the user's search query into at most " + maxRewrites
                                                + " concise, distinct retrieval queries covering domain synonyms and key clauses. Return ONLY a JSON array of strings.")
                                        .build(),
                                ModelChatRequest.ChatMessage.builder()
                                        .role("user")
                                        .content(primaryQuery)
                                        .build()))
                        .options(Map.of("temperature", 0.2))
                        .build());
                String rawContent = chatRes != null && chatRes.getData() != null
                        ? chatRes.getData().getContent() : null;
                if (StringUtils.hasText(rawContent)) {
                    for (String parsed : parseRewrittenQueries(rawContent, objectMapper)) {
                        addQueryVariant(deduplicated, normPrimary, parsed, maxRewrites);
                    }
                }
            } catch (Exception ignored) {
                // Fall back cleanly to deterministic clause decomposition when model rewrite fails.
            }
        }
        if (deduplicated.isEmpty()) {
            for (String clause : primaryQuery.split("[？?；;。\\n]+")) {
                addQueryVariant(deduplicated, normPrimary, clause, maxRewrites);
            }
        }
        return List.copyOf(deduplicated);
    }

    private static List<String> parseRewrittenQueries(String raw, ObjectMapper objectMapper) {
        String trimmed = raw.trim();
        int start = trimmed.indexOf('[');
        int end = trimmed.lastIndexOf(']');
        if (start >= 0 && end > start) {
            try {
                List<?> arr = objectMapper.readValue(trimmed.substring(start, end + 1), List.class);
                List<String> out = new ArrayList<>();
                for (Object elem : arr) {
                    if (elem != null && StringUtils.hasText(String.valueOf(elem))) {
                        out.add(String.valueOf(elem).trim());
                    }
                }
                if (!out.isEmpty()) {
                    return out;
                }
            } catch (Exception ignored) {
            }
        }
        List<String> lines = new ArrayList<>();
        for (String line : trimmed.split("\\r?\\n")) {
            String cleaned = line.replaceFirst("^[-*0-9.)\\s\"']+", "").replaceFirst("[\"']+$", "").trim();
            if (StringUtils.hasText(cleaned) && !cleaned.startsWith("```")) {
                lines.add(cleaned);
            }
        }
        return lines;
    }

    private static void addQueryVariant(Set<String> out, String normPrimary, String candidate, int cap) {
        if (out.size() >= cap || !StringUtils.hasText(candidate)) {
            return;
        }
        String rawTrimmed = candidate.trim();
        if (rawTrimmed.length() < 2) {
            return;
        }
        String trimmed = rawTrimmed.length() > 2_000 ? rawTrimmed.substring(0, 2_000) : rawTrimmed;
        if (trimmed.toLowerCase(Locale.ROOT).equals(normPrimary)) {
            return;
        }
        boolean exists = out.stream().anyMatch(existing -> existing.equalsIgnoreCase(trimmed));
        if (!exists) {
            out.add(trimmed);
        }
    }

    private static List<String> stringList(Object value) {
        if (value instanceof List<?> items) {
            return items.stream().map(RuntimeKnowledgeQueryRewriter::text).filter(StringUtils::hasText).toList();
        }
        if (value instanceof String raw && StringUtils.hasText(raw)) {
            return List.of(raw.trim());
        }
        return List.of();
    }

    private static int intValue(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value != null) {
            try {
                return Integer.parseInt(String.valueOf(value));
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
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
