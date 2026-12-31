package com.enterprise.ai.capability.semantic;

import com.enterprise.ai.capability.semantic.SemanticStore.Card;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Checks only explicitly uploaded AI fields. The glossary limits applicability, never establishes identity. */
final class MetricObjectChecks {
    private static final int LIMIT = 50;
    private final List<ObjectNode> reviews = new ArrayList<>();
    private final List<ObjectNode> filled = new ArrayList<>();
    private int reviewCount;
    private int filledCount;

    void inspect(Card card, Map<String, ObjectNode> metrics, boolean disputed) {
        var data = card.data();
        var bindings = disputed ? Map.<String, JsonNode>of() : unambiguousOutputs(data);
        for (var field : data.path("fieldSemantics")) {
            if (!field.has("termKey") || field.has("object")) continue;
            var metric = metrics.get(field.get("termKey").asText());
            if (metric == null) continue; // Rejected in the shared reference check.
            var applicable = metric.path("objectKeys");
            if (!field.has("scopePath")) {
                if (!applicable.isEmpty()) record(card, field, "VERIFY_SCOPE", null);
                continue;
            }
            // Match MetricEvidence's row boundary: the list element, or the response root for a scalar.
            String path = field.get("path").asText();
            int marker = path.indexOf("[].");
            String prefix = marker < 0 ? "" : path.substring(0, marker + 3);
            var output = marker == path.lastIndexOf("[].")
                    ? bindings.get(prefix + field.get("scopePath").asText()) : null;
            String object = output == null ? null : output.get("object").asText();
            if (object == null || !applicable.isEmpty() && !SemanticInput.strings(metric, "objectKeys", 64, 96).contains(object)) {
                record(card, field, "VERIFY_OBJECT", null);
                continue;
            }
            ((ObjectNode) field).put("object", object);
            record(card, field, "FILLED", object);
        }
    }

    private static Map<String, JsonNode> unambiguousOutputs(ObjectNode card) {
        var byPath = new HashMap<String, JsonNode>();
        // A conditional or usage-only output cannot attest the scope of a whole-card metric.
        for (var output : card.path("provides"))
            if (!output.has("whenField")) byPath.put(output.get("path").asText(), output);
        if (byPath.isEmpty()) return byPath;
        excludeConflicts(byPath, card);
        for (var usage : card.path("usages")) excludeConflicts(byPath, usage);
        return byPath;
    }

    private static void excludeConflicts(Map<String, JsonNode> byPath, JsonNode row) {
        for (var output : row.path("provides")) {
            String path = output.get("path").asText();
            var selected = byPath.get(path);
            if (selected != null && (output.has("whenField") || !output.get("object").equals(selected.get("object"))
                    || !output.get("identifier").equals(selected.get("identifier")))) byPath.remove(path);
        }
    }

    private void record(Card card, JsonNode field, String action, String object) {
        if (object == null) reviewCount++;
        else filledCount++;
        var entries = object == null ? reviews : filled;
        if (entries.size() == LIMIT) return;
        var item = card.data().objectNode().put("qualifiedName", card.name()).put("path", field.get("path").asText())
                .put("termKey", field.get("termKey").asText()).put("action", action);
        if (object != null) item.put("object", object);
        entries.add(item);
    }

    void appendTo(ObjectNode result) {
        if (reviewCount + filledCount == 0) return;
        var report = result.putObject("metricObjectChecks").put("reviewCount", reviewCount)
                .put("filledCount", filledCount).put("truncated", reviewCount + filledCount > LIMIT);
        var items = report.putArray("items").addAll(reviews);
        filled.stream().limit(LIMIT - items.size()).forEach(items::add);
    }
}
