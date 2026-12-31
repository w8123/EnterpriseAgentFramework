package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.control.client.capability.CapabilitySemanticClient.Snapshot;
import java.util.*;
import java.util.function.Predicate;

/** Project-local hints for discovery. Neither the perspective nor its words confer access. */
final class MetricPerspectives {
    static final List<String> FACT_FIELDS = List.of("key", "unit", "measureKind", "changeMode", "polarity", "targetTermKey");
    static final List<String> TERM_FIELDS = List.of("key", "term", "aliases", "category", "codeMapping",
            "definition", "unit", "measureKind", "changeMode", "polarity", "objectKeys");

    static Set<String> keys(Map<?,?> card, String object) {
        var keys = new LinkedHashSet<String>();
        if (card.get("fieldSemantics") instanceof List<?> fields) {
            for (var f : fields) {
                if (f instanceof Map<?,?> row && row.get("termKey") instanceof String key
                        && (object == null || object.equals(row.get("object")))) keys.add(key);
            }
        }
        return keys;
    }

    static Map<String,Object> visibleObject(Map<String,Object> row, List<Map<String,Object>> matches) {
        var view = AssistantSemanticContext.select(row, List.of("key","name","aliases","domainKey","summary","identifiers"));
        if (!(row.get("perspectives") instanceof List<?> perspectives)) return view;
        var metrics = new HashSet<String>();
        for (var tool : matches) {
            if ("READ".equals(tool.get("riskLevel")) && tool.get("semanticCard") instanceof Map<?,?> card)
                metrics.addAll(keys(card, (String) row.get("key")));
        }
        var projected = new ArrayList<Map<String,Object>>();
        for (var p : perspectives) {
            if (!(p instanceof Map<?,?> item) || !(item.get("metricKeys") instanceof List<?> terms)) continue;
            var allowed = terms.stream().filter(metrics::contains).toList();
            if (allowed.isEmpty()) continue;
            var copy = AssistantSemanticContext.select(item, List.of("key","name","aliases"));
            copy.put("metricKeys", allowed);
            projected.add(copy);
        }
        if (!projected.isEmpty()) view.put("perspectives", projected);
        return view;
    }

    record Selection(List<Integer> hits, int covered) {}

    // Only an explicit object and matching view can alter recall. Unknown angles keep ordinary hybrid ranking.
    static Selection select(Snapshot snapshot, List<String> topics, Map<String,Map<String,Object>> cards,
                            List<Integer> ranked, List<BusinessHybridSearch.Document> docs, int limit,
                            Predicate<String> authorisedRead) {
        var unchanged = new Selection(ranked, 0);
        if (snapshot == null || topics.isEmpty()) return unchanged;
        var requests = new LinkedHashMap<String,Set<String>>();
        for (var object : snapshot.objects()) {
            if (!(object.get("key") instanceof String key) || !(object.get("perspectives") instanceof List<?> perspectives)) continue;
            for (String topic : topics) {
                if (!mentions(topic, object)) continue;
                for (var p : perspectives) {
                    if (!(p instanceof Map<?,?> view) || !(view.get("metricKeys") instanceof List<?> metrics)
                            || !mentions(topic, view)) continue;
                    for (var metric : metrics) if (metric instanceof String id)
                        requests.computeIfAbsent(key, unused -> new LinkedHashSet<>()).add(id);
                }
            }
        }
        if (requests.isEmpty()) return unchanged;
        var first = new LinkedHashMap<String,Integer>();
        for (int i : ranked) first.putIfAbsent(docs.get(i).key(), i);
        for (int i = 0; i < docs.size(); i++) first.putIfAbsent(docs.get(i).key(), i);
        var candidates = new LinkedHashMap<String, Set<List<String>>>();
        first.forEach((name, i) -> {
            var card = cards.get(name);
            if (card == null || !card.containsKey("fieldSemantics") || !authorisedRead.test(name)) return;
            requests.forEach((object, metrics) -> {
                for (String field : keys(card, object)) if (metrics.contains(field))
                    candidates.computeIfAbsent(name, k -> new LinkedHashSet<>()).add(List.of(object, field));
            });
        });
        if (candidates.isEmpty()) return unchanged;
        // Prefer a single overview query covering multiple metrics. Preserve hybrid order for ties.
        var covered = new HashSet<List<String>>();
        var result = new LinkedHashSet<Integer>();
        int budget = Math.max(1, limit - (topics.size() - 1));
        while (result.size() < budget) {
            int best = 0;
            String choice = null;
            for (var e : candidates.entrySet()) {
                e.getValue().removeAll(covered);
                if (e.getValue().size() > best) {
                    best = e.getValue().size();
                    choice = e.getKey();
                }
            }
            if (choice == null) break;
            result.add(first.get(choice));
            covered.addAll(candidates.remove(choice));
        }
        for (int i : ranked) if (result.size() < limit) result.add(i);
        return new Selection(List.copyOf(result), covered.size());
    }

    private static boolean mentions(String query, Map<?,?> entity) {
        var text = query.toLowerCase(Locale.ROOT);
        for (String f : List.of("name","key"))
            if (entity.get(f) instanceof String s && !s.isBlank() && text.contains(s.toLowerCase(Locale.ROOT))) return true;
        return entity.get("aliases") instanceof List<?> aliases && aliases.stream().anyMatch(alias ->
                alias instanceof String s && !s.isBlank() && text.contains(s.toLowerCase(Locale.ROOT)));
    }
}
