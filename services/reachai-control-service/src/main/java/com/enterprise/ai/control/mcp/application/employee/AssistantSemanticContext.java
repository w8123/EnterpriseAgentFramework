package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.control.client.capability.CapabilitySemanticClient;
import com.enterprise.ai.control.client.capability.CapabilitySemanticClient.Snapshot;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.EmployeeSession;
import com.enterprise.ai.control.mcp.application.port.PageSemanticDirectory;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Optional descriptions only. Candidates, risk, schema and revision always come from the internal tool grant. */
@Component
class AssistantSemanticContext {
    private static final List<String> CARD_FIELDS = List.of("domainKey", "domainName", "summary", "coveredMetrics",
            "termKeys", "argHints", "fieldSemantics", "caveats", "pageLocations");
    private static final List<String> RESULT_FIELDS = List.of("fieldSemantics", "caveats", "pageLocations", "displayItems");
    private final CapabilitySemanticClient client;
    private final PageSemanticDirectory directory;
    private boolean metricSelection = true;
    private Set<String> metricProjects = Set.of();

    @org.springframework.beans.factory.annotation.Autowired
    void configureSelection(@org.springframework.beans.factory.annotation.Value("${REACHAI_METRIC_SELECTION_ENABLED:true}") boolean enabled,
                            @org.springframework.beans.factory.annotation.Value("${REACHAI_METRIC_SELECTION_PROJECTS:}") String projects) {
        metricSelection = enabled;
        metricProjects = java.util.Arrays.stream(projects.split(",")).map(String::strip)
                .filter(code -> !code.isEmpty()).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    MetricIndex index(Snapshot snapshot) {
        return snapshot != null && metricSelection && (metricProjects.isEmpty() || metricProjects.contains(snapshot.projectCode()))
                ? new MetricIndex(snapshot) : null;
    }
    private final Map<String, Snapshot> snapshots = Collections.synchronizedMap(new LinkedHashMap<>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Snapshot> eldest) { return size() > 16; }
    });

    AssistantSemanticContext(CapabilitySemanticClient client, PageSemanticDirectory directory) {
        this.client = client;
        this.directory = directory;
    }

    private static boolean isInterfaceKind(String kind) {
        return "CAPABILITY".equals(kind) || "HTTP_API".equals(kind);
    }

    Snapshot forSearch(EmployeeSession session, List<Map<String, Object>> visible) {
        var refs = new LinkedHashSet<String>();
        for (var item : visible) {
            var exposure = session.exposed().get(String.valueOf(item.get("name")));
            if (exposure != null && isInterfaceKind(exposure.tool().sourceKind().name()))
                refs.add(exposure.tool().sourceRef());
        }
        return load(session, refs, true);
    }

    private Snapshot load(EmployeeSession session, Set<String> refs, boolean includeDomains) {
        if (client == null || session.systems().size() != 1) return null;
        var access = session.systems().get(0).access();
        String code = access.projectCode();
        var known = snapshots.get(code);
        try {
            var result = client.snapshot(code, known == null ? null : known.projectId(), known == null ? null : known.revision());
            if (result == null || access.projectId() != null && result.projectId() != access.projectId()) return null;
            if (result.unchanged()) {
                return known != null && known.projectId() == result.projectId() && known.revision() == result.revision()
                        ? SemanticPageProjection.current(known, directory, refs, includeDomains) : null;
            }
            if (!code.equals(result.projectCode()) || result.cards() == null || result.domains() == null
                    || result.glossary() == null || result.disputes() == null) return null;
            snapshots.put(code, result);
            return SemanticPageProjection.current(result, directory, refs, includeDomains);
        } catch (RuntimeException unavailable) {
            // A failed metadata read must never turn an executed business write into a reported failure.
            LoggerFactory.getLogger(getClass()).debug("Business semantics unavailable for {}", code);
            return null;
        }
    }

    static Map<String, Object> card(Snapshot snapshot, String kind, String ref, String contractHash) {
        return card(snapshot, kind, ref, contractHash, new MetricIndex(snapshot), true);
    }

    /** Per-search lookup only. The permission-scoped cards, never dictionary membership, establish visibility. */
    static final class MetricIndex {
        final Map<Object,Map<String,Object>> terms = new LinkedHashMap<>();
        final Map<Object,List<String>> objects = new LinkedHashMap<>();
        final Set<Object> targets = new LinkedHashSet<>();
        MetricIndex(Snapshot snapshot) {
            if (snapshot == null) return;
            for (var term : snapshot.glossary()) if ("METRIC".equals(term.get("category"))) {
                terms.put(term.get("key"), term);
                if (term.get("targetTermKey") != null) targets.add(term.get("targetTermKey"));
            }
            for (var row : snapshot.objects()) {
                var labels = new java.util.ArrayList<String>();
                if (row.get("name") instanceof String name) labels.add(name);
                if (row.get("aliases") instanceof List<?> aliases)
                    for (var alias : aliases) if (alias instanceof String s) labels.add(s);
                objects.put(row.get("key"), labels);
            }
        }
    }

    static Map<String, Object> card(Snapshot snapshot, String kind, String ref, String contractHash,
                                    MetricIndex index, boolean trustedRead) {
        if (snapshot == null || !isInterfaceKind(kind) || ref == null) return Map.of();
        var raw = snapshot.cards().get(ref);
        var card = select(raw, CARD_FIELDS);
        boolean verified = raw != null && contractHash != null && contractHash.matches("[0-9a-f]{64}")
                && contractHash.equals(raw.get("ioContractHash"));
        if (verified) card.putAll(select(raw, List.of("accepts", "provides")));
        if (card.get("fieldSemantics") instanceof List<?> fields) {
            var retained = new java.util.ArrayList<Map<?,?>>();
            var metricPaths = new LinkedHashMap<Object, Map<?,?>>();
            for (var field : fields) {
                if (!(field instanceof Map<?,?> row)) continue;
                if (!row.containsKey("termKey")) { retained.add(row); continue; }
                if (!verified || !trustedRead) continue;
                if (index == null) { retained.add(row); continue; }
                var term = index.terms.get(row.get("termKey"));
                if (term == null || !(term.get("term") instanceof String label)) continue;
                var bound = new LinkedHashMap<Object,Object>(row);
                bound.put("metricName", label);
                if (term.get("aliases") instanceof List<?> aliases) bound.put("metricAliases", aliases);
                if (term.get("unit") != null) bound.putIfAbsent("unit", term.get("unit"));
                if (index.targets.contains(row.get("termKey"))) bound.put("targetMetric", true);
                if (index.objects.containsKey(row.get("object"))) bound.put("objectNames", index.objects.get(row.get("object")));
                retained.add(bound);
                metricPaths.put(row.get("path"), bound);
            }
            if (retained.isEmpty()) card.remove("fieldSemantics");
            else card.put("fieldSemantics", retained);
            if (!metricPaths.isEmpty()) {
                card.put("semanticRevision", snapshot.revision());
                if (raw.get("displayItems") instanceof List<?> displays) {
                    var uses = usages(snapshot, ref, contractHash);
                    var safe = new java.util.ArrayList<Map<String,Object>>();
                    for (var item : displays) {
                        if (!(item instanceof Map<?,?> row) || !contractHash.equals(row.get("contractHash"))
                                || !(row.get("key") instanceof String) || !"IDENTITY".equals(row.get("transform"))) continue;
                        var bound = metricPaths.get(row.get("path"));
                        if (bound == null || !bound.get("termKey").equals(row.get("termKey"))
                                || row.get("object") != null && !row.get("object").equals(bound.get("object"))
                                || row.get("unit") != null && !row.get("unit").equals(bound.get("unit"))
                                || row.get("usageKey") != null && uses.stream().noneMatch(u -> row.get("usageKey").equals(u.get("key"))))
                            continue;
                        var view = select(row, List.of("key", "title", "component", "purpose", "termKey",
                                "object", "unit", "aggregation", "scope", "transform", "path", "usageKey",
                                "pageKey", "routePath", "pageTitle"));
                        if (row.get("parameters") instanceof List<?> params)
                            view.put("parameters", params.stream().filter(Map.class::isInstance)
                                    .map(p -> select((Map<?,?>)p, List.of("name","source","description"))).toList());
                        safe.add(view);
                    }
                    if (!safe.isEmpty()) card.put("displayItems", safe);
                }
            }
        }
        return card;
    }

    /** Use the live, authorised invocation hash, never the semantic upload, to choose usable bindings. */
    static List<Map<String,Object>> usages(Snapshot snapshot, String ref, String contractHash) {
        if (snapshot == null || contractHash == null || !contractHash.matches("[0-9a-f]{64}")) return List.of();
        var source = snapshot.cards().get(ref);
        if (source == null || !(source.get("usages") instanceof List<?> rows)) return List.of();
        var valid = new java.util.ArrayList<Map<String,Object>>();
        for (var row : rows) {
            if (!(row instanceof Map<?,?> item) || !contractHash.equals(item.get("contractHash"))
                    || !(item.get("key") instanceof String key) || key.isBlank()
                    || !(item.get("title") instanceof String title) || title.isBlank()) continue;
            valid.add(select(item, List.of("key", "title", "aliases", "description", "fixedArgs", "requiredArgs",
                    "accepts", "provides")));
            if (valid.size() == 64) break;
        }
        return List.copyOf(valid);
    }

    static Map<String,Object> withUsages(Map<String,Object> card, List<Map<String,Object>> usages, String preferred) {
        if (usages.isEmpty()) return card;
        var copy = new LinkedHashMap<>(card);
        var ordered = usages.stream().sorted(java.util.Comparator.comparing(u -> !u.get("key").equals(preferred)))
                .toList();
        if (preferred != null && ordered.size() > 6) {
            // The session can bind only the usage definitions returned in this search.
            var projected = new java.util.ArrayList<>(ordered.subList(0, 6));
            ordered.stream().skip(6).filter(use -> use.containsKey("accepts") || use.containsKey("provides"))
                    .forEach(projected::add);
            ordered = projected;
        }
        copy.put("usages", ordered);
        if (copy.get("displayItems") instanceof List<?> displays) {
            var keys = ordered.stream().map(row -> row.get("key")).toList();
            copy.put("displayItems", displays.stream().filter(d -> d instanceof Map<?,?> row
                    && (row.get("usageKey") == null || keys.contains(row.get("usageKey")))).toList());
        }
        return copy;
    }

    Map<String, Object> callHints(EmployeeSession session, String kind, String ref, String hash) {
        if (!isInterfaceKind(kind) || ref == null) return Map.of();
        var snapshot = load(session, Set.of(ref), false);
        return verifiedHints(snapshot, card(snapshot, kind, ref, hash, index(snapshot), true));
    }

    static Map<String,Object> verifiedHints(Snapshot snapshot, Map<String,Object> card) {
        var hints = select(card, RESULT_FIELDS);
        var keys = MetricPerspectives.keys(hints, null);
        if (!keys.isEmpty()) {
            hints.put("metricTerms", snapshot.glossary().stream().filter(item -> "METRIC".equals(item.get("category"))
                    && keys.contains(item.get("key"))).map(item -> select(item, MetricPerspectives.FACT_FIELDS)).toList());
            hints.put("semanticRevision", snapshot.revision());
        }
        return hints;
    }

    static Map<String, Object> select(Map<?, ?> item, List<String> keys) {
        if (item == null) return Map.of();
        var selected = new LinkedHashMap<String, Object>();
        for (var key : keys) if (item.get(key) != null) selected.put(key, item.get(key));
        return selected;
    }

    static Map<String, String> termLabels(Snapshot snapshot) {
        if (snapshot == null) return Map.of();
        var index = new LinkedHashMap<String, String>();
        for (var entry : snapshot.glossary()) {
            if (!(entry.get("key") instanceof String key)) continue;
            var text = new StringBuilder();
            append(text, entry.get("term"));
            append(text, entry.get("aliases"));
            index.put(key, text.toString());
        }
        for (var object : snapshot.objects()) {
            var text = new StringBuilder();
            append(text, object.get("name"));
            append(text, object.get("aliases"));
            appendItems(text, object.get("identifiers"), List.of("name"));
            index.put("object/" + object.get("key"), text.toString());
        }
        return index;
    }

    record Identifier(String object, String identifier) {
        Map<String,String> view() { return Map.of("object", object, "identifier", identifier); }
    }

    static Set<Identifier> bindings(Map<?,?> card, String direction) {
        var result = new LinkedHashSet<Identifier>();
        addBindings(result, card, direction);
        if (card.get("usages") instanceof List<?> uses)
            for (var use : uses) if (use instanceof Map<?,?> row) addBindings(result, row, direction);
        return result;
    }

    private static void addBindings(Set<Identifier> result, Map<?,?> row, String direction) {
        if (row.get(direction) instanceof List<?> list)
            for (var item : list) if (item instanceof Map<?,?> entry && entry.get("object") instanceof String object
                    && entry.get("identifier") instanceof String identifier) result.add(new Identifier(object, identifier));
    }

    private static Set<String> objects(Map<?,?> card) {
        var keys = new LinkedHashSet<String>();
        for (String direction : List.of("accepts", "provides"))
            bindings(card, direction).forEach(id -> keys.add(id.object()));
        if (card.get("fieldSemantics") instanceof List<?> fields)
            for (var field : fields) if (field instanceof Map<?,?> row && row.get("object") instanceof String key)
                keys.add(key);
        return keys;
    }

    static String indexText(Map<?, ?> card, Map<String, String> labels) {
        if (card.isEmpty()) return "";
        var text = new StringBuilder();
        if (!labels.isEmpty()) for (var key : MetricPerspectives.keys(card, null)) {
            append(text, labels.get(key));
            if (text.length() >= 8192) break;
        }
        if (!labels.isEmpty()) for (String key : objects(card)) {
            append(text, labels.get("object/" + key));
            if (text.length() >= 8192) break;
        }
        if (!labels.isEmpty() && card.get("termKeys") instanceof List<?> keys) for (var key : keys) {
            append(text, labels.get(key));
            if (text.length() >= 8192) break;
        }
        appendItems(text, card.get("displayItems"), List.of("title", "pageTitle", "scope", "aggregation"));
        for (var key : List.of("domainName", "coveredMetrics", "summary")) append(text, card.get(key));
        appendItems(text, card.get("argHints"), List.of("name", "codeMap", "description"));
        appendItems(text, card.get("fieldSemantics"), List.of("label", "path", "unit"));
        appendItems(text, card.get("pageLocations"), List.of("pageTitle", "breadcrumb", "cardTitle"));
        return text.toString();
    }

    private static void appendItems(StringBuilder text, Object rows, List<String> keys) {
        if (rows instanceof List<?> list) for (Object row : list) {
            if (row instanceof Map<?, ?> item) for (String key : keys) append(text, item.get(key));
        }
    }

    private static void append(StringBuilder text, Object value) {
        if (value instanceof List<?> list) list.forEach(item -> append(text, item));
        else if (value instanceof Map<?, ?> codes) codes.forEach((k, v) -> {
            text.append(k).append(' ');
            append(text, v);
        });
        else if (value != null) text.append(value).append(' ');
    }

    static Map<String, Object> project(Snapshot snapshot, List<String> queries, List<Map<String, Object>> matches) {
        if (snapshot == null || snapshot.revision() == 0) return Map.of();
        var terms = new LinkedHashSet<>(AssistantCapabilityService.terms(String.join(" ", queries)));
        var domains = new LinkedHashSet<String>();
        var linked = new LinkedHashSet<String>();
        var linkedObjects = new LinkedHashSet<String>();
        var fieldMetrics = new LinkedHashSet<String>();
        var queryTerms = Set.copyOf(terms);
        for (var match : matches) {
            if (match.get("semanticCard") instanceof Map<?, ?> card) {
                linkedObjects.addAll(objects(card));
                fieldMetrics.addAll(MetricPerspectives.keys(card, null));
                terms.addAll(AssistantCapabilityService.terms(indexText(card, Map.of())));
                if (card.get("termKeys") instanceof List<?> keys)
                    for (var key : keys) if (key instanceof String text) linked.add(text);
                for (var key : List.of("domainKey", "domainName"))
                    if (card.get(key) instanceof String name) domains.add(name);
            }
        }
        linked.addAll(fieldMetrics);
        var glossary = java.util.stream.Stream.concat(
                snapshot.glossary().stream().filter(row -> linked.contains(row.get("key"))),
                snapshot.glossary().stream().filter(row -> !linked.contains(row.get("key"))
                        && !"METRIC".equals(row.get("category"))
                        && relevant(terms, row, "key", "term", "aliases", "codeMapping")))
                .limit(24).map(row -> select(row, MetricPerspectives.TERM_FIELDS))
                .toList();
        var decisions = snapshot.disputes().stream()
                .filter(row -> domains.contains(row.get("module")) || relevant(terms, row, "module", "title", "resolutionNote"))
                .limit(12).toList();
        var objects = java.util.stream.Stream.concat(
                snapshot.objects().stream().filter(row -> linkedObjects.contains(row.get("key"))),
                snapshot.objects().stream().filter(row -> !linkedObjects.contains(row.get("key"))
                        && relevant(queryTerms, row, "key", "name", "aliases", "summary", "identifiers")))
                .limit(24).map(row -> MetricPerspectives.visibleObject(row, matches))
                .toList();
        if (objects.isEmpty()) return Map.of("domains", snapshot.domains(), "glossary", glossary, "disputes", decisions);
        return Map.of("domains", snapshot.domains(), "glossary", glossary, "disputes", decisions, "objects", objects);
    }

    private static boolean relevant(Set<String> terms, Map<String, Object> row, String... fields) {
        for (String field : fields) {
            var words = AssistantCapabilityService.terms(Objects.toString(row.get(field), ""));
            if (!Collections.disjoint(terms, words)) return true;
        }
        return false;
    }
}
