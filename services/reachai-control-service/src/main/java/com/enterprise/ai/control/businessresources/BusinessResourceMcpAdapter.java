package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.common.capability.ProjectModuleCatalog.*;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Directory;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Item;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.port.McpPlatformBusinessResourcesPort;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Uses the same resource owner and actor as the console, without exposing import tokens or lifecycle changes. */
@Component
@RequiredArgsConstructor
class BusinessResourceMcpAdapter implements McpPlatformBusinessResourcesPort {
    private static final String UNASSIGNED = "~unassigned";
    private static final Set<String> ITEM_KEYS = Set.of("subjectType", "subjectId", "expectedRevision",
            "primaryModuleKey", "referenceModuleKeys");
    private final BusinessResourceDirectory directory;
    private final BusinessResourceGovernance governance;
    private final PlatformDelegatedRequestScope scope;

    @Override
    public ResponseEntity<?> invoke(PlatformAuthenticatedSession actor, String code, Operation op, Map<String, Object> input) {
        if (actor == null || !actor.hasResourcePermission(PlatformPermissions.PLATFORM_READ, "PROJECT", null, code))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权读取当前项目");
        boolean manage = actor.hasResourcePermission(PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, code);
        if (op != Operation.GET && !manage)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权维护当前项目");
        return scope.run(actor, request -> {
            var project = directory.project(code, manage);
            if (op == Operation.GET) return read(governance.enrich(directory.get(project)), input);
            Directory updated = switch (op) {
                case CREATE -> directory.create(project, new Create(text(input, "name"), description(input, "")));
                case UPDATE -> directory.update(project, text(input, "moduleKey"),
                        new Update(text(input, "name"), description(input, null), "ACTIVE", revision(input, 1)));
                case ASSIGN -> directory.assign(project, assignments(input));
                default -> throw new IllegalArgumentException("operation");
            };
            return ResponseEntity.ok(Map.of("projectCode", updated.projectCode(), "modules", updated.modules(),
                    "status", "APPLIED"));
        });
    }

    private static ResponseEntity<?> read(Directory view, Map<String, Object> input) {
        String key = input.containsKey("moduleKey") ? text(input, "moduleKey") : null;
        String type = input.containsKey("subjectType") ? type(input) : null;
        String stage = input.containsKey("stage") ? stage(input) : null;
        String keyword = input.containsKey("keyword") ? text(input, "keyword").toLowerCase(Locale.ROOT) : "";
        int page = input.containsKey("page") ? (int) number(input, "page", 1, Integer.MAX_VALUE) : 1;
        int size = input.containsKey("pageSize") ? (int) number(input, "pageSize", 1, 100) : 20;
        List<Item> matches = view.resources().stream()
                .filter(r -> inModule(r, key))
                .filter(r -> type == null || type.equals(r.subjectType()))
                .filter(r -> stage == null || stage.equals(r.stage()))
                .filter(r -> keyword.isEmpty() || (r.title() + " " + r.qualifiedName()).toLowerCase(Locale.ROOT).contains(keyword))
                .toList();
        long start = (long) (page - 1) * size;
        var slice = matches.stream().skip(start).limit(size).toList();
        var result = new java.util.LinkedHashMap<String, Object>(Map.of("projectCode", view.projectCode(),
                "canManage", view.canManage(), "modules", view.modules(), "resources", slice,
                "page", page, "pageSize", size, "total", matches.size(), "hasMore", start + size < matches.size()));
        if (view.release() != null) result.put("release", view.release());
        if (view.canManage() && view.moduleSuggestions() != null) {
            var visible = slice.stream().map(ModuleSuggestions.Subject::of).collect(java.util.stream.Collectors.toSet());
            var preview = view.moduleSuggestions();
            var groups = preview.groups().stream().map(g -> new ModuleSuggestions.Group(g.key(), g.name(),
                    g.moduleKey(), g.items().stream().filter(i -> visible.contains(
                    new ModuleSuggestions.Subject(i.subjectType(), i.subjectId()))).toList()))
                    .filter(g -> !g.items().isEmpty()).toList();
            result.put("moduleSuggestions", Map.of("groups", groups,
                    "unresolvedItems", preview.unresolvedItems().stream().filter(visible::contains).toList()));
        }
        return ResponseEntity.ok(result);
    }

    // Same discovery scope as the console. Agent module selection still uses primary ownership only.
    private static boolean inModule(Item item, String key) {
        if (key == null) return true;
        if (UNASSIGNED.equals(key)) return item.primaryModuleKey() == null || item.primaryModuleKey().isEmpty();
        return key.equals(item.primaryModuleKey()) || item.referenceModuleKeys().contains(key);
    }

    private static Assignments assignments(Map<String, Object> input) {
        if (!(input.get("items") instanceof List<?> items) || items.isEmpty() || items.size() > 100)
            throw new IllegalArgumentException("items");
        return new Assignments(items.stream().map(BusinessResourceMcpAdapter::assignment).toList());
    }

    private static Assignment assignment(Object value) {
        if (!(value instanceof Map<?, ?> item) || !item.keySet().equals(ITEM_KEYS)
                || !(item.get("referenceModuleKeys") instanceof List<?> refs) || refs.size() > 32
                || !refs.stream().allMatch(key -> key instanceof String s && !s.isBlank()))
            throw new IllegalArgumentException("items");
        String primary = item.get("primaryModuleKey") == null ? null : text(item, "primaryModuleKey");
        return new Assignment(type(item), number(item, "subjectId", 1, Long.MAX_VALUE), primary,
                refs.stream().map(String.class::cast).toList(), revision(item, 0));
    }

    private static String type(Map<?, ?> input) {
        String value = text(input, "subjectType");
        if (!Set.of("PAGE", "BUSINESS_METHOD", "HTTP_API").contains(value))
            throw new IllegalArgumentException("subjectType");
        return value;
    }

    private static String stage(Map<?, ?> input) {
        String value = text(input, "stage");
        if (!BusinessResourceGovernance.STAGES.contains(value))
            throw new IllegalArgumentException("stage");
        return value;
    }

    private static String text(Map<?, ?> input, String key) {
        if (input.get(key) instanceof String s && !s.isBlank()) return s;
        throw new IllegalArgumentException(key);
    }

    private static String description(Map<String, Object> input, String fallback) {
        if (input.getOrDefault("description", fallback) instanceof String value) return value;
        throw new IllegalArgumentException("description");
    }

    private static long revision(Map<?, ?> input, int min) {
        return number(input, "expectedRevision", min, Long.MAX_VALUE);
    }

    private static long number(Map<?, ?> input, String field, int min, long max) {
        Object raw = input.get(field);
        if (raw instanceof Integer || raw instanceof Long) {
            long number = ((Number) raw).longValue();
            if (number >= min && number <= max) return number;
        }
        throw new IllegalArgumentException(field);
    }
}
