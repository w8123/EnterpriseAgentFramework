package com.enterprise.ai.model.instance;

import com.enterprise.ai.model.service.ChatRequest;

import java.util.*;

/** Local capability settings and per-request routing requirements. */
public final class ModelFeatures {
    private ModelFeatures() {}

    static final List<String> PROBES = List.of("chat", "vision", "tools", "parallel", "json", "schema", "stream", "reasoning");
    static final Map<String, String> FLAGS =
            Map.of(
                    "supportsVision",
                    "vision",
                    "supportsTools",
                    "tools",
                    "supportsStreaming",
                    "stream",
                    "supportsParallelTools", "parallel",
                    "supportsStructuredOutput", "json",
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

    static Set<String> disabled(Map<String,Object> options) {
        var result = new HashSet<String>();
        if (settings(options).get("disable") instanceof List<?> list) {
            for (String flag : FLAGS.values()) if (list.contains(flag)) result.add(flag);
        }
        if (result.contains("tools")) result.add("parallel");
        if (result.contains("json")) result.add("schema");
        return result;
    }

    public static Set<String> required(ChatRequest chat, boolean stream) {
        Set<String> flags = new LinkedHashSet<>();
        if (stream) flags.add("stream");
        if (chat.getTools() != null && !chat.getTools().isEmpty()) flags.add("tools");
        if (chat.getOptions() != null) {
            var options = chat.getOptions();
            String format = String.valueOf(options.get("response_format"));
            if (format.contains("json_schema")) flags.add("schema");
            else if (format.contains("json_object")) flags.add("json");
            if (Boolean.TRUE.equals(options.get("parallel_tool_calls"))) flags.add("parallel");
            if (Boolean.TRUE.equals(options.get("enable_thinking")) || options.containsKey("reasoning_effort"))
                flags.add("reasoning");
        }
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

    public static boolean decisionOnly(ModelInstanceRuntime instance) {
        return (instance.getCapabilities() != null && instance.getCapabilities().contains("decision"))
                || ("decision-model".equals(instance.getModelName()) && instance.getConnectionConfig() != null
                    && ModelCapabilityCatalog.tokenPlan(instance.getProvider(),
                            Objects.toString(instance.getConnectionConfig().get("baseUrl"), "")));
    }

    public static boolean accepts(
            ModelInstanceRuntime instance, Set<String> required, boolean backup) {
        if (decisionOnly(instance)) return false;
        if (!Collections.disjoint(disabled(instance.getDefaultOptions()), required)) return false;
        if (backup && instance.getFailedChecks() != null && (instance.getFailedChecks().contains("chat")
                || !Collections.disjoint(instance.getFailedChecks(), required))) return false;
        return !backup || required.isEmpty()
                || instance.getCapabilities() != null && instance.getCapabilities().containsAll(required);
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
