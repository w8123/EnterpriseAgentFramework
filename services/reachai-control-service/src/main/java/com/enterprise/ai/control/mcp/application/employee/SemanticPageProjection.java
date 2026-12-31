package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.control.client.capability.CapabilitySemanticClient.Snapshot;
import com.enterprise.ai.control.mcp.application.port.PageSemanticDirectory;
import com.enterprise.ai.control.mcp.application.port.PageSemanticDirectory.Page;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Keep the cached Capability snapshot independent of the current Control page catalog. */
final class SemanticPageProjection {
    private final Map<String, Page> byKey = new LinkedHashMap<>();
    private final Map<String, Page> byRoute = new LinkedHashMap<>();

    private SemanticPageProjection(List<Page> pages) {
        for (var page : pages) {
            byKey.put(page.pageKey(), page);
            String route = page.routePattern();
            if (route != null && !route.isBlank()) byRoute.put(route, byRoute.containsKey(route) ? null : page);
        }
    }

    static Snapshot current(Snapshot raw, PageSemanticDirectory directory, Set<String> refs, boolean includeDomains) {
        var keys = new LinkedHashSet<String>();
        var routes = new LinkedHashSet<String>();
        if (includeDomains) for (var domain : raw.domains()) {
            if (domain.get("pageKeys") instanceof List<?> ids)
                for (var id : ids) if (id instanceof String text) keys.add(text);
        }
        var cards = new LinkedHashMap<String, Map<String, Object>>();
        for (var ref : refs) {
            var card = raw.cards().get(ref);
            if (card == null) continue;
            cards.put(ref, card);
            for (var collection : List.of("pageLocations", "displayItems")) {
                if (!(card.get(collection) instanceof List<?> locations)) continue;
                for (var row : locations) {
                    if (!(row instanceof Map<?, ?> location)) continue;
                    if (location.get("pageKey") instanceof String key) keys.add(key);
                    else if (location.get("routePath") instanceof String route) routes.add(route);
                }
            }
        }
        // One batched query at most. Bound the number of SQL variables for very large projects.
        int count = keys.size() + routes.size();
        var projection = new SemanticPageProjection(count == 0 ? List.of() : count <= 500
                ? directory.matching(raw.projectId(), raw.projectCode(), keys, routes)
                : directory.active(raw.projectId(), raw.projectCode()));
        cards.replaceAll((name, card) -> projection.card(card));
        return new Snapshot(raw.projectId(), raw.projectCode(), raw.revision(), false,
                includeDomains ? raw.domains().stream().map(projection::domain).toList() : List.of(),
                raw.glossary(), raw.objects(), raw.disputes(), cards);
    }

    private Map<String, Object> domain(Map<String, Object> domain) {
        if (!(domain.get("pageKeys") instanceof List<?> keys)) return domain;
        var result = new LinkedHashMap<>(domain);
        var routes = new LinkedHashSet<String>();
        if (domain.get("pageRoutes") instanceof List<?> external)
            for (var route : external) if (route instanceof String text) routes.add(text);
        for (var key : keys) {
            var page = byKey.get(key);
            if (page != null && page.routePattern() != null) routes.add(page.routePattern());
        }
        result.put("pageRoutes", List.copyOf(routes));
        return result;
    }

    private Map<String, Object> card(Map<String, Object> card) {
        if (card.get("displayItems") instanceof List<?> displays) {
            var visible = new ArrayList<Map<String,Object>>();
            for (var row : displays) {
                if (!(row instanceof Map<?,?> item)) continue;
                var key = item.get("pageKey");
                var page = key == null ? byRoute.get(item.get("routePath")) : byKey.get(key);
                if (key != null && page == null) continue;
                var safe = AssistantSemanticContext.select(item, List.of("key", "title", "component", "purpose",
                        "termKey", "object", "unit", "aggregation", "scope", "transform", "path", "usageKey",
                        "parameters", "contractHash", "pageKey", "routePath", "pageTitle"));
                if (page != null) {
                    safe.put("pageTitle", page.title());
                    safe.remove("routePath");
                    if (page.routePattern() != null) safe.put("routePath", page.routePattern());
                }
                visible.add(safe);
            }
            card = new LinkedHashMap<>(card);
            card.put("displayItems", visible);
        }
        if (!(card.get("pageLocations") instanceof List<?> locations) || locations.isEmpty()) return card;
        var projected = new ArrayList<Map<String, Object>>();
        for (var row : locations) {
            if (!(row instanceof Map<?, ?> location)) continue;
            var key = location.get("pageKey");
            var page = key == null ? byRoute.get(location.get("routePath")) : byKey.get(key);
            // Never switch an explicit reference to a different page that reused an old route.
            if (page == null && key != null) continue;
            var resolved = new LinkedHashMap<String, Object>();
            for (var field : List.of("breadcrumb", "cardTitle", "operationGuide"))
                if (location.get(field) != null) resolved.put(field, location.get(field));
            resolved.put("registered", page != null);
            if (page != null) {
                resolved.put("pageKey", page.pageKey());
                resolved.put("pageTitle", page.title());
                if (page.routePattern() != null) resolved.put("routePath", page.routePattern());
            } else if (location.get("routePath") != null) resolved.put("routePath", location.get("routePath"));
            projected.add(resolved);
        }
        var result = new LinkedHashMap<>(card);
        result.put("pageLocations", projected);
        return result;
    }
}
