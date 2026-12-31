package com.enterprise.ai.runtime.workflow;

import java.util.Map;

/** Workflow delivery requests an Agent attachment without depending on Agent configuration storage. */
public interface RuntimeWorkflowAgentAttachmentPort {
    /** The proposed tool and the attachment response must display the same generated name. */
    static String fallbackToolName(String keySlug) {
        String source = keySlug != null && !keySlug.isBlank() ? keySlug.trim() : "workflow_tool";
        String normalized = source.replaceAll("[^A-Za-z0-9_]", "_")
                .replaceAll("_+", "_")
                .replaceAll("^_+|_+$", "");
        if (normalized.isEmpty() || !Character.isLetter(normalized.charAt(0))) {
            normalized = "workflow_" + normalized;
        }
        if (normalized.length() < 2) {
            normalized = "workflow_tool";
        }
        return normalized.length() <= 128 ? normalized : normalized.substring(0, 128);
    }

    /**
     * Attaches within a project the caller already read from Runtime-owned records (for example the
     * Agent's own project), so no Capability project lookup is needed.
     */
    AttachmentResult attachInKnownProject(Long projectId, String projectCode, AttachRequest request);
    /** Page Workbench delivery only; it still auto-selects the target without a revision (see docs/status.md). */
    AttachmentResult attachPageAssistantOnly(String workflowId, PageAssistantAttachRequest request);

    /** Signed people/AI path: requires the page copilot baseRevision, or createTarget when it does not exist. */
    AttachmentResult attachPageAssistantReviewed(String workflowId, PageAssistantAttachRequest request);

    /** What a person or AI must confirm before syncing a published Page Assistant into the project page copilot. */
    PageAssistantContext pageAssistantContext(String workflowId, Long projectId, String projectCode);

    public record AttachRequest(
            String workflowId,
            String agentId,
            String agentKeySlug,
            String modelInstanceId,
            String publishedBy,
            String toolName,
            String descriptionOverride,
            Map<String, Object> inputSchema,
            Map<String, Object> outputSchema,
            String riskLevel,
            String permissionKey,
            Boolean readOnly,
            Integer priority,
            String replaceWorkflowId,
            String baseRevision
    ) {
    }

    public record PageAssistantAttachRequest(
            Long projectId,
            String projectCode,
            String agentId,
            String modelInstanceId,
            String publishedBy,
            String replaceWorkflowId,
            String baseRevision,
            boolean createTarget
    ) {
    }

    public record AttachmentResult(
            String schema,
            Long projectId,
            String projectCode,
            AgentRef agent,
            WorkflowRef workflow,
            ActiveConfigRef activeConfig,
            String toolName,
            boolean created,
            boolean reused,
            String replacedWorkflowId
    ) {
    }

    /**
     * targetExists=false means attaching initializes the default page copilot (createTarget=true);
     * otherwise the attach must carry this revision.
     */
    public record PageAssistantContext(
            int contractVersion,
            Long projectId,
            String projectCode,
            String workflowId,
            String workflowKeySlug,
            String workflowName,
            String workflowStatus,
            Long workflowActiveVersionId,
            boolean targetExists,
            String agentId,
            String agentKeySlug,
            String revision,
            Long activeConfigId,
            Integer activeConfigVersionNo,
            String activeModelInstanceId,
            boolean attached,
            Long attachedWorkflowVersionId
    ) {
    }

    public record AgentRef(String id, String keySlug) {
    }

    public record WorkflowRef(String id, String keySlug, String workflowKind) {
    }

    public record ActiveConfigRef(Long id, Integer version, String status) {
    }

}
