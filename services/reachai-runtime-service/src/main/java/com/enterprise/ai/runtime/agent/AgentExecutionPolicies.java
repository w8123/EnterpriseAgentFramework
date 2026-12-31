package com.enterprise.ai.runtime.agent;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Immutable execution choices from the reviewed Agent version. Never sourced from the chat request. */
public record AgentExecutionPolicies(String engineProfile, String binding, Map<String, Policy> workflows) {
    public enum Mode { STRICT, SUPERVISED, SMART }
    public enum Routing { AUTO, PREFER, REQUIRED }
    public enum Scope { WORKFLOW, AGENT_READ }
    public record Policy(Mode mode, Routing routing, Scope scope, int maxDecisions, int maxExtraCalls) {}
    private static final Set<String> FIELDS = Set.of("mode","routing","scope","maxDecisions","maxExtraCalls");
    public static final AgentExecutionPolicies EMPTY = new AgentExecutionPolicies(null, null, Map.of());

    public static AgentExecutionPolicies parse(ObjectMapper mapper, String json) {
        if (json == null || json.isBlank()) return EMPTY;
        try {
            JsonNode root = mapper.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(json);
            if (root == null || !root.isObject()) throw invalid();
            String engine = text(root, "engineProfile", "");
            if (!engine.isEmpty() && (!engine.matches("[a-zA-Z0-9_.-]{1,64}")
                    || !root.path("interactivePlanner").asText("").isEmpty())) throw invalid();
            JsonNode entries = root.path("workflowPolicies");
            if (!entries.isMissingNode() && !entries.isObject()) throw invalid();
            var policies = new LinkedHashMap<String, Policy>();
            entries.fields().forEachRemaining(entry -> {
                String id = entry.getKey();
                var rule = entry.getValue();
                if (id.isBlank() || id.length() > 128 || !rule.isObject()) throw invalid();
                rule.fieldNames().forEachRemaining(key -> { if (!FIELDS.contains(key)) throw invalid(); });
                policies.put(id, new Policy(Mode.valueOf(text(rule, "mode", "")),
                        Routing.valueOf(text(rule, "routing", "AUTO")), Scope.valueOf(text(rule, "scope", "WORKFLOW")),
                        number(rule, "maxDecisions", 5, 1, 20), number(rule, "maxExtraCalls", 3, 0, 10)));
            });
            if (policies.values().stream().filter(p -> p.routing == Routing.REQUIRED).count() > 1) throw invalid();
            return new AgentExecutionPolicies(engine.isEmpty() ? null : engine, text(root,"engineBinding", null), Map.copyOf(policies));
        } catch (Exception malformed) {
            throw invalid();
        }
    }

    public String required() {
        return workflows.entrySet().stream().filter(e -> e.getValue().routing == Routing.REQUIRED)
                .map(Map.Entry::getKey).findFirst().orElse(null);
    }

    public boolean allows(String id) { return required() == null || required().equals(id); }

    private static String text(JsonNode node, String field, String fallback) {
        if (!node.has(field)) return fallback;
        if (!node.get(field).isTextual()) throw invalid();
        return node.get(field).textValue();
    }
    private static int number(JsonNode node, String field, int fallback, int min, int max) {
        if (!node.has(field)) return fallback;
        var value = node.path(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < min || value.intValue() > max) throw invalid();
        return value.intValue();
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("AGENT_WORKFLOW_POLICY_INVALID"); }
}
