package com.enterprise.ai.runtime.supervisor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Only an explicit sandbox opt-in can authorize an Agent to execute code. */
record SupervisorSandboxConfig(
        boolean enabled,
        String environmentId,
        boolean python,
        boolean javascript,
        boolean visionEnabled,
        boolean readFiles,
        boolean writeFiles,
        boolean reuseFiles) {

    private static final ObjectMapper FALLBACK_MAPPER = new ObjectMapper();

    SupervisorSandboxConfig {
        environmentId = environmentId == null ? "" : environmentId.trim();
    }

    static SupervisorSandboxConfig disabled() {
        return new SupervisorSandboxConfig(false, "", false, false, false, false, false, false);
    }

    static SupervisorSandboxConfig parse(ObjectMapper mapper, String configJson) {
        if (!StringUtils.hasText(configJson)) {
            return disabled();
        }
        try {
            ObjectMapper effective = mapper == null ? FALLBACK_MAPPER : mapper;
            JsonNode root = effective.readTree(configJson);
            if (root == null || !root.isObject() || !root.has("sandbox") || root.get("sandbox").isNull()) {
                return disabled();
            }
            JsonNode node = root.get("sandbox");
            if (!node.isObject()) {
                return disabled();
            }
            boolean enabled = bool(node, "enabled", false);
            String envId = text(node, "environmentId");
            boolean python = bool(node, "python", false);
            boolean javascript = bool(node, "javascript", false);
            boolean readFiles = bool(node, "readFiles", false);
            boolean visionEnabled = readFiles && bool(node, "visionEnabled", false);
            boolean writeFiles = bool(node, "writeFiles", false);
            boolean reuseFiles = bool(node, "reuseFiles", false);
            return new SupervisorSandboxConfig(
                    enabled,
                    envId,
                    python,
                    javascript,
                    visionEnabled,
                    readFiles,
                    writeFiles,
                    reuseFiles);
        } catch (Exception malformed) {
            return disabled();
        }
    }

    boolean allowsSkillExecution() {
        return enabled;
    }

    boolean allowsDynamicCode() {
        return enabled && (python || javascript);
    }

    boolean allowsCodeRuntime(String runtime) {
        if (!allowsDynamicCode() || runtime == null) {
            return false;
        }
        return switch (runtime.trim().toLowerCase(Locale.ROOT)) {
            case "python" -> python;
            case "javascript" -> javascript;
            default -> false;
        };
    }

    List<String> allowedCodeRuntimes() {
        if (!allowsDynamicCode()) {
            return List.of();
        }
        List<String> runtimes = new ArrayList<>(2);
        if (python) {
            runtimes.add("python");
        }
        if (javascript) {
            runtimes.add("javascript");
        }
        return List.copyOf(runtimes);
    }

    String normalizedEnvironmentId() {
        return environmentId.isEmpty() ? null : environmentId;
    }

    static String agentSource(String keySlug, String agentId) {
        String id = StringUtils.hasText(keySlug)
                ? keySlug.trim()
                : (StringUtils.hasText(agentId) ? agentId.trim() : "supervisor");
        return id.startsWith("agent/") ? id : "agent/" + id;
    }

    private static boolean bool(JsonNode node, String field, boolean fallback) {
        JsonNode child = node.get(field);
        if (child == null || child.isNull()) {
            return fallback;
        }
        if (child.isBoolean()) {
            return child.booleanValue();
        }
        return fallback;
    }

    private static String text(JsonNode node, String field) {
        JsonNode child = node.get(field);
        return child == null || child.isNull() ? "" : child.asText("").trim();
    }
}
