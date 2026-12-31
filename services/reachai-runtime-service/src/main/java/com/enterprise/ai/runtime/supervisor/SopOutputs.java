package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.capability.HttpApiJsonBinding;
import com.enterprise.ai.runtime.agent.RuntimeResolvedWorkflowTarget;
import com.enterprise.ai.runtime.execution.interaction.ReadPaths;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowSchemaResolver;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.runtime.supervisor.SupervisorPromptSupport.sanitizeModelArgs;

/** A binding can only project declared fields from a public, complete JSON result.
 * Never inspect the executor's private node values, checkpoints, hidden tool results or prose. */
final class SopOutputs {
    private SopOutputs() {}
    private static final Set<String> SCALARS = Set.of("integer", "number", "boolean", "string");
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    static boolean simpleRead(SupervisorRunState state, RuntimeResolvedWorkflowTarget target) {
        var tool = target.tool();
        if (!Boolean.TRUE.equals(tool.getReadOnly()) || !"READ".equals(tool.getRiskLevel()) || state.adapter.policyService.requiresWorkflowConfirmation(
                        state.request.config(), tool)) return false;
        try {
            // Owner checks govern external calls. A local transform has no source to re-authorize.
            var version = target.version();
            return !version.businessMounted() && version.localReadOnly()
                    || state.adapter.repeatableReadPolicy != null && state.adapter.repeatableReadPolicy.isRepeatable(tool, target);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static JsonNode parse(String text) {
        if (text == null || text.isBlank() || text.length() > 262144) return JSON.missingNode();
        try { return JSON.readTree(text); }
        catch (java.io.IOException invalid) { return JSON.missingNode(); }
    }

    static String field(String name) {
        ReadPaths.checkKey(name);
        if (sanitizeModelArgs(Map.of(name, true)).isEmpty()
                || Set.of("workflowId", "workflowVersionId", "nodeOutput", "lastOutput", "previousOutput",
                        "approved", "approval", "confirmed", "approvalGrant").contains(name))
            throw new IllegalArgumentException("Reserved SOP field");
        return name;
    }

    /** Key -> leaf schema. Support scalar fields, scalar arrays and a single column of a row array. */
    static Map<String,JsonNode> fields(RuntimeResolvedWorkflowTarget target) {
        var version = target.version();
        JsonNode schema = parse(version.getSnapshotJson()).path("outputSchemaJson");
        if (schema.isTextual()) schema = parse(schema.textValue());
        if (schema.isMissingNode() || schema.isNull()) schema = parse(version.getGraphSpecSnapshotJson()).path("outputSchema");
        var result = declared(schema);
        String narrowed = target.tool().getOutputSchemaOverrideJson();
        if (narrowed != null && !narrowed.isBlank()) {
            var allowed = declared(parse(narrowed));
            result.entrySet().removeIf(e -> !e.getValue().equals(allowed.get(e.getKey())));
        }
        return result;
    }

    private static boolean permitted(String name, JsonNode schema) {
        try { field(name); }
        catch (IllegalArgumentException unsafe) { return false; }
        return !schema.path("writeOnly").asBoolean() && !schema.path("sensitive").asBoolean()
                && !"password".equals(schema.path("format").asText());
    }

    private static Map<String,JsonNode> declared(JsonNode schema) {
        var fields = new LinkedHashMap<String,JsonNode>();
        if (!"object".equals(schema.path("type").asText()) || schema.path("properties").size() > 64) return fields;
        schema.path("properties").fields().forEachRemaining(e -> {
            String key = e.getKey();
            JsonNode spec = e.getValue();
            if (!permitted(key, spec)) return;
            if (SCALARS.contains(spec.path("type").asText())) fields.put(key, spec);
            if (!"array".equals(spec.path("type").asText())) return;
            var item = spec.path("items");
            if (!permitted(key, item)) return;
            if (SCALARS.contains(item.path("type").asText())) fields.put(key, spec);
            if ("object".equals(item.path("type").asText()) && item.path("properties").size() <= 64) {
                item.path("properties").fields().forEachRemaining(column -> {
                    if (fields.size() < 64 && permitted(column.getKey(), column.getValue())
                            && SCALARS.contains(column.getValue().path("type").asText()))
                        fields.put(key + "[]." + column.getKey(),
                                JSON.createObjectNode().put("type", "array").set("items", column.getValue()));
                });
            }
        });
        fields.entrySet().removeIf(e -> HttpApiJsonBinding.unsupportedReason(e.getValue()) != null);
        return fields;
    }

    static Map<String,String> catalog(RuntimeResolvedWorkflowTarget target) {
        var types = new LinkedHashMap<String,String>();
        fields(target).forEach((path, spec) -> types.put(path, spec.has("items")
                ? "array<" + spec.path("items").path("type").asText() + ">" : spec.path("type").asText()));
        return types;
    }

    static Map<String,Object> project(RuntimeResolvedWorkflowTarget target, String answer, Set<String> wanted) {
        JsonNode body = parse(answer);
        var result = new LinkedHashMap<String,Object>();
        var fields = fields(target);
        for (String path : wanted) {
            var schema = fields.get(path);
            if (schema == null) continue;
            int index = path.indexOf("[].");
            var data = body.path(index == -1 ? path : path.substring(0, index));
            if (data.isMissingNode() || data.isNull()) continue;
            try {
                Object value;
                if (index < 0) value = JSON.convertValue(data, Object.class);
                else {
                    if (!data.isArray() || data.size() > HttpApiJsonBinding.MAX_ITEMS) continue;
                    List<Object> column = new ArrayList<>();
                    for (var row : data) {
                        JsonNode leaf = row.path(path.substring(index + 3));
                        if (leaf.isMissingNode()) throw new IllegalArgumentException("Incomplete SOP column");
                        column.add(JSON.convertValue(leaf, Object.class));
                    }
                    value = column;
                }
                result.put(path, HttpApiJsonBinding.bind(schema, value, JSON));
            } catch (IllegalArgumentException unavailable) {
                // The next step must stop or use an explicitly reviewed alternative. No inferred defaults.
            }
        }
        return Map.copyOf(result);
    }

    static void validateInput(RuntimeResolvedWorkflowTarget target, Map<String,Object> values, Set<String> bound) {
        var published = parse(RuntimeWorkflowSchemaResolver.publishedInputSchemaJson(JSON, target.version()));
        for (var schema : List.of(published, JSON.valueToTree(SupervisorPromptSupport.effectiveInputSchema(
                JSON, target.tool(), target)))) {
            if (!"object".equals(schema.path("type").asText())) throw new IllegalArgumentException("Missing SOP input");
            for (String key : bound) {
                var spec = schema.path("properties").path(field(key));
                if (!permitted(key, spec) || !spec.hasNonNull("type"))
                    throw new IllegalArgumentException("Missing SOP input field");
            }
            HttpApiJsonBinding.bind(schema, values, JSON);
        }
    }
}
