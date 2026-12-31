package com.enterprise.ai.control.capability;

import com.enterprise.ai.control.client.capability.CapabilitySemanticClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.port.McpPlatformSemanticPort;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
class ProjectSemanticMcpAdapter implements McpPlatformSemanticPort {
    private final CapabilitySemanticClient client;
    private final PlatformDelegatedRequestScope scope;

    @Override
    public ResponseEntity<?> get(PlatformAuthenticatedSession actor, String code, Map<String, Object> query) {
        admit(actor, code, PlatformPermissions.PLATFORM_READ);
        if (query.containsKey("displayInventory") && !(query.get("displayInventory") instanceof Boolean))
            throw new IllegalArgumentException("displayInventory");
        if (Boolean.TRUE.equals(query.get("displayInventory"))) return inventory(code, query);
        String name = text(query, "qualifiedName");
        return ResponseEntity.ok(client.get(code, name == null ? null : List.of(name), text(query, "module"),
                text(query, "keyword"), number(query, "page", 1), number(query, "pageSize", 20), null));
    }

    private ResponseEntity<?> inventory(String code, Map<String, Object> query) {
        if (query.containsKey("qualifiedName") || query.containsKey("module") || query.containsKey("keyword"))
            throw new IllegalArgumentException("项目展示项盘点不能按能力、板块或关键词筛选");
        int page = number(query, "page", 1);
        int size = number(query, "pageSize", 20);
        if (size > 150) throw new IllegalArgumentException("pageSize");
        var overview = client.get(code, null, null, null, 1, 0, null);
        if (!code.equals(overview.get("projectCode")) || !(overview.get("projectId") instanceof Number)
                || !(overview.get("revision") instanceof Number) || !(overview.get("displayItems") instanceof List<?> items))
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "无法确认展示项清单或项目版本");
        int start = (int) Math.min((long) (page - 1) * size, items.size());
        var result = new LinkedHashMap<String, Object>();
        for (String key : List.of("projectCode", "projectId", "revision", "displayCoverage"))
            if (overview.containsKey(key)) result.put(key, overview.get(key));
        result.put("page", page);
        result.put("pageSize", size);
        result.put("total", items.size());
        result.put("displayItems", items.subList(start, Math.min(items.size(), start + size)));
        return ResponseEntity.ok(result);
    }

    @Override
    public ResponseEntity<?> upsert(PlatformAuthenticatedSession actor, String code, Map<String, Object> input) {
        admit(actor, code, PlatformPermissions.PLATFORM_WRITE);
        var command = new LinkedHashMap<String, Object>();
        for (String field : List.of("domains", "glossary", "objects", "disputes", "cards", "displayItems"))
            if (input.containsKey(field)) command.put(field, input.get(field));
        if (command.isEmpty()) throw new IllegalArgumentException("请提供至少一类业务语义");
        for (String field : List.of("expectedRevision", "preview"))
            if (input.containsKey(field)) command.put(field, input.get(field));
        command.put("source", "AI");
        try {
            return scope.run(actor, request -> ResponseEntity.ok(client.upsert(code, command)));
        } catch (FeignException.BadRequest invalid) {
            throw new IllegalArgumentException("请检查项目、能力标识与业务语义字段");
        }
    }

    private static void admit(PlatformAuthenticatedSession actor, String code, String permission) {
        if (actor == null || !actor.hasResourcePermission(permission, "PROJECT", null, code))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "project permission is required");
    }

    private static String text(Map<String, Object> query, String field) {
        if (!query.containsKey(field)) return null;
        if (query.get(field) instanceof String value && !value.isBlank()) return value;
        throw new IllegalArgumentException(field);
    }

    private static int number(Map<String, Object> query, String field, int fallback) {
        if (!query.containsKey(field)) return fallback;
        if (query.get(field) instanceof Number value && value.intValue() > 0 && value.doubleValue() == value.intValue())
            return value.intValue();
        throw new IllegalArgumentException(field);
    }
}
