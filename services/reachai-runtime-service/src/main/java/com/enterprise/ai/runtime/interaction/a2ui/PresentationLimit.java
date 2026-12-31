package com.enterprise.ai.runtime.interaction.a2ui;

import com.enterprise.ai.runtime.execution.interaction.MeasurePolicy;
import com.enterprise.ai.runtime.execution.interaction.ReadPaths;
import com.fasterxml.jackson.databind.JsonNode;

/** Only a verified limitation of the selected records permits a partial result. */
public enum PresentationLimit {
    SINGLE_ROW("只有一条记录，已展示明细。"),
    MEASURE("计量口径无法核实或不支持相加，已展示可核实的明细。"),
    COMPARISON("数据不足以安全比较，已保留明细。"),
    DUPLICATE_LABEL("分类名称重复，已保留明细。");

    private final String notice;
    PresentationLimit(String notice) { this.notice = notice; }
    public String notice() { return notice; }

    static PresentationLimit inspect(JsonNode data, JsonNode spec, boolean chart, boolean total) {
        if (data == null || (!chart && !total) || spec.hasNonNull("view")) return null;
        JsonNode rows = data.at(spec.path("itemsPath").asText(""));
        if (rows.isObject()) rows = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode().add(rows);
        if (!rows.isArray() || rows.isEmpty()) return null;
        if (spec.hasNonNull("unitPath")) {
            String unit = ReadPaths.pointer(spec, "unitPath");
            if (unit.isEmpty()) return null;
            boolean present = false;
            for (var row : rows) {
                var field = row.at(unit);
                if (!field.isMissingNode() && !field.isNull() && !field.isTextual()) return null;
                present |= field.isTextual();
            }
            if (!present) return null;
        }
        // A missing, hidden, non-numeric or ambiguous pointer is a planning error.
        if (chart) {
            String key = spec.path("labelPath").asText("");
            String value = spec.path("valuePath").asText("");
            if (key.equals(value) || column(spec, key) == null || !numeric(rows, spec, value)) return null;
        }
        if (total && !numeric(rows, spec, spec.path("sumPath").asText(""))) return null;
        if (rows.size() == 1) return SINGLE_ROW;
        JsonNode normalized = MeasurePolicy.normalize(data, spec, rows);
        if (total) {
            String path = spec.path("sumPath").textValue();
            if (!MeasurePolicy.decide(data, spec, normalized, path, column(spec, path)).additive()) return MEASURE;
        }
        if (chart) {
            String path = spec.path("valuePath").textValue();
            if (!MeasurePolicy.consistent(normalized)
                    || !MeasurePolicy.decide(data, spec, normalized, path, column(spec, path)).comparable())
                return COMPARISON;
            var labels = new java.util.HashSet<String>();
            for (var row : normalized) {
                if (!labels.add(row.at(spec.path("labelPath").textValue()).asText().strip())) return DUPLICATE_LABEL;
            }
        }
        return null;
    }

    private static boolean numeric(JsonNode rows, JsonNode spec, String path) {
        if (column(spec, path) == null) return false;
        for (var row : rows) if (!row.at(path).isNumber()) return false;
        return true;
    }

    private static String column(JsonNode spec, String path) {
        if (path.isEmpty()) return null;
        String label = null;
        for (var c : spec.path("columns")) {
            if (!path.equals(c.path("path").textValue())) continue;
            if (label != null) return null;
            label = c.path("label").textValue();
        }
        return label;
    }
}
