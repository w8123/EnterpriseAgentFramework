package com.enterprise.ai.runtime.workflow.aicoding;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsQueryService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDebugService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowEditingException;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationResult;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowRevisionConflictException;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDocumentCanonicalizer;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService.BindingInput;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService.BindingView;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelCatalogClient;
import com.enterprise.ai.runtime.workflow.layout.RuntimeWorkflowCanvasLayoutService;
import com.enterprise.ai.runtime.workflow.mutation.RuntimeWorkflowGraphMutationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeWorkflowAiCodingServiceTest {

    private RuntimeWorkflowDefinitionService workflowService;
    private RuntimeWorkflowReleaseValidationService validationService;
    private RuntimeWorkflowDebugService debugService;
    private RuntimeWorkflowVersionService versionService;
    private RuntimeRunOpsQueryService runOpsQueryService;
    private RuntimeModelCatalogClient modelCatalogClient;
    private RuntimeCapabilityCatalogClient capabilityCatalogClient;
    private RuntimeWorkflowResourceBindingService resourceBindingService;
    private RuntimeControlCatalogClient controlCatalogClient;
    private RuntimeWorkflowAiCodingService service;

    @BeforeEach
    void setUp() {
        workflowService = mock(RuntimeWorkflowDefinitionService.class);
        validationService = mock(RuntimeWorkflowReleaseValidationService.class);
        debugService = mock(RuntimeWorkflowDebugService.class);
        versionService = mock(RuntimeWorkflowVersionService.class);
        runOpsQueryService = mock(RuntimeRunOpsQueryService.class);
        modelCatalogClient = mock(RuntimeModelCatalogClient.class);
        capabilityCatalogClient = mock(RuntimeCapabilityCatalogClient.class);
        resourceBindingService = mock(RuntimeWorkflowResourceBindingService.class);
        controlCatalogClient = mock(RuntimeControlCatalogClient.class);
        ObjectMapper objectMapper = new ObjectMapper();
        service = new RuntimeWorkflowAiCodingService(
                workflowService,
                validationService,
                debugService,
                versionService,
                runOpsQueryService,
                objectMapper,
                new RuntimeWorkflowCanvasLayoutService(objectMapper),
                new RuntimeWorkflowGraphMutationService(objectMapper, new com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry()),
                modelCatalogClient,
                capabilityCatalogClient,
                new RuntimeWorkflowDocumentCanonicalizer(objectMapper),
                resourceBindingService,
                controlCatalogClient);
        when(resourceBindingService.list(any())).thenReturn(List.of());
        when(validationService.validate(any(RuntimeWorkflowDefinitionEntity.class)))
                .thenReturn(RuntimeWorkflowReleaseValidationResult.builder().build());
        when(validationService.validateProposed(any(RuntimeWorkflowDefinitionEntity.class), any(GraphSpec.class)))
                .thenReturn(RuntimeWorkflowReleaseValidationResult.builder().build());
        when(modelCatalogClient.listActiveLlms()).thenReturn(List.of(
                Map.of("id", "model-active", "name", "Active LLM", "modelType", "LLM", "status", "ACTIVE",
                        "provider", "openai", "modelName", "gpt")));
        when(capabilityCatalogClient.listProjectTools(12L)).thenReturn(List.of(
                Map.of("toolId", 11L, "name", "orders_query", "title", "订单查询", "assetType", "BUSINESS_METHOD", "status", "ACTIVE")));
    }

    @Test
    void modelCatalogProjectsOnlyCanonicalIdentityAndName() {
        RuntimeModelCatalogClient catalog = (type, status) -> org.springframework.http.ResponseEntity.ok(
                List.of(Map.of("id", "canonical", "name", "正式名称", "keySlug", "legacy", "displayName", "old")));
        var model = catalog.listActiveLlms().get(0);
        assertEquals("canonical", model.get("id"));
        assertEquals("正式名称", model.get("name"));
        assertTrue(java.util.Collections.disjoint(model.keySet(), List.of("keySlug", "displayName")));
    }

    @Test
    void createPersistsWorkflowAndReturnsAiCodingContext() {
        when(workflowService.create(any(RuntimeWorkflowDefinitionEntity.class))).thenAnswer(inv -> {
            RuntimeWorkflowDefinitionEntity entity = inv.getArgument(0);
            entity.setId("wf-ai-1");
            entity.setUpdatedAt(LocalDateTime.of(2026, 7, 1, 9, 0));
            return entity;
        });

        RuntimeWorkflowAiCodingService.ContextView context = service.createWorkflow(
                new RuntimeWorkflowAiCodingService.CreateRequest(
                        "Order Assistant",
                        "order-assistant",
                        12L,
                        "orders",
                        "Draft from AI Coding",
                        "PAGE_ASSISTANT",
                        "GRAPH_SPEC",
                        "model-1",
                        graph("answer"),
                        Map.of("nodes", List.of()),
                        Map.of("source", "ai-coding"),
                        List.of(new BindingInput(12L, "orders", "PAGE", "orders.detail", "TARGET")),
                        "initial draft"));

        assertEquals("wf-ai-1", context.workflow().id());
        assertEquals("order-assistant", context.workflow().keySlug());
        assertEquals("PAGE_ASSISTANT", context.workflow().workflowKind());
        assertEquals("GRAPH_SPEC", context.workflow().executionEngine());
        assertEquals("USER", context.workflow().definitionAuthority());
        assertEquals("AI_CODING", context.workflow().creationChannel());
        assertEquals("answer", context.graphSpec().getEntryNodeId());
        assertEquals(true, context.validation().valid());
        assertEquals(1, context.canvas().get("layoutVersion"));
        assertEquals(Set.of("start", "answer", "end"), canvasNodeIds(context.canvas()));
        assertEquals(1, context.availableModels().size());
        assertEquals("Active LLM", ((Map<?, ?>) context.availableModels().get(0)).get("name"));
        assertEquals("model-active", ((Map<?, ?>) context.availableModels().get(0)).get("id"));
        assertEquals(1, context.availableTools().size());
        verify(workflowService).create(any(RuntimeWorkflowDefinitionEntity.class));
        verify(resourceBindingService).replace(
                any(RuntimeWorkflowDefinitionEntity.class),
                eq(List.of(new BindingInput(12L, "orders", "PAGE", "orders.detail", "TARGET"))));
    }

    @Test
    void createRejectsParameterExtractionWithoutCanonicalModeBeforeWriting() {
        GraphSpec graph = graph("extract");
        var node = graph.getNodes().get(0);
        node.setType("PARAMETER_EXTRACT");
        node.setConfig(Map.of("mode", "llm", "instruction", "extract", "fields", List.of(Map.of("name", "id"))));
        var request = new RuntimeWorkflowAiCodingService.CreateRequest("Extract", "extract", 12L, "orders",
                null, "GENERAL", "GRAPH_SPEC", null, graph, null, null, List.of(), null);
        var rejected = assertThrows(IllegalArgumentException.class, () -> service.createWorkflow(request));
        assertTrue(rejected.getMessage().contains("mode"));
        verify(workflowService, never()).create(any());
    }

    @Test
    void createRejectsPageAssistantWithoutPageBinding() {
        RuntimeWorkflowAiCodingService.CreateRequest request =
                new RuntimeWorkflowAiCodingService.CreateRequest(
                        "Order Assistant",
                        "order-assistant",
                        12L,
                        "orders",
                        null,
                        "PAGE_ASSISTANT",
                        "GRAPH_SPEC",
                        null,
                        null,
                        null,
                        null,
                        java.util.List.of(), null);

        assertThrows(IllegalArgumentException.class, () -> service.createWorkflow(request));
        verify(workflowService, never()).create(any());
    }

    @Test
    void createUsesCanonicalPageAssistantStarterWhenGraphIsOmitted() {
        when(workflowService.create(any(RuntimeWorkflowDefinitionEntity.class))).thenAnswer(inv -> {
            RuntimeWorkflowDefinitionEntity entity = inv.getArgument(0);
            entity.setId("wf-starter");
            entity.setUpdatedAt(LocalDateTime.of(2026, 7, 1, 9, 0));
            return entity;
        });

        RuntimeWorkflowAiCodingService.ContextView context = service.createWorkflow(
                new RuntimeWorkflowAiCodingService.CreateRequest(
                        "Page Starter",
                        "page-starter",
                        12L,
                        "orders",
                        null,
                        "PAGE_ASSISTANT",
                        "GRAPH_SPEC",
                        null,
                        null,
                        null,
                        null,
                        List.of(new BindingInput(12L, "orders", "PAGE", "orders.detail", "TARGET")),
                        "create starter"));

        assertEquals("user_input", context.graphSpec().getEntryNodeId());
        assertEquals(List.of("user_input"), context.graphSpec().getExitNodeIds());
        assertEquals("object", context.graphSpec().getInputSchema().get("type"));
        assertEquals("params", context.graphSpec().getNodes().get(0).getConfig().get("outputAlias"));
    }

    @Test
    void createDefaultsWorkflowKindToGeneral() {
        when(workflowService.create(any(RuntimeWorkflowDefinitionEntity.class))).thenAnswer(inv -> {
            RuntimeWorkflowDefinitionEntity entity = inv.getArgument(0);
            entity.setId("wf-chat-1");
            entity.setUpdatedAt(LocalDateTime.of(2026, 7, 1, 9, 0));
            return entity;
        });

        RuntimeWorkflowAiCodingService.ContextView context = service.createWorkflow(
                new RuntimeWorkflowAiCodingService.CreateRequest(
                        "Chat Flow",
                        "chat-flow",
                        12L,
                        "orders",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        java.util.List.of(), null));

        assertEquals("GENERAL", context.workflow().workflowKind());
        assertEquals("GRAPH_SPEC", context.workflow().executionEngine());
    }

    @Test
    void replacesResourceBindingsOnlyOnDraftWithOptimisticRevision() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        RuntimeWorkflowDefinitionEntity updated = workflow("wf-ai-1");
        updated.setUpdatedAt(LocalDateTime.of(2026, 7, 1, 10, 0));
        List<BindingInput> bindings = List.of(
                new BindingInput(12L, "orders", "PAGE", "orders.detail", "TARGET"));
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));
        when(workflowService.update(
                eq("wf-ai-1"),
                any(RuntimeWorkflowDefinitionEntity.class),
                eq("2026-07-01T09:00"))).thenReturn(updated);

        RuntimeWorkflowAiCodingService.ContextView context = service.replaceResourceBindings(
                "wf-ai-1",
                new RuntimeWorkflowAiCodingService.ResourceBindingsRequest(
                        "2026-07-01T09:00",
                        bindings,
                        "bind target page"));

        assertEquals(LocalDateTime.of(2026, 7, 1, 10, 0), context.workflow().updatedAt());
        verify(workflowService).assertRevision(workflow, "2026-07-01T09:00");
        verify(resourceBindingService).replace(workflow, bindings);
        verify(workflowService).update(
                eq("wf-ai-1"),
                any(RuntimeWorkflowDefinitionEntity.class),
                eq("2026-07-01T09:00"));
    }

    @Test
    void rejectsResourceBindingChangesAfterFirstPublish() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        workflow.setStatus("ACTIVE");
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));

        assertThrows(IllegalArgumentException.class, () -> service.replaceResourceBindings(
                "wf-ai-1",
                new RuntimeWorkflowAiCodingService.ResourceBindingsRequest(
                        "2026-07-01T09:00",
                        List.of(new BindingInput(
                                12L, "orders", "PAGE", "orders.detail", "TARGET")),
                        "move page")));

        verify(resourceBindingService, never()).replace(any(), any());
        verify(workflowService, never()).update(
                eq("wf-ai-1"),
                any(RuntimeWorkflowDefinitionEntity.class),
                any(String.class));
    }

    @Test
    void contextAddsWarningWhenModelCatalogUnavailable() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));
        when(modelCatalogClient.listActiveLlms()).thenThrow(new RuntimeException("model down"));

        RuntimeWorkflowAiCodingService.ContextView context = service.context("wf-ai-1");

        assertTrue(context.availableModels().isEmpty());
        assertTrue(context.warnings().stream().anyMatch(item ->
                item instanceof RuntimeWorkflowAiCodingService.WarningView view
                        && "MODEL_CATALOG_UNAVAILABLE".equals(view.code())));
    }

    @Test
    void contextAddsWarningWhenCapabilityCatalogUnavailable() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));
        when(capabilityCatalogClient.listProjectTools(12L)).thenThrow(new RuntimeException("capability down"));

        RuntimeWorkflowAiCodingService.ContextView context = service.context("wf-ai-1");

        assertTrue(context.availableTools().isEmpty());
        assertTrue(context.warnings().stream().anyMatch(item ->
                item instanceof RuntimeWorkflowAiCodingService.WarningView view
                        && "CAPABILITY_CATALOG_UNAVAILABLE".equals(view.code())));
    }

    @Test
    void runQueriesAreBoundToTheResolvedWorkflowAndItsProject() {
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow("wf-ai-1")));
        service.runs("wf-ai-1", 500, 180);
        verify(runOpsQueryService).recentWorkflow("wf-ai-1", 12L, "orders", 100, 30);
        when(runOpsQueryService.workflowDetail("wf-ai-1", 12L, "orders", "foreign"))
                .thenThrow(new IllegalArgumentException("not found"));
        assertThrows(IllegalArgumentException.class, () -> service.runDetail("wf-ai-1", "foreign"));
        verify(runOpsQueryService, never()).detail(any());
    }

    @Test
    void versionsCompareThePublishedDraftBeforePinsAndReportSubsequentEdits() throws Exception {
        var draft = workflow("wf-ai-1");
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(draft));
        assertTrue(service.versions("wf-ai-1").hasUnpublishedChanges());
        var published = new RuntimeWorkflowVersionEntity();
        published.setWorkflowId(draft.getId());
        published.setStatus("ACTIVE");
        published.setGraphSpecSnapshotJson("{\"nodes\":[]}");
        published.setCanvasSnapshotJson(draft.getCanvasJson());
        var mapper = new ObjectMapper().findAndRegisterModules();
        var metadata = mapper.valueToTree(draft);
        ((com.fasterxml.jackson.databind.node.ObjectNode) metadata).put("draftGraphSpec", draft.getGraphSpecJson());
        published.setSnapshotJson(metadata.toString());
        when(versionService.listVersions("wf-ai-1")).thenReturn(List.of(published));
        assertEquals(false, service.versions("wf-ai-1").hasUnpublishedChanges());
        draft.setName("Changed");
        assertTrue(service.versions("wf-ai-1").hasUnpublishedChanges());
    }

    @Test
    void patchesRequireRevisionOnSaveAndRejectWholeNodeUpdatesEvenInPreview() {
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow("wf-ai-1")));
        assertThrows(IllegalArgumentException.class, () -> service.patchWorkflow("wf-ai-1",
                new RuntimeWorkflowAiCodingService.PatchRequest(" ", false, List.of(), null, "edit")));
        for (Map<String, Object> patch : List.of(Map.<String, Object>of(), Map.<String, Object>of("name", "ambiguous"))) {
            var update = new RuntimeWorkflowAiCodingService.GraphPatchOperation(
                    RuntimeWorkflowAiCodingService.GraphPatchOperation.Op.UPDATE_NODE,
                    graphNode("answer", "ANSWER", "replacement"), "answer", patch, null, null, null, null, null);
            assertThrows(IllegalArgumentException.class, () -> service.patchWorkflow("wf-ai-1",
                    new RuntimeWorkflowAiCodingService.PatchRequest(null, true, List.of(update), null, "preview")));
        }
        verify(workflowService, never()).updateUserEditable(any(), any(), any());
    }

    @Test
    void patchAppliesGraphOperationsAndSavesWhenNotDryRun() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        AtomicReference<RuntimeWorkflowDefinitionEntity> updateRef = new AtomicReference<>();
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));
        when(workflowService.updateUserEditable(
                eq("wf-ai-1"),
                any(RuntimeWorkflowDefinitionEntity.class),
                eq("2026-07-01T09:00"))).thenAnswer(inv -> {
            RuntimeWorkflowDefinitionEntity update = inv.getArgument(1);
            updateRef.set(update);
            workflow.setGraphSpecJson(update.getGraphSpecJson());
            workflow.setCanvasJson(update.getCanvasJson());
            workflow.setUpdatedAt(LocalDateTime.of(2026, 7, 1, 10, 0));
            return workflow;
        });

        RuntimeWorkflowAiCodingService.PatchView view = service.patchWorkflow(
                "wf-ai-1",
                new RuntimeWorkflowAiCodingService.PatchRequest(
                        "2026-07-01T09:00",
                        false,
                        List.of(new RuntimeWorkflowAiCodingService.GraphPatchOperation(
                                RuntimeWorkflowAiCodingService.GraphPatchOperation.Op.ADD_NODE,
                                graphNode("tool", "TOOL", "Tool Step"),
                                null,
                                null,
                                null,
                                null,
                                null,
                                null, null)),
                        null,
                        "add tool"));

        assertEquals(true, view.saved());
        assertEquals(List.of("tool"), view.changedNodes());
        assertEquals(true, view.validation().valid());
        assertEquals(1, view.proposedCanvas().get("layoutVersion"));
        assertTrue(canvasNodeIds(view.proposedCanvas()).contains("tool"));
        assertNotNull(updateRef.get().getGraphSpecJson());
        verify(workflowService).assertRevision(workflow, "2026-07-01T09:00");
        verify(workflowService).updateUserEditable(
                eq("wf-ai-1"),
                any(RuntimeWorkflowDefinitionEntity.class),
                eq("2026-07-01T09:00"));
    }

    @Test
    void patchRejectsStaleBaseRevisionBeforeApplyingOperations() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));
        doThrow(new com.enterprise.ai.runtime.workflow.RuntimeWorkflowRevisionConflictException(
                "wf-ai-1", "2026-07-01T08:59", "2026-07-01T09:00"))
                .when(workflowService).assertRevision(workflow, "2026-07-01T08:59");

        assertThrows(
                com.enterprise.ai.runtime.workflow.RuntimeWorkflowRevisionConflictException.class,
                () -> service.patchWorkflow(
                        "wf-ai-1",
                        new RuntimeWorkflowAiCodingService.PatchRequest(
                                "2026-07-01T08:59",
                                false,
                                List.of(),
                                null,
                                "stale patch")));

        verify(workflowService, never()).updateUserEditable(
                eq("wf-ai-1"),
                any(RuntimeWorkflowDefinitionEntity.class),
                eq("2026-07-01T08:59"));
    }

    @Test
    void patchCannotSaveSdkSystemOrQuickAccessDefinitions() {
        for (String[] origin : List.of(new String[]{"SDK", "SDK_SYNC"},
                new String[]{"SYSTEM", "SYSTEM_SEED"}, new String[]{"USER", "AI_QUICK_ACCESS"})) {
            RuntimeWorkflowDefinitionEntity workflow = workflow("wf-locked");
            workflow.setDefinitionAuthority(origin[0]);
            workflow.setCreationChannel(origin[1]);
            when(workflowService.findById("wf-locked")).thenReturn(Optional.of(workflow));
            RuntimeWorkflowEditingException failure = assertThrows(RuntimeWorkflowEditingException.class,
                    () -> service.patchWorkflow("wf-locked", new RuntimeWorkflowAiCodingService.PatchRequest(
                            "2026-07-01T09:00", false, List.of(), null, "edit")));
            assertEquals("WORKFLOW_DEFINITION_READ_ONLY", failure.getCode());
        }
        verify(workflowService, never()).updateUserEditable(eq("wf-locked"), any(), any());
    }

    @Test
    void patchDoesNotPersistInvalidProposal() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));
        when(validationService.validateProposed(eq(workflow), any(GraphSpec.class)))
                .thenReturn(RuntimeWorkflowReleaseValidationResult.builder()
                        .error("ENTRY_MISSING", null, "entry is required")
                        .build());

        RuntimeWorkflowAiCodingService.PatchView view = service.patchWorkflow(
                "wf-ai-1",
                new RuntimeWorkflowAiCodingService.PatchRequest(
                        "2026-07-01T09:00",
                        false,
                        List.of(new RuntimeWorkflowAiCodingService.GraphPatchOperation(
                                RuntimeWorkflowAiCodingService.GraphPatchOperation.Op.DELETE_NODE,
                                null,
                                "answer",
                                null,
                                null,
                                null,
                                null,
                                null, null)),
                        null,
                        "remove the only node"));

        assertEquals(false, view.saved());
        assertEquals(false, view.validation().valid());
        assertEquals(List.of("entry is required"), view.errors());
        verify(workflowService, never()).updateUserEditable(
                eq("wf-ai-1"),
                any(RuntimeWorkflowDefinitionEntity.class),
                eq("2026-07-01T09:00"));
    }

    @Test
    void proposedValidationWithoutGraphSpecReturnsMissingInsteadOfValidatingCurrentDraft() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));
        when(validationService.validateProposed(eq(workflow), isNull()))
                .thenReturn(RuntimeWorkflowReleaseValidationResult.builder()
                        .error("GRAPH_SPEC_MISSING", null, "GraphSpec is required")
                        .build());

        RuntimeWorkflowAiCodingService.ValidationView view = service.validateWorkflow(
                "wf-ai-1",
                new RuntimeWorkflowAiCodingService.ValidateRequest(
                        RuntimeWorkflowAiCodingService.ValidateRequest.Mode.PROPOSED,
                        null));

        assertEquals("PROPOSED", view.mode());
        assertEquals(false, view.valid());
        assertEquals("GRAPH_SPEC_MISSING", view.errors().get(0).code());
        verify(validationService).validateProposed(workflow, null);
        verify(validationService, never()).validate(workflow);
    }

    @Test
    void deletingFinishNodeRemovesFinishReferenceAndDanglingCanvasEdge() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        workflow.setGraphSpecJson("""
                {"nodes":[{"id":"answer","type":"ANSWER"},{"id":"tool","type":"TOOL"}],
                 "edges":[{"id":"answer-tool","from":"answer","to":"tool","condition":"always"}],
                 "entryNodeId":"answer","exitNodeIds":["tool"]}
                """);
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));

        RuntimeWorkflowAiCodingService.PatchView view = service.patchWorkflow(
                "wf-ai-1",
                new RuntimeWorkflowAiCodingService.PatchRequest(
                        "2026-07-01T09:00",
                        true,
                        List.of(new RuntimeWorkflowAiCodingService.GraphPatchOperation(
                                RuntimeWorkflowAiCodingService.GraphPatchOperation.Op.DELETE_NODE,
                                null,
                                "tool",
                                null,
                                null,
                                null,
                                null,
                                null, null)),
                        null,
                        "remove finish node"));

        assertEquals(List.of(), view.proposedGraphSpec().getExitNodeIds());
        assertEquals(Set.of("start", "answer", "end"), canvasNodeIds(view.proposedCanvas()));
        assertTrue(canvasEdges(view.proposedCanvas()).stream()
                .noneMatch(edge -> "tool".equals(edge.get("source")) || "tool".equals(edge.get("target"))));
    }

    @Test
    void runDelegatesToRuntimeWorkflowDebugService() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));
        when(debugService.debugRun(any(RuntimeWorkflowDebugService.DebugRunRequest.class)))
                .thenReturn(new RuntimeWorkflowDebugService.DebugRunResult(
                        "run-1",
                        "trace-1",
                        null,
                        "WORKFLOW",
                        true,
                        "COMPLETED",
                        "ok",
                        "answer",
                        List.of(),
                        null,
                        List.of(),
                        Map.of("lastOutput", "ok"),
                        null,
                        null));

        RuntimeWorkflowAiCodingService.RunView view = service.runWorkflow(
                "wf-ai-1",
                new RuntimeWorkflowAiCodingService.RunRequest(
                        Map.of("input", "hello"),
                        "hello",
                        Map.of("source", "ai-coding"),
                        true));

        assertEquals("COMPLETED", view.status());
        assertEquals("ok", view.answer());
        assertEquals("trace-1", view.traceId());
        verify(debugService).debugRun(any(RuntimeWorkflowDebugService.DebugRunRequest.class));
    }

    @Test
    void runReturnsEmptyErrorsWhenDebugFailureHasNoMessage() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));
        when(debugService.debugRun(any(RuntimeWorkflowDebugService.DebugRunRequest.class)))
                .thenReturn(new RuntimeWorkflowDebugService.DebugRunResult(
                        "run-1",
                        "trace-1",
                        null,
                        "WORKFLOW",
                        false,
                        "FAILED",
                        null,
                        null,
                        List.of(),
                        null,
                        List.of(),
                        Map.of(),
                        null,
                        null));

        RuntimeWorkflowAiCodingService.RunView view = service.runWorkflow(
                "wf-ai-1",
                new RuntimeWorkflowAiCodingService.RunRequest(
                        Map.of("input", "hello"),
                        "hello",
                        Map.of(),
                        true));

        assertEquals("FAILED", view.status());
        assertEquals(List.of(), view.errors());
    }

    @Test
    void pageAssistantSmokeDoesNotTreatSessionIdAsUserAuthorization() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        workflow.setGraphSpecJson("""
                {"schemaVersion":2,"entryNodeId":"page","exitNodeIds":["page"],
                 "nodes":[{"id":"page","type":"PAGE_ACTION","config":{
                   "pageKey":"orders.detail","actionKey":"search"}}],"edges":[]}
                """);
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));
        RuntimeWorkflowAiCodingService.RunView view = service.smokeTestPageAssistant(
                "wf-ai-1",
                new RuntimeWorkflowAiCodingService.RunRequest(
                        Map.of("input", "search"),
                        "search",
                        Map.of("embedSessionId", "embed-1234567890abcdef", "pageBridge", Map.of("ignored", true)),
                        true));

        assertEquals("CONTEXT_REQUIRED", view.status());
        assertEquals("PAGE_BRIDGE_USER_AUTHORIZATION_REQUIRED", ((Map<?, ?>) view.metadata().get("contextResolution")).get("code"));
        verify(controlCatalogClient, never()).resolvePageBridgeContext(any());
        verify(debugService, never()).debugRun(any(RuntimeWorkflowDebugService.DebugRunRequest.class));
    }

    @Test
    void pageAssistantSmokeReportsActionableMissingEmbedSessionBeforeDebugRun() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        workflow.setGraphSpecJson("""
                {"schemaVersion":2,"entryNodeId":"page","exitNodeIds":["page"],
                 "nodes":[{"id":"page","type":"PAGE_ACTION","config":{
                   "pageKey":"orders.detail","actionKey":"search"}}],"edges":[]}
                """);
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));

        RuntimeWorkflowAiCodingService.RunView view = service.smokeTestPageAssistant(
                "wf-ai-1", new RuntimeWorkflowAiCodingService.RunRequest(Map.of(), "search", Map.of(), true));

        assertEquals("CONTEXT_REQUIRED", view.status());
        assertTrue(view.errors().get(0).contains("用户授权"));
        assertEquals("PAGE_BRIDGE_USER_AUTHORIZATION_REQUIRED",
                ((Map<?, ?>) view.metadata().get("contextResolution")).get("code"));
        verify(debugService, never()).debugRun(any(RuntimeWorkflowDebugService.DebugRunRequest.class));
    }

    @Test
    void ordinaryAiCodingRunCannotExecuteEarlierNodesBeforeAnUnauthorizedPageAction() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        workflow.setGraphSpecJson("""
                {"entryNodeId":"write","exitNodeIds":["page"],"nodes":[
                 {"id":"write","type":"TOOL","config":{}},
                 {"id":"page","type":"PAGE_ACTION","config":{"pageKey":"orders","actionKey":"open"}}
                ],"edges":[{"from":"write","to":"page"}]}
                """);
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));
        var view = service.runWorkflow("wf-ai-1", new RuntimeWorkflowAiCodingService.RunRequest(
                Map.of(), "run", Map.of("sessionId", "someone-elses-session"), false));
        assertEquals("CONTEXT_REQUIRED", view.status());
        assertEquals("PAGE_BRIDGE_USER_AUTHORIZATION_REQUIRED", ((Map<?, ?>) view.metadata().get("contextResolution")).get("code"));
        verify(debugService, never()).debugRun(any(RuntimeWorkflowDebugService.DebugRunRequest.class));
    }

    @Test
    void trustedSmokeUsesAttestedSessionAndUserInsteadOfCallerContext() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        workflow.setGraphSpecJson("""
                {"entryNodeId":"page","exitNodeIds":["page"],"nodes":[
                 {"id":"page","type":"PAGE_ACTION","config":{"pageKey":"orders","actionKey":"open"}}],"edges":[]}
                """);
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));
        when(controlCatalogClient.resolvePageBridgeContext(any())).thenReturn(
                new RuntimeControlCatalogClient.PageBridgeContextResolution(true, "OK", "ok", "trusted-session",
                        "orders", "orders-agent", "orders.list", "page-1", "/orders"));
        when(debugService.debugRunTrustedEmbed(any(), any())).thenReturn(new RuntimeWorkflowDebugService.DebugRunResult(
                "run-1", "trace-1", null, "WORKFLOW", true, "COMPLETED", "ok", "page",
                List.of(), null, List.of(), Map.of(), null, null));
        var identity = com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity.fromEmbedSession(
                "tenant-a", 12L, "orders", "real-user");
        var view = service.smokeTestPageAssistantTrusted("wf-ai-1", new RuntimeWorkflowAiCodingService.RunRequest(
                Map.of("userId", "forged-user"), "search", Map.of("sessionId", "foreign-session", "embedSessionId", "foreign-session"), false),
                "orders", "trusted-session", identity);
        assertEquals("COMPLETED", view.status());
        var captured = org.mockito.ArgumentCaptor.forClass(RuntimeWorkflowDebugService.DebugRunRequest.class);
        verify(debugService).debugRunTrustedEmbed(captured.capture(), org.mockito.ArgumentMatchers.eq(identity));
        assertEquals("trusted-session", captured.getValue().inputParams().get("sessionId"));
        assertTrue(captured.getValue().graphSpecJson().contains("\"confirm\":true"));
        verify(controlCatalogClient).resolvePageBridgeContext(org.mockito.ArgumentMatchers.argThat(
                value -> "trusted-session".equals(value.sessionId()) && "orders".equals(value.projectCode())));
        assertThrows(IllegalArgumentException.class, () -> service.smokeTestPageAssistantTrusted("wf-ai-1", null,
                "other-project", "trusted-session", identity));
        assertThrows(IllegalArgumentException.class, () -> service.smokeTestPageAssistantTrusted("wf-ai-1", null,
                "orders", "trusted-session", com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity.untrustedDebug()));
    }

    @Test
    void trustedPageSmokeNeverPretendsRealActionsAreDryRunAndRejectsExternalNodes() {
        var workflow = workflow("wf-ai-1");
        workflow.setGraphSpecJson("{\"entryNodeId\":\"page\",\"nodes\":[{\"id\":\"page\",\"type\":\"PAGE_ACTION\",\"config\":{}}],\"edges\":[]}");
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));
        var identity = com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 12L, "orders", "user");
        var dry = service.smokeTestPageAssistantTrusted("wf-ai-1", null, "orders", "session", identity);
        assertEquals("PAGE_BRIDGE_DRY_RUN_UNAVAILABLE", ((Map<?, ?>) dry.metadata().get("contextResolution")).get("code"));
        workflow.setGraphSpecJson("{\"entryNodeId\":\"tool\",\"nodes\":[{\"id\":\"tool\",\"type\":\"TOOL\",\"config\":{}},{\"id\":\"page\",\"type\":\"PAGE_ACTION\",\"config\":{}}],\"edges\":[]}");
        var unsafe = service.smokeTestPageAssistantTrusted("wf-ai-1", new RuntimeWorkflowAiCodingService.RunRequest(
                Map.of(), "test", Map.of(), false), "orders", "session", identity);
        assertEquals("PAGE_BRIDGE_UNSAFE_NODE", ((Map<?, ?>) unsafe.metadata().get("contextResolution")).get("code"));
        verify(debugService, never()).debugRunTrustedEmbed(any(), any());
    }

    @Test
    void publishDelegatesToRuntimeWorkflowVersionService() {
        RuntimeWorkflowVersionEntity published = new RuntimeWorkflowVersionEntity();
        published.setId(7L);
        published.setWorkflowId("wf-ai-1");
        published.setVersion("v1.0.0");
        published.setStatus("ACTIVE");
        published.setPublishedBy("codex");
        published.setPublishedAt(LocalDateTime.of(2026, 7, 1, 11, 0));
        when(versionService.publish(
                "wf-ai-1", "v1.0.0", "first", "system:workflow-ai-coding", "2026-07-01T09:00"))
                .thenReturn(published);

        RuntimeWorkflowAiCodingService.PublishView view = service.publishWorkflow(
                "wf-ai-1",
                new RuntimeWorkflowAiCodingService.PublishRequest(
                        "2026-07-01T09:00",
                        "v1.0.0",
                        "first",
                        "codex"));

        assertEquals(7L, view.versionId());
        assertEquals("v1.0.0", view.version());
        assertEquals("ACTIVE", view.status());
        verify(versionService).publish(
                "wf-ai-1", "v1.0.0", "first", "system:workflow-ai-coding", "2026-07-01T09:00");
    }

    @Test
    void publishPropagatesRevisionConflictWithoutFallingBackToUnconditionalPublish() {
        RuntimeWorkflowRevisionConflictException conflict = new RuntimeWorkflowRevisionConflictException(
                "wf-ai-1", "2026-07-01T09:00", "2026-07-01T09:01");
        when(versionService.publish(
                "wf-ai-1", "v1.0.0", "first", "system:workflow-ai-coding", "2026-07-01T09:00"))
                .thenThrow(conflict);

        RuntimeWorkflowRevisionConflictException thrown = assertThrows(
                RuntimeWorkflowRevisionConflictException.class,
                () -> service.publishWorkflow(
                        "wf-ai-1",
                        new RuntimeWorkflowAiCodingService.PublishRequest(
                                "2026-07-01T09:00", "v1.0.0", "first", "codex")));

        assertEquals(conflict, thrown);
        assertEquals(
                org.springframework.http.HttpStatus.CONFLICT,
                RuntimeWorkflowRevisionConflictException.class
                        .getAnnotation(org.springframework.web.bind.annotation.ResponseStatus.class)
                        .value());
        verify(versionService).publish(
                "wf-ai-1", "v1.0.0", "first", "system:workflow-ai-coding", "2026-07-01T09:00");
        verify(versionService, never()).publish("wf-ai-1", "v1.0.0", "first", "system:workflow-ai-coding", null);
    }

    @Test
    void pageAssistantCatalogUsesFirstClassBindingsAndTheRealControlCatalog() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-ai-1");
        workflow.setGraphSpecJson("""
                {
                  "schemaVersion": 2,
                  "entryNodeId": "open",
                  "exitNodeIds": ["open"],
                  "nodes": [{
                    "id": "open",
                    "type": "PAGE_ACTION",
                    "config": {
                      "pageKey": "orders.detail",
                      "actionKey": "openCancel",
                      "args": {"orderId": "123"}
                    }
                  }],
                  "edges": []
                }
                """);
        when(workflowService.findById("wf-ai-1")).thenReturn(Optional.of(workflow));
        when(resourceBindingService.list("wf-ai-1")).thenReturn(List.of(new BindingView(
                1L,
                "wf-ai-1",
                12L,
                "orders",
                "PAGE",
                "orders.detail",
                "TARGET",
                "ACTIVE",
                LocalDateTime.of(2026, 7, 1, 9, 0))));
        when(controlCatalogClient.listPageActions(
                "orders", "orders.detail", null, 1000)).thenReturn(List.of(
                new RuntimeControlCatalogClient.PageActionCatalogEntry(
                        1L, "orders", "orders.detail", "openCancel", null, null, "READ", false, null,
                        Map.of(), Map.of(), Map.of(), List.of(), null, Map.of(), "ACTIVE")));

        RuntimeWorkflowAiCodingService.PageAssistantCatalogView catalog =
                service.pageAssistantCatalog("wf-ai-1");

        assertEquals("orders.detail", catalog.context().get("pageKey"));
        assertEquals(1, catalog.catalogActions().size());
        assertEquals(1, catalog.pageActionNodes().size());
        assertEquals("MATCHED", catalog.pageActionNodes().get(0).matchStatus());
        verify(controlCatalogClient).listPageActions(
                "orders", "orders.detail", null, 1000);
    }

    @Test
    void pageAssistantEndpointsRejectGeneralWorkflows() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("wf-general");
        workflow.setWorkflowKind("GENERAL");
        when(workflowService.findById("wf-general")).thenReturn(Optional.of(workflow));

        assertThrows(IllegalArgumentException.class,
                () -> service.pageAssistantCatalog("wf-general"));
        assertThrows(IllegalArgumentException.class,
                () -> service.validatePageAssistant("wf-general", null));
        assertThrows(IllegalArgumentException.class,
                () -> service.smokeTestPageAssistant("wf-general", null));
    }

    @Test
    void taskDraftCreationPersistsTheSubmissionAssignedIdentity() {
        when(workflowService.create(any(RuntimeWorkflowDefinitionEntity.class))).thenAnswer(call -> {
            RuntimeWorkflowDefinitionEntity draft = call.getArgument(0);
            draft.setUpdatedAt(LocalDateTime.of(2026, 7, 1, 9, 0));
            return draft;
        });
        assertEquals("wf-task-identity", service.createWorkflow("wf-task-identity", taskDraftRequest()).workflow().id());
        verify(workflowService).create(org.mockito.ArgumentMatchers.argThat(
                draft -> "wf-task-identity".equals(draft.getId())));
    }

    @Test
    void taskDraftReplacementUsesLockedRevisionAndUpdatesBindingsAfterSuccessfulCas() throws Exception {
        var current = workflow("wf-task-identity");
        String revision = current.getUpdatedAt().toString();
        when(workflowService.lockForWrite(current.getId())).thenReturn(current);
        when(workflowService.update(eq(current.getId()), any(), eq(revision))).thenAnswer(call -> {
            RuntimeWorkflowDefinitionEntity update = call.getArgument(1);
            current.setName(update.getName());
            current.setGraphSpecJson(update.getGraphSpecJson());
            current.setCanvasJson(update.getCanvasJson());
            current.setExtraJson(update.getExtraJson());
            current.setUpdatedAt(current.getUpdatedAt().plusSeconds(1));
            return current;
        });

        var result = service.replaceDraft(current.getId(), taskDraftRequest(), revision);

        assertEquals("Corrected draft", result.workflow().name());
        assertEquals("corrected", result.graphSpec().getEntryNodeId());
        assertEquals("PAGE_WORKBENCH", new ObjectMapper().readTree(current.getExtraJson()).path("source").asText());
        var order = org.mockito.Mockito.inOrder(workflowService, resourceBindingService);
        order.verify(workflowService).lockForWrite(current.getId());
        order.verify(workflowService).assertRevision(current, revision);
        order.verify(workflowService).update(eq(current.getId()), any(), eq(revision));
        order.verify(resourceBindingService).replace(eq(current), eq(taskDraftRequest().resourceBindings()));
        verify(workflowService, org.mockito.Mockito.times(1)).update(any(), any(), any());
    }

    @Test
    void taskDraftReplacementRejectsMissingRevisionBeforeAnyWrites() {
        assertThrows(IllegalArgumentException.class,
                () -> service.replaceDraft("wf-task-identity", taskDraftRequest(), " "));
        verify(workflowService, never()).lockForWrite(any());
        verify(resourceBindingService, never()).replace(any(), any());
    }

    @Test
    void taskDraftReplacementDoesNotWriteBindingsAfterRevisionConflict() {
        var current = workflow("wf-task-identity");
        when(workflowService.lockForWrite(current.getId())).thenReturn(current);
        doThrow(new IllegalArgumentException("stale task draft revision"))
                .when(workflowService).assertRevision(current, "2026-01-01T00:00");
        assertThrows(IllegalArgumentException.class,
                () -> service.replaceDraft(current.getId(), taskDraftRequest(), "2026-01-01T00:00"));
        verify(workflowService, never()).update(any(), any(), any());
        verify(resourceBindingService, never()).replace(any(), any());
    }

    private RuntimeWorkflowAiCodingService.CreateRequest taskDraftRequest() {
        return new RuntimeWorkflowAiCodingService.CreateRequest("Corrected draft", "task-draft", 12L, "orders",
                "Correction", "PAGE_ASSISTANT", "GRAPH_SPEC", "model-1", graph("corrected"), null,
                Map.of("source", "PAGE_WORKBENCH"),
                List.of(new BindingInput(12L, "orders", "PAGE", "orders.detail", "TARGET")), "task draft");
    }

    private RuntimeWorkflowDefinitionEntity workflow(String id) {
        RuntimeWorkflowDefinitionEntity workflow = new RuntimeWorkflowDefinitionEntity();
        workflow.setId(id);
        workflow.setProjectId(12L);
        workflow.setProjectCode("orders");
        workflow.setKeySlug("order-assistant");
        workflow.setName("Order Assistant");
        workflow.setDescription("Draft from AI Coding");
        workflow.setWorkflowKind("PAGE_ASSISTANT");
        workflow.setExecutionEngine("GRAPH_SPEC");
        workflow.setDefinitionAuthority("USER");
        workflow.setCreationChannel("AI_CODING");
        workflow.setDefaultModelInstanceId("model-1");
        workflow.setStatus("DRAFT");
        workflow.setGraphSpecJson("{\"nodes\":[{\"id\":\"answer\",\"type\":\"ANSWER\"}],\"edges\":[],\"entryNodeId\":\"answer\"}");
        workflow.setCanvasJson("{\"nodes\":[]}");
        workflow.setUpdatedAt(LocalDateTime.of(2026, 7, 1, 9, 0));
        return workflow;
    }

    private GraphSpec graph(String entry) {
        GraphSpec graph = new GraphSpec();
        graph.setNodes(List.of(graphNode(entry, "ANSWER", "Answer")));
        graph.setEdges(List.of());
        graph.setEntryNodeId(entry);
        graph.setExitNodeIds(List.of(entry));
        return graph;
    }

    private GraphSpec.Node graphNode(String id, String type, String name) {
        GraphSpec.Node node = new GraphSpec.Node();
        node.setId(id);
        node.setType(type);
        node.setName(name);
        return node;
    }

    @SuppressWarnings("unchecked")
    private Set<String> canvasNodeIds(Map<String, Object> canvas) {
        return ((List<Map<String, Object>>) canvas.get("nodes")).stream()
                .map(item -> String.valueOf(item.get("id")))
                .collect(java.util.stream.Collectors.toSet());
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> canvasEdges(Map<String, Object> canvas) {
        return (List<Map<String, Object>>) canvas.get("edges");
    }
}
