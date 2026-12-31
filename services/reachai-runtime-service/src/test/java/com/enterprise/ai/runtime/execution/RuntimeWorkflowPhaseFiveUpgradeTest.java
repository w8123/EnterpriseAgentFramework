package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.CapabilityInvocationResponse;
import com.enterprise.ai.common.capability.CapabilityInvocationStatus;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelUsage;
import com.enterprise.ai.runtime.execution.kernel.RuntimeDebugPinSupport;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.workflow.RuntimeSdkWorkflowHotTuneSupport;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowEditingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeWorkflowPhaseFiveUpgradeTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void debugPinSkipsRealLlmOnlyInUntrustedDebugAndIsStrippedInProductionIdentity() {
        AtomicInteger modelCalls = new AtomicInteger();
        RuntimeModelServiceClient modelClient = req -> {
            modelCalls.incrementAndGet();
            return new ModelChatResult(200, "ok",
                    new ModelChatData("REAL_LLM_REPLY", "gpt-4o", "openai", null, null, null, "stop"));
        };
        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, modelClient,
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);

        String graph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "llm_1",
                  "exitNodeIds": ["ans"],
                  "nodes": [
                    {"id": "llm_1", "type": "LLM", "config": {"modelInstanceId": "m-1", "messages":[{"role":"user","content":"Hi {{ params.user }}"}]}},
                    {"id": "ans", "type": "ANSWER", "config": {"template": "OUT={{ nodeOutput.llm_1.summary }}|U={{ params.user }}"}}
                  ],
                  "edges": [{"from": "llm_1", "to": "ans", "condition": "always"}]
                }
                """;

        // 1) In DEBUG_UNTRUSTED run: pinned output skips real model call completely + variable override applies.
        Map<String, Object> debugCtx = new LinkedHashMap<>();
        debugCtx.put("params", Map.of("user", "old"));
        RuntimeDebugPinSupport.applySafeVariableOverrides(debugCtx, Map.of("params.user", "alice", "traceId", "spoofed"));
        RuntimeDebugPinSupport.bindPinnedOutputs(debugCtx, Map.of("llm_1", Map.of("summary", "PINNED_OK")));

        RuntimeGraphSpecExecutionResult debugRes = executor.execute(graph, debugCtx, WorkflowExecutionIdentity.untrustedDebug());
        assertTrue(debugRes.success(), debugRes.answer());
        assertEquals("OUT=PINNED_OK|U=alice", debugRes.answer());
        assertEquals(0, modelCalls.get(), "Pinned node must never invoke real modelClient");
        assertFalse(debugRes.resumeCheckpoint().containsKey(RuntimeDebugPinSupport.CONTEXT_KEY));

        // 2) In production project identity: pinned outputs are unconditionally stripped!
        Map<String, Object> prodCtx = new LinkedHashMap<>();
        prodCtx.put("params", Map.of("user", "bob"));
        RuntimeDebugPinSupport.bindPinnedOutputs(prodCtx, Map.of("llm_1", Map.of("summary", "FORGED_PIN")));
        WorkflowExecutionIdentity prodId = WorkflowExecutionIdentity.fromProjectWorkflowApi("erp", 10L, "erp", "project:erp");
        RuntimeGraphSpecExecutionResult prodRes = executor.execute(graph, prodCtx, prodId);
        assertTrue(prodRes.success(), prodRes.answer());
        assertEquals(1, modelCalls.get(), "Production identity must ignore/strip debug pins and invoke real LLM");
    }

    @Test
    @SuppressWarnings("unchecked")
    void llmBoundedToolLoopEnforcesAllowlistInvokesReadOnlyCapabilityAndAccumulatesUsage() throws Exception {
        List<ModelChatRequest> capturedModelReqs = new ArrayList<>();
        AtomicInteger turn = new AtomicInteger();
        JsonNode turn1ToolCalls = objectMapper.readTree("""
                [
                  {"id":"call_1","type":"function","function":{"name":"erp_order_query","arguments":"{\\"orderId\\":\\"ORD-88\\"}"}},
                  {"id":"call_2","type":"function","function":{"name":"erp_order_cancel","arguments":"{\\"orderId\\":\\"ORD-88\\"}"}},
                  {"id":"call_3","type":"function","function":{"name":"unlisted_delete","arguments":"{}"}}
                ]
                """);

        RuntimeModelServiceClient modelClient = req -> {
            capturedModelReqs.add(req);
            if (turn.getAndIncrement() == 0) {
                return new ModelChatResult(200, "ok", new ModelChatData(
                        "", "gpt-4o", "openai", new ModelUsage(20, 10, 30), null, turn1ToolCalls, "tool_calls"));
            }
            return new ModelChatResult(200, "ok", new ModelChatData(
                    "订单 ORD-88 已发货", "gpt-4o", "openai", new ModelUsage(40, 15, 55), null, null, "stop"));
        };

        RuntimeCapabilityCatalogClient capClient = mock(RuntimeCapabilityCatalogClient.class);
        when(capClient.getToolDefinition("erp:order.query"))
                .thenReturn(Map.of("qualifiedName", "erp:order.query", "sideEffect", "READ_ONLY"));
        when(capClient.getToolDefinition("erp:order.cancel"))
                .thenReturn(Map.of("qualifiedName", "erp:order.cancel", "sideEffect", "WRITE"));
        List<String> invokedQualifiedNames = new ArrayList<>();
        List<Map<String, Object>> capturedInputs = new ArrayList<>();
        when(capClient.invokeTool(any(), any())).thenAnswer(inv -> {
            String qn = inv.getArgument(0);
            Map<String, Object> req = inv.getArgument(1);
            invokedQualifiedNames.add(qn);
            capturedInputs.add((Map<String, Object>) req.get("input"));
            return new CapabilityInvocationResponse(
                    CapabilityInvocationRequest.CONTRACT_VERSION,
                    "inv-1", qn, "order_query", "查询订单",
                    CapabilityInvocationStatus.SUCCEEDED, true,
                    Map.of("orderId", "ORD-88", "status", "SHIPPED"),
                    "OK", "ok", CapabilityInvocationFailureCategory.NONE, false, 12L, 1, null, Map.of());
        });

        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, modelClient, capClient, mock(RuntimeControlCatalogClient.class), null, null, null);

        String graph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "agent_llm",
                  "exitNodeIds": ["agent_llm"],
                  "nodes": [
                    {
                      "id": "agent_llm",
                      "type": "LLM",
                      "config": {
                        "modelInstanceId": "m-1",
                        "messages":[{"role":"user","content":"查询订单 ORD-88 状态"}],
                        "agentTools": ["erp:order.query", "erp:order.cancel"],
                        "maxToolIterations": 3
                      }
                    }
                  ],
                  "edges": []
                }
                """;

        RuntimeGraphSpecExecutionResult res = executor.execute(graph, Map.of());
        assertTrue(res.success(), res.answer());
        assertEquals("订单 ORD-88 已发货", res.answer());
        assertEquals(2, capturedModelReqs.size());
        assertEquals(List.of("erp:order.query"), invokedQualifiedNames);
        assertEquals(List.of(Map.of("orderId", "ORD-88")), capturedInputs);

        Map<String, Object> loopTrace = (Map<String, Object>) res.metadata().get("toolLoopTrace");
        assertNotNull(loopTrace);
        assertEquals(2, loopTrace.get("iterations"));
        assertEquals(3, loopTrace.get("toolCallCount"));
        assertEquals(Boolean.TRUE, loopTrace.get("readOnlyEnforced"));
        List<Map<String, Object>> calls = (List<Map<String, Object>>) loopTrace.get("toolCalls");
        assertEquals("SUCCESS", calls.get(0).get("status"));
        assertEquals("FAILED", calls.get(1).get("status"));
        assertEquals("EVAL_SIDE_EFFECT_BLOCKED", calls.get(1).get("code"));
        assertEquals("DENIED_NOT_IN_ALLOWLIST", calls.get(2).get("status"));

        ModelUsage usage = (ModelUsage) res.metadata().get("usage");
        assertEquals(85, usage.getTotalTokens());
    }

    @Test
    @SuppressWarnings("unchecked")
    void llmToolLoopPassesLiteralArgsWithoutExpandingMustacheTemplates() throws Exception {
        AtomicInteger turn = new AtomicInteger();
        JsonNode toolCalls = objectMapper.readTree("""
                [
                  {"id":"call_1","type":"function","function":{"name":"erp_order_query","arguments":"{\\"orderId\\":\\"{{ params.secret }}\\"}"}}
                ]
                """);
        RuntimeModelServiceClient modelClient = req -> {
            if (turn.getAndIncrement() == 0) {
                return new ModelChatResult(200, "ok", new ModelChatData(
                        "", "gpt-4o", "openai", new ModelUsage(10, 5, 15), null, toolCalls, "tool_calls"));
            }
            return new ModelChatResult(200, "ok", new ModelChatData(
                    "done", "gpt-4o", "openai", new ModelUsage(10, 5, 15), null, null, "stop"));
        };
        RuntimeCapabilityCatalogClient capClient = mock(RuntimeCapabilityCatalogClient.class);
        when(capClient.getToolDefinition("erp:order.query"))
                .thenReturn(Map.of("qualifiedName", "erp:order.query", "sideEffect", "READ_ONLY"));
        List<Map<String, Object>> capturedInputs = new ArrayList<>();
        when(capClient.invokeTool(any(), any())).thenAnswer(inv -> {
            Map<String, Object> req = inv.getArgument(1);
            capturedInputs.add((Map<String, Object>) req.get("input"));
            return new CapabilityInvocationResponse(
                    CapabilityInvocationRequest.CONTRACT_VERSION,
                    "inv-literal", inv.getArgument(0), "order_query", "查询订单",
                    CapabilityInvocationStatus.SUCCEEDED, true, Map.of("ok", true),
                    "OK", "ok", CapabilityInvocationFailureCategory.NONE, false, 5L, 1, null, Map.of());
        });

        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, modelClient, capClient, mock(RuntimeControlCatalogClient.class), null, null, null);
        String graph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "agent_llm",
                  "exitNodeIds": ["agent_llm"],
                  "nodes": [
                    {
                      "id": "agent_llm",
                      "type": "LLM",
                      "config": {
                        "modelInstanceId": "m-1",
                        "messages":[{"role":"user","content":"查询订单"}],
                        "agentTools": ["erp:order.query"]
                      }
                    }
                  ],
                  "edges": []
                }
                """;

        RuntimeGraphSpecExecutionResult res = executor.execute(graph, Map.of("params", Map.of("secret", "TOP_SECRET")));
        assertTrue(res.success(), res.answer());
        assertEquals(List.of(Map.of("orderId", "{{ params.secret }}")), capturedInputs);
    }

    @Test
    void sdkHotTuneAllowsSafeParamsRejectsProtectedFieldsAndSurvivesSdkSync() throws Exception {
        String baseGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "fetch",
                  "exitNodeIds": ["reply"],
                  "nodes": [
                    {"id": "fetch", "type": "TOOL", "ref": {"qualifiedName": "erp:order.query"}, "config": {"inputMapping": {"id": "{{ params.id }}"}}},
                    {"id": "llm_1", "type": "LLM", "config": {"modelInstanceId": "m-locked", "messages":[{"role":"user","content":"旧提示词"}], "modelParams":{"temperature": 0.7}}},
                    {"id": "reply", "type": "ANSWER", "config": {"template": "结果：{{ nodeOutput.llm_1 }}"}}
                  ],
                  "edges": [
                    {"from": "fetch", "to": "llm_1", "condition": "always"},
                    {"from": "llm_1", "to": "reply", "condition": "always"}
                  ]
                }
                """;

        // 1) Safe prompt + temperature + template tuning succeeds while keeping modelInstanceId & skeleton intact.
        String tuned = RuntimeSdkWorkflowHotTuneSupport.validateAndApply(baseGraph, Map.of(
                "llm_1", Map.of("userPrompt", "新运营提示词", "temperature", 0.2),
                "reply", Map.of("template", "【客服回复】{{ nodeOutput.llm_1 }}")), objectMapper);
        assertTrue(tuned.contains("新运营提示词"));
        assertTrue(tuned.contains("m-locked"));
        assertTrue(tuned.contains("【客服回复】"));

        // 2) Modifying modelInstanceId or TOOL node is strictly forbidden.
        var modelBlocked = assertThrows(RuntimeWorkflowEditingException.class, () ->
                RuntimeSdkWorkflowHotTuneSupport.validateAndApply(baseGraph,
                        Map.of("llm_1", Map.of("modelInstanceId", "other-model")), objectMapper));
        assertEquals("SDK_HOT_TUNE_FIELD_FORBIDDEN", modelBlocked.getCode());

        var toolBlocked = assertThrows(RuntimeWorkflowEditingException.class, () ->
                RuntimeSdkWorkflowHotTuneSupport.validateAndApply(baseGraph,
                        Map.of("fetch", Map.of("arguments", Map.of("id", "hack"))), objectMapper));
        assertEquals("SDK_HOT_TUNE_NODE_FORBIDDEN", toolBlocked.getCode());

        // 3) Reapplying overrides onto a new SDK revision keeps surviving nodes and drops removed ones.
        var reapplied = RuntimeSdkWorkflowHotTuneSupport.reapplySurvivingOverrides(baseGraph, Map.of(
                "llm_1", Map.of("userPrompt", "保留热调提示词"),
                "removed_node", Map.of("template", "stale")), objectMapper);
        assertTrue(reapplied.effectiveGraphSpecJson().contains("保留热调提示词"));
        assertEquals(1, reapplied.survivingOverrides().size());
        assertTrue(reapplied.survivingOverrides().containsKey("llm_1"));

        // 4) Out-of-range numeric values are rejected, and similarityThreshold reaches the retrieval config.
        var badTemp = assertThrows(RuntimeWorkflowEditingException.class, () ->
                RuntimeSdkWorkflowHotTuneSupport.validateAndApply(baseGraph,
                        Map.of("llm_1", Map.of("temperature", 3.5)), objectMapper));
        assertEquals("SDK_HOT_TUNE_VALUE_INVALID", badTemp.getCode());

        String kbGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "kb_1",
                  "exitNodeIds": ["kb_1"],
                  "nodes": [
                    {"id": "kb_1", "type": "KNOWLEDGE_RETRIEVAL", "config": {"evidencePolicy":"OPTIONAL","knowledgeBaseCodes": ["policy"], "topK": 5}}
                  ],
                  "edges": []
                }
                """;
        String kbTuned = RuntimeSdkWorkflowHotTuneSupport.validateAndApply(kbGraph,
                Map.of("kb_1", Map.of("topK", 8, "similarityThreshold", 0.65)), objectMapper);
        var kbNode = objectMapper.readTree(kbTuned).at("/nodes/0/config");
        assertEquals(8, kbNode.path("topK").asInt());
        assertFalse(kbNode.has("knowledgeConfig"));
        assertEquals(0.65, kbNode.path("similarityThreshold").asDouble(), 0.0001);
    }

    @Test
    void debugPinWorksInsideImplicitDagFanOutBranch() {
        AtomicInteger modelCalls = new AtomicInteger();
        RuntimeModelServiceClient modelClient = req -> {
            modelCalls.incrementAndGet();
            return new ModelChatResult(200, "ok",
                    new ModelChatData("REAL_BRANCH_B", "gpt-4o", "openai", null, null, null, "stop"));
        };
        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, modelClient,
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);
        String graph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "start",
                  "exitNodeIds": ["ans"],
                  "nodes": [
                    {"id": "start", "type": "USER_INPUT", "config": {"fields": [{"name": "q", "type": "string"}]}},
                    {"id": "branch_a", "type": "LLM", "config": {"modelInstanceId": "m-1", "messages":[{"role":"user","content":"A={{ params.q }}"}]}},
                    {"id": "branch_b", "type": "LLM", "config": {"modelInstanceId": "m-1", "messages":[{"role":"user","content":"B={{ params.q }}"}]}},
                    {"id": "ans", "type": "ANSWER", "config": {"template": "A={{ nodeOutput.branch_a.val }}|B={{ nodeOutput.branch_b }}"}}
                  ],
                  "edges": [
                    {"from": "start", "to": "branch_a", "condition": "always"},
                    {"from": "start", "to": "branch_b", "condition": "always"},
                    {"from": "branch_a", "to": "ans", "condition": "always"},
                    {"from": "branch_b", "to": "ans", "condition": "always"}
                  ]
                }
                """;
        Map<String, Object> ctx = new LinkedHashMap<>();
        ctx.put("params", Map.of("q", "hello"));
        RuntimeDebugPinSupport.bindPinnedOutputs(ctx, Map.of("branch_a", Map.of("val", "PINNED_A")));
        RuntimeGraphSpecExecutionResult res = executor.execute(graph, ctx, WorkflowExecutionIdentity.untrustedDebug());
        assertTrue(res.success(), res.answer());
        assertEquals("A=PINNED_A|B=REAL_BRANCH_B", res.answer());
        assertEquals(1, modelCalls.get(), "Only unpinned branch_b should call modelClient");
    }

    @Test
    void ifElseNullOrderingComparisonIsFalseAndSupportsVariableValueAliases() {
        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper,
                req -> new ModelChatResult(200, "ok", new ModelChatData("ok", "m", "openai", null, null, null, "stop")),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);
        String graph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "cond",
                  "exitNodeIds": ["high", "else_ans"],
                  "nodes": [
                    {"id": "cond", "type": "IF_ELSE", "config": {
                      "conditionGroups": [
                        {"id": "high", "logic": "AND", "conditions": [
                          {"left": "{{ params.amount }}", "operator": "gte", "right": 1000}
                        ]}
                      ],
                      "defaultRoute": "else"
                    }},
                    {"id": "high", "type": "ANSWER", "config": {"template": "HIGH"}},
                    {"id": "else_ans", "type": "ANSWER", "config": {"template": "ELSE"}}
                  ],
                  "edges": [
                    {"from": "cond", "to": "high", "condition": "route:high"},
                    {"from": "cond", "to": "else_ans", "condition": "route:else"}
                  ]
                }
                """;
        // Missing/null amount must NOT match gte 1000
        RuntimeGraphSpecExecutionResult nullRes = executor.execute(graph, Map.of("params", Map.of()));
        assertTrue(nullRes.success(), nullRes.answer());
        assertEquals("ELSE", nullRes.answer());

        // Numeric match using variable/value aliases works
        RuntimeGraphSpecExecutionResult highRes = executor.execute(graph, Map.of("params", Map.of("amount", 1500)));
        assertTrue(highRes.success(), highRes.answer());
        assertEquals("HIGH", highRes.answer());
    }
}
