package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryService;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.CapabilityInvocationResponse;
import com.enterprise.ai.common.capability.CapabilityInvocationStatus;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContext;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContextResolver;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionView;
import com.enterprise.ai.runtime.agent.RuntimeAgentIdentityQuery;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelUsage;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeHttpApiToolExecutionPort;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.execution.checkpoint.WorkflowCheckpointCodec;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.runops.RuntimeGuardDecisionWriter;
import com.enterprise.ai.runtime.supervisor.AgentScopeSupervisorRuntimeAdapter;
import com.enterprise.ai.runtime.supervisor.SupervisorAgentHandoffService;
import com.enterprise.ai.runtime.supervisor.SupervisorApprovalInteractionService;
import com.enterprise.ai.runtime.supervisor.SupervisorBusinessMethodRiskGuard;
import com.enterprise.ai.runtime.supervisor.SupervisorExecutionTraceService;
import com.enterprise.ai.runtime.supervisor.SupervisorMiddlewarePipeline;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter;
import com.enterprise.ai.runtime.supervisor.SupervisorToolPolicyService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionReader;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Extreme resilience, determinism, concurrency, and security boundary tests for:
 * <ul>
 *   <li>{@link RuntimeLlmStructuredRepairSupport} nested Schema retry exhaustion & fail-closed classification</li>
 *   <li>Controlled cyclic back-edge iteration ceiling & checkpoint traversal counter persistence</li>
 *   <li>{@link RuntimeStateReducerSupport} null/NaN/ID-upsert/deep-merge & concurrent 8-way DAG fan-out reduction</li>
 *   <li>{@code DYNAMIC_MAP} empty/null/over-limit & partial worker exception / nonRecoverableWrite propagation</li>
 *   <li>{@link SupervisorMiddlewarePipeline} & {@link SupervisorAgentHandoffService} cross-project, unauthorized, cycle & depth blocking</li>
 * </ul>
 */
class RuntimeKernelResilienceExtremeRegressionTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void structuredRepairNestedSchemaExhaustionClampsRetriesNeverMultipliesNodeRetryAndNeverLeaksInvalidJson() throws Exception {
        // 1. Direct unit check on resolveRepairRetries bounds (clamps [0..2])
        assertEquals(0, RuntimeLlmStructuredRepairSupport.resolveRepairRetries(Map.of(), List.of()));
        assertEquals(1, RuntimeLlmStructuredRepairSupport.resolveRepairRetries(Map.of(), List.of(Map.of("name", "a"))));
        assertEquals(0, RuntimeLlmStructuredRepairSupport.resolveRepairRetries(Map.of("schemaRepairRetries", -10), List.of(Map.of("name", "a"))));
        assertEquals(2, RuntimeLlmStructuredRepairSupport.resolveRepairRetries(Map.of("schemaRepairRetries", 999), List.of(Map.of("name", "a"))));
        assertEquals(1, RuntimeLlmStructuredRepairSupport.resolveRepairRetries(Map.of("schemaRepairRetries", "garbage"), List.of(Map.of("name", "a"))));

        // 2. Deeply nested schema (object -> object + array<object>) failing across initial + 2 clamped repair attempts
        //    Even when LLM node ALSO configures retry={enabled:true, maxAttempts:5} and schemaRepairRetries=99,
        //    total model calls MUST be strictly 3 (1 initial + 2 repairs), NEVER 5 * 3 = 15 or 100!
        RuntimeModelServiceClient modelClient = mock(RuntimeModelServiceClient.class);
        when(modelClient.chat(any()))
                // Initial: markdown fenced JSON missing nested required order.customer.email
                .thenReturn(new ModelChatResult(200, "ok",
                        new ModelChatData("```json\n{\"order\":{\"customer\":{\"vip\":true},\"items\":[{\"sku\":\"S1\",\"qty\":2,\"price\":19.9}]}}\n```",
                                "m-1", "openai", new ModelUsage(12, 10, 22), null, null, "stop")))
                // Repair 1: email fixed, but nested array item qty is string "2" instead of strict integer
                .thenReturn(new ModelChatResult(200, "ok",
                        new ModelChatData("{\"order\":{\"customer\":{\"email\":\"a@b.com\",\"vip\":true},\"items\":[{\"sku\":\"S1\",\"qty\":\"2\",\"price\":19.9}]}}",
                                "m-1", "openai", new ModelUsage(18, 12, 30), null, null, "stop")))
                // Repair 2: types fixed, but strict mode violated by undeclared nested field order.items[0].injectedFlag
                .thenReturn(new ModelChatResult(200, "ok",
                        new ModelChatData("{\"order\":{\"customer\":{\"email\":\"a@b.com\",\"vip\":true},\"items\":[{\"sku\":\"S1\",\"qty\":2,\"price\":19.9,\"injectedFlag\":true}]}}",
                                "m-1", "openai", new ModelUsage(24, 14, 38), null, null, "stop")))
                // Would succeed if a 3rd repair were allowed — proves clamping stops at 2!
                .thenReturn(new ModelChatResult(200, "ok",
                        new ModelChatData("{\"order\":{\"customer\":{\"email\":\"a@b.com\",\"vip\":true},\"items\":[{\"sku\":\"S1\",\"qty\":2,\"price\":19.9}]}}",
                                "m-1", "openai", new ModelUsage(24, 14, 38), null, null, "stop")));

        RuntimeGraphSpecExecutionEngine engine = new RuntimeGraphSpecExecutionEngine(mapper, modelClient, null, null);
        List<String> publicDeltas = Collections.synchronizedList(new ArrayList<>());
        List<Map<String, Object>> repairProgress = Collections.synchronizedList(new ArrayList<>());
        RuntimeGraphSpecExecutionEventSink sink = new RuntimeGraphSpecExecutionEventSink() {
            @Override
            public void onNodeDelta(String nodeId, String nodeType, String text, Map<String, Object> safePayload) {
                publicDeltas.add(text);
            }

            @Override
            public void onNodeProgress(String nodeId, String nodeType, Map<String, Object> safePayload) {
                repairProgress.add(safePayload);
            }
        };

        List<Map<String, Object>> nestedOutputSchema = List.of(
                Map.of(
                        "name", "order",
                        "type", "object",
                        "required", true,
                        "properties", List.of(
                                Map.of(
                                        "name", "customer",
                                        "type", "object",
                                        "required", true,
                                        "properties", List.of(
                                                Map.of("name", "email", "type", "string", "required", true),
                                                Map.of("name", "vip", "type", "boolean", "required", true))),
                                Map.of(
                                        "name", "items",
                                        "type", "array",
                                        "required", true,
                                        "items", Map.of(
                                                "type", "object",
                                                "properties", List.of(
                                                        Map.of("name", "sku", "type", "string", "required", true),
                                                        Map.of("name", "qty", "type", "integer", "required", true),
                                                        Map.of("name", "price", "type", "number", "required", true)))))));

        String graphJson = mapper.writeValueAsString(Map.of(
                "schemaVersion", 2,
                "entryNodeId", "strict_extract",
                "exitNodeIds", List.of("strict_extract"),
                "nodes", List.of(Map.of(
                        "id", "strict_extract",
                        "type", "LLM",
                        "retry", Map.of("enabled", true, "maxAttempts", 5, "backoffMs", 0),
                        "config", Map.of(
                                "modelInstanceId", "m-1",
                                "userPrompt", "抽取订单明细",
                                "publicUserOutput", true,
                                "structuredOutput", true,
                                "strictJsonSchema", true,
                                "schemaRepairRetries", 99,
                                "outputSchema", nestedOutputSchema))),
                "edges", List.of()));

        RuntimeGraphSpecExecutionResult failed = engine.execute(
                graphJson, Map.of("input", "抽取"), sink, RuntimeGraphSpecExecutionCancellation.none());

        assertFalse(failed.success());
        assertEquals("RUNTIME_GRAPH_LLM_STRUCTURED_OUTPUT_INVALID", failed.code());
        assertTrue(failed.answer().contains("order.items[0].injectedFlag"), failed::answer);
        assertEquals(1, failed.metadata().get("attemptCount"),
                "RUNTIME_GRAPH_LLM_STRUCTURED_OUTPUT_INVALID must be classified non-retryable by RuntimeNodeRetryPolicy");
        assertNull(failed.metadata().get("structuredOutput"));
        assertTrue(publicDeltas.isEmpty(), "Invalid JSON must NEVER be emitted to public onNodeDelta stream");
        assertEquals(2, repairProgress.size());
        assertEquals(1, repairProgress.get(0).get("attempt"));
        assertEquals(2, repairProgress.get(0).get("maxRetries"));
        assertEquals(2, repairProgress.get(1).get("attempt"));
        verify(modelClient, times(3)).chat(any());

        // 3. schemaRepairRetries=0 rejects non-object JSON array immediately without extra model calls
        RuntimeModelServiceClient zeroRetryModel = mock(RuntimeModelServiceClient.class);
        when(zeroRetryModel.chat(any())).thenReturn(new ModelChatResult(200, "ok",
                new ModelChatData("[{\"not\":\"an_object\"}]", "m-1", "openai",
                        new ModelUsage(5, 5, 10), null, null, "stop")));
        RuntimeGraphSpecExecutionEngine zeroRetryEngine = new RuntimeGraphSpecExecutionEngine(mapper, zeroRetryModel, null, null);
        String zeroRetryGraph = mapper.writeValueAsString(Map.of(
                "schemaVersion", 2,
                "entryNodeId", "zero_retry_llm",
                "exitNodeIds", List.of("zero_retry_llm"),
                "nodes", List.of(Map.of(
                        "id", "zero_retry_llm",
                        "type", "LLM",
                        "config", Map.of(
                                "modelInstanceId", "m-1",
                                "userPrompt", "return json",
                                "structuredOutput", true,
                                "schemaRepairRetries", 0,
                                "outputSchema", nestedOutputSchema))),
                "edges", List.of()));
        RuntimeGraphSpecExecutionResult zeroRetryRes = zeroRetryEngine.execute(zeroRetryGraph, Map.of());
        assertFalse(zeroRetryRes.success());
        assertEquals("RUNTIME_GRAPH_LLM_STRUCTURED_OUTPUT_INVALID", zeroRetryRes.code());
        verify(zeroRetryModel, times(1)).chat(any());

        // 4. Cooperative cancellation triggered mid-repair aborts immediately with RUNTIME_GRAPH_CANCELLED
        RuntimeGraphSpecExecutionCancellation cancel = new RuntimeGraphSpecExecutionCancellation();
        RuntimeModelServiceClient cancellingModel = mock(RuntimeModelServiceClient.class);
        when(cancellingModel.chat(any())).thenAnswer(inv -> {
            cancel.cancel();
            return new ModelChatResult(200, "ok",
                    new ModelChatData("{broken_json", "m-1", "openai", new ModelUsage(1, 1, 2), null, null, "stop"));
        });
        RuntimeGraphSpecExecutionEngine cancelEngine = new RuntimeGraphSpecExecutionEngine(mapper, cancellingModel, null, null);
        RuntimeGraphSpecExecutionResult cancelledRes = cancelEngine.execute(
                graphJson, Map.of("input", "cancel"), RuntimeGraphSpecExecutionEventSink.NOOP, cancel);
        assertFalse(cancelledRes.success());
        assertEquals("RUNTIME_GRAPH_CANCELLED", cancelledRes.code());
    }

    @Test
    void controlledCyclicBackEdgeEnforcesDefaultHardCeilingAndPersistsTraversalCountsAcrossCheckpoints() {
        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                mapper, mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class), mock(RuntimeControlCatalogClient.class));

        // 1. Default maxTraversals (omitted -> 5) fails closed on 6th back-edge traversal
        String defaultLimitGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "inc",
                  "exitNodeIds": ["done"],
                  "nodes": [
                    {"id": "inc", "type": "VARIABLE_ASSIGN", "config": {
                      "operations": [{"target": "var.ticks", "operator": "increment", "value": 1}]
                    }},
                    {"id": "gate", "type": "IF_ELSE", "config": {
                      "branches": [{"id": "exit", "logic": "AND", "conditions": [
                        {"left": "{{ var.ticks }}", "operator": "gt", "right": "100"}
                      ]}]
                    }},
                    {"id": "done", "type": "ANSWER", "config": {"template": "done"}}
                  ],
                  "edges": [
                    {"from": "inc", "to": "gate", "condition": "always"},
                    {"from": "gate", "to": "done", "condition": "route:exit"},
                    {"from": "gate", "to": "inc", "condition": "route:else", "allowLoop": true}
                  ]
                }
                """;
        RuntimeGraphSpecExecutionResult defaultFailed = executor.execute(defaultLimitGraph, Map.of());
        assertFalse(defaultFailed.success());
        assertEquals("RUNTIME_GRAPH_EDGE_LOOP_LIMIT_EXCEEDED", defaultFailed.code());
        assertEquals(6L, ((Number) ((Map<?, ?>) defaultFailed.resumeCheckpoint().get("var")).get("ticks")).longValue(),
                "1 initial visit + 5 allowed back-edge traversals = 6 executions of inc before failing on 6th traversal");

        // 2. Configured maxTraversals=999 clamps to HARD_MAX_LOOP_EDGE_TRAVERSALS (32) and fails closed
        String hardClampGraph = defaultLimitGraph.replace("\"allowLoop\": true", "\"allowLoop\": true, \"maxTraversals\": 999");
        RuntimeGraphSpecExecutionResult hardFailed = executor.execute(hardClampGraph, Map.of());
        assertFalse(hardFailed.success());
        assertEquals("RUNTIME_GRAPH_EDGE_LOOP_LIMIT_EXCEEDED", hardFailed.code());
        assertTrue(hardFailed.answer().contains("(32)"), hardFailed::answer);
        assertEquals(33L, ((Number) ((Map<?, ?>) hardFailed.resumeCheckpoint().get("var")).get("ticks")).longValue());

        // 3. Checkpoint encode/decode across INTERACTION rounds preserves __edgeTraversalCounts (cannot bypass maxTraversals=1 via pause/resume)
        String interactiveLoopGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "draft",
                  "exitNodeIds": ["done"],
                  "nodes": [
                    {"id": "draft", "type": "VARIABLE_ASSIGN", "config": {
                      "operations": [{"target": "var.round", "operator": "increment", "value": 1}]
                    }},
                    {"id": "review", "type": "INTERACTION", "config": {
                      "interactionType": "CONFIRM_ACTION",
                      "title": "Confirm Draft"
                    }},
                    {"id": "done", "type": "ANSWER", "config": {"template": "OK={{ var.round }}"}}
                  ],
                  "edges": [
                    {"from": "draft", "to": "review", "condition": "always"},
                    {"from": "review", "to": "done", "condition": "route:confirm"},
                    {"id": "reject_loop", "from": "review", "to": "draft", "condition": "route:reject", "allowLoop": true, "maxTraversals": 1}
                  ]
                }
                """;
        WorkflowCheckpointCodec codec = new WorkflowCheckpointCodec(mapper);

        RuntimeGraphSpecExecutionResult pause1 = executor.execute(interactiveLoopGraph, Map.of());
        assertTrue(pause1.isWaitingUser());
        var encoded1 = codec.encode(pause1.resumeCheckpoint(), interactiveLoopGraph, "review");
        var decoded1 = codec.decode(encoded1.json(), encoded1.schemaVersion(), encoded1.engineVersion(),
                encoded1.digest(), encoded1.sizeBytes(), interactiveLoopGraph, "review");

        Map<String, Object> resumeReject1 = new LinkedHashMap<>(decoded1.state());
        resumeReject1.put(WorkflowInteractionCodes.RESUME_CONTEXT_KEY, Map.of(
                "interactionId", pause1.interactionId(), "nodeId", "review", "action", "reject", "values", Map.of()));
        RuntimeGraphSpecExecutionResult pause2 = executor.executeFromCheckpoint(
                interactiveLoopGraph, resumeReject1, "review",
                decoded1.schemaVersion(), decoded1.engineVersion(), WorkflowExecutionIdentity.untrustedDebug());
        assertTrue(pause2.isWaitingUser(), "1st back-edge traversal within maxTraversals=1 pauses cleanly for round 2");

        var encoded2 = codec.encode(pause2.resumeCheckpoint(), interactiveLoopGraph, "review");
        var decoded2 = codec.decode(encoded2.json(), encoded2.schemaVersion(), encoded2.engineVersion(),
                encoded2.digest(), encoded2.sizeBytes(), interactiveLoopGraph, "review");

        Map<String, Object> resumeReject2 = new LinkedHashMap<>(decoded2.state());
        resumeReject2.put(WorkflowInteractionCodes.RESUME_CONTEXT_KEY, Map.of(
                "interactionId", pause2.interactionId(), "nodeId", "review", "action", "reject", "values", Map.of()));
        RuntimeGraphSpecExecutionResult loopExceeded = executor.executeFromCheckpoint(
                interactiveLoopGraph, resumeReject2, "review",
                decoded2.schemaVersion(), decoded2.engineVersion(), WorkflowExecutionIdentity.untrustedDebug());
        assertFalse(loopExceeded.success());
        assertEquals("RUNTIME_GRAPH_EDGE_LOOP_LIMIT_EXCEEDED", loopExceeded.code());
    }

    @Test
    @SuppressWarnings("unchecked")
    void stateReducerSupportHandlesNullNaNCollisionBoundariesAndEightWayConcurrentDagFanOut() {
        // 1. Direct boundary unit assertions on applyReducer
        assertEquals(List.of(), RuntimeStateReducerSupport.applyReducer("append", null, null, null));
        assertEquals(List.of("seed"), RuntimeStateReducerSupport.applyReducer("append", List.of("seed"), List.of("seed"), null));
        assertEquals(List.of("seed", "scalar"), RuntimeStateReducerSupport.applyReducer("concat_list", List.of("seed"), List.of("seed"), "scalar"));
        // Prefix deduplication: branch starting from [seed] and appending "b1" after target already has [seed, "b0"]
        assertEquals(List.of("seed", "b0", "b1"),
                RuntimeStateReducerSupport.applyReducer("append", List.of("seed", "b0"), List.of("seed"), List.of("seed", "b1")));

        // add_messages: null baseline, same-ID overwrite, blank/missing-ID append
        List<Object> msgs = (List<Object>) RuntimeStateReducerSupport.applyReducer(
                "add_messages",
                List.of(Map.of("id", "m1", "text", "old"), Map.of("text", "no-id-1")),
                List.of(Map.of("id", "m1", "text", "old")),
                List.of(Map.of("id", "m1", "text", "updated"), Map.of("id", "   ", "text", "blank-id"), "raw-msg"));
        assertEquals(4, msgs.size());
        assertEquals("updated", ((Map<?, ?>) msgs.get(0)).get("text"));
        assertEquals("no-id-1", ((Map<?, ?>) msgs.get(1)).get("text"));
        assertEquals("blank-id", ((Map<?, ?>) msgs.get(2)).get("text"));
        assertEquals("raw-msg", msgs.get(3));

        // sum: null baseline, delta calculation, float promotion, and non-numeric fallback
        assertEquals(15L, RuntimeStateReducerSupport.applyReducer("sum", null, null, 15));
        assertEquals(105L, RuntimeStateReducerSupport.applyReducer("sum", 115L, 100L, 90L)); // 115 + (90 - 100) = 105
        assertEquals(12.5D, ((Number) RuntimeStateReducerSupport.applyReducer("sum", 10L, null, 2.5D)).doubleValue(), 1e-6);
        assertEquals(10L, RuntimeStateReducerSupport.applyReducer("sum", 10L, null, "not-a-number"));

        // min / max: null preservation, negative values, and NaN/non-numeric fallback
        assertEquals(-5, RuntimeStateReducerSupport.applyReducer("min", null, null, -5));
        assertEquals(-5, RuntimeStateReducerSupport.applyReducer("min", -5, null, null));
        assertEquals(-12, RuntimeStateReducerSupport.applyReducer("min", -5, null, -12));
        assertEquals(42, RuntimeStateReducerSupport.applyReducer("max", 19, null, 42));
        assertEquals("non-numeric-fallback", RuntimeStateReducerSupport.applyReducer("max", 19, null, "non-numeric-fallback"));

        // deep_merge: 3-level nested map preserving sibling updates when branch carries unchanged baseline keys
        Map<String, Object> baseDict = Map.of("l1", Map.of("keep", "base", "shared", Map.of("a", 1)));
        Map<String, Object> targetAfterB1 = (Map<String, Object>) RuntimeStateReducerSupport.applyReducer(
                "deep_merge", baseDict, baseDict,
                Map.of("l1", Map.of("keep", "modified-by-b1", "shared", Map.of("a", 1, "b1", true))));
        Map<String, Object> targetAfterB2 = (Map<String, Object>) RuntimeStateReducerSupport.applyReducer(
                "deep_merge", targetAfterB1, baseDict,
                Map.of("l1", Map.of("keep", "base", "shared", Map.of("a", 1, "b2", true))));
        Map<String, Object> l1 = (Map<String, Object>) targetAfterB2.get("l1");
        assertEquals("modified-by-b1", l1.get("keep"), "Unchanged baseline key in branch 2 must not clobber branch 1 update");
        assertEquals(Map.of("a", 1, "b1", true, "b2", true), l1.get("shared"));

        // 2. Concurrent 8-way implicit DAG fan-out reducing sum, min, max, append, and merge_dict
        RuntimeGraphSpecExecutionEngine engine = new RuntimeGraphSpecExecutionEngine(
                mapper, mock(RuntimeModelServiceClient.class), null, null);
        List<Map<String, Object>> nodes = new ArrayList<>();
        List<Map<String, Object>> edges = new ArrayList<>();
        nodes.add(Map.of("id", "start", "type", "VARIABLE_ASSIGN", "config", Map.of(
                "assignments", Map.of("var.seed", "init"))));
        int expectedSum = 0;
        for (int i = 1; i <= 8; i++) {
            int val = i * 10;
            expectedSum += val;
            String codeId = "c" + i;
            String assignId = "w" + i;
            nodes.add(Map.of("id", codeId, "type", "CODE", "config", Map.of(
                    "language", "javascript",
                    "code", "function main() { return { v: " + val + ", tag: 'b" + i + "', dict: { k" + i + ": " + i + " } }; }")));
            nodes.add(Map.of("id", assignId, "type", "VARIABLE_ASSIGN", "config", Map.of(
                    "assignments", Map.of(
                            "var.total", "{{ nodeOutput." + codeId + ".v }}",
                            "var.lowest", "{{ nodeOutput." + codeId + ".v }}",
                            "var.highest", "{{ nodeOutput." + codeId + ".v }}",
                            "var.trail", "{{ nodeOutput." + codeId + ".tag }}",
                            "var.merged", "{{ nodeOutput." + codeId + ".dict }}"))));
            edges.add(Map.of("from", "start", "to", codeId, "priority", i));
            edges.add(Map.of("from", codeId, "to", assignId));
            edges.add(Map.of("from", assignId, "to", "join_done"));
        }
        nodes.add(Map.of("id", "join_done", "type", "ANSWER", "config", Map.of(
                "template", "SUM={{ var.total }}|MIN={{ var.lowest }}|MAX={{ var.highest }}|CNT={{ var.trail | length }}")));

        String eightWayGraph;
        try {
            eightWayGraph = mapper.writeValueAsString(Map.of(
                    "schemaVersion", 2,
                    "entryNodeId", "start",
                    "exitNodeIds", List.of("join_done"),
                    "stateSchema", Map.of("reducers", Map.of(
                            "total", "sum",
                            "lowest", "min",
                            "highest", "max",
                            "trail", "append",
                            "merged", "merge_dict")),
                    "nodes", nodes,
                    "edges", edges));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }

        RuntimeGraphSpecExecutionResult eightWayRes = engine.execute(eightWayGraph, Map.of());
        assertTrue(eightWayRes.success(), eightWayRes::answer);
        assertEquals("SUM=" + expectedSum + "|MIN=10|MAX=80|CNT=8", eightWayRes.answer());
        Map<String, Object> finalVar = (Map<String, Object>) eightWayRes.resumeCheckpoint().get("var");
        assertEquals(List.of("b1", "b2", "b3", "b4", "b5", "b6", "b7", "b8"), finalVar.get("trail"));
        assertEquals(8, ((Map<?, ?>) finalVar.get("merged")).size());

        // 3. 9-way implicit DAG fan-out exceeds MAX_FANOUT_BRANCHES (8) -> deterministic fail-closed
        nodes.add(Map.of("id", "b9", "type", "TEMPLATE", "config", Map.of("template", "9")));
        edges.add(Map.of("from", "start", "to", "b9", "priority", 9));
        edges.add(Map.of("from", "b9", "to", "join_done"));
        String nineWayGraph;
        try {
            nineWayGraph = mapper.writeValueAsString(Map.of(
                    "schemaVersion", 2,
                    "entryNodeId", "start",
                    "exitNodeIds", List.of("join_done"),
                    "nodes", nodes,
                    "edges", edges));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
        RuntimeGraphSpecExecutionResult nineWayRes = engine.execute(nineWayGraph, Map.of());
        assertFalse(nineWayRes.success());
        assertEquals("RUNTIME_GRAPH_DAG_FANOUT_LIMIT_EXCEEDED", nineWayRes.code());
    }

    @Test
    @SuppressWarnings("unchecked")
    void dynamicMapHandlesEmptyNullOverLimitPartialExceptionsAndNonRecoverableWriteDeterministically() {
        AtomicInteger httpInvocations = new AtomicInteger(0);
        RuntimeHttpApiToolExecutionPort httpApiPort = (node, input, identity) -> {
            httpInvocations.incrementAndGet();
            Object item = input.get("item");
            if ("BOOM_WRITE".equals(String.valueOf(item))) {
                return new RuntimeHttpApiToolExecutionPort.Invocation(
                        false, "RUNTIME_HTTP_TIMEOUT", "uncertain write timeout", null, null, "WRITE", "UNCONFIRMED");
            }
            return new RuntimeHttpApiToolExecutionPort.Invocation(
                    true, "OK", "ok:" + item, 200, null, "READ", "CONFIRMED");
        };

        RuntimeGraphSpecExecutionEngine engine = new RuntimeGraphSpecExecutionEngine(
                mapper, mock(RuntimeModelServiceClient.class), null, null, null, null, null, httpApiPort);

        String dynamicCodeGraphTemplate = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "fan_map",
                  "exitNodeIds": ["join_ans"],
                  "stateSchema": {"reducers": {"collected": "append"}},
                  "nodes": [
                    {
                      "id": "fan_map",
                      "type": "PARALLEL",
                      "config": {
                        "mode": "DYNAMIC_MAP",
                        "itemsExpression": "params.items",
                        "itemAlias": "elem",
                        "indexAlias": "idx",
                        "maxItems": 5,
                        "maxConcurrency": 4,
                        "failureMode": "__FAILURE_MODE__",
                        "joinNodeId": "join_ans",
                        "outputAlias": "mapReport"
                      }
                    },
                    {
                      "id": "worker_js",
                      "type": "CODE",
                      "config": {
                        "language": "javascript",
                        "inputs": {"elem": "{{ var.elem }}", "idx": "{{ var.idx }}"},
                        "code": "function main(inputs) { if (inputs.elem === 'BAD') { throw new Error('worker_exploded'); } return { tag: inputs.idx + ':' + inputs.elem }; }"
                      }
                    },
                    {
                      "id": "worker_save",
                      "type": "VARIABLE_ASSIGN",
                      "config": {"assignments": {"var.collected": "{{ nodeOutput.worker_js.tag }}"}}
                    },
                    {
                      "id": "join_ans",
                      "type": "ANSWER",
                      "config": {
                        "template": "OK={{ var.mapReport.succeeded }}/FAIL={{ var.mapReport.failed }}|ITEMS={{ var.collected | default([]) | join(',') }}"
                      }
                    }
                  ],
                  "edges": [
                    {"from": "fan_map", "to": "worker_js"},
                    {"from": "worker_js", "to": "worker_save"},
                    {"from": "worker_save", "to": "join_ans"}
                  ]
                }
                """;

        String failFastGraph = dynamicCodeGraphTemplate.replace("__FAILURE_MODE__", "FAIL_FAST");
        String continueGraph = dynamicCodeGraphTemplate.replace("__FAILURE_MODE__", "CONTINUE");

        // 1. Empty collection [] and null/unresolved itemsExpression -> 0/0 fast join, zero worker runs, no alias leak
        RuntimeGraphSpecExecutionResult emptyRes = engine.execute(
                failFastGraph, Map.of("params", Map.of("items", List.of())));
        assertTrue(emptyRes.success(), emptyRes::answer);
        assertEquals("OK=0/FAIL=0|ITEMS=", emptyRes.answer());
        Map<String, Object> emptyVar = (Map<String, Object>) emptyRes.resumeCheckpoint().get("var");
        assertFalse(emptyVar.containsKey("elem"));
        assertFalse(emptyVar.containsKey("idx"));

        RuntimeGraphSpecExecutionResult unresolvedRes = engine.execute(failFastGraph, Map.of());
        assertTrue(unresolvedRes.success(), unresolvedRes::answer);
        assertEquals("OK=0/FAIL=0|ITEMS=", unresolvedRes.answer());

        // 2. Exceeding maxItems (6 > 5) -> deterministic RUNTIME_GRAPH_PARALLEL_MAX_ITEMS_EXCEEDED
        RuntimeGraphSpecExecutionResult overLimitRes = engine.execute(
                failFastGraph, Map.of("params", Map.of("items", List.of("a", "b", "c", "d", "e", "f"))));
        assertFalse(overLimitRes.success());
        assertEquals("RUNTIME_GRAPH_PARALLEL_MAX_ITEMS_EXCEEDED", overLimitRes.code());
        assertEquals("fan_map", overLimitRes.nodeId());

        // 3. Partial worker exception in FAIL_FAST mode -> aborts before joinNodeId with failureBranchIndex=2
        RuntimeGraphSpecExecutionResult failFastPartial = engine.execute(
                failFastGraph, Map.of("params", Map.of("items", List.of("ok0", "ok1", "BAD", "ok3"))));
        assertFalse(failFastPartial.success());
        assertEquals("fan_map", failFastPartial.nodeId());
        assertEquals(2, failFastPartial.metadata().get("failureBranchIndex"));

        // 4. Partial worker exception in CONTINUE mode -> records failed count=1 and merges 3 surviving items in deterministic order
        RuntimeGraphSpecExecutionResult continuePartial = engine.execute(
                continueGraph, Map.of("params", Map.of("items", List.of("ok0", "ok1", "BAD", "ok3"))));
        assertTrue(continuePartial.success(), continuePartial::answer);
        assertEquals("OK=3/FAIL=1|ITEMS=0:ok0,1:ok1,3:ok3", continuePartial.answer());

        // 5. Uncertain nonRecoverableWrite inside CONTINUE mode MUST STILL fail-closed immediately (never swallowed by CONTINUE!)
        String dynamicWriteGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "fan_write",
                  "exitNodeIds": ["join_ans"],
                  "nodes": [
                    {
                      "id": "fan_write",
                      "type": "PARALLEL",
                      "config": {
                        "mode": "DYNAMIC_MAP",
                        "itemsExpression": "params.items",
                        "itemAlias": "elem",
                        "indexAlias": "idx",
                        "maxItems": 8,
                        "maxConcurrency": 2,
                        "failureMode": "CONTINUE",
                        "joinNodeId": "join_ans"
                      }
                    },
                    {
                      "id": "http_worker",
                      "type": "TOOL",
                      "ref": {"kind": "TOOL", "qualifiedName": "http-api:orders.mutate"},
                      "config": {
                        "httpApiAssetId": 700,
                        "inputMapping": {"item": "{{ var.elem }}"}
                      }
                    },
                    {"id": "join_ans", "type": "ANSWER", "config": {"template": "SHOULD_NOT_REACH"}}
                  ],
                  "edges": [
                    {"from": "fan_write", "to": "http_worker"},
                    {"from": "http_worker", "to": "join_ans"}
                  ]
                }
                """;
        RuntimeGraphSpecExecutionResult unknownWriteRes = engine.execute(
                dynamicWriteGraph, Map.of("params", Map.of("items", List.of("A", "BOOM_WRITE", "C"))));
        assertFalse(unknownWriteRes.success(), "nonRecoverableWrite must override CONTINUE mode and fail-closed");
        assertEquals("RUNTIME_HTTP_TIMEOUT", unknownWriteRes.code());
        assertEquals(true, unknownWriteRes.metadata().get("nonRecoverableWrite"));
        assertEquals(1, unknownWriteRes.metadata().get("failureBranchIndex"));
        assertTrue(httpInvocations.get() >= 1);
    }

    @Test
    void supervisorMiddlewareAndHandoffBlockCrossProjectUnauthorizedInactiveCyclesAndExcessDepthEndToEnd() throws Exception {
        // Part A: SupervisorMiddlewarePipeline edge guardrails (beforeModel block, role exclusion, PII + afterModel block)
        RuntimeCapabilityCatalogClient capClient = mock(RuntimeCapabilityCatalogClient.class);
        when(capClient.invokeTool(eq("orders.guard.blockBefore"), any())).thenReturn(
                new CapabilityInvocationResponse(
                        CapabilityInvocationRequest.CONTRACT_VERSION, "inv-b1",
                        "orders.guard.blockBefore", "blockBefore", "Block Before",
                        CapabilityInvocationStatus.SUCCEEDED, true,
                        Map.of("blocked", true, "blockReason", "Blocked by pre-model compliance hook"),
                        "OK", "ok", CapabilityInvocationFailureCategory.NONE,
                        false, 1L, 1, null, Map.of()));
        when(capClient.invokeTool(eq("orders.guard.blockAfter"), any())).thenReturn(
                new CapabilityInvocationResponse(
                        CapabilityInvocationRequest.CONTRACT_VERSION, "inv-a1",
                        "orders.guard.blockAfter", "blockAfter", "Block After",
                        CapabilityInvocationStatus.SUCCEEDED, true,
                        Map.of("allowed", false, "reason", "Blocked by post-model audit hook"),
                        "OK", "ok", CapabilityInvocationFailureCategory.NONE,
                        false, 1L, 1, null, Map.of()));

        SupervisorMiddlewarePipeline pipeline = new SupervisorMiddlewarePipeline(mapper, capClient);

        // Malformed configJson degrades safely to unconfigured spec
        assertFalse(pipeline.parse(RuntimeAgentConfigSnapshot.builder().id(1L).configJson("{bad_json").build()).configured());

        // Unmapped role gets zero allowed tools; deniedTools always wins over "*" wildcard
        String roleMwJson = mapper.writeValueAsString(Map.of(
                "middleware", Map.of(
                        "deniedTools", List.of("handoff_to_refund_bot"),
                        "allowedToolsByRole", Map.of(
                                "vip_operator", List.of("query_order", "handoff_to_refund_bot"),
                                "guest", List.of("faq_lookup")),
                        "redactPii", List.of("PHONE", "EMAIL", "ID_CARD", "BANK_CARD"),
                        "redactRegexes", List.of(Map.of("pattern", "ORD-\\d{6}", "replacement", "ORD-******")),
                        "blockedRegexes", List.of("(?i)drop\\s+table"),
                        "afterModelCapability", "orders.guard.blockAfter")));
        var roleSpec = pipeline.parse(RuntimeAgentConfigSnapshot.builder().id(2L).configJson(roleMwJson).build());
        WorkflowExecutionIdentity unmappedRoleUser = WorkflowExecutionIdentity.fromEmbedSession(
                "t1", 10L, "orders", "u_intern", List.of("intern"));
        var unmappedBefore = pipeline.applyBeforeModel(roleSpec, "Sys", "hi", Map.of(), unmappedRoleUser, "orders", false);
        assertFalse(unmappedBefore.allowsTool("query_order"), "Unmapped role must be denied all tools when allowedToolsByRole is non-empty");
        assertFalse(unmappedBefore.allowsTool("faq_lookup"));

        WorkflowExecutionIdentity vipUser = WorkflowExecutionIdentity.fromEmbedSession(
                "t1", 10L, "orders", "u_vip", List.of("vip_operator"));
        var vipBefore = pipeline.applyBeforeModel(roleSpec, "Sys", "hi", Map.of(), vipUser, "orders", false);
        assertTrue(vipBefore.allowsTool("query_order"));
        assertFalse(vipBefore.allowsTool("handoff_to_refund_bot"), "Explicit deniedTools must override role allowlist");

        // Built-in ID_CARD, BANK_CARD, PHONE, EMAIL + custom regex PII redaction
        assertEquals("ID=1101**********123X, CARD=6222********8899",
                SupervisorMiddlewarePipeline.redactBuiltinPii("BANK_CARD",
                        SupervisorMiddlewarePipeline.redactBuiltinPii("ID_CARD", "ID=11010119900307123X, CARD=6222021234568899")));

        // Regex guardrail & afterModelCapability blocking
        var regexBlocked = pipeline.applyAfterModel(roleSpec, "Please run DROP TABLE users;", "q", vipUser, "orders", false);
        assertTrue(regexBlocked.blocked());
        var afterHookBlocked = pipeline.applyAfterModel(roleSpec, "Order ORD-123456 belongs to 13912345678", "q", vipUser, "orders", false);
        assertTrue(afterHookBlocked.blocked());
        assertTrue(afterHookBlocked.piiRedacted());
        assertEquals("Blocked by post-model audit hook", afterHookBlocked.finalAnswer());

        // Before-model hook blocking short-circuits AgentScopeSupervisorRuntimeAdapter with ZERO model invocations!
        RuntimeModelServiceClient neverCalledModel = mock(RuntimeModelServiceClient.class);
        AgentScopeSupervisorRuntimeAdapter blockedAdapter = newSupervisorAdapter(neverCalledModel);
        ReflectionTestUtils.setField(blockedAdapter, "middlewarePipeline", pipeline);
        RuntimeAgentView triageView = agentView("ag_a", 10L, "orders", "triage_a", "Triage A", true);
        RuntimeAgentConfigSnapshot blockBeforeCfg = agentConfig(10L, "ag_a", "model-triage",
                mapper.writeValueAsString(Map.of("middleware", Map.of("beforeModelCapability", "orders.guard.blockBefore"))));

        SupervisorRuntimeAdapter.SupervisorResult preBlockedResult = blockedAdapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        triageView, blockBeforeCfg, List.of(),
                        Map.of("message", "sensitive query", "sessionId", "sess-pre-block"),
                        null, null, null, vipUser, List.of(), null, List.of(), List.of()));
        assertFalse(preBlockedResult.success());
        assertEquals("SUPERVISOR_GUARDRAIL_BLOCKED", preBlockedResult.code());
        assertEquals("Blocked by pre-model compliance hook", preBlockedResult.answer());
        verifyNoInteractions(neverCalledModel);

        // Part B: SupervisorAgentHandoffService static & runtime TOCTOU cross-project / inactive / unauthorized / depth boundaries
        RuntimeAgentIdentityQuery identityQuery = mock(RuntimeAgentIdentityQuery.class);
        RuntimeAgentExecutionContextResolver contextResolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorAgentHandoffService handoffService = new SupervisorAgentHandoffService(identityQuery, contextResolver, mapper);

        RuntimeAgentView agentA = agentView("ag_a", 10L, "orders", "agent_a", "Agent A", true);
        RuntimeAgentView agentB = agentView("ag_b", 10L, "orders", "agent_b", "Agent B", true);
        RuntimeAgentView agentC = agentView("ag_c", 10L, "orders", "agent_c", "Agent C", true);
        RuntimeAgentView agentD = agentView("ag_d", 10L, "orders", "agent_d", "Agent D", true);
        RuntimeAgentView agentE = agentView("ag_e", 10L, "orders", "agent_e", "Agent E", true);
        RuntimeAgentView crossCodeAgent = agentView("ag_hr", 99L, "hr_system", "hr_bot", "HR Bot", true);
        RuntimeAgentView spoofedIdSameCodeAgent = agentView("ag_spoof", 999L, "orders", "spoof_bot", "Spoof Bot", true);
        RuntimeAgentView disabledAgent = agentView("ag_off", 10L, "orders", "disabled_bot", "Disabled Bot", false);
        RuntimeAgentView inactiveRuntimeAgent = agentView("ag_inactive", 10L, "orders", "inactive_bot", "Inactive Bot", true);
        RuntimeAgentView toctouCrossProjAgent = agentView("ag_toctou", 10L, "orders", "toctou_bot", "TOCTOU Bot", true);

        when(identityQuery.findSameProjectTarget("orders", 10L, "ag_b")).thenReturn(Optional.of(agentB));
        when(identityQuery.findSameProjectTarget("orders", 10L, "ag_c")).thenReturn(Optional.of(agentC));
        when(identityQuery.findSameProjectTarget("orders", 10L, "ag_d")).thenReturn(Optional.of(agentD));
        when(identityQuery.findSameProjectTarget("orders", 10L, "ag_e")).thenReturn(Optional.of(agentE));
        when(identityQuery.findSameProjectTarget("orders", 10L, "ag_hr")).thenReturn(Optional.of(crossCodeAgent));
        when(identityQuery.findSameProjectTarget("orders", 10L, "ag_spoof")).thenReturn(Optional.of(spoofedIdSameCodeAgent));
        when(identityQuery.findSameProjectTarget("orders", 10L, "ag_off")).thenReturn(Optional.of(disabledAgent));
        when(identityQuery.findSameProjectTarget("orders", 10L, "ag_inactive")).thenReturn(Optional.of(inactiveRuntimeAgent));
        when(identityQuery.findSameProjectTarget("orders", 10L, "ag_toctou")).thenReturn(Optional.of(toctouCrossProjAgent));
        when(identityQuery.findSameProjectTarget("orders", 10L, "ag_unregistered")).thenReturn(Optional.empty());

        // Static resolution rejects cross-projectCode, mismatched projectId, disabled, unknown, and self targets
        RuntimeAgentConfigSnapshot mixedCfg = agentConfig(100L, "ag_a", "m-a", mapper.writeValueAsString(Map.of(
                "handoffAgents", List.of("ag_a", "ag_hr", "ag_spoof", "ag_off", "ag_unregistered", "ag_b"))));
        List<SupervisorAgentHandoffService.HandoffTarget> filtered = handoffService.resolveTargets(agentA, mixedCfg, Map.of());
        assertEquals(1, filtered.size());
        assertEquals("ag_b", filtered.get(0).agentId());
        assertEquals("handoff_to_agent_b", filtered.get(0).toolName());

        // End-to-end runtime check 1: TOCTOU cross-project hijack & inactive target blocked during live tool execution!
        when(contextResolver.resolve("ag_inactive")).thenReturn(Optional.empty());
        // Simulate TOCTOU drift: ag_toctou resolved to projectId=99 / projectCode="hr_system" at execution time
        RuntimeAgentExecutionView driftedExecView = new RuntimeAgentExecutionView(
                "ag_toctou", 99L, "hr_system", "toctou_bot", "TOCTOU Bot",
                null, "PROJECT", null, true, 200L, LocalDateTime.now(), LocalDateTime.now(), "STUDIO");
        when(contextResolver.resolve("ag_toctou")).thenReturn(Optional.of(new RuntimeAgentExecutionContext(
                driftedExecView, agentConfig(200L, "ag_toctou", "m-toctou", "{}"), List.of(), List.of(), List.of(), List.of(), null)));

        List<String> capturedToolErrors = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger guardTurn = new AtomicInteger(0);
        RuntimeModelServiceClient guardModel = req -> {
            int turn = guardTurn.getAndIncrement();
            // Capture tool failure blocks sent back to the model in messages
            req.getMessages().forEach(msg -> {
                if ("tool".equalsIgnoreCase(msg.getRole()) && msg.getContent() != null) {
                    capturedToolErrors.add(msg.getContent());
                }
            });
            return switch (turn) {
                case 0 -> new ModelChatResult(200, "ok", toolCalls(
                        toolCall("c1", "handoff_to_toctou_bot", Map.of("task", "try cross project"))));
                case 1 -> new ModelChatResult(200, "ok", toolCalls(
                        toolCall("c2", "record_supervisor_plan", Map.of(
                                "summary", "replan to inactive",
                                "steps", List.of("call inactive"),
                                "workflowToolNames", List.of("handoff_to_inactive_bot")))));
                case 2 -> new ModelChatResult(200, "ok", toolCalls(
                        toolCall("c3", "handoff_to_inactive_bot", Map.of("task", "try inactive"))));
                case 3 -> new ModelChatResult(200, "ok", toolCalls(
                        toolCall("c4", "record_supervisor_plan", Map.of(
                                "summary", "abandon failed handoffs",
                                "steps", List.of("explain blocked"),
                                "workflowToolNames", List.of()))));
                case 4 -> new ModelChatResult(200, "ok", toolCalls(
                        toolCall("c5", "begin_final_answer", Map.of("summary", "done"))));
                default -> new ModelChatResult(200, "ok", textData("移交目标已被安全阻断"));
            };
        };

        AgentScopeSupervisorRuntimeAdapter guardAdapter = newSupervisorAdapter(guardModel);
        ReflectionTestUtils.setField(guardAdapter, "agentHandoffService", handoffService);
        RuntimeAgentConfigSnapshot guardCallerCfg = agentConfig(101L, "ag_a", "m-guard",
                mapper.writeValueAsString(Map.of("handoffAgents", List.of("ag_toctou", "ag_inactive"))));

        guardAdapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agentA, guardCallerCfg, List.of(),
                Map.of("message", "test handoff blocks", "sessionId", "sess-handoff-guard"),
                null, null, null, vipUser, List.of(), null, List.of(), List.of()));

        assertTrue(capturedToolErrors.stream().anyMatch(s -> s.contains("AGENT_HANDOFF_CROSS_PROJECT_DENIED")),
                () -> "Expected AGENT_HANDOFF_CROSS_PROJECT_DENIED in tool results, got: " + capturedToolErrors);
        assertTrue(capturedToolErrors.stream().anyMatch(s -> s.contains("AGENT_HANDOFF_TARGET_INACTIVE")),
                () -> "Expected AGENT_HANDOFF_TARGET_INACTIVE in tool results, got: " + capturedToolErrors);

        // End-to-end runtime check 2: Live 3-hop chain A -> B -> C -> D succeeds up to MAX_HANDOFF_DEPTH=3,
        // while at D (chain=[ag_a, ag_b, ag_c, ag_d], size=4 > 3) handoff_to_agent_e is stripped from D's toolkit!
        RuntimeAgentConfigSnapshot cfgA = agentConfig(301L, "ag_a", "model-a",
                mapper.writeValueAsString(Map.of("handoffAgents", List.of("ag_b"))));
        RuntimeAgentConfigSnapshot cfgB = agentConfig(302L, "ag_b", "model-b",
                mapper.writeValueAsString(Map.of("handoffAgents", List.of("ag_a", "ag_c")))); // ag_a cycle must be stripped!
        RuntimeAgentConfigSnapshot cfgC = agentConfig(303L, "ag_c", "model-c",
                mapper.writeValueAsString(Map.of("handoffAgents", List.of("ag_d"))));
        RuntimeAgentConfigSnapshot cfgD = agentConfig(304L, "ag_d", "model-d",
                mapper.writeValueAsString(Map.of("handoffAgents", List.of("ag_e")))); // depth=3 reached -> stripped!

        when(contextResolver.resolve("ag_b")).thenReturn(Optional.of(execContext(agentB, cfgB)));
        when(contextResolver.resolve("ag_c")).thenReturn(Optional.of(execContext(agentC, cfgC)));
        when(contextResolver.resolve("ag_d")).thenReturn(Optional.of(execContext(agentD, cfgD)));
        when(contextResolver.resolve("ag_e")).thenReturn(Optional.of(execContext(agentE, agentConfig(305L, "ag_e", "model-e", "{}"))));

        Map<String, AtomicInteger> modelTurnsByAgent = Map.of(
                "model-a", new AtomicInteger(),
                "model-b", new AtomicInteger(),
                "model-c", new AtomicInteger(),
                "model-d", new AtomicInteger());
        List<String> modelDSystemPrompts = Collections.synchronizedList(new ArrayList<>());
        List<String> handoffEvents = Collections.synchronizedList(new ArrayList<>());

        RuntimeModelServiceClient chainModel = req -> {
            String modelId = req.getModelInstanceId();
            int turn = modelTurnsByAgent.get(modelId).getAndIncrement();
            if ("model-d".equals(modelId) && turn == 0) {
                req.getMessages().stream()
                        .filter(m -> "system".equalsIgnoreCase(m.getRole()))
                        .forEach(m -> modelDSystemPrompts.add(m.getContent()));
            }
            if ("model-d".equals(modelId)) {
                return turn == 0
                        ? new ModelChatResult(200, "ok", toolCalls(toolCall("d-fin", "begin_final_answer", Map.of())))
                        : new ModelChatResult(200, "ok", textData("LEAF_D_RESOLVED"));
            }
            String nextTool = switch (modelId) {
                case "model-a" -> "handoff_to_agent_b";
                case "model-b" -> "handoff_to_agent_c";
                case "model-c" -> "handoff_to_agent_d";
                default -> throw new IllegalStateException("Unexpected model: " + modelId);
            };
            return switch (turn) {
                case 0 -> new ModelChatResult(200, "ok", toolCalls(
                        toolCall(modelId + "-h", nextTool, Map.of("task", "delegate from " + modelId))));
                case 1 -> new ModelChatResult(200, "ok", toolCalls(
                        toolCall(modelId + "-f", "begin_final_answer", Map.of())));
                default -> new ModelChatResult(200, "ok", textData("DONE_VIA_" + modelId + "->LEAF_D_RESOLVED"));
            };
        };

        AgentScopeSupervisorRuntimeAdapter chainAdapter = newSupervisorAdapter(chainModel);
        ReflectionTestUtils.setField(chainAdapter, "agentHandoffService", handoffService);

        SupervisorRuntimeAdapter.SupervisorResult chainRes = chainAdapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agentA, cfgA, List.of(),
                        Map.of("message", "deep specialist task", "sessionId", "sess-chain-3"),
                        null,
                        (event, data) -> {
                            if ("agent.handoff".equals(event) && data instanceof Map<?, ?> map) {
                                handoffEvents.add(map.get("fromAgentId") + "->" + map.get("toAgentId") + "@d" + map.get("depth"));
                            }
                        },
                        null, vipUser, List.of(), null, List.of(), List.of()));

        assertTrue(chainRes.success(), () -> chainRes.code() + ": " + chainRes.answer());
        assertEquals(List.of("ag_a->ag_b@d1", "ag_b->ag_c@d2", "ag_c->ag_d@d3"), handoffEvents);
        assertFalse(modelDSystemPrompts.isEmpty());
        assertFalse(modelDSystemPrompts.get(0).contains("handoff_to_agent_e"),
                "At MAX_HANDOFF_DEPTH=3, leaf Agent D must have zero handoff tools exposed");
    }

    private AgentScopeSupervisorRuntimeAdapter newSupervisorAdapter(RuntimeModelServiceClient modelClient) {
        SupervisorExecutionTraceService traceService = mock(SupervisorExecutionTraceService.class);
        SupervisorExecutionTraceService.TraceHandle handle =
                new SupervisorExecutionTraceService.TraceHandle("trace-ext-1", "span-ext-1", 1L, LocalDateTime.now());
        when(traceService.begin(any(), any(), any(), any())).thenReturn(handle);
        when(traceService.begin(any(), any(), any(), any(), any())).thenReturn(handle);
        when(traceService.beginOrResume(any(), any(), any(), any())).thenReturn(handle);
        when(traceService.beginOrResume(any(), any(), any(), any(), any())).thenReturn(handle);
        when(traceService.resume(any())).thenReturn(handle);

        SupervisorToolPolicyService policy = new SupervisorToolPolicyService(
                mock(RuntimeGuardDecisionWriter.class),
                mock(SupervisorApprovalInteractionService.class),
                mapper);
        AgentScopeSupervisorRuntimeAdapter adapter = new AgentScopeSupervisorRuntimeAdapter(
                modelClient,
                null,
                null,
                new RuntimeWorkflowExecutionReader(
                        mock(RuntimeWorkflowDefinitionMapper.class),
                        mock(RuntimeWorkflowVersionMapper.class)),
                mock(RuntimeGraphSpecExecutor.class),
                mock(RuntimeWorkflowInteractionSessionService.class),
                RuntimeSessionMemoryService.transientOnly(),
                policy,
                traceService,
                mapper, null, null);
        adapter.setBusinessMethodRiskGuard(mock(SupervisorBusinessMethodRiskGuard.class));
        return adapter;
    }

    private static RuntimeAgentView agentView(String id,
                                              Long projectId,
                                              String projectCode,
                                              String slug,
                                              String name,
                                              boolean enabled) {
        return new RuntimeAgentView(
                id, projectId, projectCode, slug, name, name + " specialist",
                "PROJECT", null, enabled,
                1L, 1L, 1, "ACTIVE", "AGENTSCOPE", 0,
                LocalDateTime.now(), LocalDateTime.now(), null, null, null, null, null);
    }

    private static RuntimeAgentConfigSnapshot agentConfig(Long configId,
                                                          String agentId,
                                                          String modelInstanceId,
                                                          String configJson) {
        return RuntimeAgentConfigSnapshot.builder()
                .id(configId)
                .agentId(agentId)
                .versionNo(1)
                .systemPrompt("你是企业专职助手")
                .modelInstanceId(modelInstanceId)
                .maxPlanSteps(6)
                .maxWorkflowCalls(4)
                .maxReplans(2)
                .totalTimeoutMs(15_000)
                .workflowTimeoutMs(5_000)
                .pageBridgeTimeoutMs(2_000)
                .parallelReadOnly(false)
                .policyProfile("DEV_ALLOW_ALL")
                .toolCatalogMode("ALLOW_LIST")
                .configJson(configJson)
                .build();
    }

    private static RuntimeAgentExecutionContext execContext(RuntimeAgentView view, RuntimeAgentConfigSnapshot cfg) {
        RuntimeAgentExecutionView execView = new RuntimeAgentExecutionView(
                view.id(), view.projectId(), view.projectCode(), view.keySlug(), view.name(),
                view.description(), view.visibility(), view.allowedRolesJson(), view.enabled(),
                cfg.getId(), LocalDateTime.now(), LocalDateTime.now(), "STUDIO");
        return new RuntimeAgentExecutionContext(execView, cfg, List.of(), List.of(), List.of(), List.of(), null);
    }

    private static ModelChatData textData(String content) {
        return new ModelChatData(content, "test-model", "test-provider",
                new ModelUsage(5, 5, 10), null, null, "stop");
    }

    @SafeVarargs
    private final ModelChatData toolCalls(Map<String, Object>... calls) {
        return new ModelChatData(null, "test-model", "test-provider",
                new ModelUsage(5, 5, 10), null, mapper.valueToTree(List.of(calls)), "tool_calls");
    }

    private Map<String, Object> toolCall(String id, String name, Map<String, Object> args) {
        try {
            return Map.of(
                    "id", id,
                    "type", "function",
                    "function", Map.of("name", name, "arguments", mapper.writeValueAsString(args)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
