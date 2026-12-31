package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.execution.interaction.ReadArguments;
import com.enterprise.ai.runtime.execution.interaction.ReadPaths;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Owned by one guarded Session only. Never put handles, rows or inferred arguments into conversation state. */
final class BusinessObjectBindings {
    static final int MAX_FAN_OUT = 8;
    private static final int MAX_ROWS = 800;
    private static final Pattern FIELD = Pattern.compile("[a-zA-Z][a-zA-Z0-9_-]{0,63}");
    private static final Pattern RESTRICTED = Pattern.compile(
            "(?i)pwd|access[_-]?key|x-reachai-[a-z0-9-]*key|password|passwd|secret|token|credential|authorization|cookie|api[_-]?key|private[_-]?key");
    private static final Set<String> RESERVED = Set.of("constructor", "prototype", "choiceRef", "toString",
            "valueOf", "hasOwnProperty");
    private static final Set<String> OPTIONS = Set.of("from", "object", "identifier", "match", "selectAll");
    private static final Set<String> MATCH = Set.of("field", "equals", "rowIndex");
    private final Map<String,Map<?,?>> cards = new HashMap<>();
    private final Map<String,Handle> handles = new LinkedHashMap<>();

    private record Key(String object, String identifier) {
        static Key of(Map<?,?> row) {
            if (row.get("object") instanceof String object && !object.isBlank()
                    && row.get("identifier") instanceof String id && !id.isBlank()) return new Key(object, id);
            throw mismatch();
        }
    }
    private record Candidate(Object value, String label, Map<String,Object> row, int rowIndex) {}
    private record Handle(String scope, Map<Key,List<Candidate>> rows, boolean complete) {}
    record Step(Object key, String label, Map<String,Object> arguments) {}
    record Plan(List<Step> calls, boolean fanOut, int total, boolean sourceComplete, Set<String> arrays) {}

    static Map<String,Object> schema() {
        var text = Map.of("type","string","minLength",1);
        var match = Map.of("type","object","additionalProperties",false,"minProperties",1,
                "properties",Map.of("field",text,"equals",Map.of("type",List.of("string","number","boolean")),
                        "rowIndex",Map.of("type","integer","minimum",0,"maximum",799)),
                "dependentRequired",Map.of("field",List.of("equals"),"equals",List.of("field")));
        return Map.of("type","object","minProperties",1,"maxProperties",32,
                "description","以目标 accepts.parameter 为键，使用本轮同系统只读结果，禁止重复填写 arguments。",
                "additionalProperties",Map.of("type","object","additionalProperties",false,
                        "required",List.of("from","object","identifier"),"properties",Map.of(
                                "from",Map.of("type","string","description","本轮 _resultRef，例如 read-1"),
                                "object",text,"identifier",text,"match",match,
                                "selectAll",Map.of("type","boolean","description","仅只读。数组最多 100 个值，逐项查询最多 8 次。"))));
    }

    void remember(String name, Object semanticCard) {
        if (semanticCard instanceof Map<?,?> card) cards.put(name, card);
        else cards.remove(name);
    }

    List<?> usages(String name) {
        return cards.getOrDefault(name, Map.of()).get("usages") instanceof List<?> list ? list : List.of();
    }

    private List<Map<?,?>> definitions(String name, String usage, String direction) {
        var result = new ArrayList<Map<?,?>>();
        var card = cards.get(name);
        if (card == null) return result;
        if (usage != null) for (var item : usages(name))
            if (item instanceof Map<?,?> row && usage.equals(row.get("key"))) add(result, row.get(direction));
        // A selected usage can narrow a polymorphic parameter to one object type.
        if ("accepts".equals(direction) && !result.isEmpty()) {
            var overridden = result.stream().map(row -> row.get("parameter")).toList();
            if (card.get(direction) instanceof List<?> inputs) for (var item : inputs)
                if (item instanceof Map<?,?> row && !overridden.contains(row.get("parameter"))) result.add(row);
        } else {
            add(result, card.get(direction));
        }
        return result;
    }

    private static void add(List<Map<?,?>> result, Object value) {
        if (value instanceof List<?> items) for (var item : items)
            if (item instanceof Map<?,?> row && !result.contains(row)) result.add(row);
    }

    void register(String name, String usage, String scope, Map<String,Object> output, boolean complete,
                  String listPath, Map<String,Object> payload) {
        if (output == null) return;
        var rows = new Extraction();
        for (var definition : definitions(name, usage, "provides")) {
            if (!(definition.get("path") instanceof String path) || !validPath(path, true)) continue;
            if (definition.containsKey("labelPath") && !validPath(definition.get("labelPath"), false)) continue;
            if (definition.containsKey("whenField") != definition.containsKey("whenValue")
                    || definition.containsKey("whenField") && (!validPath(definition.get("whenField"), false)
                        || !scalar(definition.get("whenValue")))) continue;
            Key key = Key.of(definition);
            var entries = rows.byKey.computeIfAbsent(key, ignored -> new ArrayList<>());
            if (listPath != null && (path.equals(listPath) || path.startsWith(listPath + ".")))
                path = "items[]" + path.substring(listPath.length());
            var parts = path.split("\\.");
            if (payload.containsKey("_fanOut") && !path.startsWith("groups[].output.")) {
                if (output.get("groups") instanceof List<?> groups) for (var group : groups)
                    if (group instanceof Map<?,?> item) rows.visit(item.get("output"), null, parts, 0, definition, entries);
            } else rows.visit(output, null, parts, 0, definition, entries);
        }
        if (rows.byKey.isEmpty()) return;
        String ref = "read-" + (handles.size() + 1);
        var handle = new Handle(scope, rows.byKey, complete && !rows.overflow);
        handles.put(ref, handle);
        payload.put("_resultRef", ref);
        summarize(handle, payload);
    }

    void truncated(Map<String,Object> payload) {
        if (!(payload.get("_resultRef") instanceof String ref)) return;
        var previous = handles.get(ref);
        if (previous == null) return; // A metric-only read has no object identifiers.
        var handle = new Handle(previous.scope(), previous.rows(), false);
        handles.put(ref, handle);
        summarize(handle, payload);
    }

    private static void summarize(Handle handle, Map<String,Object> payload) {
        var summary = new ArrayList<Map<String,Object>>();
        handle.rows().forEach((key, rows) -> {
            if (rows.isEmpty()) return;
            long count = rows.stream().map(c -> normalized(c.value())).distinct().count();
            summary.add(Map.of("object",key.object(),"identifier",key.identifier(),"count",count,"complete",handle.complete()));
        });
        if (!summary.isEmpty()) payload.put("_providedObjects",summary);
    }

    private static final class Extraction {
        final Map<Key,List<Candidate>> byKey = new LinkedHashMap<>();
        // Several identifiers of the same row share a single snapshot.
        final Map<Map<?,?>,Map<String,Object>> snapshots = new IdentityHashMap<>();
        boolean overflow;

        void visit(Object node, Map<?,?> row, String[] path, int i, Map<?,?> spec, List<Candidate> entries) {
            if (node == null || overflow) return;
            if (i == path.length) {
                if (!scalar(node) || node instanceof Boolean) return;
                if (spec.containsKey("whenField") && !equal(relative(row, spec.get("whenField")), spec.get("whenValue"))) return;
                if (entries.size() >= MAX_ROWS || snapshots.size() >= MAX_ROWS && !snapshots.containsKey(row)) {
                    overflow = true;
                    return;
                }
                Object label = relative(row, spec.get("labelPath"));
                String title = scalar(label) ? label.toString() : "";
                if (title.length() > 120) title = title.substring(0, 120);
                var snapshot = snapshots.computeIfAbsent(row, source -> snapshot(source, 0));
                entries.add(new Candidate(node, title, snapshot, entries.size()));
                return;
            }
            if (!(node instanceof Map<?,?> map)) return;
            String part = path[i];
            if (part.endsWith("[]")) {
                if (map.get(part.substring(0, part.length()-2)) instanceof List<?> list)
                    for (var item : list) {
                        visit(item, item instanceof Map<?,?> record ? record : map, path, i+1, spec, entries);
                        if (overflow) break;
                    }
            } else visit(map.get(part), row == null && i == path.length-1 ? map : row, path, i+1, spec, entries);
        }

        private static Map<String,Object> snapshot(Map<?,?> row, int depth) {
            var result = new LinkedHashMap<String,Object>();
            row.forEach((k, v) -> {
                if (!(k instanceof String key) || !validField(key)) return;
                if (scalar(v)) result.put(key,v);
                else if (v instanceof Map<?,?> child && depth < 2) result.put(key, snapshot(child, depth+1));
            });
            return result;
        }
    }

    private static boolean validField(String field) {
        return FIELD.matcher(field).matches() && !RESERVED.contains(field) && !RESTRICTED.matcher(field).find();
    }

    private static boolean validPath(Object value, boolean arrays) {
        if (!(value instanceof String path) || path.length() > (arrays ? 200 : 120)) return false;
        String[] parts = path.split("\\.", -1);
        if (parts.length > (arrays ? 6 : 3)) return false;
        for (String part : parts) {
            if (arrays && part.endsWith("[]")) part = part.substring(0, part.length()-2);
            if (!validField(part)) return false;
        }
        return true;
    }

    private static Object relative(Map<?,?> row, Object path) {
        if (!(path instanceof String name)) return null;
        Object value = row;
        for (String part : name.split("\\.")) value = value instanceof Map<?,?> map ? map.get(part) : null;
        return value;
    }

    private static boolean scalar(Object value) {
        return value instanceof String s && !s.isBlank() || value instanceof Boolean
                || value instanceof Number number && Double.isFinite(number.doubleValue());
    }

    private static Object normalized(Object value) {
        return value instanceof Number ? new BigDecimal(value.toString()).stripTrailingZeros() : value;
    }

    private static boolean equal(Object a, Object b) {
        return scalar(a) && scalar(b) && Objects.equals(normalized(a), normalized(b));
    }

    static final class Rejection extends IllegalArgumentException {
        final Map<String,Object> details;
        Rejection(String code, String message, List<?> candidates) {
            super(message);
            details = Map.of("success", false, "code", code, "message", message, "candidates", candidates);
        }
    }

    private static Rejection mismatch() {
        return new Rejection("OBJECT_BINDING_TYPE_MISMATCH",
                "请核对目标参数、来源系统、本轮结果句柄及两端的业务对象和标识，禁止混用。", List.of());
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("请核对 bindings 和 match 的字段、类型与范围。");
    }

    static Map<String,Map<?,?>> requests(Object raw) {
        if (!(raw instanceof Map<?,?> values) || values.isEmpty() || values.size() > 32) throw invalid();
        var result = new LinkedHashMap<String,Map<?,?>>();
        for (var entry : values.entrySet()) {
            if (!(entry.getKey() instanceof String path) || path.length() > 160 || path.split("\\.",-1).length > 4
                    || !(entry.getValue() instanceof Map<?,?> spec) || !OPTIONS.containsAll(spec.keySet())
                    || !(spec.get("from") instanceof String ref) || ref.isBlank()
                    || spec.containsKey("selectAll") && !(spec.get("selectAll") instanceof Boolean)) throw invalid();
            for (String part : path.split("\\.",-1)) ReadPaths.checkKey(part);
            Key.of(spec);
            result.put(path, spec);
        }
        return result;
    }

    Plan resolve(String name, String scope, BusinessReadFilters.Bound base, Map<String,Map<?,?>> requests,
                 Map<String,Object> schema, boolean pinnedRead, boolean local, boolean collection, int remaining) {
        var accepts = definitions(name, base.usage(), "accepts");
        var values = new LinkedHashMap<String,Object>();
        var arrays = new java.util.HashSet<String>();
        boolean complete = true;
        String fanParameter = null;
        List<Candidate> fanValues = List.of();
        int selections = 0;
        for (var entry : requests.entrySet()) {
            String parameter = entry.getKey();
            var spec = entry.getValue();
            if (relative(base.args(),parameter) != null)
                throw new IllegalArgumentException("已绑定参数不能重复手填，也不能与用法固定参数冲突。");
            var key = Key.of(spec);
            var target = accepts.stream().filter(row -> parameter.equals(row.get("parameter")) && key.equals(Key.of(row)))
                    .findFirst().orElseThrow(BusinessObjectBindings::mismatch);
            boolean all = Boolean.TRUE.equals(spec.get("selectAll"));
            if (all && !pinnedRead) throw new IllegalArgumentException("selectAll 仅限已固定的只读能力，禁止批量写入。");
            var handle = handles.get(spec.get("from"));
            if (handle == null || !handle.scope().equals(scope) || !handle.rows().containsKey(key)) throw mismatch();
            var rows = select(handle.rows().get(key), spec);
            if (rows.isEmpty()) throw new Rejection("OBJECT_BINDING_NO_MATCH", "没有匹配的非空对象标识，请核实条件。",List.of());
            if (!all && rows.size() > 1) {
                var choices = rows.stream().limit(12).map(c -> Map.of("rowIndex",c.rowIndex(),"label",c.label())).toList();
                throw new Rejection("OBJECT_BINDING_AMBIGUOUS", "请列出候选让员工确认，或提供精确 match，禁止猜测。",choices);
            }
            complete &= handle.complete();
            if (all) selections++;
            if (Boolean.TRUE.equals(target.get("multiple"))) {
                if (rows.size() > 100) throw new IllegalArgumentException("批量绑定最多 100 个标识，请缩小范围。");
                arrays.add(parameter);
                values.put(parameter, rows.stream().map(Candidate::value).toList());
            } else if (all) {
                fanParameter = parameter;
                fanValues = rows;
            } else values.put(parameter, rows.get(0).value());
        }
        if (fanParameter == null) {
            var args = checked(base, values, schema, arrays);
            return new Plan(List.of(new Step(null, "", args)), false, 1, complete, arrays);
        }
        if (!local || collection || selections > 1)
            throw new IllegalArgumentException("逐项查询仅限所属项目的一个只读参数，不能与 collection 同用。");
        var calls = new ArrayList<Step>();
        int limit = Math.min(MAX_FAN_OUT, remaining);
        // Validate the entire executable subset before spending even one request.
        for (var candidate : fanValues) {
            if (calls.size() >= limit) break;
            values.put(fanParameter, candidate.value());
            calls.add(new Step(candidate.value(), candidate.label(), checked(base, values, schema, arrays)));
        }
        return new Plan(calls, true, fanValues.size(), complete, arrays);
    }

    private static Map<String,Object> checked(BusinessReadFilters.Bound base, Map<String,Object> values,
                                               Map<String,Object> schema, Set<String> arrays) {
        return ReadArguments.checkedBindings(BusinessReadFilters.inject(base.args(), values), schema, arrays);
    }

    private static List<Candidate> select(List<Candidate> source, Map<?,?> spec) {
        Map<?,?> match = Map.of();
        if (spec.containsKey("match")) {
            if (!(spec.get("match") instanceof Map<?,?> filter) || filter.isEmpty() || !MATCH.containsAll(filter.keySet())
                    || filter.containsKey("field") != filter.containsKey("equals")
                    || filter.containsKey("field") && (!validPath(filter.get("field"), false) || !scalar(filter.get("equals"))))
                throw invalid();
            match = filter;
        }
        int index = -1;
        if (match.containsKey("rowIndex")) {
            if (!(match.get("rowIndex") instanceof Number number) || !scalar(number)
                    || !equal(number,number.intValue()) || number.intValue() < 0 || number.intValue() >= MAX_ROWS)
                throw invalid();
            index = number.intValue();
        }
        var distinct = new LinkedHashMap<Object,Candidate>();
        for (var candidate : source) {
            if (index >= 0 && candidate.rowIndex() != index) continue;
            if (match.containsKey("field") && !equal(relative(candidate.row(), match.get("field")), match.get("equals"))) continue;
            distinct.putIfAbsent(normalized(candidate.value()),candidate);
        }
        return List.copyOf(distinct.values());
    }
}
