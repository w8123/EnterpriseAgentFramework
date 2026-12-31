package com.enterprise.ai.model.instance;

import java.net.URI;
import java.util.*;

/** Exact API identifiers only. These declarations are never verification receipts. */
public final class ModelCapabilityCatalog {
    private ModelCapabilityCatalog() {}

    // https://help.aliyun.com/zh/model-studio/token-plan-personal-overview
    // https://help.aliyun.com/zh/model-studio/{qwen-function-calling,deepseek-api,glm-zhipu}
    private static final Set<String> BAILIAN_VISION = Set.of(
            "qwen4-max", "qwen3.8-max", "qwen3.8-flash", "qwen3.7-plus", "qwen3.6-flash",
            "deepseek-v4.1-flash", "deepseek-v4.1-flash-1017", "deepseek-v4.1-flash-1214", "glm-5.4");
    private static final Set<String> BAILIAN_TEXT = Set.of(
            "qwen3.7-max", "deepseek-v4-pro", "deepseek-v4-pro-0813", "deepseek-v4-flash-0731",
            "glm-5.3", "glm-5.2");

    public record Profile(Set<String> capabilities, Map<String,String> sources,
                          Map<String,Long> limits, String mode) {}

    static boolean tokenPlan(String provider, String url) {
        return "tongyi".equals(provider) && url != null
                && url.matches("https://token-plan\\.cn-beijing\\.maas\\.aliyuncs\\.com(?::443)?/compatible-mode/v1/?");
    }

    public static boolean workspace(String provider, String url) {
        if (!"tongyi".equals(provider) || url == null) return false;
        try {
            var uri = URI.create(url);
            String host = Objects.toString(uri.getHost(), "").toLowerCase(Locale.ROOT);
            return "https".equalsIgnoreCase(uri.getScheme()) && (uri.getPort() == -1 || uri.getPort() == 443)
                    && !host.startsWith("token-plan.")
                    && (host.matches("[a-z0-9-]+\\.[a-z0-9-]+\\.maas\\.aliyuncs\\.com")
                        || Set.of("dashscope.aliyuncs.com", "dashscope-intl.aliyuncs.com",
                                  "dashscope-us.aliyuncs.com").contains(host))
                    && uri.getPath().matches("/compatible-mode/v1/?");
        } catch (IllegalArgumentException ex) { return false; }
    }

    static Profile resolve(ModelInstanceEntity instance, Map<String,Object> connection,
                           Map<String,Object> options, Map<String,Object> template,
                           Map<String,Object> upstream, Map<String,String> checks) {
        var flags = new LinkedHashSet<String>();
        var sources = new LinkedHashMap<String,String>();
        var limits = new LinkedHashMap<String,Long>();
        String type = instance.getModelType();
        if (!"LLM".equals(type)) return new Profile(ModelFeatures.describe(type, options, template),
                Map.of(), Map.of(), "STANDARD");
        String name = Objects.toString(instance.getModelName(), "");
        String provider = instance.getProvider();
        String url = Objects.toString(connection.get("baseUrl"), "");
        String mode = "STANDARD";
        boolean plan = tokenPlan(provider, url);
        boolean compatible = "OPENAI_COMPATIBLE".equals(instance.getProtocol());
        if (plan && compatible && "decision-model".equals(name)) {
            // systemone has a typed state/questions contract. Never offer it for chat or failover.
            return new Profile(Set.of("decision"), Map.of("decision","BUILTIN"), Map.of(), "DECISION");
        }
        flags.add("chat");
        sources.put("chat", "DEFAULT");
        if (compatible && (plan || (workspace(provider, url) && url.contains(".cn-beijing.maas.aliyuncs.com/"))
                || ("tongyi".equals(provider) && url.matches("https://dashscope\\.aliyuncs\\.com/compatible-mode/v1/?")))) {
            if (plan && "auto".equals(name)) mode = "DYNAMIC";
            if (BAILIAN_VISION.contains(name) || BAILIAN_TEXT.contains(name)) {
                flags.addAll(List.of("tools", "reasoning", "stream", "json"));
                if (BAILIAN_VISION.contains(name)) flags.add("vision");
                else sources.put("vision", "UNSUPPORTED");
                // JSON Object support alone does not imply strict schema enforcement.
                if (name.equals("qwen4-max")) flags.add("schema");
                flags.forEach(key -> sources.put(key, "BUILTIN"));
            }
        }
        if (!"DYNAMIC".equals(mode)) {
            merge(flags, sources, limits, template, "TEMPLATE");
            merge(flags, sources, limits, upstream, "PROVIDER");
        }
        var settings = ModelFeatures.settings(options);
        for (String key : ModelFeatures.PROBES) {
            if (!"DYNAMIC".equals(mode) && "OK".equals(checks.get(key + "-check"))) {
                flags.add(key);
                sources.put(key, "VERIFIED");
            }
        }
        if (settings.get("enable") instanceof List<?> enabled) {
            for (String key : ModelFeatures.FLAGS.values()) {
                if (enabled.contains(key) && !"VERIFIED".equals(sources.get(key))) {
                    flags.add(key);
                    sources.put(key, "MANUAL");
                }
            }
        }
        if (flags.contains("parallel") && flags.add("tools")) sources.put("tools", sources.get("parallel"));
        if (flags.contains("schema") && flags.add("json")) sources.put("json", sources.get("schema"));
        for (String key : ModelFeatures.disabled(options)) {
            flags.remove(key);
            sources.put(key, "DISABLED");
        }
        return new Profile(flags, sources, limits, mode);
    }

    private static void merge(Set<String> flags, Map<String,String> sources, Map<String,Long> limits,
                              Map<String,Object> metadata, String source) {
        ModelFeatures.FLAGS.forEach((field, key) -> {
            if (field.equals("supportsImageInput") && metadata.get("supportsVision") instanceof Boolean) return;
            if (metadata.get(field) instanceof Boolean supported) {
                if (supported) flags.add(key);
                else flags.remove(key);
                sources.put(key, supported ? source : "UNSUPPORTED");
            }
        });
        for (String field : List.of("contextWindow", "maxInputTokens", "maxOutputTokens")) {
            if (metadata.get(field) instanceof Number n && n.longValue() > 0) limits.put(field, n.longValue());
        }
    }
}
