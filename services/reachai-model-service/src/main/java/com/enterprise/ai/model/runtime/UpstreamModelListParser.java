package com.enterprise.ai.model.runtime;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 解析供应商模型列表。兼容 OpenAI 风格 {@code {"data":[{"id":...}]}}（阿里云百炼、DeepSeek、OpenAI、
 * Gemini OpenAI 兼容层、火山方舟等）以及 Gemini 原生 {@code {"models":[{"name":"models/..."}]}}。
 */
public final class UpstreamModelListParser {

    static final int MAX_MODELS = 2_000;

    private static final Pattern RERANK = Pattern.compile("rerank");
    private static final Pattern EMBEDDING = Pattern.compile("embed|bge-(?!rerank)|text-similarity");
    private static final Pattern OCR = Pattern.compile("(^|[-_/\\.])ocr([0-9._-]|$)|paddleocr");
    private static final Pattern SPEECH = Pattern.compile("tts|sambert|cosyvoice");
    private static final Pattern TRANSCRIBE = Pattern.compile("asr|whisper|transcri|paraformer");
    private static final Pattern OTHER = Pattern.compile(
            "tts|asr|whisper|speech|audio|realtime|transcri|paraformer|sambert|cosyvoice|"
                    + "dall-e|image|wanx|wan2|flux|stable-diffusion|sora|video|moderation|"
                    + "-ocr|ocr-|livetranslate|gummy");

    private UpstreamModelListParser() {
    }

    public static List<UpstreamModel> parse(JsonNode root) {
        JsonNode items = root == null ? null : root.path("data");
        if (items == null || !items.isArray()) {
            items = root == null ? null : root.path("models");
        }
        if (items == null || !items.isArray()) {
            if (root != null && root.path("output").path("models").isArray()) {
                items = root.path("output").path("models");
            } else if (root != null && root.isArray()) {
                items = root;
            } else {
                throw new IllegalArgumentException("Model list response does not contain a data/models array");
            }
        }
        Map<String, UpstreamModel> unique = new LinkedHashMap<>();
        for (JsonNode item : items) {
            String id = text(item, "id");
            if (id == null) id = text(item, "model");
            if (id == null) id = text(item, "name");
            if (id == null && item.isTextual()) id = item.asText().trim();
            if (id == null || id.isEmpty()) continue;
            if (id.startsWith("models/")) id = id.substring("models/".length());
            Long created = item.hasNonNull("created") && item.get("created").canConvertToLong()
                    ? item.get("created").asLong() : null;
            unique.putIfAbsent(id, new UpstreamModel(id, text(item, "owned_by"), created, inferType(id), metadata(item)));
            if (unique.size() >= MAX_MODELS) break;
        }
        List<UpstreamModel> models = new ArrayList<>(unique.values());
        models.sort(Comparator
                .comparing((UpstreamModel model) -> model.created() == null ? Long.MIN_VALUE : model.created())
                .reversed()
                .thenComparing(UpstreamModel::id));
        return models;
    }

    /** Whitelist only. Never copy provider payloads or arbitrary feature names to the runtime. */
    public static Map<String,Object> metadata(JsonNode item) {
        var result = new LinkedHashMap<String,Object>();
        for (String field : List.of("capabilities", "features", "supported_parameters", "input_modalities")) {
            JsonNode values = item.path(field);
            if (!values.isArray()) continue;
            for (var value : values) {
                String key = switch (value.asText("").toLowerCase(Locale.ROOT).replace('_','-')) {
                    case "vision", "vu", "image-input" -> "supportsVision";
                    case "image" -> field.equals("input_modalities") ? "supportsVision" : null;
                    case "tools", "tool-calling", "function-calling" -> "supportsTools";
                    case "parallel-tool-calls" -> "supportsParallelTools";
                    case "json-schema" -> "supportsJsonSchema";
                    case "structured-outputs", "json-object" -> "supportsStructuredOutput";
                    case "reasoning" -> "supportsReasoning";
                    case "stream", "streaming" -> "supportsStreaming";
                    default -> null;
                };
                if (key != null) result.put(key, true);
            }
        }
        for (String key : List.of("supportsImageInput", "supportsVision", "supportsTools",
                "supportsParallelTools", "supportsStreaming", "supportsReasoning",
                "supportsJsonSchema", "supportsStructuredOutput")) {
            for (var node : List.of(item, item.path("capabilities"), item.path("features"))) {
                if (!node.path(key).isBoolean()) continue;
                result.put(key.equals("supportsImageInput") ? "supportsVision" : key, node.path(key).booleanValue());
                break;
            }
        }
        for (var node : List.of(item, item.path("model_info"))) {
            limit(result, node, "contextWindow", "context_window", "context_length");
            limit(result, node, "maxInputTokens", "max_input_tokens", "inputTokenLimit");
            limit(result, node, "maxOutputTokens", "max_output_tokens", "outputTokenLimit");
        }
        return Map.copyOf(result);
    }

    private static void limit(Map<String,Object> out, JsonNode node, String name, String... fields) {
        for (String field : fields) {
            var value = node.path(field);
            if (value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0)
                out.put(name, value.longValue());
        }
    }

    public static String inferType(String modelId) {
        String id = modelId == null ? "" : modelId.toLowerCase(Locale.ROOT);
        if (RERANK.matcher(id).find()) return "RERANKER";
        if (EMBEDDING.matcher(id).find()) return "EMBEDDING";
        if (OCR.matcher(id).find()) return "OCR";
        if (SPEECH.matcher(id).find()) return "TTS";
        if (TRANSCRIBE.matcher(id).find()) return "ASR";
        if (OTHER.matcher(id).find()) return "OTHER";
        return "LLM";
    }

    private static String text(JsonNode item, String field) {
        if (item == null || !item.isObject()) return null;
        JsonNode value = item.get(field);
        if (value == null || !value.isTextual()) return null;
        String text = value.asText().trim();
        return text.isEmpty() ? null : text;
    }
}
