package com.enterprise.ai.runtime.workflow;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.Map;
import java.util.Objects;

/** Compare the editor input, not the execution graph with resolved publication pins. */
public final class RuntimeWorkflowDraftChanges {
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };
    private final ObjectMapper objectMapper;

    RuntimeWorkflowDraftChanges(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public static boolean hasChanges(ObjectMapper mapper, RuntimeWorkflowDefinitionEntity workflow,
                                     RuntimeWorkflowVersionEntity activeVersion) {
        return new RuntimeWorkflowDraftChanges(mapper).hasChanges(RuntimeWorkflowDefinitionView.fromEntity(workflow), activeVersion);
    }

    boolean hasChanges(RuntimeWorkflowDefinitionView workflow, RuntimeWorkflowVersionEntity activeVersion) {
        if (activeVersion == null || !Objects.equals(workflow.getId(), activeVersion.getWorkflowId())) return true;
        Map<String, Object> snapshot = readSnapshot(activeVersion.getSnapshotJson());
        if (snapshot == null || !Objects.equals(workflow.getId(), snapshot.get("id"))
                || !(snapshot.get("draftGraphSpec") instanceof String originalGraph) || !StringUtils.hasText(originalGraph)
                || !jsonEquals(workflow.getGraphSpecJson(), originalGraph)
                || !jsonEquals(workflow.getCanvasJson(), activeVersion.getCanvasSnapshotJson())) return true;
        return differs(snapshot, "projectId", workflow.getProjectId())
                || differs(snapshot, "projectCode", workflow.getProjectCode())
                || differs(snapshot, "keySlug", workflow.getKeySlug())
                || differs(snapshot, "name", workflow.getName())
                || differs(snapshot, "description", workflow.getDescription())
                || differs(snapshot, "workflowKind", workflow.getWorkflowKind())
                || differs(snapshot, "executionEngine", workflow.getExecutionEngine())
                || differsJson(snapshot, "inputSchemaJson", workflow.getInputSchemaJson())
                || differsJson(snapshot, "outputSchemaJson", workflow.getOutputSchemaJson())
                || differs(snapshot, "defaultModelInstanceId", workflow.getDefaultModelInstanceId())
                || differsJson(snapshot, "defaultResourceConfigJson", workflow.getDefaultResourceConfigJson())
                || differs(snapshot, "definitionAuthority", workflow.getDefinitionAuthority())
                || differs(snapshot, "creationChannel", workflow.getCreationChannel())
                || differsJson(snapshot, "extraJson", workflow.getExtraJson());
    }

    private boolean jsonEquals(String left, String right) {
        if (!StringUtils.hasText(left) || !StringUtils.hasText(right)) {
            return !StringUtils.hasText(left) && !StringUtils.hasText(right);
        }
        try {
            JsonNode leftNode = objectMapper.readTree(left);
            JsonNode rightNode = objectMapper.readTree(right);
            return Objects.equals(leftNode, rightNode);
        } catch (Exception ignored) {
            return Objects.equals(left.trim(), right.trim());
        }
    }

    private Map<String, Object> readSnapshot(String snapshotJson) {
        if (!StringUtils.hasText(snapshotJson)) {
            return null;
        }
        try {
            return objectMapper.readValue(snapshotJson, MAP_TYPE);
        } catch (Exception ignored) {
            return null;
        }
    }

    private boolean differs(Map<String, Object> snapshot, String key, Object currentValue) {
        Object snapshotValue = snapshot.get(key);
        if (snapshotValue instanceof Number || currentValue instanceof Number) {
            return !Objects.equals(
                    snapshotValue == null ? null : snapshotValue.toString(),
                    currentValue == null ? null : currentValue.toString());
        }
        return !Objects.equals(snapshotValue, currentValue);
    }

    private boolean differsJson(Map<String, Object> snapshot, String key, String currentValue) {
        Object snapshotValue = snapshot.get(key);
        return !jsonEquals(snapshotValue == null ? null : snapshotValue.toString(), currentValue);
    }
}
