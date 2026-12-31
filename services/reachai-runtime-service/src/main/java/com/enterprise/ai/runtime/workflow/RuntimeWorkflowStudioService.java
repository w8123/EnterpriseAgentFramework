package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class RuntimeWorkflowStudioService {

    private final RuntimeWorkflowManagementService workflowManagementService;
    private final RuntimeWorkflowVersionService workflowVersionService;
    private final ObjectMapper objectMapper;
    private final RuntimeWorkflowImprovementReview improvementReview;

    public WorkflowWorkingCopyState getWorkingCopy(String workflowId) {
        RuntimeWorkflowDefinitionView workflow = requireWorkflow(workflowId);
        return toWorkingCopyState(workflow);
    }

    @Transactional
    public WorkflowWorkingCopyState saveWorkingCopy(String workflowId, SaveWorkingCopyCommand command) {
        if (command == null) {
            throw new IllegalArgumentException("workflow working copy is required");
        }
        String graphSpecJson = requireGraphSpec(command.graphSpecJson());
        validateJson("graphSpecJson", graphSpecJson, GraphSpec.class);
        validateOptionalJson("canvasJson", command.canvasJson());
        validateOptionalJson("inputSchemaJson", command.inputSchemaJson());
        validateOptionalJson("outputSchemaJson", command.outputSchemaJson());
        validateOptionalJson("defaultResourceConfigJson", command.defaultResourceConfigJson());
        validateOptionalJson("extraJson", command.extraJson());

        RuntimeWorkflowDefinitionView saved = workflowManagementService.update(workflowId,
                RuntimeWorkflowWriteCommand.builder()
                        .keySlug(command.keySlug()).name(command.name()).description(command.description())
                        .workflowKind(command.workflowKind()).executionEngine(command.executionEngine())
                        .definitionAuthority(command.definitionAuthority()).creationChannel(command.creationChannel())
                        .graphSpecJson(graphSpecJson).canvasJson(command.canvasJson())
                        .inputSchemaJson(command.inputSchemaJson()).outputSchemaJson(command.outputSchemaJson())
                        .defaultModelInstanceId(command.defaultModelInstanceId())
                        .defaultResourceConfigJson(command.defaultResourceConfigJson()).extraJson(command.extraJson())
                        .baseRevision(command.baseRevision()).build());
        String reviewedPage = reviewedPageTarget(graphSpecJson, saved);
        if (reviewedPage != null) workflowManagementService.ensureReviewedPageTarget(workflowId, reviewedPage);
        return toWorkingCopyState(saved);
    }

    /** A draft marker never grants approval; release and invocation still recheck Control. */
    private String reviewedPageTarget(String json, RuntimeWorkflowDefinitionView workflow) {
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode marker = root.path("env").path("reachaiTrustedPageDraft");
            if (!marker.isBoolean() || !marker.booleanValue()) return null;
            if (!WorkflowSemanticValues.KIND_PAGE_ASSISTANT.equals(workflow.getWorkflowKind())) {
                throw new RuntimeWorkflowEditingException("WORKFLOW_PAGE_DRAFT_INVALID", "受限页面草稿只能用于页面副驾驶 Workflow");
            }
            JsonNode nodes = root.path("nodes");
            if (!nodes.isArray()) throw new RuntimeWorkflowEditingException("WORKFLOW_PAGE_DRAFT_INVALID", "受限页面草稿缺少目标页面动作");
            JsonNode action = null;
            for (JsonNode node : nodes) {
                if ("PAGE_ACTION".equals(node.path("type").asText())) {
                    if (action != null) throw new RuntimeWorkflowEditingException("WORKFLOW_PAGE_DRAFT_INVALID", "受限页面草稿只能包含一个目标页面动作");
                    action = node;
                }
            }
            if (action == null || !action.path("config").path("pageKey").isTextual()) {
                throw new RuntimeWorkflowEditingException("WORKFLOW_PAGE_DRAFT_INVALID", "受限页面草稿缺少目标页面");
            }
            String page = action.path("config").path("pageKey").textValue();
            String project = action.path("config").path("projectCode").asText("");
            if (!StringUtils.hasText(page) || !page.equals(page.trim()) || page.contains("${")
                    || page.contains("#{") || page.contains("{{") || page.contains("}}") || page.contains("*")
                    || !project.equals(workflow.getProjectCode())) {
                throw new RuntimeWorkflowEditingException("WORKFLOW_PAGE_DRAFT_INVALID", "受限页面草稿的项目或目标页面不匹配");
            }
            return page;
        } catch (IllegalArgumentException ex) { throw ex; }
        catch (Exception ex) { throw new RuntimeWorkflowEditingException("WORKFLOW_PAGE_DRAFT_INVALID", "受限页面草稿格式无效"); }
    }

    private WorkflowWorkingCopyState toWorkingCopyState(RuntimeWorkflowDefinitionView workflow) {
        RuntimeWorkflowVersionEntity activeVersion = workflowVersionService.resolveActive(workflow.getId());
        return new WorkflowWorkingCopyState(
                workflow.getId(),
                workflow.getProjectId(),
                workflow.getProjectCode(),
                workflow.getKeySlug(),
                workflow.getName(),
                workflow.getDescription(),
                workflow.getGraphSpecJson(),
                workflow.getCanvasJson(),
                workflow.getWorkflowKind(),
                workflow.getExecutionEngine(),
                workflow.getDefinitionAuthority(),
                workflow.getCreationChannel(),
                workflow.getDefaultModelInstanceId(),
                workflow.getDefaultResourceConfigJson(),
                workflow.getStatus(),
                workflow.getExtraJson(),
                workflow.getInputSchemaJson(),
                workflow.getOutputSchemaJson(),
                workflow.getCreatedAt(),
                workflow.getUpdatedAt(),
                workflow.getDeletable(),
                revision(workflow),
                toActiveVersionSummary(activeVersion),
                new RuntimeWorkflowDraftChanges(objectMapper).hasChanges(workflow, activeVersion),
                improvementReview.pending(workflow));
    }

    private RuntimeWorkflowDefinitionView requireWorkflow(String workflowId) {
        if (!StringUtils.hasText(workflowId)) {
            throw new IllegalArgumentException("workflowId is required");
        }
        return workflowManagementService.findById(workflowId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow not found"));
    }

    private String requireGraphSpec(String graphSpecJson) {
        if (!StringUtils.hasText(graphSpecJson)) {
            throw new IllegalArgumentException("graphSpecJson is required");
        }
        return graphSpecJson.trim();
    }

    private void validateJson(String field, String json, Class<?> type) {
        try {
            Object value = objectMapper.readValue(json, type);
            if (GraphSpec.class.equals(type) && value == null) {
                throw new IllegalArgumentException(field + " must be a JSON object");
            }
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException(field + " is not valid JSON", ex);
        }
    }

    private void validateOptionalJson(String field, String json) {
        if (StringUtils.hasText(json)) {
            validateJson(field, json, Object.class);
        }
    }

    private String revision(RuntimeWorkflowDefinitionView workflow) {
        return workflow.getUpdatedAt() == null ? null : workflow.getUpdatedAt().toString();
    }

    private ActiveVersionSummary toActiveVersionSummary(RuntimeWorkflowVersionEntity activeVersion) {
        if (activeVersion == null) {
            return null;
        }
        return new ActiveVersionSummary(
                activeVersion.getId(),
                activeVersion.getVersion(),
                activeVersion.getStatus(),
                activeVersion.getPublishedBy(),
                activeVersion.getPublishedAt(),
                activeVersion.getNote());
    }

    public record WorkflowWorkingCopyState(String workflowId,
                                           Long projectId,
                                           String projectCode,
                                           String keySlug,
                                           String name,
                                           String description,
                                           String graphSpecJson,
                                           String canvasJson,
                                           String workflowKind,
                                           String executionEngine,
                                           String definitionAuthority,
                                           String creationChannel,
                                           String defaultModelInstanceId,
                                           String defaultResourceConfigJson,
                                           String status,
                                           String extraJson,
                                           String inputSchemaJson,
                                           String outputSchemaJson,
                                           LocalDateTime createdAt,
                                           LocalDateTime updatedAt,
                                           Boolean deletable,
                                           String revision,
                                           ActiveVersionSummary activeVersion,
                                           boolean hasUnpublishedChanges,
                                           RuntimeWorkflowImprovementReview.Review improvementReview) {

    }

    public record SaveWorkingCopyCommand(String graphSpecJson,
                                         String canvasJson,
                                         String extraJson,
                                         String baseRevision,
                                         String keySlug,
                                         String name,
                                         String description,
                                         String inputSchemaJson,
                                         String outputSchemaJson,
                                         String defaultModelInstanceId,
                                         String defaultResourceConfigJson,
                                         String workflowKind,
                                         String executionEngine,
                                         String definitionAuthority,
                                         String creationChannel) {
    }

    public record ActiveVersionSummary(Long id,
                                       String version,
                                       String status,
                                       String publishedBy,
                                       LocalDateTime publishedAt,
                                       String note) {
    }
}
