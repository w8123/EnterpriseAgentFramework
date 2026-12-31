package com.enterprise.ai.runtime.execution.interaction;

import com.enterprise.ai.runtime.execution.AgentInputSessionService;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Optional rendering of an existing Workflow request. The original request alone defines submission and routing. */
final class WorkflowA2uiProjection {
    private static final Set<String> FIELD_KEYS = Set.of("key", "name", "id", "type", "label", "description",
            "required", "placeholder", "targetPath", "component", "source", "slotFilling", "options");
    private static final Set<String> RESERVED = Set.of("__proto__", "prototype", "constructor", "toString",
            "toLocaleString", "valueOf", "isPrototypeOf", "hasOwnProperty", "propertyIsEnumerable");
    private static final Pattern PRIVATE = Pattern.compile(
            "(?i)password|passwd|secret|token|credential|authorization|cookie|api[_-]?key|private[_-]?key|密码|口令|密钥|验证码");
    private final List<Map<String, Object>> components = new ArrayList<>();
    private final List<String> children = new ArrayList<>();
    private final Map<String, Object> model = new LinkedHashMap<>();

    private WorkflowA2uiProjection(String title) {
        components.add(Map.of("id", "root", "component", "Card", "child", "body"));
        components.add(Map.of("id", "body", "component", "Column", "children", children));
        line("heading", label(title));
    }

    static Map<String, Object> from(WorkflowInteractionUiRequest request, Map<String, Object> config) {
        if (WorkflowInteractionPresentationPolicy.TEXT_ONLY.equals(WorkflowInteractionPresentationPolicy.mode(request))
                || request.interactionId() == null || !request.interactionId().matches("[A-Za-z0-9_-]{1,128}")
                || RESERVED.contains(request.interactionId()) || request.extension().containsKey("rendererKey")
                || config.containsKey("assignedApproval") || config.containsKey("approvalAssignment")
                || config.containsKey("validation") || config.containsKey("validations") || config.containsKey("rules")
                || Boolean.TRUE.equals(request.behavior().get("disabled"))) return null;
        try {
            var ui = new WorkflowA2uiProjection(request.title());
            switch (request.type()) {
                case "COLLECT_INPUT", "USER_CHOICE" -> {
                    require(request.schema().isEmpty() && !Boolean.TRUE.equals(request.behavior().get("readonly")));
                    require(!"true".equalsIgnoreCase(String.valueOf(config.get("multiple"))));
                    var actions = actions(request.actions());
                    if ("COLLECT_INPUT".equals(request.type())) {
                        require(config.get("fields") instanceof List<?> fields && request.fields() != null
                                && fields.size() == request.fields().size());
                        ui.form(request, actions.get("submit"));
                    } else {
                        ui.choices(request);
                    }
                    if (actions.containsKey("cancel")) ui.button("cancel", actions.get("cancel"), "cancel", Map.of());
                }
                case "PRESENT_OUTPUT" -> {
                    require(request.actions().isEmpty());
                    ui.display(request);
                }
                default -> { return null; }
            }
            var create = Map.of("surfaceId", request.interactionId(), "catalogId", AgentInputSessionService.CATALOG,
                    "components", ui.components, "dataModel", ui.model);
            return Map.of("messages", List.of(Map.of("version", "1.0", "createSurface", create)));
        } catch (IllegalArgumentException | ArithmeticException unsupported) {
            // Keep the original control intact if any part of the request cannot be represented.
            return null;
        }
    }

    private static Map<String, String> actions(List<Map<String, Object>> actions) {
        var labels = new LinkedHashMap<String, String>();
        for (var action : actions) {
            require(Set.of("key", "id", "action", "label", "style", "type").containsAll(action.keySet()));
            String name = text(first(action, "action", "key", "id"), 32);
            require("submit".equals(name) || "cancel".equals(name));
            for (String alias : List.of("action", "key", "id")) {
                require(!action.containsKey(alias) || name.equals(action.get(alias)));
            }
            String fallback = "submit".equals(name) ? "提交" : "取消";
            require(labels.put(name, label(action.getOrDefault("label", fallback))) == null);
        }
        require(labels.containsKey("submit"));
        return labels;
    }

    private void form(WorkflowInteractionUiRequest request, String submit) {
        require("form".equals(request.component()) && request.options() == null && request.fields().size() <= 6);
        var values = new LinkedHashMap<String, String>();
        var context = new LinkedHashMap<String, Object>();
        for (var field : request.fields()) {
            require(FIELD_KEYS.containsAll(field.keySet()));
            String key = label(field.get("key"));
            require(key.matches("[A-Za-z][A-Za-z0-9_]{0,63}") && !RESERVED.contains(key) && !values.containsKey(key));
            if (field.get("targetPath") instanceof String path) require(!PRIVATE.matcher(path).find());
            require(Set.of("string", "text", "number", "integer", "int").contains(String.valueOf(field.get("type"))));
            require(Set.of("input", "text", "number", "integer").contains(String.valueOf(field.getOrDefault("component", "input"))));
            require(field.get("required") == null || field.get("required") instanceof Boolean);
            require(field.get("options") == null || field.get("options") instanceof List<?> options && options.isEmpty());
            require(!(field.get("slotFilling") instanceof Map<?, ?> slots) || !Boolean.TRUE.equals(slots.get("enabled")));
            Object initial = request.prefilled().get(key);
            require(initial == null || initial instanceof String || initial instanceof Number);
            String value = initial == null ? "" : initial instanceof Number number ? decimal(number) : (String) initial;
            require(value.length() <= 2000 && value.chars().noneMatch(Character::isISOControl));
            var binding = Map.of("@path", "/values/" + key);
            values.put(key, value);
            context.put(key, binding);
            String id = "field" + values.size();
            children.add(id);
            components.add(Map.of("id", id, "component", "TextField", "label", label(field.get("label")), "value", binding));
        }
        require(!values.isEmpty() && values.keySet().containsAll(request.prefilled().keySet()));
        model.put("values", values);
        button("submit", submit, "submit", context);
    }

    private void choices(WorkflowInteractionUiRequest request) {
        require(("choice".equals(request.component()) || "select".equals(request.component()))
                && request.options() != null && !request.options().isEmpty() && request.options().size() <= 12
                && request.prefilled().isEmpty());
        if (request.fields() != null) {
            require(request.fields().size() == 1);
            var field = request.fields().get(0);
            require(FIELD_KEYS.containsAll(field.keySet()));
            require(Set.of("string", "choice", "select", "enum", "radio").contains(String.valueOf(field.get("type"))));
            require(Set.of("input", "choice", "select", "radio").contains(String.valueOf(field.getOrDefault("component", "input"))));
        }
        var values = new HashSet<String>();
        var labels = new HashSet<String>();
        for (var option : request.options()) {
            require(Set.of("id", "key", "name", "value", "label", "route", "description").containsAll(option.keySet()));
            require(option.get("description") == null || "".equals(option.get("description")));
            var value = first(option, "value", "id", "key");
            String scalar = scalar(value);
            Object display = first(option, "label", "name");
            String label = label(display == null ? scalar : display);
            require(values.add(scalar) && labels.add(label));
            String id = "choice" + values.size();
            button(id, label, "submit", Map.of("choiceRef", id));
        }
    }

    private void display(WorkflowInteractionUiRequest request) {
        require(Set.of("columns", "resultView").containsAll(request.schema().keySet()));
        Object data = request.data();
        if ("detail".equals(request.component())) {
            require(!request.schema().containsKey("columns") && data instanceof Map<?, ?>);
            var details = (Map<?, ?>) data;
            require(!details.isEmpty() && details.size() <= 6);
            var lines = new ArrayList<String>();
            details.forEach((key, value) -> lines.add(key(key) + "　" + scalar(value)));
            model.put("row0", String.join("\n", lines));
            line("row0", Map.of("@path", "/row0"));
            return;
        }
        require("table".equals(request.component()) && data != null);
        var rows = data instanceof List<?> list ? list : List.of(data);
        require(!rows.isEmpty() && (rows.size() <= 12 || rows.size() <= 48 && request.extension().containsKey("renderSchema")) && rows.get(0) instanceof Map<?, ?>);
        Map<?, ?> first = (Map<?, ?>) rows.get(0);
        Object declared = request.schema().get("columns");
        if (declared == null && data instanceof Map<?, ?> wrapper) declared = wrapper.get("columns");
        var columns = new LinkedHashMap<String, String>();
        if (declared == null) {
            require(first.size() <= 6);
            first.keySet().forEach(name -> columns.put(key(name), key(name)));
        } else {
            require(declared instanceof List<?> defs && !defs.isEmpty() && defs.size() <= 6);
            for (var item : (List<?>) declared) {
                String key;
                String label;
                if (item instanceof Map<?, ?> column) {
                    require(Set.of("key", "field", "name", "title", "label").containsAll(column.keySet()));
                    key = key(first(column, "key", "field", "name"));
                    Object title = first(column, "label", "title");
                    label = title == null ? key : label(title);
                } else {
                    label = key = key(item);
                }
                require(columns.put(key, label) == null);
            }
        }
        var values = new ArrayList<List<String>>();
        for (Object row : rows) {
            require(row instanceof Map<?, ?>);
            values.add(columns.keySet().stream().map(k -> scalar(((Map<?, ?>) row).get(k))).toList());
        }
        A2uiBasicTable.append(components, children, model, List.copyOf(columns.values()), values);
    }

    private void line(String id, Object text) {
        children.add(id);
        components.add(Map.of("id", id, "component", "Text", "variant", "body", "text", text));
    }

    private void button(String id, String label, String action, Map<String, Object> context) {
        children.add(id);
        components.add(Map.of("id", id + "Text", "component", "Text", "text", label));
        components.add(Map.of("id", id, "component", "Button", "child", id + "Text",
                "variant", "cancel".equals(action) ? "borderless" : "submit".equals(id) ? "primary" : "default",
                "action", Map.of("event", Map.of("name", action, "context", context))));
    }

    private static Object first(Map<?, ?> source, String... names) {
        for (var name : names) if (source.get(name) != null) return source.get(name);
        return null;
    }

    private static String key(Object value) {
        String name = label(value);
        require(!RESERVED.contains(name));
        return name;
    }

    private static String label(Object value) {
        String label = text(value, 100);
        require(!PRIVATE.matcher(label).find());
        return label;
    }

    private static String scalar(Object value) {
        if (value instanceof Number number) return decimal(number);
        if (value instanceof Boolean bool) return bool.toString();
        return text(value, 180);
    }

    private static String decimal(Number value) {
        var number = new BigDecimal(value.toString()).stripTrailingZeros();
        require(number.precision() <= 180 && Math.abs((long) number.scale()) <= 180);
        return text(number.toPlainString(), 180);
    }

    private static String text(Object value, int max) {
        if (value instanceof String text && !text.isBlank() && text.length() <= max
                && text.chars().noneMatch(Character::isISOControl)) return text;
        throw new IllegalArgumentException("Expected a bounded scalar");
    }

    private static void require(boolean supported) {
        if (!supported) throw new IllegalArgumentException("Unsupported Workflow projection");
    }
}
