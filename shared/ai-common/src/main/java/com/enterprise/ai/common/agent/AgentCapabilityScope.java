package com.enterprise.ai.common.agent;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** The published Agent can only narrow a project's employee catalog. Never infer a grant from display names. */
public record AgentCapabilityScope(String projectCode, String mode, String follow, Map<String, String> modules,
                                   Set<String> include, Set<String> exclude) {
    private static final Set<String> FIELDS = Set.of("projectCode", "mode", "follow", "modules", "include", "exclude");
    public static final String UNGROUPED = "ungrouped";

    public AgentCapabilityScope {
        if (!("ALL".equals(mode) || "CUSTOM".equals(mode))
                || !validFollow(follow) || modules == null || include == null || exclude == null
                || projectCode == null || projectCode.isBlank() || projectCode.length() > 128
                || !projectCode.equals(projectCode.trim()) || modules.size() > 2000
                || include.size() + exclude.size() > 20000 || !Collections.disjoint(include, exclude))
            throw invalid();
        modules.forEach((key, value) -> {
            if (!validText(key) || !(key.startsWith("module:") || key.matches("group:[1-9][0-9]*"))
                    || !validFollow(value)) throw invalid();
        });
        for (var set : List.of(include, exclude)) for (String key : set) {
            if (!validText(key) || !(key.startsWith("CAPABILITY:") || key.startsWith("WORKFLOW:")
                    || key.startsWith("PAGE:") || key.startsWith("ACTION:"))) throw invalid();
        }
        modules = Map.copyOf(modules);
        include = Set.copyOf(include);
        exclude = Set.copyOf(exclude);
    }

    private static boolean validText(String value) {
        return value != null && !value.isBlank() && value.length() <= 768
                && value.chars().noneMatch(Character::isISOControl);
    }

    private static boolean validFollow(String rule) { return "ALL".equals(rule) || "READ".equals(rule); }

    public static AgentCapabilityScope parse(JsonNode node) {
        if (node == null || node.isMissingNode()) return null;
        if (!node.isObject()) throw invalid();
        node.fieldNames().forEachRemaining(key -> { if (!FIELDS.contains(key)) throw invalid(); });
        Map<String, String> groups = new LinkedHashMap<>();
        if (node.has("modules") && !node.get("modules").isObject()) throw invalid();
        node.path("modules").fields().forEachRemaining(e -> groups.put(e.getKey(), e.getValue().textValue()));
        return new AgentCapabilityScope(node.path("projectCode").textValue(), node.path("mode").textValue(),
                node.has("follow") ? node.get("follow").textValue() : "ALL", groups,
                keys(node.path("include")), keys(node.path("exclude")));
    }

    private static Set<String> keys(JsonNode rows) {
        if (rows.isMissingNode()) return Set.of();
        if (!rows.isArray()) throw invalid();
        Set<String> keys = new LinkedHashSet<>();
        for (JsonNode key : rows) if (!key.isTextual() || !keys.add(key.textValue())) throw invalid();
        return keys;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("businessDiscovery.scope 能力范围无效，请核对项目、模块与单项选择");
    }

    public boolean usesModules() { return "CUSTOM".equals(mode) && !modules.isEmpty(); }

    public boolean permits(String project, String key, boolean readOnly, Collection<String> groupKeys) {
        if (!projectCode.equals(project)) return false;
        if ("ALL".equals(mode)) return "ALL".equals(follow) || readOnly;
        if (exclude.contains(key)) return false;
        if (include.contains(key)) return true;
        for (String group : groupKeys) {
            String rule = modules.get(group);
            if ("ALL".equals(rule) || readOnly && "READ".equals(rule)) return true;
        }
        return false;
    }

    public static String module(String key) {
        return key == null || key.isBlank() ? UNGROUPED : "module:" + key.trim();
    }

    public static String page(String pageKey) { return "PAGE:" + pageKey; }

    public static String action(String pageKey, String actionKey) {
        return "ACTION:" + pageKey.length() + ":" + pageKey + ":" + actionKey;
    }
}
