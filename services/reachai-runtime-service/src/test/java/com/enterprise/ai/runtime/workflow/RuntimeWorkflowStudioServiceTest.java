package com.enterprise.ai.runtime.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeWorkflowStudioServiceTest {
    @Test
    void deletedWorkflowIsMissingInsteadOfASuccessfulBusinessErrorEnvelope() {
        var workflows = mock(RuntimeWorkflowManagementService.class);
        var versions = mock(RuntimeWorkflowVersionService.class);
        when(workflows.findById("deleted")).thenReturn(Optional.empty());
        var service = new RuntimeWorkflowStudioService(workflows, versions, new ObjectMapper(), mock(RuntimeWorkflowImprovementReview.class));
        var missing = assertThrows(ResponseStatusException.class, () -> service.getWorkingCopy("deleted"));
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
        verify(versions, never()).resolveActive(any());
    }


    @Test
    void getWorkingCopyReturnsWorkflowCanvasAndRuntimeFields() {
        RuntimeWorkflowManagementService workflowService = mock(RuntimeWorkflowManagementService.class);
        RuntimeWorkflowVersionService versionService = mock(RuntimeWorkflowVersionService.class);
        RuntimeWorkflowStudioService service = new RuntimeWorkflowStudioService(
                workflowService, versionService, new ObjectMapper(), mock(RuntimeWorkflowImprovementReview.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-1");
        RuntimeWorkflowVersionEntity active = activeVersion(workflow);
        when(workflowService.findById("wf-1")).thenReturn(Optional.of(RuntimeWorkflowDefinitionView.fromEntity(workflow)));
        when(versionService.resolveActive("wf-1")).thenReturn(active);

        RuntimeWorkflowStudioService.WorkflowWorkingCopyState state = service.getWorkingCopy("wf-1");

        assertEquals("wf-1", state.workflowId());
        assertEquals("orders", state.keySlug());
        assertEquals("{\"nodes\":[]}", state.graphSpecJson());
        assertEquals("{\"viewport\":{}}", state.canvasJson());
        assertEquals("2026-07-14T09:30", state.revision());
        assertEquals("v1.0.0", state.activeVersion().version());
        assertFalse(state.hasUnpublishedChanges());
    }

    @Test
    void saveWorkingCopyUpdatesMetadataGraphAndCanvasWithBaseRevision() {
        RuntimeWorkflowManagementService workflowService = mock(RuntimeWorkflowManagementService.class);
        RuntimeWorkflowVersionService versionService = mock(RuntimeWorkflowVersionService.class);
        RuntimeWorkflowStudioService service = new RuntimeWorkflowStudioService(
                workflowService, versionService, new ObjectMapper(), mock(RuntimeWorkflowImprovementReview.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-1");
        RuntimeWorkflowDefinitionEntity updated = workflow("wf-1");
        updated.setName("Updated Orders");
        updated.setGraphSpecJson("{\"nodes\":[{\"id\":\"answer\",\"type\":\"ANSWER\"}],\"entryNodeId\":\"answer\"}");
        updated.setCanvasJson("{\"viewport\":{\"x\":1}}");
        updated.setUpdatedAt(LocalDateTime.of(2026, 7, 14, 9, 31));
        when(workflowService.update(eq("wf-1"), any()))
                .thenReturn(RuntimeWorkflowDefinitionView.fromEntity(updated));

        RuntimeWorkflowStudioService.WorkflowWorkingCopyState result = service.saveWorkingCopy("wf-1",
                new RuntimeWorkflowStudioService.SaveWorkingCopyCommand(
                        "{\"nodes\":[{\"id\":\"answer\",\"type\":\"ANSWER\"}],\"entryNodeId\":\"answer\"}",
                        "{\"viewport\":{\"x\":1}}",
                        "{\"draft\":true}",
                        "2026-07-14T09:30",
                        "updated-orders",
                        "Updated Orders",
                        "Updated description",
                        "{\"type\":\"object\"}",
                        "{\"type\":\"string\"}",
                        "llm-2",
                        "{\"temperature\":0.2}",
                        "GENERAL",
                        "GRAPH_SPEC",
                        "USER",
                        "STUDIO"));

        assertEquals("wf-1", result.workflowId());
        assertEquals("Updated Orders", result.name());
        assertEquals("2026-07-14T09:31", result.revision());
        assertTrue(result.hasUnpublishedChanges());
        ArgumentCaptor<RuntimeWorkflowWriteCommand> update = ArgumentCaptor.forClass(RuntimeWorkflowWriteCommand.class);
        verify(workflowService).update(eq("wf-1"), update.capture());
        assertEquals("2026-07-14T09:30", update.getValue().baseRevision());
        assertEquals("updated-orders", update.getValue().keySlug());
        assertEquals("Updated Orders", update.getValue().name());
        assertEquals("llm-2", update.getValue().defaultModelInstanceId());
        assertEquals("{\"viewport\":{\"x\":1}}", update.getValue().canvasJson());
        assertEquals("GENERAL", update.getValue().workflowKind());
        assertEquals("GRAPH_SPEC", update.getValue().executionEngine());
    }

    @Test
    void saveWorkingCopyRejectsMissingGraphSpec() {
        RuntimeWorkflowStudioService service = new RuntimeWorkflowStudioService(
                mock(RuntimeWorkflowManagementService.class),
                mock(RuntimeWorkflowVersionService.class),
                new ObjectMapper(), mock(RuntimeWorkflowImprovementReview.class));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.saveWorkingCopy("wf-1", new RuntimeWorkflowStudioService.SaveWorkingCopyCommand(null, null, null,
                        "2026-07-14T09:30", null, null, null, null, null, null, null, null, null, null, null)));

        assertEquals("graphSpecJson is required", ex.getMessage());
    }

    @Test
    void saveWorkingCopyRejectsJsonNullGraphSpecBeforeUpdatingWorkflow() {
        RuntimeWorkflowManagementService workflowService = mock(RuntimeWorkflowManagementService.class);
        RuntimeWorkflowStudioService service = new RuntimeWorkflowStudioService(
                workflowService,
                mock(RuntimeWorkflowVersionService.class),
                new ObjectMapper(), mock(RuntimeWorkflowImprovementReview.class));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.saveWorkingCopy(
                        "wf-1",
                        new RuntimeWorkflowStudioService.SaveWorkingCopyCommand("null", null, null,
                        "2026-07-14T09:30", null, null, null, null, null, null, null, null, null, null, null)));

        assertEquals("graphSpecJson must be a JSON object", ex.getMessage());
        verify(workflowService, never()).update(eq("wf-1"), any());
    }

    @Test
    void getWorkingCopyMarksPublishedMetadataChangesAsUnpublished() {
        RuntimeWorkflowManagementService workflowService = mock(RuntimeWorkflowManagementService.class);
        RuntimeWorkflowVersionService versionService = mock(RuntimeWorkflowVersionService.class);
        RuntimeWorkflowStudioService service = new RuntimeWorkflowStudioService(
                workflowService, versionService, new ObjectMapper(), mock(RuntimeWorkflowImprovementReview.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-1");
        RuntimeWorkflowVersionEntity active = activeVersion(workflow);
        active.setSnapshotJson("{\"name\":\"Published Orders\"}");
        when(workflowService.findById("wf-1")).thenReturn(Optional.of(RuntimeWorkflowDefinitionView.fromEntity(workflow)));
        when(versionService.resolveActive("wf-1")).thenReturn(active);

        RuntimeWorkflowStudioService.WorkflowWorkingCopyState state = service.getWorkingCopy("wf-1");

        assertTrue(state.hasUnpublishedChanges());
    }

    @Test
    void comparesDraftBeforePinningAndDoesNotGuessFromMissingMetadata() {
        var workflow = workflow("wf-1");
        var active = activeVersion(workflow);
        var comparison = new RuntimeWorkflowDraftChanges(new ObjectMapper());
        var draft = RuntimeWorkflowDefinitionView.fromEntity(workflow);
        active.setGraphSpecSnapshotJson("{\"nodes\":[{\"id\":\"pinned\"}]}");
        assertFalse(comparison.hasChanges(draft, active));
        active.setSnapshotJson("{}");
        assertTrue(comparison.hasChanges(draft, active));
        assertTrue(comparison.hasChanges(draft, null));
    }

    private RuntimeWorkflowDefinitionEntity workflow(String id) {
        RuntimeWorkflowDefinitionEntity entity = new RuntimeWorkflowDefinitionEntity();
        entity.setId(id);
        entity.setProjectId(7L);
        entity.setProjectCode("demo");
        entity.setKeySlug("orders");
        entity.setName("Orders");
        entity.setDescription("Order workflow");
        entity.setWorkflowKind("GENERAL");
        entity.setExecutionEngine("GRAPH_SPEC");
        entity.setDefaultModelInstanceId("llm-1");
        entity.setStatus("DRAFT");
        entity.setDefinitionAuthority("USER");
        entity.setCreationChannel("STUDIO");
        entity.setGraphSpecJson("{\"nodes\":[]}");
        entity.setCanvasJson("{\"viewport\":{}}");
        entity.setUpdatedAt(LocalDateTime.of(2026, 7, 14, 9, 30));
        return entity;
    }

    private RuntimeWorkflowVersionEntity activeVersion(RuntimeWorkflowDefinitionEntity workflow) {
        RuntimeWorkflowVersionEntity active = new RuntimeWorkflowVersionEntity();
        active.setId(9L);
        active.setWorkflowId(workflow.getId());
        active.setVersion("v1.0.0");
        active.setStatus("ACTIVE");
        active.setGraphSpecSnapshotJson("{ \"nodes\": [] }");
        active.setCanvasSnapshotJson("{\"viewport\": {}}");
        active.setSnapshotJson("""
                {"id":"wf-1","projectId":7,"projectCode":"demo","keySlug":"orders","name":"Orders",
                 "description":"Order workflow","workflowKind":"GENERAL","executionEngine":"GRAPH_SPEC",
                 "defaultModelInstanceId":"llm-1","definitionAuthority":"USER","creationChannel":"STUDIO",
                 "draftGraphSpec":"{\\\"nodes\\\":[]}"}
                """);
        active.setPublishedAt(LocalDateTime.of(2026, 7, 14, 9, 0));
        return active;
    }
}
