package com.enterprise.ai.common.sandbox;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Optional, immutable Skill package extension. It describes requirements, never grants execution. */
public final class SkillRuntimeManifest {
    public static final String FILE = "reachai-sandbox.json";
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private static final Set<String> TYPES = Set.of("string", "file", "number", "integer", "boolean", "array", "object", "files");
    private SkillRuntimeManifest() {}

    public static JsonNode read(byte[] bytes, List<String> scripts) {
        if (bytes == null) return null;
        require(bytes.length > 0 && bytes.length <= 32768, "大小应在 1 到 32768 字节之间");
        JsonNode root;
        try {
            root = JSON.readTree(bytes);
        } catch (IOException ex) {
            throw new IllegalArgumentException(FILE + " JSON 格式无效");
        }
        fields(root, Set.of("required", "entrypoints"));
        require(root.has("required") || root.has("entrypoints"), "需提供 required 或 entrypoints");
        if (root.has("required")) {
            JsonNode deps = root.get("required");
            require(deps.isArray() && deps.size() <= 64, "required 应为组件 ID 数组，最多 64 项");
            var ids = new HashSet<String>();
            for (JsonNode dep : deps) {
                require(dep.isTextual() && dep.asText().matches("[a-z0-9][a-z0-9._-]{0,63}")
                        && ids.add(dep.asText()), "组件 ID 无效或重复");
            }
        }
        if (root.has("entrypoints")) {
            JsonNode items = root.get("entrypoints");
            require(items.isArray() && items.size() <= 32, "entrypoints 应为数组，最多 32 项");
            var paths = new HashSet<String>();
            for (JsonNode item : items) {
                fields(item, Set.of("path", "steps", "inputs", "outputs"));
                String path = checkedScript(item.path("path"), scripts);
                require(paths.add(path), "入口不能重复");
                if (item.has("steps")) {
                    JsonNode steps = item.get("steps");
                    require(steps.isArray() && !steps.isEmpty() && steps.size() <= 6, "steps 应列出 1 至 6 个顺序执行的脚本");
                    for (JsonNode step : steps) checkedScript(step, scripts);
                    require(path.equals(steps.get(steps.size() - 1).asText()), "steps 最后一步必须为入口脚本");
                }
                for (String key : List.of("inputs", "outputs")) {
                    if (!item.has(key)) continue;
                    JsonNode values = item.get(key);
                    require(values.isObject() && values.size() <= 64, key + " 应为字段类型映射");
                    values.fields().forEachRemaining(field -> {
                        require(field.getKey().matches("[a-zA-Z][a-zA-Z0-9_]{0,63}"), key + " 字段名不合法");
                        require(field.getValue().isTextual() && TYPES.contains(
                                field.getValue().asText().toLowerCase(java.util.Locale.ROOT)), key + " 包含不支持的字段类型");
                    });
                }
            }
        }
        return root;
    }

    private static String checkedScript(JsonNode item, List<String> scripts) {
        String path = item.asText("");
        require(item.isTextual() && path.matches("scripts/.+\\.(py|js|cjs|mjs|sh)") && scripts.contains(path),
                "只能引用包内 scripts 目录下已登记的 Python、Node.js 或 Shell 脚本");
        return path;
    }

    private static void fields(JsonNode node, Set<String> allowed) {
        require(node != null && node.isObject(), "需要 JSON 对象");
        node.fieldNames().forEachRemaining(key -> require(allowed.contains(key), "包含未支持的配置字段"));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(FILE + " " + message);
    }
}
