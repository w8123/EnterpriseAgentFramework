package com.enterprise.ai.runtime.supervisor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Parsed top-level {@code sandbox} policy from Agent {@code configJson}.
 *
 * <p>When {@code present} is {@code false} (legacy Agent configuration without a {@code sandbox}
 * block), reviewed Skill script execution preserves existing behavior while dynamic Agent code
 * execution remains disabled.</p>
 */
record SupervisorSandboxConfig(
        boolean present,
        boolean enabled,
        String environmentId,
        boolean python,
        boolean javascript,
        boolean readFiles,
        boolean writeFiles,
        boolean reuseFiles) {

    private static final ObjectMapper FALLBACK_MAPPER = new ObjectMapper();

    SupervisorSandboxConfig {
        environmentId = environmentId == null ? "" : environmentId.trim();
    }

    static SupervisorSandboxConfig legacy() {
        return new SupervisorSandboxConfig(false, true, "", false, false, true, true, true);
    }

    static SupervisorSandboxConfig parse(ObjectMapper mapper, String configJson) {
        if (!StringUtils.hasText(configJson)) {
            return legacy();
        }
        try {
            ObjectMapper effective = mapper == null ? FALLBACK_MAPPER : mapper;
            JsonNode root = effective.readTree(configJson);
            if (root == null || !root.isObject() || !root.has("sandbox") || root.get("sandbox").isNull()) {
                return legacy();
            }
            JsonNode node = root.get("sandbox");
            if (!node.isObject()) {
                return new SupervisorSandboxConfig(true, false, "", false, false, false, false, false);
            }
            boolean enabled = bool(node, "enabled", false);
            String envId = text(node, "environmentId");
            boolean python = bool(node, "python", false);
            boolean javascript = bool(node, "javascript", false);
            boolean readFiles = bool(node, "readFiles", false);
            boolean writeFiles = bool(node, "writeFiles", false);
            boolean reuseFiles = bool(node, "reuseFiles", false);
            return new SupervisorSandboxConfig(
                    true,
                    enabled,
                    envId,
                    python,
                    javascript,
                    readFiles,
                    writeFiles,
                    reuseFiles);
        } catch (Exception malformed) {
            return new SupervisorSandboxConfig(true, false, "", false, false, false, false, false);
        }
    }

    boolean allowsSkillExecution() {
        return !present || enabled;
    }

    boolean allowsDynamicCode() {
        return present && enabled && (python || javascript);
    }

    boolean allowsCodeRuntime(String runtime) {
        if (!allowsDynamicCode() || runtime == null) {
            return false;
        }
        return switch (runtime.trim().toLowerCase(Locale.ROOT)) {
            case "python", "py" -> python;
            case "node", "javascript", "js" -> javascript;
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
        if (child.isTextual()) {
            String raw = child.asText("").trim();
            if ("true".equalsIgnoreCase(raw)) return true;
            if ("false".equalsIgnoreCase(raw)) return false;
        }
        return fallback;
    }

    private static String text(JsonNode node, String field) {
        JsonNode child = node.get(field);
        return child == null || child.isNull() ? "" : child.asText("").trim();
    }
}
