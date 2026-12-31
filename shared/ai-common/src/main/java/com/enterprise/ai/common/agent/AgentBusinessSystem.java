package com.enterprise.ai.common.agent;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** A linked system exposes only published reads. Write grants are separate, versioned authorizations. */
public record AgentBusinessSystem(long projectId, String projectCode, AgentCapabilityScope scope) {
    private static final Set<String> FIELDS = Set.of("projectId", "projectCode", "scope");

    public AgentBusinessSystem {
        if (projectId <= 0 || scope == null || !scope.projectCode().equals(projectCode)
                || projectCode.chars().anyMatch(Character::isISOControl)
                || !scope.writes().isEmpty() || !"READ".equals(scope.follow())
                || scope.modules().values().stream().anyMatch(rule -> !"READ".equals(rule))
                || "ALL".equals(scope.mode()) && !scope.exclude().isEmpty()
                || scope.include().stream().anyMatch(key -> !operation(key))
                || scope.exclude().stream().anyMatch(key -> !operation(key))) throw invalid();
        if (scope.pins() != null) {
            for (var pin : scope.pins().entrySet()) {
                String key = pin.getKey();
                if (!operation(key) || pin.getValue().size() != 1 || scope.exclude().contains(key)
                        || "CUSTOM".equals(scope.mode()) && scope.modules().isEmpty()
                        && !scope.include().contains(key)) throw invalid();
            }
        }
    }

    public static void requireSourceVersion(JsonNode settings) {
        if (settings == null || !settings.has("sourceVersion")) throw invalid();
        var version = settings.get("sourceVersion");
        if (!version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() != 2
                || settings.has("ownerEnabled") && !settings.path("ownerEnabled").isBoolean()) throw invalid();
    }

    private static void validateSources(JsonNode settings) {
        if (settings != null && (settings.has("sourceVersion") || settings.has("ownerEnabled")
                || settings.has("systems") || settings.has("writeRequests"))) requireSourceVersion(settings);
    }

    public static boolean ownerEnabled(JsonNode settings) {
        validateSources(settings);
        return settings == null || settings.path("ownerEnabled").asBoolean(true);
    }

    /** Declaration for the target project's review. It grants no permission and never enters a read scope. */
    public record WriteRequest(long projectId, String projectCode, String sourceKind, String sourceRef) {}

    public static List<WriteRequest> writeRequests(JsonNode settings) {
        if (settings == null || !settings.has("writeRequests")) return List.of();
        var rows = settings.path("writeRequests");
        requireSourceVersion(settings);
        if (!rows.isArray()) throw invalidWrite();
        var result = new LinkedHashSet<WriteRequest>();
        for (var item : rows) {
            var id = item.path("projectId");
            var code = item.path("projectCode").textValue();
            var kind = item.path("sourceKind").textValue();
            var ref = item.path("sourceRef").textValue();
            if (!item.isObject() || item.size() != 4 || !id.isIntegralNumber() || !id.canConvertToLong()
                    || id.longValue() <= 0 || code == null || code.isBlank() || !code.equals(code.trim())
                    || code.chars().anyMatch(Character::isISOControl)
                    || !("CAPABILITY".equals(kind) || "HTTP_API".equals(kind))
                    || ref == null || ref.isBlank() || !ref.equals(ref.trim()) || ref.chars().anyMatch(Character::isISOControl)
                    || !result.add(new WriteRequest(id.longValue(), code, kind, ref))) throw invalidWrite();
        }
        return List.copyOf(result);
    }

    private static IllegalArgumentException invalidWrite() {
        return new IllegalArgumentException("请逐项核对关联项目写入声明，操作不可重复");
    }

    public static List<AgentBusinessSystem> read(JsonNode settings) {
        validateSources(settings);
        if (settings == null || !settings.has("systems")) return List.of();
        var systems = settings.get("systems");
        if (!systems.isArray() || systems.size() > 8) throw invalid();
        var ids = new HashSet<Long>();
        var codes = new HashSet<String>();
        var result = new ArrayList<AgentBusinessSystem>();
        for (var item : systems) {
            item.fieldNames().forEachRemaining(key -> { if (!FIELDS.contains(key)) throw invalid(); });
            var id = item.path("projectId");
            var code = item.path("projectCode").textValue();
            if (!id.isIntegralNumber() || !id.canConvertToLong() || !ids.add(id.longValue())
                    || code == null || !codes.add(code.toLowerCase(Locale.ROOT))) throw invalid();
            result.add(new AgentBusinessSystem(id.longValue(), code, AgentCapabilityScope.parse(item.path("scope"))));
        }
        return List.copyOf(result);
    }

    private static boolean operation(String key) {
        return key.startsWith("CAPABILITY:") && key.length() > "CAPABILITY:".length()
                || key.startsWith("HTTP_API:") && key.length() > "HTTP_API:".length();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("请核对业务系统和只读接口范围，系统不可重复，最多挂载 8 个系统");
    }
}
