package com.enterprise.ai.capability.semantic;

import com.enterprise.ai.capability.semantic.SemanticStore.Card;
import com.enterprise.ai.capability.semantic.SemanticStore.Project;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.capability.semantic.SemanticInput.*;

/** Project-owned inventory. Mapping is a source-level fact, never a permission or proof of execution. */
final class DisplayInventory {
    private final Project project;
    private final Map<String, Card> cards;
    private final SemanticUsageContracts contracts;
    private final Map<String, ObjectNode> terms;
    private final Set<String> targets = new HashSet<>();
    private final Set<String> disputes;
    private static final Set<String> STATUSES = Set.of("PENDING", "UNMAPPED", "COMPUTED", "MOCK", "STATIC",
            "CONFLICT", "MAPPED");
    private static final Set<String> PURPOSES = Set.of("VALUE", "TREND", "LIST", "SUMMARY", "YOY", "MOM", "TARGET");
    private static final Set<String> SOURCES = Set.of("USER", "PAGE", "TIME", "FIXED", "UPSTREAM", "DEFAULT");

    DisplayInventory(Project project, SemanticUsageContracts contracts, Map<String, Card> cards,
                     ArrayNode glossary, ArrayNode disputes) {
        this.project = project;
        this.cards = cards;
        this.contracts = contracts;
        this.terms = index(glossary, "key", 96);
        for (var term : glossary)
            if (term.hasNonNull("targetTermKey")) targets.add(term.get("targetTermKey").asText());
        this.disputes = ProjectSemanticService.disputedNames(disputes);
    }

    ArrayNode merge(ObjectNode request, boolean console, ObjectNode result) {
        var current = index(project.displayItems(), "key", 96);
        var submitted = index(list(request, "displayItems", 150), "key", 96);
        var updated = result.putArray("updatedDisplayKeys");
        var deleted = result.putArray("deletedDisplayKeys");
        var skipped = result.putArray("skippedLockedDisplayItems");
        var attesting = result.arrayNode();
        submitted.forEach((key, patch) -> {
            var old = current.get(key);
            if (!console && old != null && old.path("humanLocked").asBoolean()) {
                skipped.add(key);
                return;
            }
            if (patch.has("deleted")) {
                fields(patch, "key", "deleted");
                require(patch.get("deleted").isBoolean() && patch.get("deleted").asBoolean()
                        && request.has("expectedRevision"), "删除展示项需要当前 expectedRevision");
                if (current.remove(key) != null) deleted.add(key);
                return;
            }
            ObjectNode next = old == null ? patch.deepCopy() : old.deepCopy().setAll(patch);
            if (console && !patch.has("humanLocked")) next.put("humanLocked", true);
            lock(next, console);
            validate(next);
            if (mapped(next)) {
                // Changing a claim must not silently re-use an earlier page's evidence. A title-only
                // edit or lock toggle never renews a stale contract or field pin.
                boolean rebinding = patch.has("bindings") || old == null || !mapped(old);
                for (String field : List.of("termKey", "object", "unit", "purpose", "aggregation", "scope",
                        "pageKey", "routePath", "component", "sourceRevision", "transform"))
                    if (old != null && !old.path(field).equals(next.path(field))) rebinding = true;
                if (rebinding) {
                    require(patch.has("bindings") && patch.has("sourceRevision") && patch.has("evidence"),
                            "重新核对展示项需同时提交来源修订、绑定与证据");
                    attesting.add(next);
                }
            }
            current.put(key, next);
        });
        var verifier = verifier(attesting);
        for (var item : attesting) verifier.pin((ObjectNode) item);
        var oldItems = index(project.displayItems(), "key", 96);
        require(current.size() <= 5000, "displayItems");
        var locations = new HashSet<List<String>>();
        current.forEach((key, item) -> {
            if (!item.equals(oldItems.get(key))) updated.add(key);
            // A scoped page plus a stable component identifies an item; fixed dates and filter
            // values are not separate inventory entries.
            if (item.has("component") && (item.has("pageKey") || item.has("routePath")))
                require(locations.add(List.of(item.path("pageKey").asText(item.path("routePath").asText()),
                        item.path("component").asText(), item.path("purpose").asText(),
                        item.path("termKey").asText(), item.path("aggregation").asText(),
                        item.path("scope").asText())), "同一页面组件、用途与口径重复");
        });
        return result.arrayNode().addAll(current.values());
    }

    private static boolean mapped(JsonNode item) {
        return "MAPPED".equals(item.path("status").asText());
    }

    private static String identifier(JsonNode row, String key, int length) {
        String name = id(row, key, length);
        require(!Set.of("__proto__", "constructor", "prototype").contains(name), key);
        return name;
    }

    private void validate(ObjectNode row) {
        fields(row, "key", "title", "pageKey", "routePath", "pageTitle", "component", "module", "batch",
                "purpose", "termKey", "object", "unit", "aggregation", "scope", "transform", "formula",
                "sourceRevision", "humanLocked", "evidence", "status", "bindings");
        identifier(row, "key", 96);
        required(row, "title", 200);
        require(STATUSES.contains(required(row, "status", 16)), "displayItems.status");
        require(PURPOSES.contains(required(row, "purpose", 16)), "displayItems.purpose");
        optional(row, 300, "pageKey", "routePath", "pageTitle", "component", "module", "batch",
                "aggregation", "scope", "sourceRevision");
        optional(row, 160, "unit");
        optional(row, 600, "formula");
        row.fields().forEachRemaining(e -> require(!e.getValue().isNull(), "displayItems"));
        optionalEvidence(row);
        if (row.has("routePath")) {
            String route = row.get("routePath").asText();
            require((route.startsWith("/") || route.startsWith("#/")) && !route.contains("//")
                    && !route.contains("?") && !route.contains("\\") && route.chars().noneMatch(Character::isWhitespace),
                    "展示项路由只接受无查询参数的站内路径");
        }
        if (row.has("object")) identifier(row, "object", 96);
        if (row.has("termKey")) {
            var term = terms.get(identifier(row, "termKey", 96));
            require(term != null && "METRIC".equals(term.path("category").asText()), "展示项必须引用已登记指标");
        }
        if (!row.has("transform")) row.put("transform", "IDENTITY");
        String transform = required(row, "transform", 20);
        require(Set.of("IDENTITY", "PERCENT", "FORMULA").contains(transform), "displayItems.transform");
        if ("FORMULA".equals(transform)) required(row, "formula", 600);
        if (mapped(row)) {
            require("IDENTITY".equals(transform) && !row.has("formula") && row.has("termKey")
                    && row.has("sourceRevision") && row.has("evidence") && row.path("bindings").size() == 1,
                    "已映射展示项须有指标、来源修订、依据及单一直接取值路径");
        }
        var paths = new HashSet<List<String>>();
        for (var binding : list(row, "bindings", 12)) {
            fields(binding, "qualifiedName", "usageKey", "path", "parameters", "contractHash", "assetKind",
                    "evidence", "basisHash");
            String name = identifier(binding, "qualifiedName", QUALIFIED_NAME_LIMIT);
            if (binding.has("usageKey")) identifier(binding, "usageKey", 96);
            path(binding, "path", true);
            require(paths.add(List.of(name, binding.path("usageKey").asText(), binding.get("path").asText())),
                    "重复的展示项绑定");
            optionalEvidence(binding);
            for (String hash : List.of("contractHash", "basisHash"))
                if (binding.has(hash)) require(required(binding, hash, 64).matches("[0-9a-f]{64}"), hash);
            if (binding.has("assetKind")) require(Set.of("BUSINESS_METHOD", "HTTP_API").contains(
                    required(binding, "assetKind", 24)), "assetKind");
            var names = new HashSet<String>();
            for (var parameter : list(binding, "parameters", 32)) {
                fields(parameter, "name", "source", "description");
                require(names.add(argumentName(required(parameter, "name", 160))), "重复的展示项条件");
                require(SOURCES.contains(required(parameter, "source", 16)), "parameters.source");
                optional(parameter, 300, "description");
            }
        }
        require(row.toString().length() <= 16_000, "displayItems");
    }

    private DisplayBindings verifier(ArrayNode items) {
        var names = new LinkedHashSet<String>();
        for (var item : items) if (mapped(item)) names.add(item.at("/bindings/0/qualifiedName").asText());
        var selected = names.stream().filter(cards::containsKey).map(cards::get).toList();
        return new DisplayBindings(cards, terms, targets, disputes, contracts.current(project, selected));
    }

    // Rebuild in one pass from the same revision. Include unresolved links for impact analysis.
    void describe(ArrayNode items, ObjectNode result) {
        var verifier = verifier(items);
        var rows = result.putArray("displayItems");
        var index = result.putObject("displayIndex").put("projectId", project.id()).put("revision", project.revision());
        var byTerm = index.putObject("byTerm");
        var byCapability = index.putObject("byCapability");
        var byField = index.putObject("byField");
        int mapped = 0, stale = 0, conflicts = 0;
        for (var item : items) {
            var view = (ObjectNode) item.deepCopy();
            if (mapped(item)) verifier.refresh(view);
            switch (view.path("status").asText()) {
                case "MAPPED" -> mapped++;
                case "STALE" -> stale++;
                case "CONFLICT" -> conflicts++;
            }
            rows.add(view);
            var key = view.get("key");
            if (view.has("termKey")) byTerm.withArrayProperty(view.get("termKey").asText()).add(key);
            var seen = new HashSet<String>();
            var fields = new HashSet<List<String>>();
            for (var binding : view.path("bindings")) {
                String name = binding.get("qualifiedName").asText();
                String path = binding.get("path").asText();
                if (seen.add(name)) byCapability.withArrayProperty(name).add(key);
                if (fields.add(List.of(name, path))) byField.withObjectProperty(name).withArrayProperty(path).add(key);
            }
        }
        result.putObject("displayCoverage").put("known", !items.isEmpty()).put("total", items.size())
                .put("mapped", mapped).put("distinctMetrics", byTerm.size()).put("stale", stale).put("conflicts", conflicts);
    }

    void project(ArrayNode items, ObjectNode projectedCards) {
        var verifier = verifier(items);
        for (var item : items) {
            if (!mapped(item)) continue;
            var view = (ObjectNode) item.deepCopy();
            verifier.refresh(view);
            if (!mapped(view)) continue;
            var binding = view.at("/bindings/0");
            if (!(projectedCards.get(binding.get("qualifiedName").asText()) instanceof ObjectNode owner)) continue;
            var runtime = owner.withArrayProperty("displayItems").addObject();
            for (String key : List.of("key", "title", "pageKey", "routePath", "pageTitle", "component", "purpose",
                    "termKey", "object", "unit", "aggregation", "scope", "transform"))
                if (view.has(key)) runtime.set(key, view.get(key));
            for (String key : List.of("path", "usageKey", "contractHash", "parameters"))
                if (binding.has(key)) runtime.set(key, binding.get(key));
        }
    }
}
