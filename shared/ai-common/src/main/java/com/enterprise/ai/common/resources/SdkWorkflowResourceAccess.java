package com.enterprise.ai.common.resources;

import com.fasterxml.jackson.databind.JsonNode;

/** Control and Runtime use the executable GraphSpec strategy when identifying resource nodes. */
public final class SdkWorkflowResourceAccess {
    public static final String FIELD = "sdkResourceAccess";
    private SdkWorkflowResourceAccess() { }

    public static boolean requiresModel(String type, JsonNode config) {
        if ("LLM".equals(type)) return true;
        if ("SKILL".equals(type)) {
            String mode = value(config, "skillConfig", "mode");
            return "AI".equalsIgnoreCase(mode);
        }
        if ("INTENT_CLASSIFIER".equals(type)) {
            String strategy = value(config, "classifierConfig", "strategy");
            return "LLM".equalsIgnoreCase(strategy) || "HYBRID".equalsIgnoreCase(strategy);
        }
        if ("PARAMETER_EXTRACT".equals(type)) {
            String mode = value(config, "parameterConfig", "extractMode");
            if (mode.isEmpty()) mode = value(config, "parameterConfig", "mode");
            return "LLM".equalsIgnoreCase(mode);
        }
        return false;
    }

    private static String value(JsonNode config, String nested, String key) {
        JsonNode value = config.hasNonNull(key) ? config.path(key) : config.path(nested).path(key);
        return value.asText("").trim();
    }
}
