package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.CapabilityInvocationResponse;
import com.enterprise.ai.common.capability.CapabilityInvocationStatus;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWriteClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeHttpApiToolExecutionPort;
import com.enterprise.ai.runtime.execution.RuntimeInteractionResumeService;
import com.enterprise.ai.runtime.execution.RuntimeStepExecutionObserver;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.execution.checkpoint.WorkflowCheckpointException;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionException;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionView;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.RunRequest;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowCheckpointService.CheckpointDetailView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowCheckpointService.CheckpointSummaryView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowCheckpointService.RecoverRequest;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowCheckpointService.UpdateStateRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Extreme boundary, snapshot deep-copy isolation, external side-effect replay guard,
 * and multi-threaded concurrency regression tests for step-level checkpoints and Time-Travel.
 */
class RuntimeCheckpointTimeTravelExtremeRegressionTest {

    @org.junit.jupiter.api.extension.RegisterExtension
    final WorkflowPersistenceFixture persistence = new WorkflowPersistenceFixture();


    private static final String NESTED_STATE_GRAPH_JSON = """
            {
              "schemaVersion": 2,
              "entryNodeId": "seed_nested",
              "exitNodeIds": ["done"],
              "conversationVariables": [
                {"name": "prefs", "type": "object", "defaultValue": {"channels": ["email"], "quota": {"daily": 10}}}
              ],
              "nodes": [
                {
                  "id": "seed_nested",
                  "type": "CODE",
                  "config": {
                    "language": "javascript",
                    "code": "function main(inputs) { return { cart: { customer: { tier: 'silver', tags: ['cn', 'new'] }, items: [{ sku: 'A1', qty: 1 }] } }; }",
                    "outputAlias": "seedOut"
                  }
                },
                {
                  "id": "bind_vars",
                  "type": "VARIABLE_ASSIGN",
                  "config": {
                    "assignments": {
                      "var.cart": "{{ nodeOutput.seed_nested.cart }}",
                      "var.auditTrail": ["step-bound"]
                    }
                  }
                },
                {
                  "id": "append_audit",
                  "type": "VARIABLE_ASSIGN",
                  "config": {
                    "operations": [
                      {"target": "var.auditTrail", "operator": "append", "value": "finalized"},
                      {"target": "var.cart.customer.region", "operator": "set", "value": "APAC"}
                    ]
                  }
                },
                {
                  "id": "done",
                  "type": "ANSWER",
                  "config": {
                    "template": "TIER={{ var.cart.customer.tier }}|REGION={{ var.cart.customer.region }}|TAGS={{ var.cart.customer.tags | join(',') }}|TRAIL={{ var.auditTrail | join('>') }}|CONV={{ conversation.prefs.channels | join(',') }}"
                  }
                }
              ],
              "edges": [
                {"from": "seed_nested", "to": "bind_vars", "condition": "always"},
                {"from": "bind_vars", "to": "append_audit", "condition": "always"},
                {"from": "append_audit", "to": "done", "condition": "always"}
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
    private RuntimeCapabilityCatalogClient capabilityClient;
    private AtomicReferencePort httpApiPortHolder;
    private RuntimeGraphSpecExecutor executor;
    private RuntimeWorkflowCheckpointService checkpointService;
    private RuntimeProjectWorkflowExecutionService executionService;

    private static final class AtomicReferencePort implements RuntimeHttpApiToolExecutionPort {
        volatile RuntimeHttpApiToolExecutionPort delegate;

        @Override
        public Invocation invoke(com.enterprise.ai.agent.graph.GraphSpec.Node node,
                                 Map<String, Object> input,
                                 com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity identity) {
            if (delegate == null) {
                return new Invocation(false, "HTTP_API_STUB_UNSET", "stub unset", 500, null);
            }
            return delegate.invoke(node, input, identity);
        }
    }

    @BeforeEach
    void setUp() {
        workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        versionMapper = mock(RuntimeWorkflowVersionMapper.class);
        snapshotQuery = mock(RuntimePublishedWorkflowSnapshotQuery.class);

        registerWorkflow("wf_nested", "nested_flow", 101L, "proj_alpha", 7L, NESTED_STATE_GRAPH_JSON);

        executionStore = persistence.executionStore(mapper);
        capabilityClient = mock(RuntimeCapabilityCatalogClient.class);
        httpApiPortHolder = new AtomicReferencePort();
        executor = new RuntimeGraphSpecExecutor(
                mapper,
                mock(RuntimeModelServiceClient.class),
                capabilityClient,
                mock(RuntimeControlCatalogClient.class),
                mock(RuntimeKnowledgeRetrievalClient.class),
                mock(WorkflowHttpClient.class),
                httpApiPortHolder);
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

    private void registerWorkflow(String workflowId,
                                  String keySlug,
                                  Long projectId,
                                  String projectCode,
                                  Long versionId,
                                  String graphJson) {
        RuntimeWorkflowDefinitionEntity wf = new RuntimeWorkflowDefinitionEntity();
        wf.setId(workflowId);
        wf.setKeySlug(keySlug);
        wf.setName(keySlug);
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
                new RuntimePublishedWorkflowSnapshot(workflowId, versionId, graphJson, "GENERAL", projectId, projectCode, null, null, null));
    }

    @Test
    @SuppressWarnings("unchecked")
    void forkAndStatePatchDeepCopyIsolateNestedMapsListsAndOutputsWithoutPollutingHistoricalSnapshots() {
        ExecutionView original = executionService.run(new RunRequest(
                101L, "proj_alpha", null, "wf_nested", 7L, "start", Map.of(), null, "tester"));
        assertEquals("COMPLETED", original.status());
        assertEquals("TIER=silver|REGION=APAC|TAGS=cn,new|TRAIL=step-bound>finalized|CONV=email", original.answer());

        List<CheckpointSummaryView> origHistory = checkpointService.listCheckpoints("proj_alpha", original.executionId());
        assertEquals(4, origHistory.size());
        String bindVarsCpId = origHistory.get(1).checkpointId();
        assertEquals("bind_vars", origHistory.get(1).nodeId());

        // 1. Returned decoded views enforce immutability on nested Map/List and fresh re-decoding on top-level map
        CheckpointDetailView beforeDetail = checkpointService.getCheckpoint("proj_alpha", original.executionId(), bindVarsCpId);
        Map<String, Object> beforeCart = (Map<String, Object>) beforeDetail.variables().get("cart");
        Map<String, Object> beforeCustomer = (Map<String, Object>) beforeCart.get("customer");
        List<Object> beforeTags = (List<Object>) beforeCustomer.get("tags");
        assertThrows(UnsupportedOperationException.class, () -> beforeCustomer.put("tier", "hacked"));
        assertThrows(UnsupportedOperationException.class, () -> beforeTags.add("injected"));
        beforeDetail.variables().put("topLevelTamper", "polluted");

        CheckpointDetailView rereadBefore = checkpointService.getCheckpoint("proj_alpha", original.executionId(), bindVarsCpId);
        assertFalse(rereadBefore.variables().containsKey("topLevelTamper"));

        // 2. Construct deeply nested MUTABLE Maps & Lists for state patch + forkAndRun
        List<String> mutableTags = new ArrayList<>(List.of("vip", "diamond"));
        Map<String, Object> mutableCustomer = new LinkedHashMap<>();
        mutableCustomer.put("tier", "platinum");
        mutableCustomer.put("tags", mutableTags);
        List<Map<String, Object>> mutableItems = new ArrayList<>();
        mutableItems.add(new LinkedHashMap<>(Map.of("sku", "PRO-99", "qty", 5)));
        Map<String, Object> mutableCart = new LinkedHashMap<>();
        mutableCart.put("customer", mutableCustomer);
        mutableCart.put("items", mutableItems);

        List<String> mutableAuditTrail = new ArrayList<>(List.of("fork-seed"));
        Map<String, Object> patchValues = new LinkedHashMap<>();
        patchValues.put("var.cart", mutableCart);
        patchValues.put("var.auditTrail", mutableAuditTrail);

        List<String> mutableChannels = new ArrayList<>(List.of("sms", "im"));
        Map<String, Object> mutableConvPrefs = new LinkedHashMap<>();
        mutableConvPrefs.put("channels", mutableChannels);

        Map<String, Object> mutableNodeOut = new LinkedHashMap<>();
        mutableNodeOut.put("patchedSeed", new ArrayList<>(List.of("x", "y")));

        Map<String, Object> forkOutcomeA = checkpointService.updateState(
                "proj_alpha", 101L, original.executionId(),
                new UpdateStateRequest(
                        101L, "proj_alpha", bindVarsCpId,
                        patchValues,
                        Map.of("prefs", mutableConvPrefs),
                        Map.of("seed_nested", mutableNodeOut),
                        null, null,
                        true, false, null, null, "tester"));

        CheckpointDetailView patchedCp = (CheckpointDetailView) forkOutcomeA.get("checkpoint");
        ExecutionView forkedA = (ExecutionView) forkOutcomeA.get("forkedExecution");
        assertNotNull(forkedA);
        assertNotEquals(original.executionId(), forkedA.executionId());
        assertEquals("COMPLETED", forkedA.status());
        assertEquals("TIER=platinum|REGION=APAC|TAGS=vip,diamond|TRAIL=fork-seed>finalized|CONV=sms,im", forkedA.answer());

        // 3. Post-call caller mutation of the input mutable collections MUST NOT pollute persisted STATE_PATCH or forked snapshots
        mutableTags.add("POST_CALL_POISON");
        mutableCustomer.put("tier", "POISONED");
        mutableAuditTrail.add("POISON_TRAIL");
        mutableChannels.add("POISON_CHANNEL");

        // 4. Fork a second divergent branch (forkedB) from the exact same historical checkpoint bindVarsCpId
        Map<String, Object> forkOutcomeB = checkpointService.updateState(
                "proj_alpha", 101L, original.executionId(),
                new UpdateStateRequest(
                        101L, "proj_alpha", bindVarsCpId,
                        Map.of("var.cart.customer.tier", "gold"),
                        null, null, null, null,
                        true, false, null, null, "tester"));
        ExecutionView forkedB = (ExecutionView) forkOutcomeB.get("forkedExecution");
        assertEquals("COMPLETED", forkedB.status());
        // Notice bindVarsCpId still had original tags=['cn','new'], trail=['step-bound'], conv=['email']!
        assertEquals("TIER=gold|REGION=APAC|TAGS=cn,new|TRAIL=step-bound>finalized|CONV=email", forkedB.answer());

        // 5. Re-verify original checkpoint bindVarsCpId, original terminal checkpoint, and STATE_PATCH checkpoint are completely unpolluted
        CheckpointDetailView afterOrigCp = checkpointService.getCheckpoint("proj_alpha", original.executionId(), bindVarsCpId);
        Map<String, Object> origCartAfter = (Map<String, Object>) afterOrigCp.variables().get("cart");
        Map<String, Object> origCustomerAfter = (Map<String, Object>) origCartAfter.get("customer");
        assertEquals("silver", origCustomerAfter.get("tier"));
        assertFalse(origCustomerAfter.containsKey("region"), "Downstream append_audit region write must never leak back into bind_vars snapshot");
        assertEquals(List.of("cn", "new"), origCustomerAfter.get("tags"));
        assertEquals(List.of("step-bound"), afterOrigCp.variables().get("auditTrail"));
        Map<String, Object> origPrefsAfter = (Map<String, Object>) afterOrigCp.conversationVariables().get("prefs");
        assertEquals(List.of("email"), origPrefsAfter.get("channels"));
        assertNotNull(((Map<?, ?>) afterOrigCp.nodeOutputs().get("seed_nested")).get("cart"));

        CheckpointDetailView persistedPatch = checkpointService.getCheckpoint("proj_alpha", original.executionId(), patchedCp.checkpointId());
        Map<String, Object> patchCartAfter = (Map<String, Object>) persistedPatch.variables().get("cart");
        Map<String, Object> patchCustAfter = (Map<String, Object>) patchCartAfter.get("customer");
        assertEquals("platinum", patchCustAfter.get("tier"));
        assertEquals(List.of("vip", "diamond"), patchCustAfter.get("tags"));
        assertFalse(patchCustAfter.containsKey("region"), "Forked execution downstream mutation must not leak back into STATE_PATCH snapshot");
        assertEquals(List.of("fork-seed"), persistedPatch.variables().get("auditTrail"));

        assertEquals("TIER=silver|REGION=APAC|TAGS=cn,new|TRAIL=step-bound>finalized|CONV=email",
                executionService.get("proj_alpha", original.executionId()).answer());
    }

    @Test
    void nestedManagedSubmissionOnAParentStepBlocksForkWithoutExplicitReplay() {
        String graph = """
                {"entryNodeId":"loop","exitNodeIds":["done"],"nodes":[
                 {"id":"loop","type":"LOOP","config":{"bodyNodeIds":["submit"]}},
                 {"id":"submit","type":"CODE","config":{"executionMode":"MANAGED"}},
                 {"id":"done","type":"ANSWER","config":{"template":"done"}}],
                 "edges":[{"from":"loop","to":"done"}]}
                """;
        registerWorkflow("wf_managed", "managed", 101L, "proj_alpha", 51L, graph);
        String id = "wfe_managed_parent";
        String now = Instant.now().toString();
        executionStore.save(101L, "proj_alpha", new ExecutionView(
                id, "trace_managed", "proj_alpha", "wf_managed", "managed",
                51L, "COMPLETED", true, true, "WORKFLOW_EXECUTION_COMPLETED",
                null, null, null, null, null, null, null, now, now), null, null);
        // The engine propagates the nested MANAGED submission to the parent StepSnapshot.
        checkpointService.recordStepSnapshot("proj_alpha", id, null, "wf_managed", 51L, graph,
                new RuntimeStepExecutionObserver.StepSnapshot(1, "AFTER_NODE", "loop", "LOOP", "done",
                        "COMPLETED", Map.of("__sideEffectCommitted", true), Map.of(), true));
        var cp = checkpointService.listCheckpoints("proj_alpha", id).get(0);
        assertTrue(cp.sideEffectCommitted());
        for (Boolean allow : new Boolean[] {null, false}) {
            var blocked = assertThrows(ExecutionException.class, () -> checkpointService.updateState(
                    "proj_alpha", 101L, id, new UpdateStateRequest(101L, "proj_alpha", cp.checkpointId(),
                            Map.of("var.audit", "checked"), null, null, null, "done", true, allow, null, null, "auditor")));
            assertEquals(409, blocked.status());
            assertEquals("WORKFLOW_SIDE_EFFECT_REPLAY_GUARD", blocked.code());
        }
        assertEquals(1, checkpointService.listCheckpoints("proj_alpha", id).size());
    }

    @Test
    void externalWriteSideEffectGuardsEnforceDownstreamPropagationPatchPreservationCrashRecoveryAndTamperRejection() {
        // Part A: KNOWLEDGE_WRITE propagates sideEffectCommitted to all downstream pure nodes and survives STATE_PATCH
        String kbWriteGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "prep",
                  "exitNodeIds": ["done"],
                  "nodes": [
                    {"id": "prep", "type": "VARIABLE_ASSIGN", "config": {"assignments": {"var.tag": "v1"}}},
                    {"id": "write_kb", "type": "KNOWLEDGE_WRITE", "config": {
                      "knowledgeBaseCode": "kb_finance",
                      "titleExpression": "Ledger Entry",
                      "contentExpression": "tag={{ var.tag }}"
                    }},
                    {"id": "post_calc", "type": "TEMPLATE", "config": {"template": "calc:{{ var.tag }}", "outputAlias": "calcOut"}},
                    {"id": "done", "type": "ANSWER", "config": {"template": "OK={{ var.calcOut }}"}}
                  ],
                  "edges": [
                    {"from": "prep", "to": "write_kb"},
                    {"from": "write_kb", "to": "post_calc"},
                    {"from": "post_calc", "to": "done"}
                  ]
                }
                """;
        registerWorkflow("wf_kb_side_effect", "kb_side_effect", 101L, "proj_alpha", 11L, kbWriteGraph);
        AtomicInteger kbWriteCount = new AtomicInteger(0);
        RuntimeKnowledgeWriteClient kbWriteClient = mock(RuntimeKnowledgeWriteClient.class);
        when(kbWriteClient.writeText(any())).thenAnswer(inv -> {
            kbWriteCount.incrementAndGet();
            return new RuntimeKnowledgeWriteClient.WriteResult(200, "ok", Map.of("fileId", 88L, "chunkCount", 1));
        });
        executor.setKnowledgeWriteClient(kbWriteClient);

        ExecutionView finished = executionService.run(new RunRequest(
                101L, "proj_alpha", null, "wf_kb_side_effect", 11L, "write", Map.of(), null, "auditor"));
        assertEquals("COMPLETED", finished.status());
        assertEquals(1, kbWriteCount.get());

        List<CheckpointSummaryView> cps = checkpointService.listCheckpoints("proj_alpha", finished.executionId());
        assertEquals(4, cps.size());
        assertFalse(cps.get(0).sideEffectCommitted(), "Pre-write checkpoint must have sideEffectCommitted=false");
        assertTrue(cps.get(1).sideEffectCommitted(), "KNOWLEDGE_WRITE checkpoint must mark sideEffectCommitted=true");
        assertTrue(cps.get(2).sideEffectCommitted(), "Downstream pure node post_calc must inherit sideEffectCommitted=true");
        assertTrue(cps.get(3).sideEffectCommitted(), "Terminal ANSWER node must inherit sideEffectCommitted=true");

        // Forking from downstream pure node post_calc without allowSideEffectReplay=true is STILL blocked (409)
        String postCalcCpId = cps.get(2).checkpointId();
        ExecutionException downstreamBlocked = assertThrows(ExecutionException.class, () ->
                checkpointService.updateState("proj_alpha", 101L, finished.executionId(),
                        new UpdateStateRequest(101L, "proj_alpha", postCalcCpId,
                                Map.of("var.calcOut", "override"), null, null, null, "done",
                                true, false, null, null, "auditor")));
        assertEquals(409, downstreamBlocked.status());
        assertEquals("WORKFLOW_SIDE_EFFECT_REPLAY_GUARD", downstreamBlocked.code());

        // Two-step patch (forkAndRun=false) preserves sideEffectCommitted=true; subsequent fork without confirmation is still blocked!
        Map<String, Object> patchOnly = checkpointService.updateState("proj_alpha", 101L, finished.executionId(),
                new UpdateStateRequest(101L, "proj_alpha", cps.get(1).checkpointId(),
                        Map.of("var.tag", "v2"), null, null, null, null,
                        false, false, null, null, "auditor"));
        CheckpointDetailView patchedDetail = (CheckpointDetailView) patchOnly.get("checkpoint");
        assertTrue(patchedDetail.sideEffectCommitted());

        ExecutionException patchedForkBlocked = assertThrows(ExecutionException.class, () ->
                checkpointService.updateState("proj_alpha", 101L, finished.executionId(),
                        new UpdateStateRequest(101L, "proj_alpha", patchedDetail.checkpointId(),
                                Map.of(), null, null, null, null,
                                true, false, null, null, "auditor")));
        assertEquals(409, patchedForkBlocked.status());
        assertEquals("WORKFLOW_SIDE_EFFECT_REPLAY_GUARD", patchedForkBlocked.code());

        // Explicit allowSideEffectReplay=true permits fork from post-write checkpoint without re-invoking write_kb
        Map<String, Object> confirmedFork = checkpointService.updateState("proj_alpha", 101L, finished.executionId(),
                new UpdateStateRequest(101L, "proj_alpha", patchedDetail.checkpointId(),
                        Map.of(), null, null, null, null,
                        true, true, null, null, "auditor"));
        ExecutionView confirmedForkView = (ExecutionView) confirmedFork.get("forkedExecution");
        assertEquals("COMPLETED", confirmedForkView.status());
        assertEquals("OK=calc:v2", confirmedForkView.answer());
        assertEquals(1, kbWriteCount.get(), "Resuming after write_kb at post_calc must not re-execute write_kb");

        // Part B: HTTP API WRITE failure marks nonRecoverableWrite -> recover() blocks with 409 WORKFLOW_RECOVERY_UNSAFE_SIDE_EFFECT
        String httpWriteGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "http_write_tool",
                  "exitNodeIds": ["done"],
                  "nodes": [
                    {
                      "id": "http_write_tool",
                      "type": "TOOL",
                      "ref": {"kind": "TOOL", "qualifiedName": "http-api:orders.debit"},
                      "config": {"httpApiAssetId": 501}
                    },
                    {"id": "done", "type": "ANSWER", "config": {"template": "DEBITED={{ lastOutput }}"}}
                  ],
                  "edges": [{"from": "http_write_tool", "to": "done"}]
                }
                """;
        registerWorkflow("wf_http_write", "http_write", 101L, "proj_alpha", 12L, httpWriteGraph);
        AtomicBoolean shouldFailWrite = new AtomicBoolean(true);
        httpApiPortHolder.delegate = (node, input, id) -> shouldFailWrite.get()
                ? new RuntimeHttpApiToolExecutionPort.Invocation(
                        false, "RUNTIME_HTTP_TIMEOUT", "upstream write timeout", null, null, "WRITE", "UNCONFIRMED")
                : new RuntimeHttpApiToolExecutionPort.Invocation(
                        true, "OK", "TX-9001", 200, null, "WRITE", "CONFIRMED");

        ExecutionView failedWriteExec = executionService.run(new RunRequest(
                101L, "proj_alpha", null, "wf_http_write", 12L, "debit", Map.of(), null, "auditor"));
        assertEquals("FAILED", failedWriteExec.status());

        List<CheckpointSummaryView> failedWriteCps = checkpointService.listCheckpoints("proj_alpha", failedWriteExec.executionId());
        assertEquals(1, failedWriteCps.size());
        assertEquals("FAILED", failedWriteCps.get(0).status());
        assertTrue(failedWriteCps.get(0).sideEffectCommitted(), "Uncertain HTTP API WRITE failure must set sideEffectCommitted=true");

        ExecutionException unsafeRecover = assertThrows(ExecutionException.class, () ->
                checkpointService.recover("proj_alpha", 101L, failedWriteExec.executionId(),
                        new RecoverRequest(101L, "proj_alpha", null, false, null, null, "auditor")));
        assertEquals(409, unsafeRecover.status());
        assertEquals("WORKFLOW_RECOVERY_UNSAFE_SIDE_EFFECT", unsafeRecover.code());

        // Once operator verifies upstream state and sets allowSideEffectReplay=true, recover succeeds
        shouldFailWrite.set(false);
        ExecutionView recoveredWrite = checkpointService.recover("proj_alpha", 101L, failedWriteExec.executionId(),
                new RecoverRequest(101L, "proj_alpha", null, true, null, null, "auditor"));
        assertEquals("COMPLETED", recoveredWrite.status());
        assertEquals("DEBITED=TX-9001", recoveredWrite.answer());

        // Part C: Tampering with stored checkpoint JSON triggers fail-closed digest integrity rejection
        List<RuntimeWorkflowCheckpointEntity> rawEntities =
                checkpoints.store().listByExecution("proj_alpha", recoveredWrite.executionId());
        assertFalse(rawEntities.isEmpty());
        RuntimeWorkflowCheckpointEntity targetRaw = rawEntities.get(0);
        String originalStateJson = targetRaw.getStateJson();
        // Keep exact byte length so size check passes and SHA-256 digest check is specifically exercised
        String tamperedJson = originalStateJson.replaceFirst("\"proj_alpha\"", "\"proj_tampr\"");
        assertEquals(originalStateJson.length(), tamperedJson.length());
        targetRaw.setStateJson(tamperedJson);
        assertEquals(1, checkpoints.mapper().updateById(targetRaw));
        WorkflowCheckpointException digestRejected = assertThrows(WorkflowCheckpointException.class, () ->
                checkpointService.getCheckpoint("proj_alpha", recoveredWrite.executionId(), targetRaw.getCheckpointId()));
        assertEquals("RUNTIME_CHECKPOINT_DIGEST_MISMATCH", digestRejected.code());
    }

    @Test
    void concurrentCheckpointReadWriteMaintainsMonotonicStepSequenceAndRejectsMissingOrCrossProjectRecover() throws Exception {
        registerWorkflow("wf_beta", "beta_flow", 202L, "proj_beta", 21L, NESTED_STATE_GRAPH_JSON);

        // 1. Seed a valid execution in proj_alpha and another paused execution in proj_beta
        String alphaExecId = "wfe_concurrent_alpha_001";
        String now = Instant.now().toString();
        executionStore.save(101L, "proj_alpha", new ExecutionView(
                alphaExecId, "trace_alpha_1", "proj_alpha", "wf_nested", "nested_flow",
                7L, "RUNNING", true, false, "WORKFLOW_EXECUTION_RUNNING",
                null, null, null, null, null, null, null, now, now), null, null);

        // 2. Concurrent out-of-order writers (16 threads writing steps 1..80 in shuffled order) + 8 concurrent readers
        int totalSteps = 80;
        List<Integer> shuffledSteps = new ArrayList<>(totalSteps);
        for (int s = 1; s <= totalSteps; s++) {
            shuffledSteps.add(s);
        }
        Collections.shuffle(shuffledSteps);

        ExecutorService pool = Executors.newFixedThreadPool(24);
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicBoolean writersDone = new AtomicBoolean(false);
        List<Throwable> errors = new CopyOnWriteArrayList<>();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < totalSteps; i++) {
            final int stepNo = shuffledSteps.get(i);
            futures.add(pool.submit(() -> {
                try {
                    startGate.await(5, TimeUnit.SECONDS);
                    Map<String, Object> state = new LinkedHashMap<>();
                    state.put("var", Map.of("counter", stepNo, "writerThread", Thread.currentThread().getName()));
                    checkpointService.recordStepSnapshot(
                            "proj_alpha",
                            alphaExecId,
                            null,
                            "wf_nested",
                            7L,
                            NESTED_STATE_GRAPH_JSON,
                            new RuntimeStepExecutionObserver.StepSnapshot(
                                    stepNo,
                                    "AFTER_NODE",
                                    "bind_vars",
                                    "VARIABLE_ASSIGN",
                                    "append_audit",
                                    "COMPLETED",
                                    state,
                                    Map.of("step", stepNo),
                                    false));
                } catch (Throwable t) {
                    errors.add(t);
                }
            }));
        }

        for (int r = 0; r < 8; r++) {
            futures.add(pool.submit(() -> {
                try {
                    startGate.await(5, TimeUnit.SECONDS);
                    while (!writersDone.get()) {
                        List<CheckpointSummaryView> snapshot =
                                checkpointService.listCheckpoints("proj_alpha", alphaExecId);
                        int prev = -1;
                        for (CheckpointSummaryView item : snapshot) {
                            assertTrue(item.stepIndex() > prev,
                                    "Observed non-monotonic step sequence under concurrency: prev=" + prev + ", curr=" + item.stepIndex());
                            prev = item.stepIndex();
                        }
                        if (!snapshot.isEmpty()) {
                            CheckpointSummaryView sample = snapshot.get(snapshot.size() - 1);
                            CheckpointDetailView detail = checkpointService.getCheckpoint(
                                    "proj_alpha", alphaExecId, sample.checkpointId());
                            assertEquals(sample.stepIndex(), detail.stepIndex());
                        }
                    }
                } catch (Throwable t) {
                    errors.add(t);
                }
            }));
        }

        startGate.countDown();
        for (int i = 0; i < totalSteps; i++) {
            futures.get(i).get(15, TimeUnit.SECONDS);
        }
        writersDone.set(true);
        for (int i = totalSteps; i < futures.size(); i++) {
            futures.get(i).get(15, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        assertTrue(errors.isEmpty(), () -> "Concurrent checkpoint access threw unexpected errors: " + errors);
        List<CheckpointSummaryView> finalHistory = checkpointService.listCheckpoints("proj_alpha", alphaExecId);
        assertEquals(totalSteps, finalHistory.size());
        for (int idx = 0; idx < totalSteps; idx++) {
            assertEquals(idx + 1, finalHistory.get(idx).stepIndex());
            assertEquals(idx + 1, ((Number) finalHistory.get(idx).variables().get("counter")).intValue());
        }

        // 3. Long executions retain the earliest checkpoints for historical reads and replay checks.
        String longExecId = "wfe_long_history_001";
        executionStore.save(101L, "proj_alpha", new ExecutionView(
                longExecId, "trace_long", "proj_alpha", "wf_nested", "nested_flow",
                7L, "RUNNING", true, false, "WORKFLOW_EXECUTION_RUNNING",
                null, null, null, null, null, null, null, now, now), null, null);
        for (int s = 1; s <= 525; s++) {
            checkpointService.recordStepSnapshot("proj_alpha", longExecId, null, "wf_nested", 7L,
                    NESTED_STATE_GRAPH_JSON,
                    new RuntimeStepExecutionObserver.StepSnapshot(
                            s, "AFTER_NODE", "bind_vars", "VARIABLE_ASSIGN", "append_audit",
                            "COMPLETED", Map.of("var", Map.of("seq", s)), null, false));
        }
        List<CheckpointSummaryView> history = checkpointService.listCheckpoints("proj_alpha", longExecId);
        assertEquals(525, history.size());
        assertEquals(1, history.get(0).stepIndex());
        assertEquals(525, history.get(524).stepIndex());

        // 4. Strict rejection of missing, malformed, empty-checkpoint, cross-execution, and cross-project recover / access
        ExecutionView betaPaused = executionService.run(new RunRequest(
                202L, "proj_beta", null, "wf_beta", 21L, "pause beta", Map.of(), null, "beta_dev",
                null, null, null, null, null, null, List.of("append_audit"), null));
        assertEquals("WAITING_INPUT", betaPaused.status());
        String betaCpId = checkpointService.listCheckpoints("proj_beta", betaPaused.executionId()).get(0).checkpointId();

        // 4a. Non-existent executionId -> 404 WORKFLOW_EXECUTION_NOT_FOUND
        ExecutionException missingExec = assertThrows(ExecutionException.class, () ->
                checkpointService.recover("proj_alpha", 101L, "wfe_does_not_exist_999", null));
        assertEquals(404, missingExec.status());
        assertEquals("WORKFLOW_EXECUTION_NOT_FOUND", missingExec.code());

        // 4b. Cross-project executionId (proj_alpha attempting to recover/read/patch proj_beta's executionId) -> 404 WORKFLOW_EXECUTION_NOT_FOUND
        ExecutionException crossProjRecover = assertThrows(ExecutionException.class, () ->
                checkpointService.recover("proj_alpha", 101L, betaPaused.executionId(), null));
        assertEquals(404, crossProjRecover.status());
        assertEquals("WORKFLOW_EXECUTION_NOT_FOUND", crossProjRecover.code());

        ExecutionException crossProjList = assertThrows(ExecutionException.class, () ->
                checkpointService.listCheckpoints("proj_alpha", betaPaused.executionId()));
        assertEquals(404, crossProjList.status());
        assertEquals("WORKFLOW_EXECUTION_NOT_FOUND", crossProjList.code());

        ExecutionException crossProjDetail = assertThrows(ExecutionException.class, () ->
                checkpointService.getCheckpoint("proj_alpha", betaPaused.executionId(), betaCpId));
        assertEquals(404, crossProjDetail.status());
        assertEquals("WORKFLOW_EXECUTION_NOT_FOUND", crossProjDetail.code());

        ExecutionException crossProjPatch = assertThrows(ExecutionException.class, () ->
                checkpointService.updateState("proj_alpha", 101L, betaPaused.executionId(),
                        new UpdateStateRequest(101L, "proj_alpha", null, Map.of("var.x", 1),
                                null, null, null, null, true, false, null, null, "attacker")));
        assertEquals(404, crossProjPatch.status());
        assertEquals("WORKFLOW_EXECUTION_NOT_FOUND", crossProjPatch.code());

        // 4c. Same-project cross-execution checkpointId injection -> 404 WORKFLOW_CHECKPOINT_NOT_FOUND
        String otherCheckpointId = history.get(0).checkpointId();
        ExecutionException crossExecCp = assertThrows(ExecutionException.class, () ->
                checkpointService.recover("proj_alpha", 101L, alphaExecId,
                        new RecoverRequest(101L, "proj_alpha", otherCheckpointId, false, null, null, "tester")));
        assertEquals(404, crossExecCp.status());
        assertEquals("WORKFLOW_CHECKPOINT_NOT_FOUND", crossExecCp.code());

        // 4d. Execution with zero persisted checkpoints -> 404 WORKFLOW_CHECKPOINT_EMPTY
        String emptyCpExecId = "wfe_no_checkpoints_yet";
        executionStore.save(101L, "proj_alpha", new ExecutionView(
                emptyCpExecId, "trace_empty", "proj_alpha", "wf_nested", "nested_flow",
                7L, "RUNNING", true, false, "WORKFLOW_EXECUTION_RUNNING",
                null, null, null, null, null, null, null, now, now), null, null);
        ExecutionException noCheckpoints = assertThrows(ExecutionException.class, () ->
                checkpointService.recover("proj_alpha", 101L, emptyCpExecId, null));
        assertEquals(404, noCheckpoints.status());
        assertEquals("WORKFLOW_CHECKPOINT_EMPTY", noCheckpoints.code());

        // 4e. Invalid identifiers & forbidden reserved namespace writes -> 400 fail-closed
        assertEquals("PROJECT_CODE_INVALID", assertThrows(ExecutionException.class, () ->
                checkpointService.recover("INVALID_UPPER", 101L, alphaExecId, null)).code());
        assertEquals("EXECUTION_ID_INVALID", assertThrows(ExecutionException.class, () ->
                checkpointService.recover("proj_alpha", 101L, "../traversal", null)).code());
        assertEquals("CHECKPOINT_ID_INVALID", assertThrows(ExecutionException.class, () ->
                checkpointService.getCheckpoint("proj_alpha", alphaExecId, "../bad")).code());

        for (String forbiddenField : List.of("sys.userId", "env.apiKey", "params.orderId", "__workflowExecutionIdentity")) {
            ExecutionException forbidden = assertThrows(ExecutionException.class, () ->
                    checkpointService.updateState("proj_beta", 202L, betaPaused.executionId(),
                            new UpdateStateRequest(202L, "proj_beta", null, Map.of(forbiddenField, "injected"),
                                    null, null, null, null, false, false, null, null, "attacker")));
            assertEquals(400, forbidden.status());
            assertEquals("WORKFLOW_STATE_FIELD_FORBIDDEN", forbidden.code());
        }
        assertEquals("WORKFLOW_CONVERSATION_VAR_INVALID", assertThrows(ExecutionException.class, () ->
                checkpointService.updateState("proj_beta", 202L, betaPaused.executionId(),
                        new UpdateStateRequest(202L, "proj_beta", null, null,
                                Map.of("sys", "hijack"), null, null, null, false, false, null, null, "attacker"))).code());
        assertEquals("WORKFLOW_RESUME_NODE_INVALID", assertThrows(ExecutionException.class, () ->
                checkpointService.updateState("proj_beta", 202L, betaPaused.executionId(),
                        new UpdateStateRequest(202L, "proj_beta", null, Map.of("var.ok", 1),
                                null, null, null, "non_existent_node", false, false, null, null, "tester"))).code());

        // 4f. Legitimate proj_beta owner still recovers betaPaused cleanly to completion
        ExecutionView betaRecovered = checkpointService.recover("proj_beta", 202L, betaPaused.executionId(), null);
        assertEquals("COMPLETED", betaRecovered.status());
        assertTrue(betaRecovered.answer().startsWith("TIER=silver|REGION=APAC"));
    }

    @Test
    void breakpointRecoverAndTimeTravelForkAcrossSequentialCapabilityToolsHandlesDecodedControlMapSafely() {
        String twoToolsGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "tool_first",
                  "exitNodeIds": ["done"],
                  "nodes": [
                    {
                      "id": "tool_first",
                      "type": "TOOL",
                      "ref": {"kind": "TOOL", "qualifiedName": "orders.lookup"},
                      "config": {"outputAlias": "firstOut"}
                    },
                    {
                      "id": "tool_second",
                      "type": "TOOL",
                      "ref": {"kind": "TOOL", "qualifiedName": "orders.shippingQuote"},
                      "config": {
                        "inputMapping": {"tier": "{{ var.firstOut.tier }}"},
                        "outputAlias": "secondOut"
                      }
                    },
                    {
                      "id": "done",
                      "type": "ANSWER",
                      "config": {"template": "QUOTE={{ var.firstOut.tier }}:{{ var.secondOut.fee }}"}
                    }
                  ],
                  "edges": [
                    {"from": "tool_first", "to": "tool_second"},
                    {"from": "tool_second", "to": "done"}
                  ]
                }
                """;
        registerWorkflow("wf_two_tools", "two_tools", 101L, "proj_alpha", 33L, twoToolsGraph);

        // Only the capability catalog can establish that both calls are safe to replay.
        for (String name : List.of("orders.lookup", "orders.shippingQuote")) {
            when(capabilityClient.getToolDefinition(name))
                    .thenReturn(Map.of("qualifiedName", name, "sideEffect", "READ_ONLY"));
        }
        when(capabilityClient.invokeTool(org.mockito.ArgumentMatchers.eq("orders.lookup"), any())).thenReturn(
                new CapabilityInvocationResponse(
                        CapabilityInvocationRequest.CONTRACT_VERSION, "inv-1",
                        "orders.lookup", "lookup", "Lookup",
                        CapabilityInvocationStatus.SUCCEEDED, true,
                        Map.of("tier", "standard"),
                        "OK", "ok", CapabilityInvocationFailureCategory.NONE,
                        false, 1L, 1, null, Map.of()));
        when(capabilityClient.invokeTool(org.mockito.ArgumentMatchers.eq("orders.shippingQuote"), any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Map<String, Object> req = (Map<String, Object>) inv.getArgument(1);
            @SuppressWarnings("unchecked")
            Map<String, Object> in = (Map<String, Object>) req.get("input");
            String tier = String.valueOf(in.get("tier"));
            int fee = "vip".equals(tier) ? 0 : 25;
            return new CapabilityInvocationResponse(
                    CapabilityInvocationRequest.CONTRACT_VERSION, "inv-2",
                    "orders.shippingQuote", "shippingQuote", "Shipping Quote",
                    CapabilityInvocationStatus.SUCCEEDED, true,
                    Map.of("fee", fee),
                    "OK", "ok", CapabilityInvocationFailureCategory.NONE,
                    false, 1L, 1, null, Map.of());
        });

        // 1. Pause at interruptBefore=["tool_second"] AFTER tool_first recorded __runtimeCapabilityInvocationControls,
        //    then recover() — verifies decoded UnmodifiableMap does not throw UnsupportedOperationException on tool_second!
        ExecutionView paused = executionService.run(new RunRequest(
                101L, "proj_alpha", null, "wf_two_tools", 33L, "calc", Map.of(), null, "dev1",
                null, null, null, null, null, null, List.of("tool_second"), null));
        assertEquals("WAITING_INPUT", paused.status());
        assertEquals("tool_second", paused.nodeId());

        ExecutionView recovered = checkpointService.recover("proj_alpha", 101L, paused.executionId(), null);
        assertEquals("COMPLETED", recovered.status());
        assertEquals("QUOTE=standard:25", recovered.answer());

        // 2. Time-travel back to tool_first checkpoint, patch var.firstOut.tier='vip', and forkAndRun into tool_second
        var checkpoints = checkpointService.listCheckpoints("proj_alpha", recovered.executionId());
        assertEquals("tool_first", checkpoints.get(0).nodeId());
        assertTrue(checkpoints.stream().noneMatch(CheckpointSummaryView::sideEffectCommitted));
        String toolFirstCpId = checkpoints.get(0).checkpointId();
        Map<String, Object> forkedMap = checkpointService.updateState(
                "proj_alpha", 101L, recovered.executionId(),
                new UpdateStateRequest(101L, "proj_alpha", toolFirstCpId,
                        Map.of("var.firstOut", Map.of("tier", "vip")),
                        null, null, null, null,
                        true, false, null, null, "dev1"));
        ExecutionView forked = (ExecutionView) forkedMap.get("forkedExecution");
        assertEquals("COMPLETED", forked.status());
        assertEquals("QUOTE=vip:0", forked.answer());
        verify(capabilityClient).invokeTool(org.mockito.ArgumentMatchers.eq("orders.lookup"), any());
        verify(capabilityClient, times(2)).invokeTool(org.mockito.ArgumentMatchers.eq("orders.shippingQuote"), any());
    }
}
