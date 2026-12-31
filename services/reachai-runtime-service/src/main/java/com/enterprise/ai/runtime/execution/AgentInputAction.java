package com.enterprise.ai.runtime.execution;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.runtime.execution.AgentInputSessionService.invalid;

/** The stored surface is the authority for which button and inputs are available. */
record AgentInputAction(String name, String source, Map<String, Object> values) {

    static AgentInputAction read(Map<String, Object> ui, Map<String, Object> submit) {
        String action = text(submit.get("action"));
        check(Set.of("submit", "cancel").contains(action));
        Map<?, ?> values = object(submit.getOrDefault("values", Map.of()));
        if ("cancel".equals(action) && values.isEmpty()) {
            return new AgentInputAction(action, "", Map.of());
        }
        check(values.keySet().equals(Set.of("a2ui")));
        Map<?, ?> message = object(values.get("a2ui"));
        check(message.keySet().equals(Set.of("version", "action")) && "1.0".equals(message.get("version")));
        Map<?, ?> event = object(message.get("action"));
        check(event.keySet().equals(Set.of("name", "surfaceId", "sourceComponentId", "timestamp", "context")));
        check(ui.get("interactionId").equals(event.get("surfaceId")));
        String source = text(event.get("sourceComponentId"));
        try {
            Instant.parse(text(event.get("timestamp")));
        } catch (DateTimeParseException ex) {
            throw invalid();
        }
        Map<?, ?> context = object(event.get("context"));
        Map<?, ?> button = null;
        Map<String, Object> fields = new LinkedHashMap<>();
        for (Object component : components(ui)) {
            Map<?, ?> node = object(component);
            if (source.equals(node.get("id"))) {
                check(button == null && "Button".equals(node.get("component")));
                button = object(object(node.get("action")).get("event"));
            }
            if ("TextField".equals(node.get("component"))) {
                Map<?, ?> binding = object(node.get("value"));
                String path = text(binding.get("@path"));
                check(path.matches("/values/[A-Za-z][A-Za-z0-9_]{0,49}"));
                String key = path.substring("/values/".length());
                check(fields.put(key, binding) == null && fields.size() <= 6);
            }
        }
        check(button != null && text(event.get("name")).equals(button.get("name")));
        Map<?, ?> expected = button.containsKey("context") ? object(button.get("context")) : Map.of();
        check(action.equals(button.get("name")) || ("submit".equals(action) && expected.containsKey("choiceRef")
                && text(button.get("name")).matches("select[A-Z][a-zA-Z0-9_]{0,47}")));
        check(context.keySet().equals(expected.keySet()));
        if ("cancel".equals(action)) {
            check(context.isEmpty());
            return new AgentInputAction(action, source, Map.of());
        }
        Map<String, Object> answers = new LinkedHashMap<>();
        if (expected.containsKey("choiceRef")) {
            String ref = text(expected.get("choiceRef"));
            check(ref.equals(context.get("choiceRef")));
            answers.put("choiceRef", ref);
            fields.put("choiceRef", ref);
        }
        check(!fields.isEmpty() && fields.equals(expected));
        for (String key : fields.keySet()) {
            if ("choiceRef".equals(key)) continue;
            if ("".equals(context.get(key)) && canOmit(ui,key)) {
                answers.put(key,"");
                continue;
            }
            String value = text(context.get(key));
            check(value.length() <= 500 && value.indexOf('\0') < 0);
            answers.put(key, value.strip());
        }
        return new AgentInputAction(action, source, Map.copyOf(answers));
    }

    // This hint only admits the empty wire value. ReadArguments rechecks the saved
    // dependency and the pinned contract before a pending interaction can be claimed.
    private static boolean canOmit(Map<String, Object> ui, String key) {
        if (!(object(ui.get("extension")).get("typedInput") instanceof Map<?,?> input)
                || !"1.0".equals(input.get("version")) || !(input.get("fields") instanceof List<?> hints)) return false;
        for (var item : hints) {
            if (item instanceof Map<?,?> hint && key.equals(hint.get("key")))
                return Boolean.FALSE.equals(hint.get("required")) || hint.containsKey("visibleWhen");
        }
        return false;
    }

    static List<?> components(Map<String, Object> ui) {
        check("AGENT_INPUT".equals(ui.get("type")) && "a2ui".equals(ui.get("component"))
                && Boolean.TRUE.equals(object(ui.get("behavior")).get("blocking")));
        Object messages = object(object(ui.get("extension")).get("a2ui")).get("messages");
        if (!(messages instanceof List<?> list) || list.size() != 1) throw invalid();
        Map<?, ?> envelope = object(list.get(0));
        Map<?, ?> surface = object(envelope.get("createSurface"));
        check("1.0".equals(envelope.get("version")) && AgentInputSessionService.CATALOG.equals(surface.get("catalogId"))
                && text(ui.get("interactionId")).equals(surface.get("surfaceId")));
        if (!(surface.get("components") instanceof List<?> components) || components.isEmpty()) throw invalid();
        return components;
    }

    private static void check(boolean valid) {
        if (!valid) throw invalid();
    }

    private static Map<?, ?> object(Object value) {
        if (value instanceof Map<?, ?> map) return map;
        throw invalid();
    }

    private static String text(Object value) {
        if (value instanceof String s && !s.isBlank()) return s;
        throw invalid();
    }
}
