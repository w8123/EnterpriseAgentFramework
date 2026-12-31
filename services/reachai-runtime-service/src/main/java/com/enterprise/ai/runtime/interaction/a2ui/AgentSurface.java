package com.enterprise.ai.runtime.interaction.a2ui;

import com.enterprise.ai.runtime.execution.AgentInputSessionService;
import com.enterprise.ai.runtime.execution.interaction.A2uiBasicTable;
import com.enterprise.ai.runtime.execution.interaction.MeasurePolicy;
import com.enterprise.ai.runtime.execution.interaction.ReadPaths;
import com.enterprise.ai.runtime.execution.interaction.ReadValidationException;
import static com.enterprise.ai.runtime.execution.interaction.ReadValidationException.Rule.*;

import static com.enterprise.ai.runtime.execution.interaction.ReadPaths.checkKey;
import static com.enterprise.ai.runtime.execution.interaction.ReadPaths.pointer;
import static com.enterprise.ai.runtime.execution.interaction.ReadPaths.privateName;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Builds a bounded Basic Catalog subset. Only server code constructs components, bindings and
 * actions. Engine-supplied strings are plain text. Business values come from an authorized read.
 */
public final class AgentSurface {
    public static final String CATALOG = AgentInputSessionService.CATALOG;
    public static final String ASK = "reachai_ui_ask";
    public static final String PRESENT = "reachai_ui_present";

    public record Input(Map<String, Object> request, Map<String, Object> binding) {}

    private final List<Map<String, Object>> components = new ArrayList<>();
    private final List<String> children = new ArrayList<>();
    private final Map<String, Object> model = new LinkedHashMap<>();
    private final String title;

    private AgentSurface(String title) {
        this.title = title;
        components.add(Map.of("id", "root", "component", "Card", "child", "body"));
        components.add(Map.of("id", "body", "component", "Column", "children", children));
        line("heading", title);
    }

    public static Map<String,Object> notice(String id, String title, String text) {
        var ui = new AgentSurface(title);
        ui.line("notice", text);
        return ui.request(id, false);
    }

    public static Input ask(String id, JsonNode spec, JsonNode data, Map<String,Object> schema, boolean typed) {
        if (typed && schema.get("properties") instanceof Map<?,?> props && !props.isEmpty()) {
            return TypedReadForm.create(id, spec, data, schema);
        }
        if (spec.hasNonNull("bindings") || spec.hasNonNull("groupPath") || spec.hasNonNull("childrenPath"))
            throw new ReadValidationException(ARGUMENT_BINDING);
        return basic(id, spec, data);
    }

    /** A requested choice may be supplied by the pinned contract without a candidate lookup. */
    public static boolean hasDeclaredChoice(JsonNode spec, Map<String,Object> schema) {
        return TypedReadForm.hasDeclaredChoice(spec, schema);
    }

    static Input basic(String id, JsonNode spec, JsonNode data) {
        var ui = new AgentSurface(label(spec, "title"));
        var binding = new LinkedHashMap<String, Object>();
        if (spec.hasNonNull("fields") && !spec.path("fields").isEmpty()) {
            ui.fields(spec.get("fields"), binding, !spec.hasNonNull("valueKey"));
        }
        if (!binding.containsKey("types") || spec.hasNonNull("valueKey")) ui.choices(spec, data, binding);
        ui.button("cancel", "取消", "cancel", Map.of());
        var request = new LinkedHashMap<>(ui.request(id, true));
        request.put("ttlSeconds", AgentInputSessionService.DEFAULT_TTL_SECONDS);
        return new Input(Map.copyOf(request), binding);
    }

    private void fields(JsonNode fields, Map<String, Object> binding, boolean standalone) {
        if (!fields.isArray() || fields.isEmpty() || fields.size() > 6) throw new ReadValidationException(COLUMN_LIMIT);
        var types = new LinkedHashMap<String, String>();
        var targets = new LinkedHashMap<String,String>();
        var initial = new LinkedHashMap<String, String>();
        var context = new LinkedHashMap<String, Object>();
        for (var f : fields) {
            String target = label(f,"key");
            String key = target.contains(".") ? "slot" + types.size() : checkKey(target);
            if (target.contains(".")) targets.put(key,target);
            String type = f.path("type").asText("string");
            if (!Set.of("string", "integer", "number").contains(type) || types.put(key, type) != null) throw new ReadValidationException(INPUT_TYPE);
            var path = Map.of("@path", "/values/" + key);
            initial.put(key, "");
            context.put(key, path);
            String fieldId = "field" + types.size();
            children.add(fieldId);
            components.add(Map.of("id", fieldId, "component", "TextField", "label", label(f, "label"), "value", path));
        }
        model.put("values", initial);
        binding.put("types", types);
        if (!targets.isEmpty()) binding.put("fieldTargets", targets);
        if (standalone) button("submit", "继续查询", "submit", context);
    }

    private void choices(JsonNode spec, JsonNode data, Map<String, Object> binding) {
        JsonNode rows = rows(spec, data);
        if (!rows.isArray() || rows.size() < 2 || rows.size() > 12) throw new ReadValidationException(ROW_LIMIT);
        var values = new LinkedHashMap<String, Object>();
        var labels = new HashSet<String>();
        String labelPath = pointer(spec, "labelPath");
        String valuePath = pointer(spec, "valuePath");
        for (var row : rows) {
            String label = scalar(row.at(labelPath), 100);
            JsonNode value = row.at(valuePath);
            scalar(value, 200);
            if (!labels.add(label)) throw new ReadValidationException(INVALID_SELECTION);
            String ref = UUID.randomUUID().toString();
            values.put(ref, value.isNumber() ? value.numberValue() : value.isBoolean() ? value.booleanValue() : value.asText());
            var context = new LinkedHashMap<String,Object>();
            context.put("choiceRef", ref);
            if (binding.get("types") instanceof Map<?,?> fields)
                fields.keySet().forEach(k -> context.put((String) k, Map.of("@path", "/values/" + k)));
            button("choice" + values.size(), label, "submit", context);
        }
        String valueKey = label(spec, "valueKey");
        String[] parts = valueKey.split("\\.", -1);
        if (parts.length > 4) throw new ReadValidationException(INPUT_NAME);
        for (String part : parts) checkKey(part);
        binding.put("valueKey", valueKey);
        binding.put("choices", values);
    }

    private record Column(String label, String path) {}

    public static Map<String, Object> display(String id, JsonNode spec, JsonNode data) {
        var ui = new AgentSurface(label(spec, "title"));
        JsonNode rows = rows(spec, data);
        JsonNode requested = spec.path("columns");
        if (!requested.isArray() || requested.isEmpty() || requested.size() > 6)
            throw new ReadValidationException(COLUMN_LIMIT);
        var columns = new ArrayList<Column>();
        int count = rows.isArray() ? rows.size() : 1;
        // Projection only selects fields. A claim about a subset must never label the full read.
        var matching = spec.get("matchingRows");
        if (matching != null && (!matching.isIntegralNumber() || !matching.canConvertToInt()
                || matching.intValue() != count)) throw new ReadValidationException(ROW_SCOPE_MISMATCH);
        if (count == 0 || count > (spec.path("paged").asBoolean(false) ? 48 : 12))
            throw new ReadValidationException(ROW_LIMIT);
        if (!rows.isArray()) rows = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.arrayNode().add(rows);
        for (var column : requested) {
            int index = columns.size();
            try {
                String path = ReadPaths.metricPointer(column, "path", rows);
                String name = column.path("label").asText("");
                boolean metric = ReadPaths.counterName(name) && path.equals("/" + name);
                columns.add(new Column(metric ? name : label(column, "label"), path));
                for (var row : rows) displayValue(row.at(path));
            } catch (ReadValidationException error) {
                throw error.atColumn(index);
            }
        }
        var normalized = MeasurePolicy.normalize(data, spec, rows);
        return ui.renderDisplay(id, spec, data, columns, normalized, normalized != rows);
    }

    private Map<String,Object> renderDisplay(String id, JsonNode spec, JsonNode data, List<Column> columns,
                                              JsonNode rows, boolean converted) {
        boolean blocked = false;
        if (rows.size() == 1 && !Set.of("component","document").contains(spec.path("view").asText(""))) {
            var row = rows.get(0);
            StringBuilder description = new StringBuilder();
            for (var column : columns) {
                if (!description.isEmpty()) description.append("\n");
                description.append(column.label()).append("　").append(displayValue(row.at(column.path())));
            }
            model.put("row0", description.toString());
            line("row0", Map.of("@path", "/row0"));
        } else {
            var values = new ArrayList<List<String>>();
            for (var row : rows) {
                values.add(columns.stream().map(column -> displayValue(row.at(column.path()))).toList());
            }
            var measures = new LinkedHashMap<String,MeasurePolicy.Decision>();
            for (var column : columns) {
                measures.put(column.path(), MeasurePolicy.decide(data, spec, rows, column.path(), column.label()));
            }
            var headings = columns.stream().map(column -> {
                String unit = measures.get(column.path()).unit();
                return converted && rows.get(0).at(column.path()).isNumber() && unit != null
                        ? column.label() + "（" + unit + "）" : column.label();
            }).toList();
            A2uiBasicTable.append(components, children, model, headings, values);
            var value = spec.path("valuePath").asText("");
            blocked = measures.containsKey(value) && !measures.get(value).comparable();
            if (columns.size() == 2 || !measures.containsKey(value)) {
                blocked |= columns.stream().anyMatch(col -> !measures.get(col.path()).comparable()
                        && (rows.get(0).at(col.path()).isNumber()
                            || rows.get(0).at(col.path()).asText().matches("[-+]?[0-9]+([.][0-9]+)?")));
            }
            blocked |= !MeasurePolicy.consistent(rows);
            String total = displayedTotal(spec, columns, rows, measures);
            if (total != null) line("tableTotal", total);
        }
        var display = request(id, false);
        if (!blocked) return display;
        var copy = new LinkedHashMap<>(display);
        copy.put("extension", Map.of("a2ui", ((Map<?,?>) display.get("extension")).get("a2ui"), "chartDisabled", true));
        return copy;
    }

    // Text clients get the same selected cells and server-calculated totals, never model-invented quantities.
    public static String displayText(ObjectMapper mapper, Object request) {
        JsonNode card = mapper.valueToTree(request);
        var surface = card.at("/extension/a2ui/messages/0/createSurface");
        var text = new StringBuilder(card.path("title").asText("查询结果"));
        for (var item : surface.path("components")) {
            if (item.path("id").asText().equals("tableTotal")) text.append("\n").append(item.path("text").asText());
        }
        var cells = surface.path("dataModel");
        if (cells.has("row0")) text.append("\n").append(cells.path("row0").asText());
        for (int row = 0; cells.has("cell" + row + "_0"); row++) {
            text.append("\n");
            for (int col = 0; cells.has("cell" + row + "_" + col); col++) {
                if (col > 0) text.append(" · ");
                text.append(cells.path("cell" + row + "_" + col).asText());
            }
        }
        return text.toString();
    }

    private static String displayValue(JsonNode value) {
        if (value == null || value.isMissingNode() || value.isNull()) throw new ReadValidationException(MISSING_VALUE);
        if (value.isNumber()) return decimalText(value.decimalValue());
        if (!value.isTextual()) return scalar(value, 180);
        // Normalize presentation only. Never rewrite choice IDs, input, paths or raw results.
        String text = value.textValue().replaceAll("[\\r\\n\\t]+", " ");
        if (text.chars().anyMatch(Character::isISOControl)) throw new ReadValidationException(CONTROL_CHARACTER);
        text = text.strip();
        if (text.isEmpty()) throw new ReadValidationException(MISSING_VALUE);
        if (text.length() <= 180) return text;
        int end = Character.isHighSurrogate(text.charAt(169)) ? 169 : 170;
        return text.substring(0, end) + "…（已截断）";
    }

    private static String decimalText(BigDecimal value) {
        BigDecimal normalized = value.stripTrailingZeros();
        // Bound exponent expansion before allocating a plain string or aligning scales for addition.
        if (normalized.precision() > 180 || Math.abs((long) normalized.scale()) > 180) throw new ReadValidationException(TEXT_LIMIT);
        String text = normalized.toPlainString();
        if (text.length() > 180) throw new ReadValidationException(TEXT_LIMIT);
        return text;
    }

    /** Optional totals refer only to visible rows and an explicitly selected, numeric column. */
    private static String displayedTotal(JsonNode spec, List<Column> columns, JsonNode rows,
                                         Map<String, MeasurePolicy.Decision> measures) {
        if (!spec.hasNonNull("sumPath")) return null;
        try {
            String path = ReadPaths.metricPointer(spec, "sumPath", rows);
            var matches = columns.stream().filter(c -> c.path().equals(path)).toList();
            if (matches.size() != 1) return null;
            if (!measures.get(path).additive()) return null;
            String unit = measures.get(path).unit();
            BigDecimal sum = BigDecimal.ZERO;
            for (var row : rows) {
                JsonNode value = row.at(path);
                if (!value.isNumber()) return null;
                sum = sum.add(value.decimalValue().stripTrailingZeros());
            }
            boolean ambiguous = columns.stream().anyMatch(c -> !c.path().equals(path) && rows.get(0).at(c.path()).isNumber());
            String metric = ambiguous ? "（" + matches.get(0).label() + "）" : "";
            return "所示合计" + metric + "　" + decimalText(sum) + (unit == null ? "" : " " + unit);
        } catch (IllegalArgumentException | ArithmeticException invalidTotal) {
            // An unsuitable unit, pointer or sum must not hide the underlying rows.
            return null;
        }
    }

    private void line(String id, Object text) {
        children.add(id);
        components.add(Map.of("id", id, "component", "Text", "text", text, "variant", "body"));
    }

    private void button(String id, String text, String action, Map<String, Object> context) {
        children.add(id);
        components.add(Map.of("id", id + "Text", "component", "Text", "text", text));
        components.add(Map.of("id", id, "component", "Button", "child", id + "Text",
                "variant", "cancel".equals(action) ? "borderless" : "submit".equals(id) ? "primary" : "default",
                "action", Map.of("event", Map.of("name", action, "context", context))));
    }

    private Map<String, Object> request(String id, boolean waiting) {
        var create = Map.of("version", "1.0", "createSurface",
                Map.of("surfaceId", id, "catalogId", CATALOG, "components", components, "dataModel", model));
        return Map.of("type", waiting ? "AGENT_INPUT" : "AGENT_DISPLAY", "component", "a2ui",
                "interactionId", id, "title", title, "message", title,
                "behavior", Map.of("blocking", waiting), "presentation", Map.of("mode", "text_and_card"),
                "extension", Map.of("a2ui", Map.of("messages", List.of(create))));
    }

    static JsonNode rows(JsonNode spec, JsonNode data) {
        if (data == null) throw new ReadValidationException(MISSING_VALUE);
        JsonNode node = data.at(spec.hasNonNull("itemsPath") ? pointer(spec, "itemsPath") : "");
        if (node.isMissingNode() || node.isNull()) throw new ReadValidationException(MISSING_VALUE);
        return node;
    }

    static String scalar(JsonNode value, int max) {
        if (value == null || !value.isTextual() && !value.isNumber() && !value.isBoolean())
            throw new ReadValidationException(NON_SCALAR);
        if (value.asText().chars().anyMatch(Character::isISOControl))
            throw new ReadValidationException(CONTROL_CHARACTER);
        String text = value.asText().strip();
        if (text.isEmpty() || text.length() > max) throw new ReadValidationException(TEXT_LIMIT);
        return text;
    }

    static String label(JsonNode node, String name) {
        if (!node.path(name).isTextual()) throw new ReadValidationException(INPUT_TYPE);
        String text = scalar(node.get(name), 100);
        if (privateName(text)) throw new ReadValidationException(RESTRICTED_FIELD);
        return text;
    }

    /** Describe available pointers, never send business values a second time or guess a path. */
    static List<Map<String, Object>> projections(JsonNode data, boolean typed) {
        var candidates = new ArrayList<Map<String, Object>>();
        collect(data, "", 0, candidates, new int[]{128}, typed);
        // RuntimeMcpToolExecutionService wraps a successful SDK return value in {"data": ...}.
        // A flat object is a single row. Do not project envelope metadata or promote an empty,
        // oversized or otherwise unusable nested collection to a successful summary.
        if (candidates.isEmpty() && data != null && data.size() == 1 && data.path("data").isObject()) {
            var row = data.path("data");
            for (var field : row) if (field.isContainerNode()) return candidates;
            addProjection(row, null, "/data", candidates);
        }
        return candidates;
    }

    private static void collect(JsonNode node, String path, int depth,
                                List<Map<String, Object>> result, int[] remaining, boolean typed) {
        if (node == null || depth > 5 || remaining[0]-- <= 0 || result.size() >= 4) return;
        if (node.isArray()) {
            if (node.isEmpty() || node.size() > (typed ? 100 : 48)) return;
            if (typed && node.get(0).isValueNode()) {
                try {
                    for (var row : node) scalar(row, 100);
                    result.add(Map.of("itemsPath", path, "rows", node.size(), "rowPaths", List.of("")));
                } catch (ReadValidationException ignored) {
                    // A scalar list must be usable in full.
                }
                return;
            }
            addProjection(node.get(0), node, path, result);
            if (typed && node.get(0).isObject() && !result.isEmpty()
                    && path.equals(result.get(result.size() - 1).get("itemsPath"))) {
                var children = new ArrayList<String>();
                for (var row : node) {
                    var fields = row.fields();
                    while (fields.hasNext() && children.size() < 4 && remaining[0]-- > 0) {
                        var entry = fields.next();
                        var name = entry.getKey();
                        if (entry.getValue().isArray() && !entry.getValue().isEmpty() && entry.getValue().get(0).isObject()
                                && safePathPart(name) && !"_measures".equals(name) && !children.contains("/" + name))
                            children.add("/" + name);
                    }
                }
                if (!children.isEmpty()) {
                    var selected = new LinkedHashMap<>(result.get(result.size() - 1));
                    selected.put("childrenPaths", children);
                    result.set(result.size() - 1, selected);
                }
            }
        } else if (node.isObject()) {
            var names = node.fieldNames();
            while (names.hasNext() && result.size() < 4 && remaining[0] > 0) {
                String name = names.next();
                if (!"_measures".equals(name) && safePathPart(name)) collect(node.get(name), path + "/" + name, depth + 1, result, remaining, typed);
            }
            if (depth == 0 && result.isEmpty()) addProjection(node, null, path, result);
        }
    }

    private static boolean safePathPart(String name) {
        return name.matches("[\\p{L}_][\\p{L}\\p{N}_-]{0,47}") && !privateName(name);
    }

    private static void addProjection(JsonNode first, JsonNode array, String path, List<Map<String, Object>> result) {
        var paths = new ArrayList<String>();
        var names = first.fieldNames();
        while (names.hasNext() && paths.size() < 24) {
            String name = names.next();
            boolean counter = ReadPaths.counterName(name);
            if (!counter && !safePathPart(name)) continue;
            try {
                boolean verified = true;
                if (array == null) {
                    displayValue(first.get(name));
                    verified = !counter || ReadPaths.counter(first.get(name));
                } else {
                    for (var row : array) {
                        displayValue(row.get(name));
                        if (counter && !ReadPaths.counter(row.get(name))) verified = false;
                    }
                }
                if (!verified) continue;
                paths.add("/" + name);
            } catch (IllegalArgumentException missingOrPrivate) {
                // Never advertise columns that do not render for every row.
            }
        }
        if (!paths.isEmpty()) result.add(Map.of("itemsPath", path, "rows", array == null ? 1 : array.size(),
                "rowPaths", paths));
    }

    /** A read projection never traverses traces, internal tool calls or checkpoint state. */
    public static JsonNode readData(ObjectMapper mapper, Object output) {
        try {
            if (output == null) return null;
            String raw = output instanceof String s ? s : mapper.writeValueAsString(output);
            if (raw.length() > 65536) return null;
            JsonNode data = mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(raw);
            return data != null && data.isContainerNode() ? data : null;
        } catch (Exception ignored) {
            return null;
        }
    }
}
