package com.enterprise.ai.common.resources;

import com.fasterxml.jackson.databind.JsonNode;

/** Control and Runtime use the executable GraphSpec strategy when identifying resource nodes. */
public final class SdkWorkflowResourceAccess {
    public static final String FIELD = "sdkResourceAccess";
    private SdkWorkflowResourceAccess() { }

    public static boolean requiresModel(String type, JsonNode config) {
        if ("LLM".equals(type)) return true;
        if ("SKILL".equals(type)) {
            String mode = value(config, "mode");
            return "AI".equalsIgnoreCase(mode);
        }
        if ("INTENT_CLASSIFIER".equals(type)) {
            String strategy = value(config, "strategy");
            return "LLM".equalsIgnoreCase(strategy) || "HYBRID".equalsIgnoreCase(strategy);
        }
        if ("PARAMETER_EXTRACT".equals(type)) {
            if (config == null || !config.isObject() || config.has("mode") || config.has("input")
                    || config.has("parameters") || config.has("parameterConfig")) {
                throw new IllegalArgumentException("PARAMETER_EXTRACT requires a flat config without retired fields");
            }
            String mode = config.path("extractMode").textValue();
            if ("llm".equals(mode)) return true;
            if ("expression".equals(mode)) return false;
            throw new IllegalArgumentException("PARAMETER_EXTRACT requires config.extractMode: expression or llm");
        }
        return false;
    }

    private static String value(JsonNode config, String key) {
        return config == null ? "" : config.path(key).asText("").trim();
    }
}
