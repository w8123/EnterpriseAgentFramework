package com.enterprise.ai.common.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.*;

/** The published Agent can only narrow a project's employee catalog. Never infer a grant from display names. */
public record AgentCapabilityScope(String projectCode, String mode, String follow, Map<String, String> modules,
                                   Set<String> include, Set<String> exclude,
                                   @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, String> writes,
                                   @JsonInclude(JsonInclude.Include.NON_NULL) Map<String, List<String>> pins) {
    private static final Set<String> FIELDS = Set.of("projectCode", "mode", "follow", "modules", "include", "exclude", "writes", "pins");
    public static final String PROJECT_MODULE = "project-module:";
    public static final String UNGROUPED = "ungrouped";

    public AgentCapabilityScope(String projectCode, String mode, String follow, Map<String, String> modules,
                                Set<String> include, Set<String> exclude) {
        this(projectCode, mode, follow, modules, include, exclude, Map.of(), null);
    }

    public AgentCapabilityScope {
        if (!("ALL".equals(mode) || "CUSTOM".equals(mode))
                || !validFollow(follow) || modules == null || include == null || exclude == null
                || projectCode == null || projectCode.isBlank() || projectCode.length() > 128
                || !projectCode.equals(projectCode.trim()) || modules.size() > 2000
                || include.size() + exclude.size() > 20000 || !Collections.disjoint(include, exclude))
            throw invalid();
        modules.forEach((key, value) -> {
            if (!validText(key) || !key.startsWith(PROJECT_MODULE) || key.substring(PROJECT_MODULE.length()).isBlank()
                    || !validFollow(value)) throw invalid();
        });
        for (var set : List.of(include, exclude)) for (String key : set) {
            if (!validKey(key)) throw invalid();
        }
        writes = writes == null ? Map.of() : Map.copyOf(writes);
        if (!include.containsAll(writes.keySet())) throw invalid();
        writes.forEach((key, version) -> {
            if (!(key.startsWith("CAPABILITY:") || key.startsWith("HTTP_API:") || key.startsWith("WORKFLOW:"))
                    || !validVersion(version)) throw invalid();
        });
        if (pins != null) {
            if (pins.size() > 20000) throw invalid();
            var versions = new TreeMap<String, List<String>>();
            pins.forEach((key, values) -> {
                if (!validKey(key) || values == null || values.isEmpty()
                        || values.stream().anyMatch(value -> !validVersion(value))) throw invalid();
                versions.put(key, values.stream().distinct().sorted().toList());
            });
            pins = Collections.unmodifiableMap(versions);
        }
        modules = Map.copyOf(modules);
        include = Set.copyOf(include);
        exclude = Set.copyOf(exclude);
    }

    private static boolean validKey(String key) {
        return validText(key) && (key.startsWith("CAPABILITY:") || key.startsWith("HTTP_API:")
                || key.startsWith("WORKFLOW:") || key.startsWith("PAGE:") || key.startsWith("ACTION:"));
    }

    private static boolean validVersion(String value) {
        return value != null && value.length() == 64
                && value.chars().allMatch(c -> c >= '0' && c <= '9' || c >= 'a' && c <= 'f');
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
        Map<String, String> writes = new LinkedHashMap<>();
        if (node.has("writes") && !node.get("writes").isObject()) throw invalid();
        node.path("writes").fields().forEachRemaining(e -> {
            if (!e.getValue().isTextual()) throw invalid();
            writes.put(e.getKey(), e.getValue().textValue());
        });
        Map<String, List<String>> pins = new LinkedHashMap<>();
        if (node.has("pins") && !node.get("pins").isObject()) throw invalid();
        node.path("pins").fields().forEachRemaining(e -> pins.put(e.getKey(), List.copyOf(keys(e.getValue()))));
        return new AgentCapabilityScope(node.path("projectCode").textValue(), node.path("mode").textValue(),
                node.has("follow") ? node.get("follow").textValue() : "ALL", groups,
                keys(node.path("include")), keys(node.path("exclude")), writes, node.has("pins") ? pins : null);
    }

    public static AgentCapabilityScope selection(JsonNode settings, String project) {
        var scope = parse(settings.path("scope"));
        if (scope == null) return new AgentCapabilityScope(project, "ALL", "ALL", Map.of(), Set.of(), Set.of());
        if (!scope.projectCode().equals(project)) throw invalid();
        return scope;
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

    public boolean usesModules() { return pins == null && "CUSTOM".equals(mode) && !modules.isEmpty(); }

    /** An empty snapshot denies everything. Only draft selections can be evaluated without pins. */
    public AgentCapabilityScope withPins(Map<String, List<String>> snapshot) {
        return new AgentCapabilityScope(projectCode, mode, follow, modules, include, exclude, writes, snapshot);
    }

    /** Do not send expansion rules with a frozen grant. */
    public AgentCapabilityScope execution() {
        return pins == null ? this : new AgentCapabilityScope(projectCode, "CUSTOM", "READ", Map.of(),
                Set.of(), Set.of(), Map.of(), pins);
    }

    public boolean permits(String project, String key, boolean readOnly, Collection<String> groupKeys, String version) {
        if (pins == null) return permits(project, key, readOnly, groupKeys);
        return projectCode.equals(project) && version != null && pins.getOrDefault(key, List.of()).contains(version);
    }

    public boolean permits(String project, String key, boolean readOnly, Collection<String> groupKeys) {
        if (pins != null || !projectCode.equals(project)) return false;
        if ("ALL".equals(mode)) return "ALL".equals(follow) || readOnly;
        if (exclude.contains(key)) return false;
        if (include.contains(key)) return true;
        for (String group : groupKeys) {
            String rule = modules.get(group);
            if ("ALL".equals(rule) || readOnly && "READ".equals(rule)) return true;
        }
        return false;
    }

    public static String page(String pageKey) { return "PAGE:" + pageKey; }

    public static String action(String pageKey, String actionKey) {
        return "ACTION:" + pageKey.length() + ":" + pageKey + ":" + actionKey;
    }
}
