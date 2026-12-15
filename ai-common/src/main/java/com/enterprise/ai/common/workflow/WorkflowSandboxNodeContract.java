package com.enterprise.ai.common.workflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Shared contract between Control and Runtime for Workflow {@code SKILL} nodes and
 * {@code CODE} {@code SANDBOX} mode nodes.
 *
 * <p>Browser and external client inputs never carry trusted snapshots or authorization flags:
 * Control strips {@link #ATTESTED_SNAPSHOT_KEY} on every public/AI-coding boundary and replaces
 * it only with catalog-verified published Skill version metadata after enforcing permissions.</p>
 */
public final class WorkflowSandboxNodeContract {

    public static final String NODE_TYPE_SKILL = "SKILL";
    public static final String NODE_TYPE_CODE = "CODE";

    public static final String SKILL_MODE_SCRIPT = "SCRIPT";
    public static final String SKILL_MODE_AI = "AI";
    public static final Set<String> SKILL_MODES = Set.of(SKILL_MODE_SCRIPT, SKILL_MODE_AI);

    public static final String CODE_EXECUTION_LIGHT = "LIGHT";
    public static final String CODE_EXECUTION_SANDBOX = "SANDBOX";
    public static final String CODE_EXECUTION_MANAGED = "MANAGED";
    public static final Set<String> CODE_EXECUTION_MODES = Set.of(CODE_EXECUTION_LIGHT, CODE_EXECUTION_SANDBOX, CODE_EXECUTION_MANAGED);
    public static final Set<String> MANAGED_PROVIDERS = Set.of("CODEX", "OPENCODE");

    public static final int SKILL_MIN_ITERATIONS = 1;
    public static final int SKILL_MAX_ITERATIONS = 6;
    public static final int SKILL_DEFAULT_ITERATIONS = 4;

    /** Server-attested Skill version snapshot inside {@code node.config}; always stripped from client input. */
    public static final String ATTESTED_SNAPSHOT_KEY = "skillSnapshot";

    private static final Set<String> STRIPPED_CLIENT_CONFIG_KEYS = Set.of(
            ATTESTED_SNAPSHOT_KEY,
            "__skillSnapshot",
            "skillBinding",
            "__trustedIdentity",
            "scriptApproved",
            "sandboxApproved"
    );

    private static final List<String> SNAPSHOT_IDENTITY_FIELDS = List.of(
            "skillId",
            "skillVersionId",
            "publisher",
            "name",
            "visibility",
            "projectCode",
            "version",
            "sourceSha256",
            "contentTreeSha256",
            "sourceRoot",
            "packageManifestJson",
            "hasScripts",
            "scriptApproved"
    );

    private WorkflowSandboxNodeContract() {
    }

    public static Map<String, Object> effectiveSkillConfig(Map<String, Object> rawConfig) {
        return mergedConfig(rawConfig, "skillConfig");
    }

    public static Map<String, Object> effectiveCodeConfig(Map<String, Object> rawConfig) {
        return mergedConfig(rawConfig, "codeConfig");
    }

    public static Map<String, Object> mergedConfig(Map<String, Object> rawConfig, String nestedKey) {
        if (rawConfig == null || rawConfig.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        Object nested = rawConfig.get(nestedKey);
        if (nested instanceof Map<?, ?> nestedMap) {
            nestedMap.forEach((k, v) -> {
                if (k != null && v != null) {
                    merged.put(String.valueOf(k), v);
                }
            });
        }
        rawConfig.forEach((k, v) -> {
            if (k != null && !nestedKey.equals(k) && v != null) {
                merged.put(k, v);
            }
        });
        return merged;
    }

    public static String normalizeSkillMode(Object rawMode) {
        String text = trimToNull(rawMode);
        return text == null ? null : text.toUpperCase(Locale.ROOT);
    }

    public static String normalizeCodeExecutionMode(Object rawExecutionMode) {
        String text = trimToNull(rawExecutionMode);
        if (text == null) {
            return CODE_EXECUTION_LIGHT;
        }
        return text.toUpperCase(Locale.ROOT);
    }

    public static boolean isManagedCode(Map<String, Object> config) {
        return CODE_EXECUTION_MANAGED.equals(normalizeCodeExecutionMode(effectiveCodeConfig(config).get("executionMode")));
    }

    public static boolean requiresCodeAdmin(Map<String, Object> config) {
        return isCodeSandboxMode(config) || isManagedCode(config);
    }

    public static boolean validManagedTask(Map<String, Object> config) {
        return config.get("executorProvider") instanceof String provider && MANAGED_PROVIDERS.contains(provider)
                && config.get("objective") instanceof String task && !task.isBlank() && task.length() <= 8000;
    }

    public static boolean isCodeSandboxMode(Map<String, Object> rawConfig) {
        Map<String, Object> effective = effectiveCodeConfig(rawConfig);
        return CODE_EXECUTION_SANDBOX.equals(normalizeCodeExecutionMode(effective.get("executionMode")));
    }

    public static String normalizeEnvironmentId(Object rawEnvId) {
        String text = trimToNull(rawEnvId);
        return text == null ? "" : text;
    }

    public static Long positiveLong(Object raw) {
        if (raw instanceof Number number) {
            long val = number.longValue();
            if (raw instanceof Double || raw instanceof Float) {
                double d = number.doubleValue();
                if (!Double.isFinite(d) || d != Math.rint(d)) {
                    return null;
                }
            }
            return val > 0L ? val : null;
        }
        String text = trimToNull(raw);
        if (text == null || !text.matches("[1-9][0-9]{0,17}")) {
            return null;
        }
        try {
            long parsed = Long.parseLong(text);
            return parsed > 0L ? parsed : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public static Integer strictIterations(Object raw) {
        if (raw == null || (raw instanceof String s && s.isBlank())) {
            return SKILL_DEFAULT_ITERATIONS;
        }
        if (raw instanceof Number number) {
            if (raw instanceof Double || raw instanceof Float) {
                double d = number.doubleValue();
                if (!Double.isFinite(d) || d != Math.rint(d)) {
                    return null;
                }
            }
            return number.intValue();
        }
        String text = trimToNull(raw);
        if (text == null || !text.matches("-?[0-9]{1,9}")) {
            return null;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public static String normalizeRelativeScriptPath(Object rawPath) {
        String trimmed = trimToNull(rawPath);
        if (trimmed == null) {
            return null;
        }
        while (trimmed.startsWith("./")) {
            trimmed = trimmed.substring(2);
        }
        if (trimmed.isEmpty() || trimmed.length() > 512 || trimmed.startsWith("/") || trimmed.contains("\\")) {
            return null;
        }
        String[] segments = trimmed.split("/");
        List<String> clean = new ArrayList<>(segments.length);
        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                return null;
            }
            clean.add(seg);
        }
        return String.join("/", clean);
    }

    public static String resolveRuntimeForScriptPath(String normalizedPath) {
        if (normalizedPath == null) {
            return null;
        }
        String lower = normalizedPath.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".py")) {
            return "python";
        }
        if (lower.endsWith(".js") || lower.endsWith(".mjs") || lower.endsWith(".cjs")) {
            return "node";
        }
        if (lower.endsWith(".sh") || lower.endsWith(".bash")) {
            return "shell";
        }
        return null;
    }

    public static String resolveCodeSandboxRuntime(Object rawLanguage) {
        String lang = trimToNull(rawLanguage);
        if (lang == null) {
            return null;
        }
        String lower = lang.toLowerCase(Locale.ROOT);
        if ("python".equals(lower) || "python3".equals(lower) || "py".equals(lower)) {
            return "python";
        }
        if ("javascript".equals(lower) || "js".equals(lower)) {
            return "node";
        }
        return null;
    }

    /** Strips any browser/client-supplied snapshot or authorization markers from a node config map. */
    public static Map<String, Object> stripUntrustedClientFields(Map<String, Object> config) {
        if (config == null || config.isEmpty()) {
            return config;
        }
        Map<String, Object> cleaned = new LinkedHashMap<>();
        config.forEach((key, value) -> {
            if (key == null || STRIPPED_CLIENT_CONFIG_KEYS.contains(key)) {
                return;
            }
            if ("skillConfig".equals(key) && value instanceof Map<?, ?> nested) {
                Map<String, Object> nestedClean = new LinkedHashMap<>();
                nested.forEach((nk, nv) -> {
                    if (nk != null && !STRIPPED_CLIENT_CONFIG_KEYS.contains(String.valueOf(nk))) {
                        nestedClean.put(String.valueOf(nk), nv);
                    }
                });
                cleaned.put(key, nestedClean);
            } else {
                cleaned.put(key, value);
            }
        });
        return cleaned;
    }

    public static boolean sameAttestedSnapshot(Map<?, ?> left, Map<?, ?> right) {
        if (left == null || right == null) {
            return false;
        }
        for (String field : SNAPSHOT_IDENTITY_FIELDS) {
            Object lv = left.get(field);
            Object rv = right.get(field);
            if (lv instanceof Number ln && rv instanceof Number rn) {
                if (ln.longValue() != rn.longValue()) {
                    return false;
                }
            } else if (!Objects.equals(lv, rv)) {
                return false;
            }
        }
        return true;
    }

    public static String trimToNull(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    /** Immutable server-attested Skill version binding snapshot stored in GraphSpec. */
    public record AttestedSkillSnapshot(
            Long skillId,
            Long skillVersionId,
            String publisher,
            String name,
            String displayName,
            String visibility,
            String projectCode,
            String version,
            String sourceSha256,
            String contentTreeSha256,
            String sourceRoot,
            String packageManifestJson,
            boolean hasScripts,
            boolean scriptApproved) {

        public String identity() {
            return publisher + "/" + name;
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("skillId", skillId);
            map.put("skillVersionId", skillVersionId);
            map.put("publisher", publisher);
            map.put("name", name);
            if (displayName != null) {
                map.put("displayName", displayName);
            }
            map.put("visibility", visibility);
            if (projectCode != null) {
                map.put("projectCode", projectCode);
            }
            map.put("version", version);
            map.put("sourceSha256", sourceSha256);
            map.put("contentTreeSha256", contentTreeSha256);
            map.put("sourceRoot", sourceRoot == null ? "" : sourceRoot);
            map.put("packageManifestJson", packageManifestJson);
            map.put("hasScripts", hasScripts);
            map.put("scriptApproved", scriptApproved);
            return Map.copyOf(map);
        }

        public static AttestedSkillSnapshot fromMap(Object raw) {
            if (!(raw instanceof Map<?, ?> map)) {
                return null;
            }
            Long skillId = positiveLong(map.get("skillId"));
            Long skillVersionId = positiveLong(map.get("skillVersionId"));
            String publisher = trimToNull(map.get("publisher"));
            String name = trimToNull(map.get("name"));
            String version = trimToNull(map.get("version"));
            String sourceSha = trimToNull(map.get("sourceSha256"));
            String treeSha = trimToNull(map.get("contentTreeSha256"));
            String manifest = trimToNull(map.get("packageManifestJson"));
            if (skillId == null || skillVersionId == null
                    || publisher == null || name == null || version == null
                    || sourceSha == null || !sourceSha.matches("[0-9a-fA-F]{64}")
                    || treeSha == null || !treeSha.matches("[0-9a-fA-F]{64}")
                    || manifest == null) {
                return null;
            }
            String sourceRoot = map.get("sourceRoot") == null ? "" : String.valueOf(map.get("sourceRoot")).trim();
            boolean hasScripts = Boolean.TRUE.equals(map.get("hasScripts"))
                    || "true".equalsIgnoreCase(trimToNull(map.get("hasScripts")));
            boolean scriptApproved = Boolean.TRUE.equals(map.get("scriptApproved"))
                    || "true".equalsIgnoreCase(trimToNull(map.get("scriptApproved")));
            return new AttestedSkillSnapshot(
                    skillId,
                    skillVersionId,
                    publisher,
                    name,
                    trimToNull(map.get("displayName")),
                    trimToNull(map.get("visibility")),
                    trimToNull(map.get("projectCode")),
                    version,
                    sourceSha.toLowerCase(Locale.ROOT),
                    treeSha.toLowerCase(Locale.ROOT),
                    sourceRoot,
                    manifest,
                    hasScripts,
                    scriptApproved);
        }
    }
}
