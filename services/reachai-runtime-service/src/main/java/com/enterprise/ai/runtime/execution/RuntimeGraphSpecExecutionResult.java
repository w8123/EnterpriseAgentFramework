package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.execution.interaction.WorkflowApprovalAssignment;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * GraphSpec execution outcome. {@link #resumeCheckpoint()} is an internal resume state and must not be
 * copied into public API / SSE / uiRequest payloads.
 */
public record RuntimeGraphSpecExecutionResult(boolean success,
                                              String code,
                                              String answer,
                                              String nodeId,
                                              String nodeType,
                                              List<Map<String, Object>> steps,
                                              Map<String, Object> metadata,
                                              @JsonIgnore
                                              Map<String, Object> resumeCheckpoint) {

    public RuntimeGraphSpecExecutionResult {
        steps = steps == null ? List.of() : List.copyOf(steps);
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        resumeCheckpoint = resumeCheckpoint == null ? Map.of() : copyCheckpoint(resumeCheckpoint);
    }

    /** Node-level / failure constructors without a resume checkpoint. */
    public RuntimeGraphSpecExecutionResult(boolean success,
                                           String code,
                                           String answer,
                                           String nodeId,
                                           String nodeType,
                                           List<Map<String, Object>> steps,
                                           Map<String, Object> metadata) {
        this(success, code, answer, nodeId, nodeType, steps, metadata, Map.of());
    }

    /** The runtime recorded a successful business call returning data, including an empty result set. */
    public boolean hasBusinessDataEvidence() {
        if (!success || isWaitingUser() || !(metadata.get("workflowNodeTraces") instanceof List<?> nodes)) return false;
        return nodes.stream().anyMatch(item -> item instanceof Map<?, ?> node
                && "TOOL".equals(node.get("nodeType")) && "SUCCESS".equals(node.get("status"))
                && Boolean.TRUE.equals(node.get("confirmedBusinessData")));
    }

    public boolean isWaitingUser() {
        return WorkflowInteractionCodes.WAITING.equals(code);
    }

    /** Carry the same interaction contract through each parent without copying child outputs or replacing parent traces. */
    public void copyWaitingMetadataTo(Map<String, Object> target) {
        for (String key : List.of("uiRequest", "interactionId", "interactionType", "validationErrors", "missing",
                WorkflowApprovalAssignment.METADATA_KEY, WorkflowApprovalAssignment.POLICY_KEY)) {
            if (metadata.containsKey(key)) target.put(key, metadata.get(key));
        }
        target.put("status", "WAITING_USER");
    }

    /** Public projection of the first business read. No prior operation or nested partial execution may be hidden. */
    public String singleReadRefusal() {
        if (success || !"TOOL".equals(nodeType) || uiRequest() != null || nodeId == null
                || !com.enterprise.ai.common.capability.CapabilityInvocationResponse.BUSINESS_REFUSED.equals(code)
                || !(metadata.get("publicReadRefusal") instanceof String reason) || !reason.equals(answer)) return null;
        if (!(metadata.get("workflowNodeTraces") instanceof List<?> nodes) || nodes.isEmpty() || nodes.size() > 2) return null;
        if (nodes.size() == 2 && (!(nodes.get(0) instanceof Map<?, ?> input)
                || !"USER_INPUT".equals(input.get("nodeType")) || !"SUCCESS".equals(input.get("status")))) return null;
        return nodes.get(nodes.size() - 1) instanceof Map<?, ?> refusal && "FAILED".equals(refusal.get("status"))
                && "TOOL".equals(refusal.get("nodeType")) && code.equals(refusal.get("failureCode"))
                && nodeId.equals(refusal.get("nodeId")) ? reason : null;
    }

    /** Canonical execution lifecycle status derived from the executor outcome. */
    public WorkflowExecutionStatus executionStatus() {
        return WorkflowExecutionStatus.fromResult(success, code);
    }

    public Object uiRequest() {
        return metadata.get("uiRequest");
    }

    public String interactionId() {
        Object value = metadata.get("interactionId");
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    public RuntimeGraphSpecExecutionResult withResumeCheckpoint(Map<String, Object> context) {
        return new RuntimeGraphSpecExecutionResult(
                success, code, answer, nodeId, nodeType, steps, metadata, context);
    }

    public RuntimeGraphSpecExecutionResult withMetadata(Map<String, Object> nextMetadata) {
        return new RuntimeGraphSpecExecutionResult(
                success, code, answer, nodeId, nodeType, steps, nextMetadata, resumeCheckpoint);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> copyCheckpoint(Map<String, Object> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof Map<?, ?> nested) {
                copy.put(entry.getKey(), copyCheckpoint((Map<String, Object>) nested));
            } else if (value instanceof List<?> list) {
                // List.copyOf rejects null elements; workflow context (LOOP results etc.) may contain nulls.
                copy.put(entry.getKey(), new ArrayList<>(list));
            } else {
                copy.put(entry.getKey(), value);
            }
        }
        return Collections.unmodifiableMap(copy);
    }
}
