package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeInteractionResumeService;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.runops.RuntimeRunSnapshots;
import com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter;
import com.enterprise.ai.runtime.trace.RuntimeTraceRootService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeProjectWorkflowExecutionServiceTest {

    @org.junit.jupiter.api.extension.RegisterExtension
    final WorkflowPersistenceFixture persistence = new WorkflowPersistenceFixture();


    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test void personalResponseGoesOnlyToTheCurrentCallerAndNeverToCheckpointOrOtel() {
        var workflows = mock(RuntimeWorkflowDefinitionMapper.class);
        var versions = mock(RuntimeWorkflowVersionMapper.class);
        var snapshots = mock(RuntimePublishedWorkflowSnapshotQuery.class);
        var workflow = new RuntimeWorkflowDefinitionEntity();
        workflow.setId("personal1");
        workflow.setName("Personal");
        workflow.setKeySlug("personal");
        workflow.setStatus("ACTIVE");
        when(workflows.selectById("personal1")).thenReturn(workflow);
        var version = new RuntimeWorkflowVersionEntity();
        version.setId(71L);
        version.setWorkflowId("personal1");
        version.setVersion("v1");
        when(versions.listActive("personal1")).thenReturn(List.of(version));
        var graph = """
                {"schemaVersion":2,"nodes":[{"id":"reply","type":"ANSWER"}],"edges":[]}
                """;
        when(snapshots.resolve("personal1",71L)).thenReturn(new RuntimePublishedWorkflowSnapshot(
                "personal1",71L,graph,"GENERAL",null,null,null,null, null));
        var executor = mock(RuntimeGraphSpecExecutor.class);
        when(executor.execute(any(),any(),any(),any(),any(),any(),any())).thenReturn(
                new com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult(
                        true,"OK","private response","reply","ANSWER",List.of(),Map.of("structuredOutput",Map.of("qty",12))));
        var store = mock(RuntimeProjectWorkflowExecutionStore.class);
        var otel = mock(RuntimeWorkflowOtelTraceExporter.class);
        var cp = mock(RuntimeWorkflowCheckpointService.class);
        var service = new RuntimeProjectWorkflowExecutionService(workflows, versions, snapshots, executor,
                null,null,objectMapper,store,null,otel);
        service.setCheckpointService(cp);
        var lifecycle = mock(RuntimeRunLifecycleService.class);
        service.setRunLifecycleService(lifecycle);
        var answer = service.runPersonal("platform-user:9","personal1","my question", Map.of());
        assertEquals("private response",answer.answer());
        assertEquals(Map.of("qty",12),answer.structuredOutput());
        var rows = ArgumentCaptor.forClass(RuntimeProjectWorkflowExecutionService.ExecutionView.class);
        verify(store,org.mockito.Mockito.times(2)).save(any(),eq("personal:platform-user:9:personal1"),rows.capture(),any(),any());
        assertTrue(rows.getValue().success());
        assertTrue(rows.getAllValues().stream().allMatch(row -> row.answer() == null && row.structuredOutput() == null));
        org.mockito.Mockito.verifyNoInteractions(cp,otel);
        verify(lifecycle).beginPublishedWorkflow(any(),any(),eq("PERSONAL_APP"),any(),eq(Map.of()),any());
        verify(lifecycle).finishWorkflow(any(),eq(true),any(),org.mockito.ArgumentMatchers.isNull(),eq(0),any());
    }

    @Test
    void runExecutesPublishedWorkflowSuspendsOnHumanApprovalAndResumesViaSignal() throws Exception {
        RuntimeWorkflowDefinitionMapper workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        RuntimeWorkflowVersionMapper versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        RuntimePublishedWorkflowSnapshotQuery snapshotQuery = mock(RuntimePublishedWorkflowSnapshotQuery.class);
        RuntimeWorkflowInteractionSessionService sessionService = mock(RuntimeWorkflowInteractionSessionService.class);
        RuntimeInteractionResumeService resumeService = mock(RuntimeInteractionResumeService.class);

        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper,
                mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);

        RuntimeWorkflowDefinitionEntity def = new RuntimeWorkflowDefinitionEntity();
        def.setId("wf-approval-1");
        def.setProjectId(10L);
        def.setProjectCode("erp");
        def.setKeySlug("refund-approval");
        def.setName("Refund Approval");
        when(workflowMapper.selectOne(any())).thenReturn(def);

        RuntimeWorkflowVersionEntity ver = new RuntimeWorkflowVersionEntity();
        ver.setId(55L);
        ver.setWorkflowId("wf-approval-1");
        ver.setStatus("ACTIVE");
        when(versionMapper.listActive("wf-approval-1")).thenReturn(List.of(ver));

        Map<String, Object> graph = Map.of(
                "schemaVersion", 2,
                "entryNodeId", "approve_1",
                "exitNodeIds", List.of("ans_ok", "ans_no"),
                "nodes", List.of(
                        Map.of("id", "approve_1", "type", "HUMAN_APPROVAL", "config", Map.of(
                                "title", "Approve Refund",
                                "prompt", "Approve refund for {{ params.orderId }}?")),
                        Map.of("id", "ans_ok", "type", "ANSWER", "config", Map.of("template", "Refund approved")),
                        Map.of("id", "ans_no", "type", "ANSWER", "config", Map.of("template", "Refund rejected"))),
                "edges", List.of(
                        Map.of("from", "approve_1", "to", "ans_ok", "condition", "route:approved"),
                        Map.of("from", "approve_1", "to", "ans_no", "condition", "route:rejected")));

        RuntimePublishedWorkflowSnapshot snapshot = new RuntimePublishedWorkflowSnapshot(
                "wf-approval-1", 55L, objectMapper.writeValueAsString(graph),
                "GENERAL", 10L, "erp", null, null, null);
        when(snapshotQuery.resolve("wf-approval-1", 55L)).thenReturn(snapshot);
        when(sessionService.createWaitingSession(any()))
                .thenReturn(new RuntimeWorkflowInteractionSessionService.WaitingSession("ix_saved", "{}"));

        RuntimeProjectWorkflowExecutionService service = new RuntimeProjectWorkflowExecutionService(
                workflowMapper, versionMapper, snapshotQuery, executor, sessionService, resumeService, objectMapper,
                persistence.executionStore(objectMapper),
                new RuntimeWorkflowWebhookDispatcher(objectMapper),
                new RuntimeWorkflowOtelTraceExporter(objectMapper, "", ""));
        RuntimeTraceRootService rootSpans = mock(RuntimeTraceRootService.class);
        RuntimeTraceEvidenceWriter traceEvidence = mock(RuntimeTraceEvidenceWriter.class);
        RuntimeRunLifecycleService runLifecycle = mock(RuntimeRunLifecycleService.class);
        when(rootSpans.startBestEffort(any())).thenAnswer(inv -> {
            RuntimeTraceRootService.Start req = inv.getArgument(0);
            return new RuntimeTraceRootService.Handle(1L, req.traceId(), req.spanId(), LocalDateTime.now(),
                    new RuntimeTraceRootService.Scope(req.projectCode(), req.tenantId(), req.appId()));
        });
        when(rootSpans.finishBestEffort(any(), any())).thenReturn(true);
        when(rootSpans.resumeWorkflow(any())).thenAnswer(inv ->
                new RuntimeTraceRootService.Handle(1L, inv.getArgument(0), "span_1", LocalDateTime.now(),
                        new RuntimeTraceRootService.Scope("erp", "erp", "erp")));
        service.setRootSpans(rootSpans);
        service.setTraceEvidence(traceEvidence);
        service.setRunLifecycleService(runLifecycle);

        RuntimeProjectWorkflowExecutionService.ExecutionView waiting = service.run(
                new RuntimeProjectWorkflowExecutionService.RunRequest(
                        10L, "erp", "refund-approval", null, null, null,
                        Map.of("orderId", "ORD-88"), 30_000L, "sys-1"));

        assertTrue(waiting.waiting());
        assertEquals("WAITING_INPUT", waiting.status());
        assertNotNull(waiting.interactionId());
        assertEquals("approve_1", waiting.nodeId());

        ArgumentCaptor<RuntimeWorkflowInteractionSessionService.CreateRequest> createCaptor =
                ArgumentCaptor.forClass(RuntimeWorkflowInteractionSessionService.CreateRequest.class);
        verify(sessionService).createWaitingSession(createCaptor.capture());
        assertEquals("erp", createCaptor.getValue().tenantId());
        assertEquals("erp", createCaptor.getValue().appId());
        assertEquals("project:erp", createCaptor.getValue().userId());
        assertEquals(waiting.executionId(), createCaptor.getValue().sessionId());

        when(resumeService.resume(eq(waiting.interactionId()), any(), any())).thenReturn(Map.of(
                "success", true,
                "waiting", false,
                "status", "COMPLETED",
                "code", "RUNTIME_GRAPH_EXECUTED",
                "answer", "Refund approved",
                "nodeId", "ans_ok",
                "nodeType", "ANSWER"));

        RuntimeProjectWorkflowExecutionService.ExecutionView completed = service.signal(
                "erp", 10L, waiting.executionId(),
                new RuntimeProjectWorkflowExecutionService.SignalRequest(
                        10L, "erp", "approved", Map.of("comment", "ok"), "ok", "idem-9", "approver-1"));

        assertFalse(completed.waiting());
        assertTrue(completed.success());
        assertEquals("COMPLETED", completed.status());
        assertEquals("Refund approved", completed.answer());

        RuntimeProjectWorkflowExecutionService.ExecutionView fetched = service.get("erp", waiting.executionId());
        assertEquals("COMPLETED", fetched.status());

        ArgumentCaptor<RuntimeRunSnapshots.PublishedWorkflow> publishedCaptor =
                ArgumentCaptor.forClass(RuntimeRunSnapshots.PublishedWorkflow.class);
        verify(runLifecycle).beginPublishedWorkflow(eq(waiting.traceId()), any(), eq("API"),
                publishedCaptor.capture(), any(), any());
        assertEquals("erp", publishedCaptor.getValue().projectCode());
        assertEquals("wf-approval-1", publishedCaptor.getValue().workflowId());
        verify(traceEvidence, atLeastOnce()).appendChild(any());
        verify(runLifecycle).finishWorkflow(eq(waiting.traceId()), eq(false),
                eq(WorkflowInteractionCodes.WAITING), any(), anyInt(), any());
        verify(runLifecycle).finishWorkflow(eq(waiting.traceId()), eq(true),
                eq("RUNTIME_GRAPH_EXECUTED"), eq("Refund approved"), anyInt(), any());
    }
}
