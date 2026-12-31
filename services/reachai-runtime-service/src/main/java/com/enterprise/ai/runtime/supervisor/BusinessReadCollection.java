package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.analytics.VerifiedReadPages;
import com.enterprise.ai.common.analytics.VerifiedReadPages.Continuation;
import com.enterprise.ai.runtime.execution.interaction.MeasurePolicy;
import com.enterprise.ai.runtime.execution.interaction.ReadPaths;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Bounded, opt-in collection reads. Neither the model nor a response can choose another call target. */
final class BusinessReadCollection {
    private BusinessReadCollection() {}
    static final int PAGE_LIMIT = VerifiedReadPages.PAGE_LIMIT;
    private static final List<String> OPERATIONS = List.of("LIST", "COUNT", "GROUP_COUNT", "DISTINCT_COUNT", "SUM");

    static Map<String,Object> schema() {
        return Map.of("type", "object", "description",
                "Only for a pinned local READ when ALL matching pages are needed. Pass page 1 and size 1–100 in arguments. "
                        + "For a count alone prefer the business total. field is an exact row key for grouping, distinct count or additive sum.",
                "properties", Map.of("operation", Map.of("type", "string", "enum", OPERATIONS),
                        "field", Map.of("type", "string", "maxLength", 64),
                        "maxPages", Map.of("type", "integer", "minimum", 1, "maximum", PAGE_LIMIT)),
                "required", List.of("operation"), "additionalProperties", false);
    }

    record Request(String operation, String field, int maxPages) {}
    record Result(Map<String,Object> output, Map<String,Object> coverage, boolean complete) {}
    static Request request(Object raw) {
        if (raw == null) return null;
        if (!(raw instanceof Map<?,?> m) || !Set.of("operation", "field", "maxPages").containsAll(m.keySet())
                || !(m.get("operation") instanceof String op) || !OPERATIONS.contains(op))
            throw invalid();
        boolean needsField = !op.equals("LIST") && !op.equals("COUNT");
        if (needsField != m.containsKey("field") || needsField && (!(m.get("field") instanceof String field)
                || !field.matches("[\\p{L}_][\\p{L}0-9_-]{0,63}"))) throw invalid();
        long pages = m.containsKey("maxPages") ? integer(m.get("maxPages"), -1) : PAGE_LIMIT;
        if (pages < 1 || pages > PAGE_LIMIT || needsField && ReadPaths.privateName((String)m.get("field"))) throw invalid();
        return new Request(op, (String)m.get("field"), (int)pages);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Check collection.operation, field and maxPages. Do not guess missing fields.");
    }

    private static long integer(Object value, long fallback) {
        if (!(value instanceof Number number)) return fallback;
        try { return new BigDecimal(number.toString()).longValueExact(); }
        catch (NumberFormatException | ArithmeticException e) { return fallback; }
    }

    static Result collect(ObjectMapper json, Request query, Map<String,Object> schema, Map<String,Object> args,
                          Map<String,Object> first, Continuation cursor, Function<Map<String,Object>, Map<String,Object>> fetch) {
        boolean list = "LIST".equals(query.operation);
        var mode = list ? VerifiedReadPages.Mode.LIST : VerifiedReadPages.Mode.AGGREGATE;
        var batch = VerifiedReadPages.collect(json, mode, query.maxPages, schema, args, first, cursor, fetch);
        var coverage = batch.coverage();
        if (!batch.complete() && !coverage.containsKey("firstPage"))
            return new Result(Map.of(), coverage, false);
        var answer = list ? VerifiedReadPages.normalizedList(first, batch)
                : aggregate(json, query, first, batch.rows());
        if (answer == null) {
            coverage.put("complete", false);
            coverage.put("reason", "UNVERIFIED_MEASURE_OR_FIELD");
            coverage.put("notice", "只核实了部分范围，禁止将本页、截断或未完成的结果作为全部记录汇总。");
            return new Result(Map.of(), coverage, false);
        }
        if (batch.complete()) {
            coverage.put("operation", query.operation);
            if (query.field != null) coverage.put("field", query.field);
        }
        return new Result(answer, coverage, batch.complete());
    }

    private static Map<String,Object> aggregate(ObjectMapper json, Request query, Map<String,Object> first,
                                               List<Map<?,?>> rows) {
        if ("COUNT".equals(query.operation)) return Map.of("count", rows.size());
        if ("SUM".equals(query.operation)) {
            JsonNode spec = json.valueToTree(Map.of("itemsPath", VerifiedReadPages.pointer(first)));
            var rule = MeasurePolicy.decide(json.valueToTree(first), spec, json.valueToTree(rows), "/" + query.field, query.field);
            if (!rule.additive() || rows.isEmpty()) return null;
            BigDecimal sum = BigDecimal.ZERO;
            for (var row : rows) {
                if (!(row.get(query.field) instanceof Number n)) return null;
                var value = new BigDecimal(n.toString());
                if (value.precision() > 120 || Math.abs((long)value.scale()) > 120) return null;
                sum = sum.add(value);
            }
            return rule.unit() == null ? Map.of("sum", sum) : Map.of("sum", sum, "unit", rule.unit());
        }
        var counts = new LinkedHashMap<Object,Integer>();
        for (var row : rows) {
            var key = row.get(query.field);
            if (!(key instanceof String s && !s.isBlank() && s.length() <= 128 || key instanceof Boolean || key instanceof Number))
                return null;
            counts.merge(key, 1, Integer::sum);
        }
        if ("DISTINCT_COUNT".equals(query.operation)) return Map.of("distinctCount", counts.size());
        if (counts.size() > 100) return null;
        return Map.of("groups", counts.entrySet().stream().map(e -> Map.of("value", e.getKey(), "count", e.getValue())).toList());
    }

}
