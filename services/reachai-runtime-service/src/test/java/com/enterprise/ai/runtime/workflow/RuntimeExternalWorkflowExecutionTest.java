package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeInteractionResumeService;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.runops.RuntimeRunSnapshots;
import com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter;
import com.enterprise.ai.runtime.trace.RuntimeTraceRootService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeExternalWorkflowExecutionTest {

    @org.junit.jupiter.api.extension.RegisterExtension
    final WorkflowPersistenceFixture persistence = new WorkflowPersistenceFixture();


    private RuntimeWorkflowDefinitionMapper workflowMapper;
    private RuntimeWorkflowVersionMapper versionMapper;
    private RuntimePublishedWorkflowSnapshotQuery snapshotQuery;
    private RuntimeGraphSpecExecutor graphSpecExecutor;
    private RuntimeProjectWorkflowExecutionService service;
    private RuntimeExternalWorkflowExecutionInternalController controller;

    @BeforeEach
    void setUp() {
        workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        snapshotQuery = mock(RuntimePublishedWorkflowSnapshotQuery.class);
        graphSpecExecutor = mock(RuntimeGraphSpecExecutor.class);
        RuntimeWorkflowInteractionSessionService interactionSessions = mock(RuntimeWorkflowInteractionSessionService.class);
        RuntimeInteractionResumeService interactionResume = mock(RuntimeInteractionResumeService.class);
        service = new RuntimeProjectWorkflowExecutionService(
                workflowMapper,
                versionMapper,
                snapshotQuery,
                graphSpecExecutor,
                interactionSessions,
                interactionResume,
                new ObjectMapper(),
                persistence.executionStore(new ObjectMapper()),
                new RuntimeWorkflowWebhookDispatcher(new ObjectMapper()),
                new RuntimeWorkflowOtelTraceExporter(new ObjectMapper(), "", ""));
        controller = new RuntimeExternalWorkflowExecutionInternalController(service);
    }

    @Test
    void runsProjectScopedWorkflowWithExternalApiIdentityAndOptionalVersionId() {
        RuntimeWorkflowDefinitionEntity wf = workflow("wf_erp_1", 10L, "erp-demo", "stock_check");
        when(workflowMapper.selectById("wf_erp_1")).thenReturn(wf);
        RuntimePublishedWorkflowSnapshot snapshot = snapshot("wf_erp_1", 42L, 10L, "erp-demo");
        when(snapshotQuery.resolve("wf_erp_1", 42L)).thenReturn(snapshot);
        stubExternalExecution(
                new RuntimeGraphSpecExecutionResult(true, "OK", "库存 120 件", "end", "END", List.of(),
                        Map.of("structuredOutput", Map.of("qty", 120))));

        var view = service.runExternal("wf_erp_1", new RuntimeProjectWorkflowExecutionService.ExternalRunRequest(
                42L, "查库存", Map.of("sku", "SKU-1"), 10_000L, "idem-1", "biz-1", null, null, null, null));

        assertEquals("COMPLETED", view.status());
        assertTrue(view.success());
        assertEquals("wf_erp_1", view.workflowId());
        assertEquals(42L, view.versionId());
        assertEquals("erp-demo", view.projectCode());
        assertEquals("库存 120 件", view.answer());

        ArgumentCaptor<WorkflowExecutionIdentity> identityCaptor = ArgumentCaptor.forClass(WorkflowExecutionIdentity.class);
        verify(graphSpecExecutor).execute(any(), any(), any(), any(), identityCaptor.capture(),
                eq(RuntimeEvalExecutionContext.none()), isNull());
        WorkflowExecutionIdentity identity = identityCaptor.getValue();
        assertEquals(WorkflowExecutionIdentity.Source.WORKFLOW_EXTERNAL_API, identity.source());
        assertTrue(identity.projectTrusted());
        assertFalse(identity.userTrusted());
        assertEquals("erp-demo", identity.projectCode());
        assertEquals("wf-api:wf_erp_1", identity.userId());
    }

    @Test
    void recordsExternalApiExecutionIntoRuntimeRunAndTraceSpansForRunOpsAndCost() {
        RuntimeTraceRootService rootSpans = mock(RuntimeTraceRootService.class);
        RuntimeTraceEvidenceWriter traceEvidence = mock(RuntimeTraceEvidenceWriter.class);
        RuntimeRunLifecycleService runLifecycle = mock(RuntimeRunLifecycleService.class);
        when(rootSpans.startBestEffort(any())).thenAnswer(inv -> {
            RuntimeTraceRootService.Start req = inv.getArgument(0);
            return new RuntimeTraceRootService.Handle(7L, req.traceId(), req.spanId(), LocalDateTime.now(),
                    new RuntimeTraceRootService.Scope(req.projectCode(), req.tenantId(), req.appId()));
        });
        when(rootSpans.finishBestEffort(any(), any())).thenReturn(true);
        service.setRootSpans(rootSpans);
        service.setTraceEvidence(traceEvidence);
        service.setRunLifecycleService(runLifecycle);

        RuntimeWorkflowDefinitionEntity wf = workflow("wf_erp_obs", 10L, "erp-demo", "stock_check");
        when(workflowMapper.selectById("wf_erp_obs")).thenReturn(wf);
        RuntimeWorkflowVersionEntity active = new RuntimeWorkflowVersionEntity();
        active.setId(42L);
        active.setVersion("v1.2.0");
        when(versionMapper.listActive("wf_erp_obs")).thenReturn(List.of(active));
        when(snapshotQuery.resolve("wf_erp_obs", 42L)).thenReturn(snapshot("wf_erp_obs", 42L, 10L, "erp-demo"));
        stubExternalExecution(
                new RuntimeGraphSpecExecutionResult(true, "RUNTIME_GRAPH_EXECUTED", "ok", "llm_1", "LLM", List.of(),
                        Map.of("workflowNodeTraces", List.of(Map.of(
                                "nodeId", "llm_1",
                                "nodeType", "LLM",
                                "status", "SUCCESS",
                                "latencyMs", 45)))));

        var view = service.runExternal("wf_erp_obs", new RuntimeProjectWorkflowExecutionService.ExternalRunRequest(
                null, "查库存", Map.of(), null, null, "ORD-99", null, null, null, null));

        assertEquals("COMPLETED", view.status());
        ArgumentCaptor<RuntimeRunSnapshots.PublishedWorkflow> publishedCaptor =
                ArgumentCaptor.forClass(RuntimeRunSnapshots.PublishedWorkflow.class);
        verify(runLifecycle).beginPublishedWorkflow(eq(view.traceId()), any(), eq("API"),
                publishedCaptor.capture(), any(), any());
        assertEquals("erp-demo", publishedCaptor.getValue().projectCode());
        assertEquals("v1.2.0", publishedCaptor.getValue().version());
        verify(traceEvidence).appendChild(any());
        verify(runLifecycle).finishWorkflow(eq(view.traceId()), eq(true),
                eq("RUNTIME_GRAPH_EXECUTED"), eq("ok"), eq(1), any());
    }

    @Test
    void runsGlobalWorkflowWithoutProjectCodeAndIsolatesExecutionsAndIdempotencyAcrossWorkflows() {
        RuntimeWorkflowDefinitionEntity wfA = workflow("wf_global_a", null, null, "global_a");
        RuntimeWorkflowDefinitionEntity wfB = workflow("wf_global_b", null, null, "global_b");
        when(workflowMapper.selectById("wf_global_a")).thenReturn(wfA);
        when(workflowMapper.selectById("wf_global_b")).thenReturn(wfB);

        RuntimeWorkflowVersionEntity activeA = new RuntimeWorkflowVersionEntity();
        activeA.setId(101L);
        activeA.setWorkflowId("wf_global_a");
        when(versionMapper.listActive("wf_global_a")).thenReturn(List.of(activeA));
        when(snapshotQuery.resolve("wf_global_a", 101L)).thenReturn(snapshot("wf_global_a", 101L, null, null));

        RuntimeWorkflowVersionEntity activeB = new RuntimeWorkflowVersionEntity();
        activeB.setId(202L);
        activeB.setWorkflowId("wf_global_b");
        when(versionMapper.listActive("wf_global_b")).thenReturn(List.of(activeB));
        when(snapshotQuery.resolve("wf_global_b", 202L)).thenReturn(snapshot("wf_global_b", 202L, null, null));

        stubExternalExecution(
                new RuntimeGraphSpecExecutionResult(true, "OK", "ok", "end", "END", List.of(), Map.of()));

        var viewA = service.runExternal("wf_global_a", new RuntimeProjectWorkflowExecutionService.ExternalRunRequest(
                null, "hello A", Map.of(), null, "shared-idem-key", null, null, null, null, null));
        var viewB = service.runExternal("wf_global_b", new RuntimeProjectWorkflowExecutionService.ExternalRunRequest(
                null, "hello B", Map.of(), null, "shared-idem-key", null, null, null, null, null));

        assertNull(viewA.projectCode());
        assertEquals("COMPLETED", viewA.status());
        assertEquals("COMPLETED", viewB.status());
        assertNotNull(service.getExternal("wf_global_a", viewA.executionId()));

        RuntimeProjectWorkflowExecutionService.ExecutionException crossRead = assertThrows(
                RuntimeProjectWorkflowExecutionService.ExecutionException.class,
                () -> service.getExternal("wf_global_b", viewA.executionId()));
        assertEquals(404, crossRead.status());

        RuntimeProjectWorkflowExecutionService.ExecutionException crossCancel = assertThrows(
                RuntimeProjectWorkflowExecutionService.ExecutionException.class,
                () -> service.cancelExternal("wf_global_b", viewA.executionId()));
        assertEquals(404, crossCancel.status());

        ArgumentCaptor<WorkflowExecutionIdentity> identityCaptor = ArgumentCaptor.forClass(WorkflowExecutionIdentity.class);
        verify(graphSpecExecutor, org.mockito.Mockito.times(2))
                .execute(any(), any(), any(), any(), identityCaptor.capture(), eq(RuntimeEvalExecutionContext.none()), isNull());
        WorkflowExecutionIdentity globalIdentity = identityCaptor.getAllValues().get(0);
        assertFalse(globalIdentity.projectTrusted());
        assertFalse(globalIdentity.userTrusted());
        assertNull(globalIdentity.projectCode());
    }

    @Test
    void rejectsUnpublishedWorkflowWithConflict() {
        when(workflowMapper.selectById("wf_draft")).thenReturn(workflow("wf_draft", null, null, "draft"));
        when(versionMapper.listActive("wf_draft")).thenReturn(List.of());

        RuntimeProjectWorkflowExecutionService.ExecutionException ex = assertThrows(
                RuntimeProjectWorkflowExecutionService.ExecutionException.class,
                () -> service.runExternal("wf_draft", null));
        assertEquals(409, ex.status());
        assertEquals("WORKFLOW_NOT_PUBLISHED", ex.code());
    }

    @Test
    void failsClosedWhenWorkflowSuspendsForHumanInteraction() {
        RuntimeWorkflowDefinitionEntity wf = workflow("wf_approval", 5L, "erp", "approval");
        when(workflowMapper.selectById("wf_approval")).thenReturn(wf);
        RuntimeWorkflowVersionEntity active = new RuntimeWorkflowVersionEntity();
        active.setId(9L);
        when(versionMapper.listActive("wf_approval")).thenReturn(List.of(active));
        when(snapshotQuery.resolve("wf_approval", 9L)).thenReturn(snapshot("wf_approval", 9L, 5L, "erp"));
        stubExternalExecution(
                new RuntimeGraphSpecExecutionResult(true, WorkflowInteractionCodes.WAITING, "请确认",
                        "approval_1", "HUMAN_APPROVAL", List.of(), Map.of("interactionId", "int_1"), Map.of()));

        var view = service.runExternal("wf_approval", null);
        assertEquals("FAILED", view.status());
        assertFalse(view.waiting());
        assertEquals("WORKFLOW_EXTERNAL_API_INTERACTION_UNSUPPORTED", view.code());
    }

    @Test
    void internalControllerEnforcesWorkflowApiKeyIdentityAndWorkflowIdBinding() {
        MockHttpServletRequest wrongSourceReq = new MockHttpServletRequest();
        wrongSourceReq.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR, new VerifiedInternalServiceAuth(
                InternalServiceAuthHeaders.CALLER_CONTROL,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL,
                "erp",
                "wf-api:wf_1"));
        assertEquals(HttpStatus.UNAUTHORIZED, controller.run(wrongSourceReq, "wf_1", null).getStatusCode());

        MockHttpServletRequest wrongWorkflowReq = new MockHttpServletRequest();
        wrongWorkflowReq.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR, new VerifiedInternalServiceAuth(
                InternalServiceAuthHeaders.CALLER_CONTROL,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY,
                "erp",
                "wf-api:wf_other"));
        assertEquals(HttpStatus.UNAUTHORIZED, controller.run(wrongWorkflowReq, "wf_1", null).getStatusCode());

        RuntimeWorkflowDefinitionEntity wf = workflow("wf_1", 1L, "erp", "wf1");
        when(workflowMapper.selectById("wf_1")).thenReturn(wf);
        RuntimeWorkflowVersionEntity active = new RuntimeWorkflowVersionEntity();
        active.setId(7L);
        when(versionMapper.listActive("wf_1")).thenReturn(List.of(active));
        when(snapshotQuery.resolve("wf_1", 7L)).thenReturn(snapshot("wf_1", 7L, 1L, "erp"));
        stubExternalExecution(
                new RuntimeGraphSpecExecutionResult(true, "OK", "done", "end", "END", List.of(), Map.of()));

        MockHttpServletRequest okReq = new MockHttpServletRequest();
        okReq.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR, new VerifiedInternalServiceAuth(
                InternalServiceAuthHeaders.CALLER_CONTROL,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY,
                "erp",
                "wf-api:wf_1"));
        var ok = controller.run(okReq, "wf_1", null);
        assertEquals(HttpStatus.OK, ok.getStatusCode());
        assertTrue(assertInstanceOf(RuntimeProjectWorkflowExecutionService.ExecutionView.class, ok.getBody()).success());
    }

    @Test
    void servesExternalParametersAndExecutionTraceScopedToWorkflow() throws Exception {
        RuntimeWorkflowDefinitionEntity wf = workflow("wf_meta_1", 10L, "erp-demo", "contract_review");
        wf.setDescription("审阅合同 PDF");
        when(workflowMapper.selectById("wf_meta_1")).thenReturn(wf);
        RuntimeWorkflowVersionEntity active = new RuntimeWorkflowVersionEntity();
        active.setId(55L);
        active.setVersion("v2.0.0");
        when(versionMapper.listActive("wf_meta_1")).thenReturn(List.of(active));
        String graphWithInputs = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "start",
                  "exitNodeIds": ["end"],
                  "nodes": [
                    {
                      "id": "start",
                      "type": "USER_INPUT",
                      "config": {
                        "outputAlias": "params",
                        "fields": [
                          {"name": "contract", "type": "file", "required": true, "description": "待审阅合同"},
                          {"name": "priority", "type": "string", "required": false, "defaultValue": "normal"}
                        ]
                      }
                    },
                    {"id": "end", "type": "ANSWER", "config": {"template": "ok"}}
                  ],
                  "edges": [{"from": "start", "to": "end"}]
                }
                """;
        when(snapshotQuery.resolve("wf_meta_1", 55L)).thenReturn(new RuntimePublishedWorkflowSnapshot(
                "wf_meta_1", 55L, graphWithInputs, "GENERAL", 10L, "erp-demo", null, null, null));
        stubExternalExecution(
                new RuntimeGraphSpecExecutionResult(true, "OK", "审阅完成", "end", "ANSWER", List.of(), Map.of()));

        MockHttpServletRequest authReq = new MockHttpServletRequest();
        authReq.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR, new VerifiedInternalServiceAuth(
                InternalServiceAuthHeaders.CALLER_CONTROL,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY,
                "erp-demo",
                "wf-api:wf_meta_1"));

        var paramsResp = controller.parameters(authReq, "wf_meta_1");
        assertEquals(HttpStatus.OK, paramsResp.getStatusCode());
        @SuppressWarnings("unchecked")
        Map<String, Object> paramsBody = (Map<String, Object>) paramsResp.getBody();
        assertEquals("wf_meta_1", paramsBody.get("workflowId"));
        assertEquals("v2.0.0", paramsBody.get("version"));
        assertEquals("审阅合同 PDF", paramsBody.get("description"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> fields = (List<Map<String, Object>>) paramsBody.get("fields");
        assertEquals(2, fields.size());
        assertEquals("contract", fields.get(0).get("name"));
        assertEquals("file", fields.get(0).get("type"));
        assertEquals(true, fields.get(0).get("required"));
        assertNotNull(paramsBody.get("inputSchema"));

        var execView = service.runExternal("wf_meta_1", new RuntimeProjectWorkflowExecutionService.ExternalRunRequest(
                null, "开始", Map.of("contract", "https://example.com/a.pdf"), null, null, null, null, null, null, null));
        var traceResp = controller.trace(authReq, "wf_meta_1", execView.executionId());
        assertEquals(HttpStatus.OK, traceResp.getStatusCode());
        @SuppressWarnings("unchecked")
        Map<String, Object> traceBody = (Map<String, Object>) traceResp.getBody();
        assertEquals(execView.executionId(), traceBody.get("executionId"));
        assertEquals("COMPLETED", traceBody.get("status"));
        assertNotNull(traceBody.get("otlp"));
    }

    private void stubExternalExecution(RuntimeGraphSpecExecutionResult result) {
        when(graphSpecExecutor.execute(any(), any(), any(), any(), any(),
                eq(RuntimeEvalExecutionContext.none()), isNull())).thenReturn(result);
    }

    private static RuntimeWorkflowDefinitionEntity workflow(String id, Long projectId, String projectCode, String slug) {
        RuntimeWorkflowDefinitionEntity wf = new RuntimeWorkflowDefinitionEntity();
        wf.setId(id);
        wf.setProjectId(projectId);
        wf.setProjectCode(projectCode);
        wf.setKeySlug(slug);
        wf.setName(slug);
        return wf;
    }

    private static RuntimePublishedWorkflowSnapshot snapshot(String wfId, Long versionId, Long projectId, String projectCode) {
        return new RuntimePublishedWorkflowSnapshot(
                wfId,
                versionId,
                "{\"schemaVersion\":2,\"nodes\":[],\"edges\":[]}",
                "GENERAL",
                projectId,
                projectCode,
                null,
                null, null);
    }
}
