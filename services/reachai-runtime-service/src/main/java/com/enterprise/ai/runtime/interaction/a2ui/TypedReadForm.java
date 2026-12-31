package com.enterprise.ai.runtime.interaction.a2ui;

import com.enterprise.ai.runtime.execution.interaction.ReadInputPeriod;
import com.enterprise.ai.runtime.execution.interaction.ReadPaths;
import com.enterprise.ai.runtime.execution.interaction.ReadValidationException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.runtime.execution.interaction.ReadValidationException.Rule.*;

/** Compiles a negotiated form into Basic fields, optional presentation hints and a private binding.
 * Widget type, option values and dependencies never come from the model or a browser. */
final class TypedReadForm {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> TYPES = Set.of("string", "integer", "number", "boolean", "array");
    private final JsonNode schema;
    private final ArrayNode fields = JSON.createArrayNode();
    private final Map<String,Map<String,Object>> hints = new LinkedHashMap<>();
    private final Map<String,Map<String,Object>> slots = new LinkedHashMap<>();
    private final Map<String,String> keys = new LinkedHashMap<>();
    private final List<String> fixedArrays = new ArrayList<>();

    private TypedReadForm(Map<String,Object> contract) { schema = JSON.valueToTree(contract); }

    static AgentSurface.Input create(String id, JsonNode spec, JsonNode data, Map<String,Object> schema) {
        if (!spec.isObject() || spec.hasNonNull("fields") && !spec.path("fields").isArray())
            throw new ReadValidationException(INPUT_TYPE);
        var form = new TypedReadForm(schema);
        if (spec.hasNonNull("arguments")) form.checkKnown("",spec.get("arguments"));
        if (spec.hasNonNull("valueKey")) spec = ReadOptionSet.scalarDefaults(spec, data);
        var basic = (ObjectNode) spec.deepCopy();
        boolean extra = spec.hasNonNull("bindings") || spec.hasNonNull("groupPath") || spec.hasNonNull("childrenPath");
        if (spec.hasNonNull("valueKey")) {
            ReadOptionSet.requireProjection(spec,data);
            var target = AgentSurface.label(spec, "valueKey");
            var property = form.property(target);
            if (property.hasNonNull("x-reachai-visibleWhen")) throw new ReadValidationException(ARGUMENT_BINDING);
            boolean array = "array".equals(property.path("type").asText());
            if (!extra && !array && form.pairedMonths(spec,data,target,property)) {
                basic.remove("valueKey");
            } else {
                for (var field : spec.path("fields")) form.field(field);
                if (extra || array || AgentSurface.rows(spec, data).size() > 12) {
                    form.choice(spec, data, target, property, array);
                    basic.remove("valueKey");
                }
            }
        } else {
            if (extra) throw new ReadValidationException(ARGUMENT_BINDING);
            for (var field : spec.path("fields")) form.field(field);
        }
        form.linkConditions();
        form.pairRanges();
        basic.set("fields", form.fields);
        var input = AgentSurface.basic(id, basic, data);
        if (!form.fixedArrays.isEmpty()) input.binding().put("fixedArrays",List.copyOf(form.fixedArrays));
        if (form.hints.isEmpty()) return input;
        var request = new LinkedHashMap<>(input.request());
        var extension = new LinkedHashMap<String,Object>();
        ((Map<?,?>)request.get("extension")).forEach((k,v) -> extension.put((String)k,v));
        extension.put("typedInput", Map.of("version","1.0","fields", List.copyOf(form.hints.values())));
        request.put("extension",extension);
        input.binding().put("typed",form.slots);
        if (JSON.valueToTree(form.slots).toString().length() > 65536 ||
                JSON.valueToTree(extension).toString().length() > 65536) throw new ReadValidationException(TEXT_LIMIT);
        return new AgentSurface.Input(Map.copyOf(request),input.binding());
    }

    private void checkKnown(String prefix, JsonNode arguments) {
        if (!arguments.isObject() || arguments.size() > 24) throw new ReadValidationException(INPUT_TYPE);
        var fields = arguments.fields();
        while (fields.hasNext()) {
            var item = fields.next();
            String path = prefix + ReadPaths.checkKey(item.getKey());
            var declared = property(path);
            if (declared.hasNonNull("x-reachai-visibleWhen"))
                throw new ReadValidationException(ARGUMENT_BINDING);
            if (item.getValue().isObject()) checkKnown(path + ".",item.getValue());
            if (item.getValue().isArray()) {
                if (!"array".equals(declared.path("type").asText())
                        || !Set.of("integer","number","boolean","string").contains(declared.at("/items/type").asText("")))
                    throw new ReadValidationException(INPUT_TYPE);
                fixedArrays.add(path);
            }
        }
    }

    static boolean hasDeclaredChoice(JsonNode spec, Map<String,Object> schema) {
        var fields = spec.path("fields");
        if (!fields.isArray() || fields.size() > 6 || spec.hasNonNull("valueKey")) return false;
        var form = new TypedReadForm(schema);
        for (var field : fields) {
            var path = AgentSurface.label(field, "key");
            var property = form.property(path);
            var type = property.path("type").asText("string");
            var scalar = "array".equals(type) ? property.path("items") : property;
            if ("boolean".equals(type) || scalar.path("enum").isArray() && !scalar.path("enum").isEmpty()
                    || ReadOptionSet.fromDescription(path, property) != null)
                return true;
        }
        return false;
    }

    private JsonNode property(String path) {
        String[] parts = path.split("\\.",-1);
        if (parts.length > 4) throw new ReadValidationException(INPUT_NAME);
        JsonNode node = schema;
        for (String part : parts) {
            node = node.path("properties").path(ReadPaths.checkKey(part));
            if (!node.isObject() || restricted(node) || restricted(node.path("items"))
                    || part.matches("(?i)(?:attachment|file)(?:Id|Ids|Path|Url)?"))
                throw new ReadValidationException(RESTRICTED_FIELD);
        }
        return node;
    }

    private static boolean restricted(JsonNode field) {
        return field.path("readOnly").asBoolean() || field.path("writeOnly").asBoolean()
                || field.path("x-sensitive").asBoolean() || field.path("format").asText("")
                .matches("(?i)file|binary|attachment|byte|password");
    }

    private String slot(String path, String label, String type) {
        if (fields.size() >= 6) throw new ReadValidationException(COLUMN_LIMIT);
        String key = path.contains(".") ? "slot" + fields.size() : path;
        if (keys.containsValue(key) || keys.putIfAbsent(path, key) != null)
            throw new ReadValidationException(ARGUMENT_BINDING);
        fields.addObject().put("key", path).put("label",label).put("type",type);
        return key;
    }

    private void field(JsonNode field) {
        String path = AgentSurface.label(field, "key");
        String label = AgentSurface.label(field,"label");
        var declaration = property(path);
        String type = declaration.path("type").asText("string");
        if (!TYPES.contains(type) || !TYPES.contains(field.path("type").asText(type)))
            throw new ReadValidationException(INPUT_TYPE);
        String key = slot(path,label, Set.of("array","boolean").contains(type) ? "string" : type);
        var hint = new LinkedHashMap<String,Object>();
        var saved = new LinkedHashMap<String,Object>();
        var options = "array".equals(type) ? declaration.path("items") : declaration;
        String name = path.substring(path.lastIndexOf('.') + 1);
        String period = ReadInputPeriod.kind(name, declaration);
        var description = ReadOptionSet.fromDescription(path, declaration);
        if (options.hasNonNull("enum")) {
            ReadOptionSet.fromEnum(path,options).bind(hint, saved, declaration);
        } else if (description != null) {
            description.bind(hint, saved, declaration);
        } else if ("boolean".equals(type)) hint.put("kind","boolean");
        else if ("array".equals(type)) throw new ReadValidationException(INPUT_TYPE);
        else if (!period.isEmpty()) {
            hint.put("kind",period);
            if (ReadInputPeriod.compact(declaration)) saved.put("compact",true);
            if ("quarter".equals(period) && declaration.path("description").asText("").matches("(?s).*\\d{4}-[1-4]\\b.*"))
                saved.put("numericQuarter",true);
            bound(hint,declaration,period,"min","formatMinimum","minimum");
            bound(hint,declaration,period,"max","formatMaximum","maximum");
            if (hint.get("min") instanceof String min && hint.get("max") instanceof String max
                    && min.compareTo(max) > 0) throw new ReadValidationException(INPUT_RANGE);
        } else hint.put("kind","text");
        boolean required = required(path);
        if (!required && declaration.path("x-reachai-required").isBoolean() && !declaration.get("x-reachai-required").booleanValue())
            hint.put("required",false);
        if (!"text".equals(hint.get("kind")) || hint.size() > 1 || declaration.hasNonNull("x-reachai-visibleWhen"))
            save(key,type,hint,saved);
    }

    private static void bound(Map<String,Object> hint, JsonNode schema, String kind, String key,
                              String date, String number) {
        var bound = schema.path(date);
        if (bound.isMissingNode() && "year".equals(kind)) bound = schema.path(number);
        if (bound.isMissingNode()) return;
        ReadInputPeriod.check(kind,bound.asText(),Map.of());
        hint.put(key,bound.asText());
    }

    private boolean required(String path) {
        String[] parts = path.split("\\.");
        var parent = schema;
        for (int i=0; i<parts.length-1; i++) parent = parent.path("properties").path(parts[i]);
        for (var key : parent.path("required")) if (parts[parts.length-1].equals(key.asText())) return true;
        return false;
    }

    private void linkConditions() {
        for (var entry : keys.entrySet()) {
            var path = entry.getKey();
            var when = property(path).path("x-reachai-visibleWhen");
            if (when.isMissingNode() || when.isNull()) continue;
            if (required(path)) throw new ReadValidationException(ARGUMENT_BINDING);
            var link = condition(path,when);
            hints.get(entry.getValue()).put("visibleWhen",link);
            slots.get(entry.getValue()).put("visibleWhen",link);
        }
    }

    private Map<String,String> condition(String path, JsonNode when) {
        String target = path.substring(0,path.lastIndexOf('.') + 1) + ReadPaths.checkKey(when.path("key").asText(""));
        String key = keys.get(target);
        var prior = slots.get(key);
        if (prior == null || property(target).hasNonNull("x-reachai-visibleWhen"))
            throw new ReadValidationException(ARGUMENT_BINDING);
        var match = when.path("value");
        if ("boolean".equals(prior.get("kind")) && match.isBoolean())
            return Map.of("key",key,"value",match.asText());
        if ("select".equals(prior.get("kind")) && prior.get("rows") instanceof Map<?,?> rows) {
            for (var row : rows.entrySet()) {
                if (row.getValue() instanceof Map<?,?> values && match.equals(JSON.valueToTree(values.get(target))))
                    return Map.of("key",key,"value",(String)row.getKey());
            }
        }
        throw new ReadValidationException(ARGUMENT_BINDING);
    }

    private void choice(JsonNode spec, JsonNode data, String target, JsonNode declaration, boolean multi) {
        var mappings = new LinkedHashMap<String,String>();
        mappings.put(target,ReadOptionSet.path(spec, "valuePath"));
        if (spec.hasNonNull("bindings")) {
            var extra = spec.get("bindings");
            if (multi || !extra.isArray() || extra.isEmpty() || extra.size()>5)
                throw new ReadValidationException(ARGUMENT_BINDING);
            for (var entry : extra) {
                if (!entry.isObject() || entry.size()!=2) throw new ReadValidationException(ARGUMENT_BINDING);
                String path = AgentSurface.label(entry,"key");
                if (keys.containsKey(path) || property(path).hasNonNull("x-reachai-visibleWhen")
                        || !Set.of("boolean","integer","number","string").contains(property(path).path("type").asText(""))
                        || mappings.putIfAbsent(path, ReadOptionSet.path(entry,"path")) != null)
                    throw new ReadValidationException(ARGUMENT_BINDING);
            }
        }
        var hint = new LinkedHashMap<String,Object>();
        var saved = new LinkedHashMap<String,Object>();
        ReadOptionSet.fromRead(spec,data,mappings).bind(hint,saved,declaration);
        // The surface already shows the model's title. Name the field by its selection mode and size.
        int count = ((List<?>)hint.get("options")).size();
        String key = slot(target, "候选项（" + count + " 项，" + (multi ? "可多选" : "单选") + "）", "string");
        save(key,declaration.path("type").asText("string"),hint,saved);
    }

    private void save(String key,String type,Map<String,Object> hint,Map<String,Object> saved) {
        hint.put("key",key);
        hints.put(key,hint);
        saved.put("type",type);
        hint.forEach((name,value) -> { if (!"options".equals(name)) saved.put(name,value); });
        slots.put(key,saved);
    }

    private String rangeEnd(String path) {
        int i = path.lastIndexOf('.') + 1;
        String name = path.substring(i);
        String end = property(path).path("x-reachai-rangeEndKey").asText("");
        if (end.isEmpty()) {
            end = name.replaceFirst("^(?:start|begin)(?=[A-Z_]|$)", "end")
                    .replaceFirst("^from(?=[A-Z_]|$)", "to")
                    .replaceFirst("(?:Start|Begin)$", "End").replaceFirst("From$", "To");
            if (end.equals(name)) return "";
        }
        return path.substring(0,i) + ReadPaths.checkKey(end);
    }

    // A model may bind one month to a list and ask for the other as a calendar.
    // A contiguous set of ISO months can be represented losslessly by a bounded picker.
    // Sparse lists, business identifiers and multi-field choices must retain their original bindings.
    private boolean pairedMonths(JsonNode spec, JsonNode data, String target, JsonNode declaration) {
        if (spec.path("fields").size() != 1 || !spec.path("labelPath").asText().isEmpty()
                || !spec.path("valuePath").asText().isEmpty() || !"string".equals(declaration.path("type").asText())
                || declaration.hasNonNull("enum") || ReadInputPeriod.compact(declaration)
                || !"month".equals(ReadInputPeriod.kind(target.substring(target.lastIndexOf('.')+1),declaration))) return false;
        var other = spec.path("fields").get(0);
        String path = AgentSurface.label(other, "key");
        boolean start = path.equals(rangeEnd(target));
        if (!start && !target.equals(rangeEnd(path))) return false;
        var property = property(path);
        if (!"month".equals(ReadInputPeriod.kind(path.substring(path.lastIndexOf('.')+1),property))
                || property.hasNonNull("enum") || property.hasNonNull("x-reachai-visibleWhen")) return false;
        var rows = AgentSurface.rows(spec,data);
        if (!rows.isArray() || rows.size() < 2 || rows.size() > 100) return false;
        var months = new java.util.TreeSet<java.time.YearMonth>();
        for (var row : rows) {
            if (!row.isTextual()) return false;
            ReadInputPeriod.check("month",row.asText(),Map.of());
            if (!months.add(java.time.YearMonth.parse(row.asText()))) throw new ReadValidationException(INVALID_SELECTION);
        }
        if (!months.first().plusMonths(months.size()-1).equals(months.last())) return false;
        var picker = JSON.createObjectNode().put("key",target).put("label",start ? "开始月份" : "结束月份");
        field(start ? picker : other);
        field(start ? other : picker);
        var key = keys.get(target);
        var hint = hints.get(key);
        if (!"month".equals(hint.get("kind"))) throw new ReadValidationException(ARGUMENT_BINDING);
        String min = months.first().toString(), max = months.last().toString();
        if (hint.get("min") instanceof String lower && lower.compareTo(min) > 0) min = lower;
        if (hint.get("max") instanceof String upper && upper.compareTo(max) < 0) max = upper;
        if (min.compareTo(max) > 0) throw new ReadValidationException(INPUT_RANGE);
        var bounds = Map.of("min",min,"max",max);
        hint.putAll(bounds);
        slots.get(key).putAll(bounds);
        return true;
    }

    private void pairRanges() {
        var paired = new java.util.HashSet<String>();
        for (var entry : keys.entrySet()) {
            var hint = hints.get(entry.getValue());
            if (hint == null || !ReadInputPeriod.calendar((String)hint.get("kind"))) continue;
            String key = keys.get(rangeEnd(entry.getKey()));
            var other = hints.get(key);
            if (other != null && !key.equals(entry.getValue()) && hint.get("kind").equals(other.get("kind"))) {
                if (!paired.add(key) || !paired.add(entry.getValue())) throw new ReadValidationException(ARGUMENT_BINDING);
                hint.put("rangeEndKey", key);
                slots.get(entry.getValue()).put("rangeEndKey", key);
            }
        }
    }
}
