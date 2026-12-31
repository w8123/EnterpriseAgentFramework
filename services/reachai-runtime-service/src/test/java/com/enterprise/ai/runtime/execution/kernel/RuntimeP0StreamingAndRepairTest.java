package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.client.capability.CapabilityResponses;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelUsage;
import com.enterprise.ai.runtime.client.model.RuntimeModelStreamHttpClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RuntimeP0StreamingAndRepairTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void agentToolsLoopStreamsToolCallsProgressReasoningAndFinalAnswerDeltas() throws Exception {
        RuntimeModelServiceClient modelClient = mock(RuntimeModelServiceClient.class);
        RuntimeCapabilityCatalogClient capabilityClient = mock(RuntimeCapabilityCatalogClient.class);
        RuntimeControlCatalogClient controlClient = mock(RuntimeControlCatalogClient.class);

        when(capabilityClient.getToolDefinition("orders:query")).thenReturn(Map.of(
                "qualifiedName", "orders:query",
                "name", "query",
                "sideEffect", "READ",
                "status", "ENABLED"));
        when(capabilityClient.invokeTool(eq("orders:query"), any())).thenAnswer(
                CapabilityResponses.returning(Map.of("orderId", "ORD-99", "refundAmount", 128.5)));

        AtomicInteger streamTurn = new AtomicInteger(0);
        RuntimeModelStreamHttpClient fakeStreamClient = new RuntimeModelStreamHttpClient(objectMapper, "http://localhost:18601") {
            @Override
            public void streamChatEvents(ModelChatRequest request, Consumer<ModelStreamEventDto> onEvent,
                                         com.enterprise.ai.runtime.client.model.ModelStreamSubscription subscription) {
                int turn = streamTurn.incrementAndGet();
                if (turn == 1) {
                    ModelStreamEventDto r1 = new ModelStreamEventDto();
                    r1.type = "reasoning.delta";
                    r1.text = "先查订单...";
                    onEvent.accept(r1);

                    ModelStreamEventDto tc1 = new ModelStreamEventDto();
                    tc1.type = "tool_call.delta";
                    tc1.toolCall = new ToolCallDeltaDto();
                    tc1.toolCall.index = 0;
                    tc1.toolCall.id = "call_1";
                    tc1.toolCall.type = "function";
                    tc1.toolCall.name = "orders_query";
                    tc1.toolCall.arguments = "{\"orderId\":";
                    onEvent.accept(tc1);

                    ModelStreamEventDto tc2 = new ModelStreamEventDto();
                    tc2.type = "tool_call.delta";
                    tc2.toolCall = new ToolCallDeltaDto();
                    tc2.toolCall.index = 0;
                    tc2.toolCall.arguments = "\"ORD-99\"}";
                    onEvent.accept(tc2);

                    ModelStreamEventDto done1 = new ModelStreamEventDto();
                    done1.type = "completed";
                    done1.finishReason = "tool_calls";
                    onEvent.accept(done1);
                } else {
                    ModelStreamEventDto c1 = new ModelStreamEventDto();
                    c1.type = "content.delta";
                    c1.text = "可退金额：";
                    onEvent.accept(c1);

                    ModelStreamEventDto c2 = new ModelStreamEventDto();
                    c2.type = "content.delta";
                    c2.text = "128.5 元";
                    onEvent.accept(c2);

                    ModelStreamEventDto usage = new ModelStreamEventDto();
                    usage.type = "usage";
                    usage.usage = Map.of("promptTokens", 30, "completionTokens", 12, "totalTokens", 42);
                    onEvent.accept(usage);

                    ModelStreamEventDto done2 = new ModelStreamEventDto();
                    done2.type = "completed";
                    done2.finishReason = "stop";
                    onEvent.accept(done2);
                }
            }
        };

        RuntimeGraphSpecExecutionEngine engine = new RuntimeGraphSpecExecutionEngine(
                objectMapper, modelClient, capabilityClient, controlClient);
        engine.setModelStreamClient(fakeStreamClient);

        List<String> contentDeltas = new ArrayList<>();
        List<String> reasoningDeltas = new ArrayList<>();
        List<Map<String, Object>> progressEvents = new ArrayList<>();

        RuntimeGraphSpecExecutionEventSink sink = new RuntimeGraphSpecExecutionEventSink() {
            @Override
            public void onNodeDelta(String nodeId, String nodeType, String text, Map<String, Object> safePayload) {
                contentDeltas.add(text);
            }

            @Override
            public void onNodeReasoningDelta(String nodeId, String nodeType, String text, Map<String, Object> safePayload) {
                reasoningDeltas.add(text);
            }

            @Override
            public void onNodeProgress(String nodeId, String nodeType, Map<String, Object> safePayload) {
                progressEvents.add(safePayload);
            }
        };

        String graphJson = objectMapper.writeValueAsString(Map.of(
                "schemaVersion", 2,
                "entryNodeId", "agent_llm",
                "exitNodeIds", List.of("agent_llm"),
                "nodes", List.of(Map.of(
                        "id", "agent_llm",
                        "type", "LLM",
                        "config", Map.of(
                                "modelInstanceId", "m-1",
                                "messages", java.util.List.of(Map.of("role", "user", "content", "查询 ORD-99 可退金额")),
                                "streamReasoning", true,
                                "agentTools", List.of("orders:query"),
                                "maxToolIterations", 3))),
                "edges", List.of()));

        RuntimeGraphSpecExecutionResult result = engine.execute(
                graphJson,
                Map.of("input", "查询 ORD-99"),
                sink,
                RuntimeGraphSpecExecutionCancellation.none(),
                WorkflowExecutionIdentity.fromAgent("default", 1L, "orders", "emp-1"));

        assertTrue(result.success(), result.answer());
        assertEquals("可退金额：128.5 元", result.answer());
        assertEquals(List.of("可退金额：", "128.5 元"), contentDeltas);
        assertEquals(List.of("先查订单..."), reasoningDeltas);
        assertEquals(2, progressEvents.size());
        assertEquals("tool_call.started", progressEvents.get(0).get("phase"));
        assertEquals("tool_call.completed", progressEvents.get(1).get("phase"));
        assertEquals("SUCCESS", progressEvents.get(1).get("status"));
        verifyNoInteractions(modelClient); // Stream client handled both turns without falling back to sync chat
    }

    @Test
    void structuredOutputAutomaticallyRepairsInvalidJsonAndEmitsProgress() throws Exception {
        RuntimeModelServiceClient modelClient = mock(RuntimeModelServiceClient.class);
        when(modelClient.chat(any()))
                .thenReturn(new ModelChatResult(200, "ok",
                        new ModelChatData("{\"summary\":\"missing amount\"}", "m", "p",
                                new ModelUsage(10, 5, 15), null, null, "stop")))
                .thenReturn(new ModelChatResult(200, "ok",
                        new ModelChatData("{\"summary\":\"退款完成\",\"amount\":99.0}", "m", "p",
                                new ModelUsage(20, 8, 28), null, null, "stop")));

        RuntimeGraphSpecExecutionEngine engine = new RuntimeGraphSpecExecutionEngine(
                objectMapper, modelClient, null, null);

        List<Map<String, Object>> progressEvents = new ArrayList<>();
        RuntimeGraphSpecExecutionEventSink sink = new RuntimeGraphSpecExecutionEventSink() {
            @Override
            public void onNodeProgress(String nodeId, String nodeType, Map<String, Object> safePayload) {
                progressEvents.add(safePayload);
            }
        };

        String graphJson = objectMapper.writeValueAsString(Map.of(
                "schemaVersion", 2,
                "entryNodeId", "extract_llm",
                "exitNodeIds", List.of("extract_llm"),
                "nodes", List.of(Map.of(
                        "id", "extract_llm",
                        "type", "LLM",
                        "config", Map.of(
                                "modelInstanceId", "m-1",
                                "messages", java.util.List.of(Map.of("role", "user", "content", "总结退款")),
                                "structuredOutput", true,
                                "strictJsonSchema", true,
                                "outputSchema", List.of(
                                        Map.of("name", "summary", "type", "string", "required", true),
                                        Map.of("name", "amount", "type", "number", "required", true))))),
                "edges", List.of()));

        RuntimeGraphSpecExecutionResult result = engine.execute(
                graphJson, Map.of("input", "test"), sink, RuntimeGraphSpecExecutionCancellation.none());

        assertTrue(result.success(), result.answer());
        assertEquals(1, result.metadata().get("schemaRepairAttempts"));
        @SuppressWarnings("unchecked")
        Map<String, Object> structured = (Map<String, Object>) result.metadata().get("structuredOutput");
        assertEquals("退款完成", structured.get("summary"));
        assertEquals(99.0, ((Number) structured.get("amount")).doubleValue(), 0.001);
        assertEquals(1, progressEvents.size());
        assertEquals("schema_repair.retry", progressEvents.get(0).get("phase"));
        verify(modelClient, times(2)).chat(any());
    }

    @Test
    void codeNodeEmitsCustomProgressEventsAndStripsReservedProgressKey() throws Exception {
        RuntimeGraphSpecExecutionEngine engine = new RuntimeGraphSpecExecutionEngine(
                objectMapper, mock(RuntimeModelServiceClient.class), null, null);
        List<Map<String, Object>> progressEvents = new ArrayList<>();
        RuntimeGraphSpecExecutionEventSink sink = new RuntimeGraphSpecExecutionEventSink() {
            @Override
            public void onNodeProgress(String nodeId, String nodeType, Map<String, Object> safePayload) {
                progressEvents.add(safePayload);
            }
        };

        String graphJson = objectMapper.writeValueAsString(Map.of(
                "schemaVersion", 2,
                "entryNodeId", "js_step",
                "exitNodeIds", List.of("js_step"),
                "nodes", List.of(Map.of(
                        "id", "js_step",
                        "type", "CODE",
                        "config", Map.of(
                                "language", "javascript",
                                "code", "function main(inputs) { return { total: 3, __progress: ['step-1', { step: 2, pct: 100 }] }; }",
                                "outputs", Map.of("total", "number")))),
                "edges", List.of()));

        RuntimeGraphSpecExecutionResult result = engine.execute(
                graphJson, Map.of(), sink, RuntimeGraphSpecExecutionCancellation.none());

        assertTrue(result.success(), result.answer());
        @SuppressWarnings("unchecked")
        Map<String, Object> structured = (Map<String, Object>) result.metadata().get("structuredOutput");
        assertFalse(structured.containsKey("__progress"));
        assertEquals(3, ((Number) structured.get("total")).intValue());
        assertEquals(2, progressEvents.size());
        assertEquals("step-1", progressEvents.get(0).get("message"));
        assertEquals(100, ((Number) progressEvents.get(1).get("pct")).intValue());
    }

    @Test
    void reviewEditInteractionPrefillsUpstreamValuesAcceptsEditsAndRoutesRejectSafely() throws Exception {
        RuntimeGraphSpecExecutionEngine engine = new RuntimeGraphSpecExecutionEngine(
                objectMapper, mock(RuntimeModelServiceClient.class), null, null);
        String graphJson = objectMapper.writeValueAsString(Map.of(
                "schemaVersion", 2,
                "entryNodeId", "review_draft",
                "exitNodeIds", List.of("approved_ans", "rejected_ans"),
                "nodes", List.of(
                        Map.of("id", "review_draft", "type", "INTERACTION", "config", Map.of(
                                "interactionType", "REVIEW_EDIT",
                                "title", "审阅退款金额",
                                "dataExpression", "params.aiDraft",
                                "outputAlias", "reviewed",
                                "fields", List.of(
                                        Map.of("key", "orderId", "type", "string", "required", true),
                                        Map.of("key", "refundAmount", "type", "number", "required", true)))),
                        Map.of("id", "approved_ans", "type", "ANSWER", "config", Map.of(
                                "template", "OK:{{ var.reviewed.orderId }}={{ var.reviewed.refundAmount }}")),
                        Map.of("id", "rejected_ans", "type", "ANSWER", "config", Map.of(
                                "template", "REJECTED:{{ var.reviewed.action }}"))),
                "edges", List.of(
                        Map.of("from", "review_draft", "to", "approved_ans", "condition", "always"),
                        Map.of("from", "review_draft", "to", "rejected_ans", "condition", "route:reject"))));

        RuntimeGraphSpecExecutionResult paused = engine.execute(
                graphJson, Map.of("aiDraft", Map.of("orderId", "ORD-77", "refundAmount", 50.0)));
        assertTrue(paused.isWaitingUser());
        @SuppressWarnings("unchecked")
        Map<String, Object> uiReq = (Map<String, Object>) paused.uiRequest();
        @SuppressWarnings("unchecked")
        Map<String, Object> prefilled = (Map<String, Object>) uiReq.get("prefilled");
        assertEquals("ORD-77", prefilled.get("orderId"));
        assertEquals(50.0, ((Number) prefilled.get("refundAmount")).doubleValue(), 0.001);

        // Resume with edited values -> follows submit / always edge to approved_ans
        Map<String, Object> submitState = new java.util.LinkedHashMap<>(paused.resumeCheckpoint());
        submitState.put("__interactionResume", Map.of(
                "interactionId", paused.interactionId(),
                "nodeId", "review_draft",
                "action", "submit",
                "values", Map.of("orderId", "ORD-77", "refundAmount", 42.5)));
        RuntimeGraphSpecExecutionResult edited = engine.executeFromNode(graphJson, submitState, "review_draft");
        assertTrue(edited.success(), edited.answer());
        assertEquals("OK:ORD-77=42.5", edited.answer());

        // Resume with reject (even without filling required fields!) -> strictly follows route:reject, never falls through always
        Map<String, Object> rejectState = new java.util.LinkedHashMap<>(paused.resumeCheckpoint());
        rejectState.put("__interactionResume", Map.of(
                "interactionId", paused.interactionId(),
                "nodeId", "review_draft",
                "action", "reject",
                "values", Map.of()));
        RuntimeGraphSpecExecutionResult rejected = engine.executeFromNode(graphJson, rejectState, "review_draft");
        assertTrue(rejected.success(), rejected.answer());
        assertEquals("REJECTED:reject", rejected.answer());
    }
}
