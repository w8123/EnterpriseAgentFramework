package com.enterprise.ai.runtime.execution.interaction;

import com.enterprise.ai.runtime.execution.AgentInputSessionService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static com.enterprise.ai.runtime.execution.interaction.ReadValidationException.Rule.*;

/** Only a pinned read contract can authorize carried arguments. The client supplies visible slots only. */
public final class ReadArguments {
    private ReadArguments() {}
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Revalidate server-carried query values against the current published read contract. */
    public static Map<String,Object> checked(Map<String,Object> arguments, Map<String,Object> schema) {
        return checkedBindings(arguments, schema, Set.of());
    }

    /** Only paths populated from verified object bindings may carry lists. Ordinary reads remain scalar-only. */
    public static Map<String,Object> checkedBindings(Map<String,Object> arguments, Map<String,Object> schema,
                                                     Set<String> arrayPaths) {
        var safe = copy(arguments, 0, "", arrayPaths);
        validate(safe, JSON.valueToTree(schema), 0, !arrayPaths.isEmpty());
        return safe;
    }

    private static JsonNode inputContract(Object schema) {
        JsonNode contract = JSON.valueToTree(schema);
        var properties = contract.path("properties");
        if (!properties.isObject() || properties.isEmpty()) throw new ReadValidationException(ARGUMENT_BINDING);
        if (contract.toString().length() > 32768) throw new ReadValidationException(TEXT_LIMIT);
        return contract;
    }

    public static void bind(Map<String,Object> binding, JsonNode spec, Map<String,Object> schema, String kind) {
        var contract = inputContract(schema);
        if (spec.hasNonNull("arguments")) {
            var fixed = spec.get("arguments");
            if (!fixed.isObject()) throw new ReadValidationException(INPUT_TYPE);
            if (!fixed.isEmpty()) {
                if (fixed.toString().length() > 8000) throw new ReadValidationException(TEXT_LIMIT);
                binding.put("fixed", JSON.convertValue(fixed, Map.class));
            }
        }
        binding.put("inputSchema", schema);
        // Validate every candidate and all required paths before creating a wait.
        var choices = binding.get("choices") instanceof Map<?,?> map ? map.values() : List.of("");
        for (var choice : choices) {
            var args = base(binding);
            if (binding.get("valueKey") instanceof String path) insert(args, path, choice, kind);
            if (binding.get("types") instanceof Map<?,?> fields) {
                fields.forEach((key,type) -> bindSlot(args, binding, contract, kind, (String)key, (String)type));
            }
            validate(args, contract, 0, binding.containsKey("fixedArrays"));
        }
    }

    private static String target(Map<?,?> binding, String key) {
        if (binding.get("fieldTargets") instanceof Map<?,?> paths && paths.get(key) instanceof String path) return path;
        return key;
    }

    private record Slot(String type) {}

    private static Map<?,?> slot(Map<?,?> binding, String key) {
        if (binding.get("typed") instanceof Map<?,?> slots && slots.get(key) instanceof Map<?,?> field) return field;
        return Map.of();
    }

    private static void bindSlot(Map<String,Object> args, Map<?,?> binding, JsonNode schema, String kind,
                                 String key, String type) {
        var field = slot(binding,key);
        String primary = target(binding,key);
        if (!(field.get("rows") instanceof Map<?,?> rows)) {
            insert(args,primary,new Slot(field.get("type") instanceof String bound ? bound : type),kind);
            return;
        }
        // Check all options against the contract in linear time, including additional
        // inputs filled by that row. Never construct a cartesian product of enums.
        boolean multi = "multiSelect".equals(field.get("kind"));
        Set<?> targets = null;
        for (var row : rows.values()) {
            if (!(row instanceof Map<?,?> values) || !values.containsKey(primary)
                    || multi && values.size() != 1 || targets != null && !targets.equals(values.keySet())) throw invalid();
            for (var entry : values.entrySet()) {
                String path = (String)entry.getKey();
                JsonNode property = schema;
                for (var part : path.split("\\.")) property = property.path("properties").path(ReadPaths.checkKey(part));
                if (targets == null) insert(args,path,new Slot(property.path("type").asText("string")),kind);
                checkScalar(entry.getValue());
                validate(entry.getValue(),multi ? property.path("items") : property,0);
            }
            targets = values.keySet();
        }
        if (targets == null) throw invalid();
    }

    public static Map<String,Object> resolve(Map<?,?> binding, Map<String,Object> values, String kind) {
        var args = base(binding);
        var rest = new LinkedHashMap<>(values);
        if (binding.get("choices") instanceof Map<?,?> choices) {
            if (!(rest.remove("choiceRef") instanceof String ref) || !choices.containsKey(ref)
                    || !(binding.get("valueKey") instanceof String key)) {
                throw new ReadValidationException(INVALID_SELECTION);
            }
            insert(args, key, choices.get(ref), kind);
        }
        if (binding.get("types") instanceof Map<?,?> fields) {
            if (!fields.keySet().equals(rest.keySet())) throw invalid();
            rest.forEach((key,v) -> {
                if (!(v instanceof String text)) throw new ReadValidationException(INPUT_TYPE);
                var slot = slot(binding,key);
                if (slot.isEmpty()) {
                    insert(args, target(binding,key), AgentInputSessionService.scalar(String.valueOf(fields.get(key)), text), kind);
                } else resolveField(args, slot, kind, target(binding,key), text, rest);
            });
        } else if (!rest.isEmpty()) throw invalid();
        validate(args, inputContract(binding.get("inputSchema")), 0,
                binding.containsKey("typed") || binding.containsKey("fixedArrays"));
        if (args.isEmpty()) throw invalid();
        return Map.copyOf(args);
    }

    private static void resolveField(Map<String,Object> args, Map<?,?> slot, String kind, String target,
                                     String text, Map<String,Object> submitted) {
        if (text.length() > 500) throw new ReadValidationException(TEXT_LIMIT);
        if (slot.get("visibleWhen") instanceof Map<?,?> condition
                && !condition.get("value").equals(submitted.get(condition.get("key")))) {
            if (!text.isEmpty()) throw invalid();
            return;
        }
        if (text.isEmpty()) {
            if (Boolean.FALSE.equals(slot.get("required"))) return;
            throw new ReadValidationException(REQUIRED_INPUT);
        }
        String widget = (String)slot.get("kind");
        if ("select".equals(widget) || "multiSelect".equals(widget)) {
            if (!(slot.get("rows") instanceof Map<?,?> rows)) throw invalid();
            if ("multiSelect".equals(widget)) {
                var values = new ArrayList<Object>();
                for (String ref : handles(text,slot)) {
                    if (!(rows.get(ref) instanceof Map<?,?> row) || !row.containsKey(target))
                        throw new ReadValidationException(INVALID_SELECTION);
                    values.add(row.get(target));
                }
                insert(args,target,List.copyOf(values),kind);
            } else {
                if (!(rows.get(text) instanceof Map<?,?> row) || !row.containsKey(target))
                    throw new ReadValidationException(INVALID_SELECTION);
                row.forEach((path,value) -> insert(args,(String)path,value,kind));
            }
        } else if ("boolean".equals(widget)) {
            if (!"true".equals(text) && !"false".equals(text)) throw new ReadValidationException(INPUT_TYPE);
            insert(args,target,Boolean.valueOf(text),kind);
        } else if (ReadInputPeriod.calendar(widget)) {
            if (slot.get("rangeEndKey") instanceof String end && submitted.get(end) instanceof String finish
                    && !finish.isEmpty() && (text.length() != finish.length() || text.compareTo(finish) > 0))
                throw new ReadValidationException(INPUT_RANGE);
            insert(args,target,ReadInputPeriod.wire(widget,text,slot),kind);
        } else if ("text".equals(widget)) {
            insert(args,target,AgentInputSessionService.scalar((String)slot.get("type"),text),kind);
        } else throw invalid();
    }

    private static List<String> handles(String text, Map<?,?> slot) {
        try {
            JsonNode list = JSON.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(text);
            if (list == null || !list.isArray() || list.size() < ((Number)slot.get("minItems")).intValue()
                    || list.size() > ((Number)slot.get("maxItems")).intValue()) throw new ReadValidationException(INPUT_RANGE);
            var selected = new java.util.LinkedHashSet<String>();
            for (var item : list) if (!item.isTextual() || !selected.add(item.textValue()))
                throw new ReadValidationException(INVALID_SELECTION);
            return List.copyOf(selected);
        } catch (java.io.IOException invalidJson) {
            throw new ReadValidationException(INVALID_SELECTION);
        }
    }

    private static Map<String,Object> base(Map<?,?> binding) {
        if (!(binding.get("fixed") instanceof Map<?,?> fixed)) return new LinkedHashMap<>();
        // Only the server's compiled form names these immutable, schema-checked array paths.
        var arrays = new java.util.HashSet<String>();
        if (binding.get("fixedArrays") instanceof List<?> paths && binding.containsKey("inputSchema")) {
            for (var path : paths) if (!(path instanceof String name) || !arrays.add(name)) throw invalid();
        }
        return copy(fixed, 0, "", arrays);
    }

    private static Map<String,Object> copy(Map<?,?> source, int depth, String prefix, Set<String> arrayPaths) {
        if (depth > 3 || source.size() > 24) throw invalid();
        var result = new LinkedHashMap<String,Object>();
        source.forEach((k,v) -> {
            String key = ReadPaths.checkKey(String.valueOf(k));
            if (v instanceof Map<?,?> child) {
                result.put(key, copy(child, depth + 1, prefix + key + ".", arrayPaths));
            } else if (v instanceof List<?> values && arrayPaths.contains(prefix + key)) {
                if (values.isEmpty() || values.size() > 100) throw new ReadValidationException(INPUT_RANGE);
                values.forEach(ReadArguments::checkScalar);
                result.put(key, List.copyOf(values));
            } else {
                checkScalar(v);
                result.put(key, v);
            }
        });
        return result;
    }

    private static void checkScalar(Object value) {
        if (value instanceof Number || value instanceof Boolean) return;
        if (!(value instanceof String text)) throw new ReadValidationException(INPUT_TYPE);
        if (text.isBlank() || text.length() > 500) throw new ReadValidationException(TEXT_LIMIT);
        if (text.chars().anyMatch(Character::isISOControl)) throw new ReadValidationException(CONTROL_CHARACTER);
    }

    @SuppressWarnings("unchecked")
    private static void insert(Map<String,Object> args, String path, Object value, String kind) {
        var parts = path.split("\\.",-1);
        if (parts.length > 4 || parts.length > 1 && !"CAPABILITY".equals(kind)) throw invalid();
        for (int i=0; i<parts.length-1; i++) {
            Object child = args.computeIfAbsent(ReadPaths.checkKey(parts[i]), ignored -> new LinkedHashMap<>());
            if (!(child instanceof Map)) throw invalid();
            args = (Map<String,Object>) child;
        }
        if (value == null || args.putIfAbsent(ReadPaths.checkKey(parts[parts.length-1]), value) != null) throw invalid();
    }

    private static void validate(Object value, JsonNode schema, int depth) {
        validate(value, schema, depth, false);
    }

    private static void validate(Object value, JsonNode schema, int depth, boolean boundArrays) {
        if (depth > 4 || !schema.isObject() || schema.path("readOnly").asBoolean(false)) throw invalid();
        var type = schema.path("type").asText("");
        if (value instanceof Map<?,?> fields) {
            if (!type.isEmpty() && !"object".equals(type)) throw new ReadValidationException(INPUT_TYPE);
            for (var required : schema.path("required")) {
                if (!fields.containsKey(required.asText())) throw new ReadValidationException(REQUIRED_INPUT);
            }
            fields.forEach((key,item) -> validate(item, schema.path("properties").path((String)key), depth+1, boundArrays));
            return;
        }
        if (boundArrays && value instanceof List<?> values) {
            if (!"array".equals(type)) throw new ReadValidationException(INPUT_TYPE);
            if (values.isEmpty() || values.size() > 100 || values.size() < schema.path("minItems").asInt(0)
                    || values.size() > schema.path("maxItems").asInt(100))
                throw new ReadValidationException(INPUT_RANGE);
            var items = schema.has("items") ? schema.get("items") : JSON.createObjectNode();
            var seen = schema.path("uniqueItems").asBoolean() ? new java.util.HashSet<>() : null;
            for (var item : values) {
                checkScalar(item);
                if (seen != null && !seen.add(item instanceof Number ? decimal(item).stripTrailingZeros() : item))
                    throw new ReadValidationException(INPUT_RANGE);
                validate(item, items, depth);
            }
            return;
        }
        String actual = scalarType(value);
        boolean integerAsNumber = "number".equals(type) && "integer".equals(actual);
        if (!type.isEmpty() && !type.equals(actual) && !integerAsNumber)
            throw new ReadValidationException(INPUT_TYPE);
        if (value instanceof Slot) return;
        if (schema.path("enum").isArray()) {
            boolean found = false;
            for (var option : schema.get("enum")) {
                boolean matches = value instanceof Number && option.isNumber()
                        ? decimal(value).compareTo(option.decimalValue()) == 0
                        : option.equals(JSON.valueToTree(value));
                if (matches) {
                    found = true;
                    break;
                }
            }
            if (!found) throw new ReadValidationException(INPUT_RANGE);
        }
        if (value instanceof String s) {
            int size = s.codePointCount(0,s.length());
            if (size < schema.path("minLength").asInt(0) || size > schema.path("maxLength").asInt(500)) {
                throw new ReadValidationException(INPUT_RANGE);
            }
            if ("date".equals(schema.path("format").asText())) {
                try {
                    java.time.LocalDate.parse(s);
                } catch (java.time.DateTimeException ex) {
                    throw new ReadValidationException(INPUT_RANGE);
                }
            }
        }
        if (value instanceof Number) {
            var number = decimal(value);
            boolean below = schema.has("minimum") && number.compareTo(schema.get("minimum").decimalValue()) < 0;
            boolean above = schema.has("maximum") && number.compareTo(schema.get("maximum").decimalValue()) > 0;
            if (below || above) throw new ReadValidationException(INPUT_RANGE);
        }
    }

    private static BigDecimal decimal(Object value) { return new BigDecimal(value.toString()); }
    private static String scalarType(Object value) {
        if (value instanceof Slot slot) return slot.type;
        if (value instanceof String) return "string";
        if (value instanceof Boolean) return "boolean";
        if (!(value instanceof Number)) throw new ReadValidationException(INPUT_TYPE);
        return decimal(value).stripTrailingZeros().scale() <= 0 ? "integer" : "number";
    }

    private static ReadValidationException invalid() { return new ReadValidationException(ARGUMENT_BINDING); }
}
