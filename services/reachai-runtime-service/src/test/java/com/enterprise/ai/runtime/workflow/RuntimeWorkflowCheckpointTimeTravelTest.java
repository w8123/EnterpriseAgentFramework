package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWriteClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeInteractionResumeService;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeWorkflowCheckpointTimeTravelTest {

    @org.junit.jupiter.api.extension.RegisterExtension
    final WorkflowPersistenceFixture persistence = new WorkflowPersistenceFixture();


    private static final String GRAPH_JSON = """
            {
              "schemaVersion": 2,
              "entryNodeId": "step1",
              "exitNodeIds": ["done"],
              "nodes": [
                {
                  "id": "step1",
                  "type": "VARIABLE_ASSIGN",
                  "config": {
                    "assignments": {
                      "var.tier": "silver",
                      "var.discount": "10"
                    }
                  }
                },
                {
                  "id": "step2",
                  "type": "TEMPLATE",
                  "config": {
                    "template": "tier={{ var.tier }},discount={{ var.discount }}",
                    "outputAlias": "quote"
                  }
                },
                {
                  "id": "done",
                  "type": "ANSWER",
                  "config": {
                    "template": "FINAL[{{ var.quote }}]"
                  }
                }
              ],
              "edges": [
                {"from": "step1", "to": "step2", "condition": "always"},
                {"from": "step2", "to": "done", "condition": "always"}
              ]
            }
            """;

    private final ObjectMapper mapper = new ObjectMapper();
    private RuntimeWorkflowDefinitionMapper workflowMapper;
    private RuntimeWorkflowVersionMapper versionMapper;
    private RuntimePublishedWorkflowSnapshotQuery snapshotQuery;
    private RuntimeProjectWorkflowExecutionStore executionStore;
    @RegisterExtension
    final RuntimeWorkflowCheckpointFixture checkpoints = new RuntimeWorkflowCheckpointFixture();
    private RuntimeGraphSpecExecutor executor;
    private RuntimeWorkflowCheckpointService checkpointService;
    private RuntimeProjectWorkflowExecutionService executionService;

    @BeforeEach
    void setUp() {
        workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        snapshotQuery = mock(RuntimePublishedWorkflowSnapshotQuery.class);

        RuntimeWorkflowDefinitionEntity wf = new RuntimeWorkflowDefinitionEntity();
        wf.setId("wf_quote");
        wf.setKeySlug("quote_flow");
        wf.setName("Quote Flow");
        wf.setProjectId(101L);
        wf.setProjectCode("proj_demo");
        wf.setExecutionEngine("GRAPH_SPEC");
        when(workflowMapper.selectById("wf_quote")).thenReturn(wf);

        RuntimeWorkflowVersionEntity ver = new RuntimeWorkflowVersionEntity();
        ver.setId(7L);
        ver.setWorkflowId("wf_quote");
        ver.setVersion("1.0.0");
        ver.setStatus("ACTIVE");
        when(versionMapper.listActive("wf_quote")).thenReturn(List.of(ver));
        when(versionMapper.selectById(7L)).thenReturn(ver);

        when(snapshotQuery.resolve("wf_quote", 7L)).thenReturn(
                new RuntimePublishedWorkflowSnapshot("wf_quote", 7L, GRAPH_JSON, "GENERAL", 101L, "proj_demo", null, null, null));

        executionStore = persistence.executionStore(mapper);
        executor = new RuntimeGraphSpecExecutor(
                mapper,
                mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);
        checkpointService = new RuntimeWorkflowCheckpointService(
                checkpoints.store(), executionStore, snapshotQuery, workflowMapper, executor, mapper,
                mock(RuntimeWorkflowInteractionSessionService.class));
        executionService = new RuntimeProjectWorkflowExecutionService(
                workflowMapper, versionMapper, snapshotQuery, executor,
                mock(RuntimeWorkflowInteractionSessionService.class),
                mock(RuntimeInteractionResumeService.class),
                mapper, executionStore,
                new RuntimeWorkflowWebhookDispatcher(mapper),
                new RuntimeWorkflowOtelTraceExporter(mapper, "", ""));
        executionService.setCheckpointService(checkpointService);
    }

    @Test
    void recordsSuperstepHistoryAndSupportsTimeTravelForkWithPatchedVariables() {
        var runReq = new RuntimeProjectWorkflowExecutionService.RunRequest(
                101L, "proj_demo", null, "wf_quote", 7L, "quote me", Map.of(), null, "dev1");
        var completed = executionService.run(runReq);
        assertEquals("COMPLETED", completed.status());
        assertEquals("FINAL[tier=silver,discount=10]", completed.answer());

        List<RuntimeWorkflowCheckpointService.CheckpointSummaryView> history =
                checkpointService.listCheckpoints("proj_demo", completed.executionId());
        assertEquals(3, history.size());
        assertEquals("step1", history.get(0).nodeId());
        assertEquals("step2", history.get(0).nextNodeId());
        assertEquals("silver", history.get(0).variables().get("tier"));
        assertEquals("step2", history.get(1).nodeId());
        assertEquals("done", history.get(2).nodeId());

        // Time-travel back to step 1 checkpoint, patch var.tier='platinum' and var.discount='35', and fork!
        String step1CpId = history.get(0).checkpointId();
        Map<String, Object> forkOutcome = checkpointService.updateState(
                "proj_demo", 101L, completed.executionId(),
                new RuntimeWorkflowCheckpointService.UpdateStateRequest(
                        101L, "proj_demo", step1CpId,
                        Map.of("tier", "platinum", "discount", "35"),
                        null, null, null, null,
                        true, false, null, null, "dev1"));

        var forked = (RuntimeProjectWorkflowExecutionService.ExecutionView) forkOutcome.get("forkedExecution");
        assertNotNull(forked);
        assertNotEquals(completed.executionId(), forked.executionId());
        assertEquals("COMPLETED", forked.status());
        assertEquals("FINAL[tier=platinum,discount=35]", forked.answer());

        // Original execution remains intact
        assertEquals("FINAL[tier=silver,discount=10]",
                executionService.get("proj_demo", completed.executionId()).answer());
    }

    @Test
    void interruptBeforeBreakpointPausesAllowsStateEditAndRecoversCleanly() {
        var runReq = new RuntimeProjectWorkflowExecutionService.RunRequest(
                101L, "proj_demo", null, "wf_quote", 7L, "quote me", Map.of(), null, "dev1",
                null, null, null, null, null, null, List.of("step2"), null);

        var paused = executionService.run(runReq);
        assertEquals("WAITING_INPUT", paused.status());
        assertTrue(paused.waiting());
        assertEquals("WORKFLOW_BREAKPOINT_PAUSED", paused.code());
        assertEquals("step2", paused.nodeId());

        // Inspect state at breakpoint, modify var.tier='gold', then recover past breakpoint
        checkpointService.updateState("proj_demo", 101L, paused.executionId(),
                new RuntimeWorkflowCheckpointService.UpdateStateRequest(
                        101L, "proj_demo", null,
                        Map.of("var.tier", "gold", "var.discount", "20"),
                        null, null, null, null,
                        false, false, null, null, "dev1"));

        var recovered = checkpointService.recover("proj_demo", 101L, paused.executionId(), null);
        assertEquals("COMPLETED", recovered.status());
        assertEquals("FINAL[tier=gold,discount=20]", recovered.answer());
    }

    @Test
    void sideEffectReplayGuardBlocksUnconfirmedForkAfterWriteNode() {
        String writeGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "write_kb",
                  "exitNodeIds": ["done"],
                  "nodes": [
                    {"id": "write_kb", "type": "KNOWLEDGE_WRITE", "config": {
                      "knowledgeBaseCode": "kb_audit",
                      "titleExpression": "Audit Log",
                      "contentExpression": "entry-1"
                    }},
                    {"id": "done", "type": "ANSWER", "config": {"template": "logged"}}
                  ],
                  "edges": [{"from": "write_kb", "to": "done"}]
                }
                """;
        when(snapshotQuery.resolve("wf_quote", 7L)).thenReturn(
                new RuntimePublishedWorkflowSnapshot("wf_quote", 7L, writeGraph, "GENERAL", 101L, "proj_demo", null, null, null));
        RuntimeKnowledgeWriteClient kbWrite = mock(RuntimeKnowledgeWriteClient.class);
        when(kbWrite.writeText(any())).thenReturn(new RuntimeKnowledgeWriteClient.WriteResult(200, "ok", Map.of("fileId", 1L)));
        executor.setKnowledgeWriteClient(kbWrite);

        var finished = executionService.run(new RuntimeProjectWorkflowExecutionService.RunRequest(
                101L, "proj_demo", null, "wf_quote", 7L, "go", Map.of(), null, "dev1"));
        assertEquals("COMPLETED", finished.status());

        var history = checkpointService.listCheckpoints("proj_demo", finished.executionId());
        assertTrue(history.get(0).sideEffectCommitted());

        var blocked = assertThrows(RuntimeProjectWorkflowExecutionService.ExecutionException.class, () ->
                checkpointService.updateState("proj_demo", 101L, finished.executionId(),
                        new RuntimeWorkflowCheckpointService.UpdateStateRequest(
                                101L, "proj_demo", history.get(0).checkpointId(),
                                Map.of("note", "override"), null, null, null, "done",
                                true, false, null, null, "dev1")));
        assertEquals(409, blocked.status());
        assertEquals("WORKFLOW_SIDE_EFFECT_REPLAY_GUARD", blocked.code());
    }
}
