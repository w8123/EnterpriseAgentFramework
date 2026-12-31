package com.enterprise.ai.runtime.interaction.a2ui;

import com.enterprise.ai.runtime.execution.interaction.ReadPaths;
import com.enterprise.ai.runtime.execution.interaction.ReadValidationException;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.enterprise.ai.runtime.execution.interaction.ReadValidationException.Rule.*;
import static com.enterprise.ai.runtime.interaction.a2ui.AgentSurface.scalar;

/** Options are projected only from a pinned target enum or the latest authorized result.
 * The client receives labels and per-form opaque handles, never the maps applied at submission. */
final class ReadOptionSet {
    private static final Pattern CONSTANT = Pattern.compile("([A-Z][A-Z0-9_]{0,89})（([^（）\\p{Cc}]{1,100})）(?:、|$)");
    private static final Pattern LABELED = Pattern.compile("([\\p{IsHan}]{1,24})[:：]([A-Z][A-Z0-9_]{0,89})(?:[;；]|$)");
    private static final String CODE = "(0|-?[1-9][0-9]{0,9})";
    private static final String LABEL = "([\\p{IsHan}]{1,32})";
    private static final String NEXT = "(?:\\h*[,，、;；/]\\h*|\\h+|$)";
    private static final Pattern GROUP = Pattern.compile("[\\p{IsHan}\\h]{1,32}(?:\\(([^()（）]+)\\)|（([^()（）]+)）)");
    private static final Pattern PREFIX = Pattern.compile("[\\p{IsHan}]{0,24}(?:类型|类别|状态|级别|方式|模式|选项|枚举|可选值)[:：]\\h*");
    private static final Pattern CODE_FIRST = Pattern.compile(CODE + "\\h*[-:：]?\\h*" + LABEL + NEXT);
    private static final Pattern EXPLICIT_CODE = Pattern.compile(CODE + "\\h*[-:：]\\h*" + LABEL + NEXT);
    private static final Pattern NAME_FIRST = Pattern.compile(LABEL + "\\h*[:：]\\h*" + CODE + NEXT);
    private final List<Map<String,String>> options = new ArrayList<>();
    private final Map<String,Map<String,Object>> rows = new LinkedHashMap<>();
    private final Set<String> labels = new HashSet<>();
    private int visited;

    void bind(Map<String,Object> hint, Map<String,Object> slot, JsonNode schema) {
        if (options.isEmpty()) throw new ReadValidationException(INVALID_SELECTION);
        if ("array".equals(schema.path("type").asText())) {
            if (new HashSet<>(rows.values()).size() != rows.size()) throw new ReadValidationException(INVALID_SELECTION);
            int min = Math.max(1,schema.path("minItems").asInt(1));
            int max = Math.min(options.size(), Math.min(24,schema.path("maxItems").asInt(24)));
            if (min > max) throw new ReadValidationException(INPUT_RANGE);
            hint.put("kind","multiSelect");
            hint.put("minItems",min);
            hint.put("maxItems",max);
        } else hint.put("kind","select");
        hint.put("options", options);
        slot.put("rows", rows);
    }

    /** Some source SDKs preserve enum codes in the field description only.
     * Reject prose, incomplete pairs and mixed syntaxes rather than guessing values. */
    static ReadOptionSet fromDescription(String key, JsonNode field) {
        String description = field.path("description").asText("").strip();
        if (description.isEmpty() || description.length() > 4096 || field.hasNonNull("enum")) return null;
        return switch (field.path("type").asText("string")) {
            case "integer" -> integerChoices(key, description, field);
            case "string" -> stringChoices(key, description);
            default -> null;
        };
    }

    // Only infer a list when every entry follows one grammar. Unmarked text needs
    // an explicit code/label separator so that units and numeric ranges stay inputs.
    private static ReadOptionSet integerChoices(String key, String text, JsonNode field) {
        var group = GROUP.matcher(text);
        var prefix = PREFIX.matcher(text);
        Pattern pattern;
        if (group.matches()) {
            text = group.group(group.start(1) >= 0 ? 1 : 2).strip();
            pattern = CODE_FIRST;
        } else if (prefix.lookingAt() && CODE_FIRST.matcher(text).region(prefix.end(),text.length()).lookingAt()) {
            text = text.substring(prefix.end());
            pattern = CODE_FIRST;
        } else {
            pattern = NAME_FIRST.matcher(text).lookingAt() ? NAME_FIRST : EXPLICIT_CODE;
        }
        if (text.isEmpty() || text.matches("(?s).*[,，、;；/]$")) return null;
        var pair = pattern.matcher(text);
        var values = new LinkedHashMap<Integer,String>();
        var names = new HashSet<String>();
        for (int pos = 0; pos < text.length(); pos = pair.end()) {
            if (values.size() >= 100 || !pair.region(pos,text.length()).lookingAt()) return null;
            String label = pair.group(pattern == NAME_FIRST ? 1 : 2);
            int code;
            try { code = Integer.parseInt(pair.group(pattern == NAME_FIRST ? 2 : 1)); }
            catch (NumberFormatException outOfRange) { return null; }
            if (ReadPaths.privateName(label) || !names.add(label) || values.putIfAbsent(code,label) != null
                    || field.has("minimum") && code < field.path("minimum").asDouble()
                    || field.has("maximum") && code > field.path("maximum").asDouble()) return null;
        }
        if (values.size() < 2) return null;
        var choices = new ReadOptionSet();
        values.forEach((code,name) -> choices.add(name,"",Map.of(key,code)));
        return choices;
    }

    private static ReadOptionSet stringChoices(String key, String description) {
        String marker = "枚举常量可选值为";
        int offset = description.lastIndexOf(marker);
        boolean constants = offset >= 0;
        String text = constants ? description.substring(offset + marker.length()).strip()
                : description.strip().replaceFirst("^[\\p{IsHan}]{1,16}\\s+", "");
        if (text.length() > 4096 || text.isBlank() || text.matches("(?s).*[、;；]$")) return null;
        var pairs = (constants ? CONSTANT : LABELED).matcher(text);
        var choices = new ReadOptionSet();
        var codes = new HashSet<String>();
        int cursor = 0;
        while (cursor < text.length()) {
            if (!pairs.region(cursor,text.length()).lookingAt()) return null;
            String code = pairs.group(constants ? 1 : 2);
            String label = pairs.group(constants ? 2 : 1).strip();
            if (label.isEmpty() || !codes.add(code) || ReadPaths.privateName(code) || ReadPaths.privateName(label))
                return null;
            choices.add(label,"",Map.of(key,code));
            cursor = pairs.end();
        }
        return codes.size() >= 2 ? choices : null;
    }

    static ReadOptionSet fromEnum(String target, JsonNode schema) {
        var set = new ReadOptionSet();
        JsonNode names = schema.path("enumNames");
        JsonNode values = schema.path("enum");
        if (!values.isArray() || values.size() > 100 || !names.isMissingNode()
                && (!names.isArray() || names.size() != values.size())) throw new ReadValidationException(INVALID_SELECTION);
        var seen = new HashSet<Object>();
        for (int i=0; i<values.size(); i++) {
            JsonNode item = values.get(i);
            String label = scalar(names.isArray() ? names.get(i) : item, 100);
            Object actual = value(item);
            if (!seen.add(actual)) throw new ReadValidationException(INVALID_SELECTION);
            set.add(label, "", Map.of(target,actual));
        }
        return set;
    }

    static ReadOptionSet fromRead(JsonNode spec, JsonNode data, Map<String,String> projections) {
        var set = new ReadOptionSet();
        var source = AgentSurface.rows(spec,data);
        if (!source.isArray() || source.isEmpty()) throw new ReadValidationException(ROW_LIMIT);
        String group = spec.hasNonNull("groupPath") ? path(spec,"groupPath") : null;
        String children = spec.hasNonNull("childrenPath") ? path(spec,"childrenPath") : null;
        if (group != null && children != null || "".equals(children)) throw new ReadValidationException(PATH_SYNTAX);
        set.collect(source, path(spec,"labelPath"), group, children, "", projections, 0);
        return set;
    }

    /** A single fully projected scalar list has only one possible label and value per row.
     * Supply omitted pointers only. Never replace an explicit pointer or a bound target. */
    static JsonNode scalarDefaults(JsonNode spec, JsonNode data) {
        if (spec.has("itemsPath") && spec.has("labelPath") && spec.has("valuePath")) return spec;
        var paths = AgentSurface.projections(data, true);
        if (paths.size() != 1 || !List.of("").equals(paths.get(0).get("rowPaths"))) return spec;
        var normalized = (com.fasterxml.jackson.databind.node.ObjectNode)spec.deepCopy();
        if (!spec.has("itemsPath")) normalized.put("itemsPath",(String)paths.get(0).get("itemsPath"));
        if (!spec.has("labelPath")) normalized.put("labelPath","");
        if (!spec.has("valuePath")) normalized.put("valuePath","");
        return normalized;
    }

    /** Choices cannot search arbitrary subtrees, even when the form falls back to Basic buttons. */
    static void requireProjection(JsonNode spec, JsonNode data) {
        String items = spec.hasNonNull("itemsPath") ? path(spec,"itemsPath") : "";
        var projection = AgentSurface.projections(data,true).stream()
                .filter(p -> items.equals(p.get("itemsPath"))).findFirst()
                .orElseThrow(() -> new ReadValidationException(ROW_LIMIT));
        var visible = (List<?>) projection.get("rowPaths");
        boolean tree = spec.hasNonNull("childrenPath");
        if (tree && (!(projection.get("childrenPaths") instanceof List<?> children)
                || !children.contains(path(spec,"childrenPath")))) throw new ReadValidationException(PATH_SYNTAX);
        var requested = new ArrayList<>(List.of(path(spec,"labelPath"),path(spec,"valuePath")));
        if (spec.hasNonNull("groupPath")) requested.add(path(spec,"groupPath"));
        for (var binding : spec.path("bindings")) requested.add(path(binding,"path"));
        // The tree's leaves can carry a field missing on its branch nodes. collect() checks
        // each leaf before allocating a usable card. Never permit indices or nested selectors.
        for (String field : requested) {
            if (field.indexOf('/',1) >= 0 || !tree && !visible.contains(field))
                throw new ReadValidationException(PATH_SYNTAX);
        }
    }

    static String path(JsonNode spec, String name) {
        String path = ReadPaths.pointer(spec,name);
        if (!path.isEmpty()) for (String part : path.substring(1).split("/",-1)) {
            if (!part.matches("[\\p{L}_][\\p{L}\\p{N}_-]{0,47}") ||
                    Set.of("__proto__", "constructor", "prototype").contains(part))
                throw new ReadValidationException(PATH_SYNTAX);
        }
        return path;
    }

    private void collect(JsonNode list, String labelPath, String groupPath, String childrenPath, String parent,
                         Map<String,String> mappings, int depth) {
        if (depth > 5 || !list.isArray()) throw new ReadValidationException(ROW_LIMIT);
        for (var row : list) {
            if (++visited > 200) throw new ReadValidationException(ROW_LIMIT);
            String label = scalar(row.at(labelPath),100);
            String group = groupPath == null ? parent : scalar(row.at(groupPath),256);
            if (group.length()>256) throw new ReadValidationException(TEXT_LIMIT);
            if (childrenPath != null) {
                var children = row.at(childrenPath);
                if (!children.isMissingNode() && !children.isNull()) {
                    if (!children.isArray()) throw new ReadValidationException(INVALID_SELECTION);
                    if (!children.isEmpty()) {
                        collect(children, labelPath, null, childrenPath,
                                parent.isEmpty() ? label : parent + " / " + label, mappings, depth+1);
                        continue;
                    }
                }
            }
            var values = new LinkedHashMap<String,Object>();
            mappings.forEach((key,path) -> values.put(key, value(row.at(path))));
            add(label, group, values);
        }
    }

    private void add(String label, String group, Map<String,Object> values) {
        if (options.size() >= 100) throw new ReadValidationException(ROW_LIMIT);
        if (!labels.add(group + "\n" + label)) throw new ReadValidationException(INVALID_SELECTION);
        String ref;
        do { ref = UUID.randomUUID().toString().replace("-", "").substring(0,12); } while (rows.containsKey(ref));
        rows.put(ref, values);
        options.add(group.isBlank() ? Map.of("label",label,"value",ref) :
                Map.of("label",label,"value",ref,"group",group));
    }

    private static Object value(JsonNode node) {
        scalar(node,200);
        return node.isNumber() ? node.numberValue() : node.isBoolean() ? node.booleanValue() : node.textValue();
    }
}
