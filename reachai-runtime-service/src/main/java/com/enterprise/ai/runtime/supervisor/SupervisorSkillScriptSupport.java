package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.sandbox.SandboxAdminException;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ManifestFileSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Pure parsing and normalization helpers shared by {@link SupervisorSkillScriptToolbox}. */
final class SupervisorSkillScriptSupport {

    static final int MAX_ARGS = 64;
    static final int MAX_ARG_LENGTH = 8_192;

    private SupervisorSkillScriptSupport() {
    }

    static Map<String, ManifestFileSpec> parseManifestFiles(ObjectMapper objectMapper, String manifestJson) {
        if (!StringUtils.hasText(manifestJson)) {
            return Map.of();
        }
        try {
            JsonNode root = objectMapper.readTree(manifestJson);
            JsonNode files = root == null ? null : root.path("files");
            if (files == null || !files.isArray()) {
                return Map.of();
            }
            Map<String, ManifestFileSpec> parsed = new LinkedHashMap<>();
            for (JsonNode entry : files) {
                String path = normalizeRelativePath(entry.path("path").asText(null));
                long size = entry.path("size").asLong(-1L);
                String sha = entry.path("sha256").asText("").trim().toLowerCase(Locale.ROOT);
                if (path != null && size >= 0L && sha.matches("[0-9a-f]{64}")) {
                    parsed.put(path, new ManifestFileSpec(path, size, sha));
                }
            }
            return Map.copyOf(parsed);
        } catch (Exception ignored) {
            return Map.of();
        }
    }

    static String normalizeRelativePath(String raw) {
        if (!StringUtils.hasText(raw)) return null;
        String trimmed = raw.trim();
        while (trimmed.startsWith("./")) {
            trimmed = trimmed.substring(2);
        }
        if (trimmed.isEmpty() || trimmed.length() > 512 || trimmed.startsWith("/") || trimmed.contains("\\")) {
            return null;
        }
        String[] segments = trimmed.split("/");
        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                return null;
            }
        }
        return String.join("/", segments);
    }

    static String resolveRuntimeForExtension(String normalizedPath) {
        String lower = normalizedPath.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".py")) return "python";
        if (lower.endsWith(".js") || lower.endsWith(".mjs") || lower.endsWith(".cjs")) return "node";
        if (lower.endsWith(".sh") || lower.endsWith(".bash")) return "shell";
        return null;
    }

    static String resolveDynamicCodeRuntime(String rawLanguage) {
        if (!StringUtils.hasText(rawLanguage)) {
            return null;
        }
        return switch (rawLanguage.trim().toLowerCase(Locale.ROOT)) {
            case "python", "py" -> "python";
            case "javascript", "js", "node", "nodejs" -> "node";
            default -> null;
        };
    }

    static String normalizeConsumerErrorCode(SandboxAdminException ex) {
        String msg = ex.getMessage();
        if (msg != null && msg.contains("缺少所需组件")) {
            return "SANDBOX_REQUIRED_COMPONENT_MISSING";
        }
        return ex.code();
    }

    static List<String> parseCliArgs(Object raw) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("args must be an array of strings");
        }
        if (list.size() > MAX_ARGS) {
            throw new IllegalArgumentException("args must contain at most " + MAX_ARGS + " items");
        }
        List<String> result = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            Object item = list.get(i);
            if (item == null) {
                throw new IllegalArgumentException("args[" + i + "] must not be null");
            }
            String str = String.valueOf(item);
            if (str.length() > MAX_ARG_LENGTH || str.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("args[" + i + "] exceeds length limit or contains NUL");
            }
            result.add(str);
        }
        return List.copyOf(result);
    }
}
