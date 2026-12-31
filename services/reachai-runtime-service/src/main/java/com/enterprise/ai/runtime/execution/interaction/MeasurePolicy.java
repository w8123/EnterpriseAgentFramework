package com.enterprise.ai.runtime.execution.interaction;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.LinkedHashSet;
import java.util.Set;

/** Measurement metadata is read only from the authorized result, never from model arguments.
 * _measures is keyed by itemsPath + row pointer. A declared contract is closed by default.
 */
public final class MeasurePolicy {
    private MeasurePolicy() {}
    public record Decision(boolean comparable, boolean additive, String unit) {}
    private static final Decision DETAIL = new Decision(false, false, null);

    public static boolean consistent(JsonNode rows) {
        try { return dimensions(rows, null).size() <= 1; }
        catch (IllegalArgumentException missing) { return false; }
    }

    private static Set<String> dimensions(JsonNode rows, String requested) {
        var paths = new LinkedHashSet<String>();
        if (requested != null) paths.add(requested);
        for (var row : rows) {
            row.fieldNames().forEachRemaining(key -> {
                if (key.matches("(?i)(.*[_-])?(unit|uom|currency|currencyCode|unitCode|unitName|币种|单位)|.*(Unit|Currency|Uom|单位|币种)(Name|Code)?"))
                    paths.add("/" + key);
            });
        }
        var units = new LinkedHashSet<String>();
        for (var path : paths) {
            for (var row : rows) {
                var value = row.at(path);
                if (!value.isTextual() || value.asText().isBlank() || value.asText().length() > 24
                        || value.asText().chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException();
                units.add(value.asText().strip());
            }
        }
        return units;
    }

    /** A conversion requires an explicit result-side factor for every source unit, including
     * the target. Change the measure and its displayed unit together, or leave all rows intact. */
    public static JsonNode normalize(JsonNode data, JsonNode spec, JsonNode rows) {
        var contract = data.path("_measures");
        if (!contract.isObject() || !rows.isArray() || rows.size() < 2) return rows;
        try {
            var result = rows.deepCopy();
            var converted = new LinkedHashSet<String>();
            var units = new LinkedHashSet<String>();
            for (var column : spec.path("columns")) {
                String path = ReadPaths.metricPointer(column, "path", rows);
                var rule = contract.path(spec.path("itemsPath").asText("") + path);
                if (!rule.has("factors") || !converted.add(path)) continue;
                String key = ReadPaths.pointer(rule,"unitPath");
                String unit = rule.path("unit").textValue();
                if (!rule.path("comparable").isBoolean() || !rule.path("comparable").booleanValue()
                        || unit == null || unit.isBlank() || unit.length() > 24 || unit.chars().anyMatch(Character::isISOControl)
                        || !key.matches("/[\\p{L}_][\\p{L}0-9_-]*") || !path.matches("/[\\p{L}_][\\p{L}0-9_-]*")
                        || !rule.path("factors").path(unit).isNumber()
                        || rule.path("factors").path(unit).decimalValue().compareTo(java.math.BigDecimal.ONE) != 0)
                    return rows;
                if (spec.has("unitPath") && !key.equals(ReadPaths.pointer(spec,"unitPath"))) return rows;
                units.add(key);
                for (int i=0; i<rows.size(); i++) {
                    JsonNode row = rows.get(i);
                    if (!row.at(key).isTextual() || !row.at(path).isNumber()) return rows;
                    var factor = rule.path("factors").path(row.at(key).asText());
                    if (!factor.isNumber() || factor.decimalValue().signum() <= 0) return rows;
                    var value = row.at(path).decimalValue().multiply(factor.decimalValue());
                    if (value.precision() > 120 || Math.abs((long)value.scale()) > 120) return rows;
                    var output = (com.fasterxml.jackson.databind.node.ObjectNode) result.get(i);
                    output.put(path.substring(1), value);
                    output.put(key.substring(1), unit);
                }
            }
            if (converted.isEmpty() || units.size() != 1) return rows;
            for (var column : spec.path("columns")) {
                String path = column.path("path").asText();
                if (!converted.contains(path) && rows.get(0).at(path).isNumber()) return rows;
            }
            return consistent(result) ? result : rows;
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            return rows;
        }
    }

    public static Decision decide(JsonNode data, JsonNode spec, JsonNode rows, String path, String label) {
        try {
            String requested = spec.has("unitPath") ? ReadPaths.pointer(spec,"unitPath") : null;
            if ("".equals(requested)) return DETAIL;
            var contract = data.path("_measures");
            if (!contract.isMissingNode()) {
                var rule = contract.path(spec.path("itemsPath").asText("") + path);
                if (!rule.isObject() || !rule.path("comparable").isBoolean() || !rule.path("comparable").booleanValue())
                    return DETAIL;
                String defined = rule.has("unitPath") ? ReadPaths.pointer(rule,"unitPath") : null;
                if (requested != null && !requested.equals(defined)) return DETAIL;
                var units = dimensions(rows, defined);
                if (units.size() > 1) return DETAIL;
                String unit = units.stream().findFirst().orElse(null);
                if (rule.has("unit")) {
                    if (!rule.path("unit").isTextual()) return DETAIL;
                    String fixed = rule.path("unit").textValue();
                    if (!fixed.matches("[^\\p{Cntrl}]{1,24}") || fixed.isBlank() || unit != null && !unit.equals(fixed)) return DETAIL;
                    unit = fixed;
                }
                return new Decision(true, rule.path("additive").isBoolean() && rule.path("additive").booleanValue(),unit);
            }
            // Legacy scalar results: veto ambiguous identifiers, ratios and conflicting or absent dimensions.
            var units = dimensions(rows, requested);
            if (units.size() > 1 || units.stream().anyMatch(u -> Set.of("%","％","‰","bps").contains(u))
                    || path.matches(".*(?:Id|ID|Code|Rate|Ratio|Percent|Average|Avg|Index)$|(?i).*[/_-](id|ref|code|rate|ratio|percent|average|avg|index)$")
                    || label.matches(".*(编号|标识|编码|比率|平均|比例|百分|%|率|单价|均值).*")) return DETAIL;
            // Arbitrary model-selected columns are not proof of an additive measure.
            // Unitless measures must opt in through the result contract.
            if (units.isEmpty() || dimensions(rows, null).isEmpty()) return DETAIL;
            return new Decision(true, true, units.iterator().next());
        } catch (IllegalArgumentException invalid) {
            return DETAIL;
        }
    }
}
