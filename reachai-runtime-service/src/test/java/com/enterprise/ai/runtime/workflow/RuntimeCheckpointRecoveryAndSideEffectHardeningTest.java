package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.CapabilityInvocationResponse;
import com.enterprise.ai.common.capability.CapabilityInvocationStatus;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeInteractionEventMapper;
import com.enterprise.ai.runtime.execution.RuntimeInteractionExpiryProcessor;
import com.enterprise.ai.runtime.execution.RuntimeInteractionResumeService;
import com.enterprise.ai.runtime.execution.RuntimeInteractionSessionEntity;
import com.enterprise.ai.runtime.execution.RuntimeInteractionSessionMapper;
import com.enterprise.ai.runtime.execution.RuntimeStepExecutionObserver;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionException;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionView;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.RunRequest;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.SignalRequest;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowCheckpointService.CheckpointSummaryView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowCheckpointService.RecoverRequest;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowCheckpointService.UpdateStateRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Regression tests for A3-08 (recover concurrency / RUNNING status protection),
 * A3-09 (re-entry interaction session registration during recover / forkAndRun),
 * and A3-10 (rewind-before-write side-effect guard + Java WRITE Capability & HTTP POST write tagging).
 */
class RuntimeCheckpointRecoveryAndSideEffectHardeningTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private RuntimeWorkflowDefinitionMapper workflowMapper;
    private RuntimeWorkflowVersionMapper versionMapper;
    private RuntimePublishedWorkflowSnapshotQuery snapshotQuery;
    private RuntimeProjectWorkflowExecutionStore executionStore;
    private RuntimeWorkflowCheckpointStore checkpointStore;
    private RuntimeCapabilityCatalogClient capabilityClient;
    private WorkflowHttpClient httpClient;
    private RuntimeWorkflowInteractionSessionService interactionSessionService;
    private RuntimeInteractionResumeService interactionResumeService;
    private Map<String, RuntimeInteractionSessionEntity> persistedSessions;
    private RuntimeGraphSpecExecutor executor;
    private RuntimeWorkflowCheckpointService checkpointService;
    private RuntimeProjectWorkflowExecutionService executionService;

    @BeforeEach
    void setUp() {
        workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        snapshotQuery = mock(RuntimePublishedWorkflowSnapshotQuery.class);
        capabilityClient = mock(RuntimeCapabilityCatalogClient.class);
        httpClient = mock(WorkflowHttpClient.class);

        persistedSessions = new ConcurrentHashMap<>();
        RuntimeInteractionSessionMapper sessionMapper = mock(RuntimeInteractionSessionMapper.class);
        RuntimeInteractionEventMapper eventMapper = mock(RuntimeInteractionEventMapper.class);
        doAnswer(inv -> {
            RuntimeInteractionSessionEntity entity = inv.getArgument(0);
            persistedSessions.put(entity.getId(), entity);
            return 1;
        }).when(sessionMapper).insert(any(RuntimeInteractionSessionEntity.class));
        when(sessionMapper.selectById(any())).thenAnswer(inv -> persistedSessions.get(inv.getArgument(0)));
        when(sessionMapper.update(any(), any())).thenReturn(1);

        executionStore = new RuntimeProjectWorkflowExecutionStore(null, mapper);
        checkpointStore = new RuntimeWorkflowCheckpointStore(null);
        executor = new RuntimeGraphSpecExecutor(
                mapper,
                mock(RuntimeModelServiceClient.class),
                capabilityClient,
                mock(RuntimeControlCatalogClient.class),
                mock(RuntimeKnowledgeRetrievalClient.class),
                httpClient,
                null,
                null);

        interactionSessionService = new RuntimeWorkflowInteractionSessionService(sessionMapper, eventMapper, mapper);
        RuntimeInteractionExpiryProcessor expiryProcessor = mock(RuntimeInteractionExpiryProcessor.class);
        when(expiryProcessor.expireOne(any(), any())).thenReturn(true);
        interactionResumeService = new RuntimeInteractionResumeService(
                interactionSessionService, executor, mapper, expiryProcessor);

        checkpointService = new RuntimeWorkflowCheckpointService(
                checkpointStore, executionStore, snapshotQuery, workflowMapper, executor, mapper,
                null, interactionSessionService);
        executionService = new RuntimeProjectWorkflowExecutionService(
                workflowMapper, versionMapper, snapshotQuery, executor,
                interactionSessionService,
                interactionResumeService,
                mapper, executionStore,
                new RuntimeWorkflowWebhookDispatcher(mapper),
                new RuntimeWorkflowOtelTraceExporter(mapper, "", ""));
        executionService.setCheckpointService(checkpointService);
    }

    private void registerWorkflow(String workflowId, String slug, Long projectId, String projectCode, Long versionId, String graphJson) {
        RuntimeWorkflowDefinitionEntity wf = new RuntimeWorkflowDefinitionEntity();
        wf.setId(workflowId);
        wf.setKeySlug(slug);
        wf.setName(slug);
        wf.setProjectId(projectId);
        wf.setProjectCode(projectCode);
        wf.setExecutionEngine("GRAPH_SPEC");
        when(workflowMapper.selectById(workflowId)).thenReturn(wf);

        RuntimeWorkflowVersionEntity ver = new RuntimeWorkflowVersionEntity();
        ver.setId(versionId);
        ver.setWorkflowId(workflowId);
        ver.setVersion("1.0.0");
        ver.setStatus("ACTIVE");
        when(versionMapper.listActive(workflowId)).thenReturn(List.of(ver));
        when(versionMapper.selectById(versionId)).thenReturn(ver);

        when(snapshotQuery.resolve(workflowId, versionId)).thenReturn(
                new RuntimePublishedWorkflowSnapshot(workflowId, versionId, graphJson, "GENERAL", projectId, projectCode, null, null));
    }

    @Test
    void recoverRejectsRunningExecutionAndPreventsConcurrentDualRecovery() throws Exception {
        String slowGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "step1",
                  "exitNodeIds": ["done"],
                  "nodes": [
                    {"id": "step1", "type": "VARIABLE_ASSIGN", "config": {"assignments": {"var.x": "1"}}},
                    {"id": "slow_tool", "type": "TOOL", "ref": {"kind": "TOOL", "qualifiedName": "orders.slowCheck"}},
                    {"id": "done", "type": "ANSWER", "config": {"template": "DONE={{ lastOutput }}"}}
                  ],
                  "edges": [
                    {"from": "step1", "to": "slow_tool"},
                    {"from": "slow_tool", "to": "done"}
                  ]
                }
                """;
        registerWorkflow("wf_recover_lock", "recover_lock", 101L, "proj_lock", 1L, slowGraph);

        // 1. Execution currently RUNNING with an existing step 1 checkpoint must fail with 409 WORKFLOW_EXECUTION_ALREADY_RUNNING
        String runningExecId = "wfe_currently_running_1";
        String now = Instant.now().toString();
        executionStore.save(101L, "proj_lock", new ExecutionView(
                runningExecId, "trace_run_1", "proj_lock", "wf_recover_lock", "recover_lock",
                1L, "RUNNING", true, false, "WORKFLOW_EXECUTION_RUNNING",
                null, null, "step1", "VARIABLE_ASSIGN", null, null, null, now, now), null, null);
        checkpointService.recordStepSnapshot("proj_lock", runningExecId, null, "wf_recover_lock", 1L, slowGraph,
                new RuntimeStepExecutionObserver.StepSnapshot(
                        1, "AFTER_NODE", "step1", "VARIABLE_ASSIGN", "slow_tool",
                        "COMPLETED", Map.of("var", Map.of("x", "1")), null, false));

        ExecutionException alreadyRunning = assertThrows(ExecutionException.class, () ->
                checkpointService.recover("proj_lock", 101L, runningExecId, null));
        assertEquals(409, alreadyRunning.status());
        assertEquals("WORKFLOW_EXECUTION_ALREADY_RUNNING", alreadyRunning.code());

        // 2. Two concurrent recover() calls on a breakpoint-paused execution: exactly one runs slow_tool, the second gets 409!
        AtomicInteger toolInvocations = new AtomicInteger(0);
        CountDownLatch enteredTool = new CountDownLatch(1);
        CountDownLatch releaseTool = new CountDownLatch(1);
        when(capabilityClient.invokeTool(eq("orders.slowCheck"), any())).thenAnswer(inv -> {
            toolInvocations.incrementAndGet();
            enteredTool.countDown();
            releaseTool.await(5, TimeUnit.SECONDS);
            return new CapabilityInvocationResponse(
                    CapabilityInvocationRequest.CONTRACT_VERSION, "inv-slow",
                    "orders.slowCheck", "slowCheck", "Slow Check",
                    CapabilityInvocationStatus.SUCCEEDED, true,
                    "ok-once", "OK", "ok", CapabilityInvocationFailureCategory.NONE,
                    false, 10L, 1, null, Map.of());
        });

        ExecutionView paused = executionService.run(new RunRequest(
                101L, "proj_lock", null, "wf_recover_lock", 1L, "go", Map.of(), null, "dev1",
                null, null, null, null, null, null, List.of("slow_tool"), null));
        assertEquals("WAITING_INPUT", paused.status());

        ExecutorService racePool = Executors.newFixedThreadPool(2);
        try {
            Future<ExecutionView> first = racePool.submit(() ->
                    checkpointService.recover("proj_lock", 101L, paused.executionId(), null));
            assertTrue(enteredTool.await(3, TimeUnit.SECONDS));

            ExecutionException secondConflict = assertThrows(ExecutionException.class, () ->
                    checkpointService.recover("proj_lock", 101L, paused.executionId(), null));
            assertEquals(409, secondConflict.status());
            assertEquals("WORKFLOW_EXECUTION_ALREADY_RUNNING", secondConflict.code());

            releaseTool.countDown();
            ExecutionView winner = first.get(5, TimeUnit.SECONDS);
            assertEquals("COMPLETED", winner.status());
            assertEquals(1, toolInvocations.get(), "Non-idempotent downstream node must execute only once");
        } finally {
            racePool.shutdownNow();
        }
    }

    @Test
    void recoverAndForkRegisterDurableInteractionSessionWhenHittingDownstreamInteractionNode() {
        String hitlGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "prep",
                  "exitNodeIds": ["done"],
                  "nodes": [
                    {"id": "prep", "type": "VARIABLE_ASSIGN", "config": {"assignments": {"var.orderId": "ORD-100"}}},
                    {
                      "id": "ask_reason",
                      "type": "INTERACTION",
                      "config": {
                        "interactionType": "COLLECT_INPUT",
                        "title": "Provide approval note",
                        "fields": [{"key": "note", "label": "Note", "type": "string", "required": true}]
                      }
                    },
                    {"id": "done", "type": "ANSWER", "config": {"template": "APPROVED={{ var.orderId }}:{{ nodeOutput.ask_reason.note }}"}}
                  ],
                  "edges": [
                    {"from": "prep", "to": "ask_reason"},
                    {"from": "ask_reason", "to": "done"}
                  ]
                }
                """;
        registerWorkflow("wf_hitl_recover", "hitl_recover", 101L, "proj_hitl", 1L, hitlGraph);

        // Pause at breakpoint BEFORE ask_reason, then recover -> hits INTERACTION (WAITING_INPUT)
        ExecutionView pausedAtBp = executionService.run(new RunRequest(
                101L, "proj_hitl", null, "wf_hitl_recover", 1L, "start", Map.of(), null, "dev1",
                null, null, null, null, null, null, List.of("ask_reason"), null));
        assertEquals("WORKFLOW_BREAKPOINT_PAUSED", pausedAtBp.code());

        ExecutionView waitingAfterRecover = checkpointService.recover("proj_hitl", 101L, pausedAtBp.executionId(), null);
        assertEquals("WAITING_INPUT", waitingAfterRecover.status());
        assertNotNull(waitingAfterRecover.interactionId());
        assertTrue(persistedSessions.containsKey(waitingAfterRecover.interactionId()),
                "recover() hitting INTERACTION must persist RuntimeInteractionSessionEntity");

        // Now signal() must find the persisted session and complete the workflow (no 404 RUNTIME_INTERACTION_NOT_FOUND!)
        ExecutionView completed = executionService.signal("proj_hitl", 101L, pausedAtBp.executionId(),
                new SignalRequest(101L, "proj_hitl", "submit", Map.of("note", "ship-it"), null, "idem-sig-1", "dev1"));
        assertEquals("COMPLETED", completed.status());
        assertEquals("APPROVED=ORD-100:ship-it", completed.answer());

        // Also verify forkAndRun from prep checkpoint hitting ask_reason registers its own durable session
        List<CheckpointSummaryView> cps = checkpointService.listCheckpoints("proj_hitl", pausedAtBp.executionId());
        Map<String, Object> forkOut = checkpointService.updateState("proj_hitl", 101L, pausedAtBp.executionId(),
                new UpdateStateRequest(101L, "proj_hitl", cps.get(0).checkpointId(),
                        Map.of("var.orderId", "ORD-200"), null, null, null, "ask_reason",
                        true, false, null, null, "dev1"));
        ExecutionView forkedWaiting = (ExecutionView) forkOut.get("forkedExecution");
        assertEquals("WAITING_INPUT", forkedWaiting.status());
        assertNotNull(forkedWaiting.interactionId());
        assertTrue(persistedSessions.containsKey(forkedWaiting.interactionId()),
                "forkAndRun hitting INTERACTION must persist RuntimeInteractionSessionEntity");

        ExecutionView forkedCompleted = executionService.signal("proj_hitl", 101L, forkedWaiting.executionId(),
                new SignalRequest(101L, "proj_hitl", "submit", Map.of("note", "fork-ok"), null, "idem-sig-2", "dev1"));
        assertEquals("COMPLETED", forkedCompleted.status());
        assertEquals("APPROVED=ORD-200:fork-ok", forkedCompleted.answer());
    }

    @Test
    void rewindBeforeCommittedWriteBlocksUnconfirmedForkAndTagsJavaWriteCapabilityAndHttpPost() {
        // 1. Rewinding to pre-write step1 checkpoint when step2 committed a write must block forkAndRun unless allowSideEffectReplay=true
        String writeAfterPrepGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "prep",
                  "exitNodeIds": ["done"],
                  "nodes": [
                    {"id": "prep", "type": "VARIABLE_ASSIGN", "config": {"assignments": {"var.amount": "100"}}},
                    {"id": "cap_write", "type": "TOOL", "ref": {"kind": "TOOL", "qualifiedName": "ledger.postDebit"}},
                    {"id": "http_post", "type": "HTTP_REQUEST", "config": {"method": "POST", "url": "https://api.example.com/notify"}},
                    {"id": "done", "type": "ANSWER", "config": {"template": "OK"}}
                  ],
                  "edges": [
                    {"from": "prep", "to": "cap_write"},
                    {"from": "cap_write", "to": "http_post"},
                    {"from": "http_post", "to": "done"}
                  ]
                }
                """;
        registerWorkflow("wf_write_guard", "write_guard", 101L, "proj_guard", 1L, writeAfterPrepGraph);

        when(capabilityClient.getToolDefinition("ledger.postDebit")).thenReturn(Map.of("sideEffect", "WRITE"));
        when(capabilityClient.invokeTool(eq("ledger.postDebit"), any())).thenReturn(
                new CapabilityInvocationResponse(
                        CapabilityInvocationRequest.CONTRACT_VERSION, "inv-debit",
                        "ledger.postDebit", "postDebit", "Post Debit",
                        CapabilityInvocationStatus.SUCCEEDED, true,
                        Map.of("txId", "TX-1"), "OK", "ok", CapabilityInvocationFailureCategory.NONE,
                        false, 5L, 1, null, Map.of()));
        when(httpClient.execute(any())).thenReturn(new WorkflowHttpClient.HttpExecutionResult(
                true, "OK", 200, Map.of(), "{\"sent\":true}", Map.of("sent", true),
                null, 12L, 10, 15, "https://api.example.com/notify", false));

        ExecutionView finished = executionService.run(new RunRequest(
                101L, "proj_guard", null, "wf_write_guard", 1L, "run", Map.of(), null, "auditor"));
        assertEquals("COMPLETED", finished.status());

        List<CheckpointSummaryView> cps = checkpointService.listCheckpoints("proj_guard", finished.executionId());
        assertEquals(4, cps.size());
        assertFalse(cps.get(0).sideEffectCommitted(), "prep checkpoint is pre-write");
        assertTrue(cps.get(1).sideEffectCommitted(), "Java Capability with sideEffect=WRITE must mark sideEffectCommitted=true");
        assertTrue(cps.get(2).sideEffectCommitted(), "HTTP_REQUEST POST must mark sideEffectCommitted=true");

        // Rewinding back to cps.get(0) (prep, where sideEffectCommitted=false) with forkAndRun=true & allowSideEffectReplay=false MUST be blocked!
        ExecutionException rewindBlocked = assertThrows(ExecutionException.class, () ->
                checkpointService.updateState("proj_guard", 101L, finished.executionId(),
                        new UpdateStateRequest(101L, "proj_guard", cps.get(0).checkpointId(),
                                Map.of("var.amount", "200"), null, null, null, null,
                                true, false, null, null, "auditor")));
        assertEquals(409, rewindBlocked.status());
        assertEquals("WORKFLOW_SIDE_EFFECT_REPLAY_GUARD", rewindBlocked.code());

        // 2. HTTP POST failure marks sideEffectCommitted=true, and two-step STATE_PATCH(forkAndRun=false) + recover() still blocks!
        String failingHttpPostGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "http_post_fail",
                  "exitNodeIds": ["done"],
                  "nodes": [
                    {"id": "http_post_fail", "type": "HTTP_REQUEST", "config": {"method": "POST", "url": "https://api.example.com/charge"}},
                    {"id": "done", "type": "ANSWER", "config": {"template": "CHARGED"}}
                  ],
                  "edges": [{"from": "http_post_fail", "to": "done"}]
                }
                """;
        registerWorkflow("wf_http_fail", "http_fail", 101L, "proj_guard", 2L, failingHttpPostGraph);
        when(httpClient.execute(any())).thenReturn(new WorkflowHttpClient.HttpExecutionResult(
                false, "RUNTIME_HTTP_TIMEOUT", 0, Map.of(), "Read timed out", null,
                null, 5000L, 20, 0, "https://api.example.com/charge", false));

        ExecutionView failedPost = executionService.run(new RunRequest(
                101L, "proj_guard", null, "wf_http_fail", 2L, "charge", Map.of(), null, "auditor"));
        assertEquals("FAILED", failedPost.status());
        List<CheckpointSummaryView> failCps = checkpointService.listCheckpoints("proj_guard", failedPost.executionId());
        assertTrue(failCps.get(0).sideEffectCommitted(), "Timed-out HTTP POST must mark sideEffectCommitted=true");

        // Attempt bypass via STATE_PATCH(forkAndRun=false) followed by recover(allowSideEffectReplay=false)
        checkpointService.updateState("proj_guard", 101L, failedPost.executionId(),
                new UpdateStateRequest(101L, "proj_guard", null,
                        Map.of("var.note", "patched"), null, null, null, null,
                        false, false, null, null, "auditor"));
        ExecutionException patchThenRecoverBlocked = assertThrows(ExecutionException.class, () ->
                checkpointService.recover("proj_guard", 101L, failedPost.executionId(),
                        new RecoverRequest(101L, "proj_guard", null, false, null, null, "auditor")));
        assertEquals(409, patchThenRecoverBlocked.status());
        assertEquals("WORKFLOW_RECOVERY_UNSAFE_SIDE_EFFECT", patchThenRecoverBlocked.code());
    }
}
