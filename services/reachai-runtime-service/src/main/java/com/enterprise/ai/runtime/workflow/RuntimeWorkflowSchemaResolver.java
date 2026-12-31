package com.enterprise.ai.runtime.workflow;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.Map;

/** Published contracts never fall back to the working copy. GraphSpec declares only inputSchema. */
public final class RuntimeWorkflowSchemaResolver {

    private RuntimeWorkflowSchemaResolver() {
    }

    public static String inputSchemaJson(ObjectMapper objectMapper,
                                         RuntimeWorkflowDefinitionEntity workflow,
                                         RuntimeWorkflowVersionEntity version) {
        if (version != null) {
            return publishedInputSchemaJson(objectMapper, RuntimeWorkflowPublishedVersionView.fromEntity(version));
        }
        if (workflow == null) return null;
        String explicit = workflow.getInputSchemaJson();
        return StringUtils.hasText(explicit) ? explicit.trim()
                : graphSchemaJson(objectMapper, workflow.getGraphSpecJson(), "inputSchema");
    }

    public static String outputSchemaJson(ObjectMapper objectMapper,
                                          RuntimeWorkflowDefinitionEntity workflow,
                                          RuntimeWorkflowVersionEntity version) {
        if (version != null) {
            return schemaJson(objectMapper, readMap(objectMapper, version.getSnapshotJson()).get("outputSchemaJson"));
        }
        if (workflow == null || !StringUtils.hasText(workflow.getOutputSchemaJson())) return null;
        return workflow.getOutputSchemaJson().trim();
    }

    public static String publishedInputSchemaJson(ObjectMapper objectMapper,
                                                 RuntimeWorkflowPublishedVersionView version) {
        if (version == null) return null;
        Map<String, Object> snapshot = readMap(objectMapper, version.getSnapshotJson());
        String explicit = schemaJson(objectMapper, snapshot.get("inputSchemaJson"));
        return StringUtils.hasText(explicit) ? explicit : graphSchemaJson(objectMapper,
                version.getGraphSpecSnapshotJson(), "inputSchema");
    }

    /** An explicit tool binding with properties overrides the pinned published input contract. */
    public static String publishedInputSchemaJson(ObjectMapper objectMapper,
                                                  RuntimeWorkflowPublishedVersionView version,
                                                  String bindingOverrideJson) {
        Map<String, Object> override = readMap(objectMapper, bindingOverrideJson);
        if (override != null && override.get("properties") instanceof Map<?, ?> properties && !properties.isEmpty()) {
            return bindingOverrideJson;
        }
        return publishedInputSchemaJson(objectMapper, version);
    }

    private static String graphSchemaJson(ObjectMapper objectMapper, String graphJson, String graphField) {
        if (!StringUtils.hasText(graphJson)) {
            return null;
        }
        return schemaJson(objectMapper, readMap(objectMapper, graphJson).get(graphField));
    }

    private static Map<String, Object> readMap(ObjectMapper objectMapper, String json) {
        if (!StringUtils.hasText(json)) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() { });
        } catch (Exception ignored) {
            return Map.of();
        }
    }

    private static String schemaJson(ObjectMapper objectMapper, Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String json) {
            return StringUtils.hasText(json) ? json.trim() : null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ignored) {
            return null;
        }
    }

}
