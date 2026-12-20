package com.enterprise.ai.model.instance;

import com.enterprise.ai.model.service.ChatRequest;

import java.util.*;

/**
 * Locally managed options are stripped before upstream calls. Unknown legacy capabilities remain
 * usable.
 */
public final class ModelFeatures {
    private ModelFeatures() {}

    private static final Map<String, String> FLAGS =
            Map.of(
                    "supportsVision",
                    "vision",
                    "supportsTools",
                    "tools",
                    "supportsStreaming",
                    "stream",
                    "supportsJsonSchema",
                    "schema",
                    "supportsReasoning",
                    "reasoning",
                    "supportsImageInput",
                    "vision");
    private static final Set<String> OPTIONS =
            Set.of(
                    "enable",
                    "disable",
                    "unitPrice",
                    "currency",
                    "space",
                    "voice",
                    "language",
                    "timeoutSeconds");

    public static void validate(ModelType type, Object value) {
        if (!(value instanceof Map<?, ?> settings) || !OPTIONS.containsAll(settings.keySet()))
            throw new IllegalArgumentException("模型能力配置无效");
        for (var entry : settings.entrySet()) {
            Object item = entry.getValue();
            boolean valid =
                    switch (entry.getKey().toString()) {
                        case "enable", "disable" ->
                                type == ModelType.LLM
                                        && item instanceof List<?> list
                                        && list.size() <= 16
                                        && list.stream()
                                                .allMatch(
                                                        flag ->
                                                                flag instanceof String
                                                                        && FLAGS.containsValue(
                                                                                flag));
                        case "unitPrice" ->
                                item instanceof Number n
                                        && Double.isFinite(n.doubleValue())
                                        && n.doubleValue() >= 0
                                        && n.doubleValue() < 1_000_000
                                        && new java.math.BigDecimal(n.toString())
                                                        .stripTrailingZeros()
                                                        .scale()
                                                <= 8;
                        case "currency" -> "CNY".equals(item) || "USD".equals(item);
                        case "timeoutSeconds" -> item instanceof Integer i && i >= 1 && i <= 480;
                        default -> item instanceof String s && s.matches("[a-zA-Z0-9_.:-]{1,96}");
                    };
            if (!valid) throw new IllegalArgumentException("模型能力或计价参数无效");
        }
    }

    public static Map<?, ?> settings(Map<String, Object> options) {
        return options != null && options.get("reachai") instanceof Map<?, ?> map ? map : Map.of();
    }

    public static Set<String> describe(
            String type, Map<String, Object> options, Map<String, Object> template) {
        var flags = new LinkedHashSet<String>();
        if (type == null) return flags;
        flags.add(type.equals("LLM") ? "chat" : type.toLowerCase(Locale.ROOT));
        if ("LLM".equals(type))
            FLAGS.forEach(
                    (key, flag) -> {
                        if (Boolean.TRUE.equals(template.get(key))) flags.add(flag);
                    });
        Map<?, ?> settings = settings(options);
        if (settings.get("enable") instanceof List<?> values)
            values.forEach(v -> flags.add(String.valueOf(v)));
        if (settings.get("disable") instanceof List<?> values) flags.removeAll(values);
        return flags;
    }

    public static Set<String> required(ChatRequest chat, boolean stream) {
        Set<String> flags = new LinkedHashSet<>();
        if (stream) flags.add("stream");
        if (chat.getTools() != null && !chat.getTools().isEmpty()) flags.add("tools");
        if (chat.getOptions() != null
                && String.valueOf(chat.getOptions().get("response_format")).contains("json_schema"))
            flags.add("schema");
        if (chat.getMessages() != null
                && chat.getMessages().stream()
                        .anyMatch(
                                msg ->
                                        msg != null
                                                && msg.getImageUrls() != null
                                                && !msg.getImageUrls().isEmpty()))
            flags.add("vision");
        return flags;
    }

    public static boolean accepts(
            ModelInstanceRuntime instance, Set<String> required, boolean backup) {
        var disabled = settings(instance.getDefaultOptions()).get("disable");
        if (disabled instanceof List<?> list && !Collections.disjoint(list, required)) return false;
        return !backup
                || required.isEmpty()
                || instance.getCapabilities() == null
                || instance.getCapabilities().containsAll(required);
    }

    public static boolean compatible(ModelInstanceRuntime primary, ModelInstanceRuntime other) {
        if (!Objects.equals(primary.getModelType(), other.getModelType())) return false;
        if (other.getProjectCode() != null
                && !Objects.equals(primary.getProjectCode(), other.getProjectCode())) return false;
        if ("EMBEDDING".equals(primary.getModelType())) {
            Object space = settings(primary.getDefaultOptions()).get("space");
            return space != null
                    ? space.equals(settings(other.getDefaultOptions()).get("space"))
                    : Objects.equals(primary.getProvider(), other.getProvider())
                            && Objects.equals(primary.getModelName(), other.getModelName());
        }
        return true;
    }
}
