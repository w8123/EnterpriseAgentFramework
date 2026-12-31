package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.ModelStreamSubscription;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.client.model.RuntimeModelStreamHttpClient;
import com.enterprise.ai.runtime.trace.usage.RuntimeModelUsageRecorder;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeWorkflowPhaseOneUpgradeTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void llmStructuredOutputValidatesSchemaInjectsContextVariablesAndFeedsDownstream() throws Exception {
        RuntimeModelServiceClient modelClient = mock(RuntimeModelServiceClient.class);
        ModelChatData data = new ModelChatData();
        data.setContent("```json\n{\"priority\": 2, \"summary\": \"urgent ticket\", \"tags\": [\"vip\", \"billing\"]}\n```");
        data.setModel("gpt-4o");
        when(modelClient.chat(any())).thenReturn(new ModelChatResult(200, "ok", data));

        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, modelClient,
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);

        Map<String, Object> graph = Map.of(
                "schemaVersion", 2,
                "entryNodeId", "prep",
                "exitNodeIds", List.of("ans"),
                "nodes", List.of(
                        Map.of("id", "prep", "type", "VARIABLE_ASSIGN", "config", Map.of(
                                "assignments", Map.of("customer_tier", "PLATINUM"))),
                        Map.of("id", "llm_1", "type", "LLM", "config", Map.of(
                                "modelInstanceId", "m-1",
                                "outputAlias", "triage",
                                "messages", java.util.List.of(Map.of("role", "system", "content", "Classify tickets"), Map.of("role", "user", "content", "Ticket: {{ input }}")),
                                "contextVariables", List.of("input", "var.customer_tier"),
                                "outputFormat", "json",
                                "structuredOutput", true,
                                "strictJsonSchema", true,
                                "outputSchema", List.of(
                                        Map.of("name", "priority", "type", "integer", "required", true),
                                        Map.of("name", "summary", "type", "string", "required", true),
                                        Map.of("name", "tags", "type", "array", "required", false),
                                        Map.of("name", "owner", "type", "string", "required", false, "defaultValue", "support-l1")))),
                        Map.of("id", "ans", "type", "ANSWER", "config", Map.of(
                                "template", "P{{ nodeOutput.llm_1.priority }}|{{ var.triage.owner }}|{{ var.triage.tags[0] }}|{{ var.triage.tags | join('/') }}"))),
                "edges", List.of(
                        Map.of("from", "prep", "to", "llm_1", "condition", "always"),
                        Map.of("from", "llm_1", "to", "ans", "condition", "always")));

        RuntimeGraphSpecExecutionResult result = executor.execute(
                objectMapper.writeValueAsString(graph),
                Map.of("input", "Invoice failed"));

        assertTrue(result.success(), "Expected success but got: " + result.code() + " - " + result.answer());
        assertEquals("P2|support-l1|vip|vip/billing", result.answer());

        ArgumentCaptor<ModelChatRequest> captor = ArgumentCaptor.forClass(ModelChatRequest.class);
        verify(modelClient).chat(captor.capture());
        ModelChatRequest sent = captor.getValue();
        assertNotNull(sent.getOptions());
        assertTrue(sent.getOptions().containsKey("response_format"));
        String systemMsg = sent.getMessages().get(0).getContent();
        assertTrue(systemMsg.contains("var.customer_tier: PLATINUM"), "Context variable should be injected");
        assertTrue(systemMsg.contains("JSON Schema"), "Schema directive should be appended");
    }

    @Test
    void llmStrictStructuredOutputRejectsMissingRequiredField() throws Exception {
        RuntimeModelServiceClient modelClient = mock(RuntimeModelServiceClient.class);
        ModelChatData data = new ModelChatData();
        data.setContent("{\"summary\":\"missing score\"}");
        when(modelClient.chat(any())).thenReturn(new ModelChatResult(200, "ok", data));

        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, modelClient,
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);

        Map<String, Object> graph = Map.of(
                "schemaVersion", 2,
                "entryNodeId", "llm_1",
                "exitNodeIds", List.of("llm_1"),
                "nodes", List.of(
                        Map.of("id", "llm_1", "type", "LLM", "config", Map.of(
                                "modelInstanceId", "m-1",
                                "messages", java.util.List.of(Map.of("role", "user", "content", "{{ input }}")),
                                "structuredOutput", true,
                                "strictJsonSchema", true,
                                "outputSchema", List.of(
                                        Map.of("name", "score", "type", "integer", "required", true),
                                        Map.of("name", "summary", "type", "string", "required", true))))),
                "edges", List.of());

        RuntimeGraphSpecExecutionResult result = executor.execute(
                objectMapper.writeValueAsString(graph), Map.of("input", "test"));

        assertFalse(result.success());
        assertEquals("RUNTIME_GRAPH_LLM_STRUCTURED_OUTPUT_INVALID", result.code());
    }

    @Test
    void llmStreamsIncrementalTokensRecordsUsageAndSupportsHardInFlightCancellation() throws Exception {
        RuntimeModelServiceClient syncClient = mock(RuntimeModelServiceClient.class);
        RuntimeModelUsageRecorder usageRecorder = mock(RuntimeModelUsageRecorder.class);

        RuntimeModelStreamHttpClient fakeStreamClient = new RuntimeModelStreamHttpClient(objectMapper, "http://localhost:18601") {
            @Override
            public void streamChatEvents(ModelChatRequest request, Consumer<ModelStreamEventDto> onEvent, ModelStreamSubscription subscription) {
                ModelStreamEventDto d1 = new ModelStreamEventDto();
                d1.type = "content.delta";
                d1.text = "Hello ";
                onEvent.accept(d1);

                ModelStreamEventDto r = new ModelStreamEventDto();
                r.type = "reasoning.delta";
                r.text = "secret chain of thought";
                onEvent.accept(r);

                ModelStreamEventDto d2 = new ModelStreamEventDto();
                d2.type = "content.delta";
                d2.text = "World!";
                onEvent.accept(d2);

                ModelStreamEventDto u = new ModelStreamEventDto();
                u.type = "usage";
                u.usage = Map.of("promptTokens", 12, "completionTokens", 8, "totalTokens", 20);
                onEvent.accept(u);

                ModelStreamEventDto done = new ModelStreamEventDto();
                done.type = "completed";
                done.finishReason = "stop";
                onEvent.accept(done);
            }
        };

        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, syncClient,
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);
        executor.setModelStreamClient(fakeStreamClient);
        executor.setModelUsageRecorder(usageRecorder);

        Map<String, Object> graph = Map.of(
                "schemaVersion", 2,
                "entryNodeId", "llm_1",
                "exitNodeIds", List.of("llm_1"),
                "nodes", List.of(Map.of("id", "llm_1", "type", "LLM", "config", Map.of(
                        "modelInstanceId", "m-stream",
                        "messages", java.util.List.of(Map.of("role", "user", "content", "{{ input }}"))))),
                "edges", List.of());

        List<String> deltas = new ArrayList<>();
        RuntimeGraphSpecExecutionEventSink sink = new RuntimeGraphSpecExecutionEventSink() {
            @Override
            public void onNodeDelta(String nodeId, String nodeType, String text, Map<String, Object> safePayload) {
                deltas.add(text);
            }
        };

        RuntimeGraphSpecExecutionResult result = executor.execute(
                objectMapper.writeValueAsString(graph),
                Map.of("input", "greet", "traceId", "trace-stream-1"),
                sink,
                RuntimeGraphSpecExecutionCancellation.none());

        assertTrue(result.success());
        assertEquals("Hello World!", result.answer());
        assertEquals(List.of("Hello ", "World!"), deltas);
        assertEquals(Boolean.TRUE, result.metadata().get("streamed"));
        assertEquals(23, result.metadata().get("reasoningLength"));
        assertFalse(result.metadata().toString().contains("secret chain of thought"));
        verify(usageRecorder).record("trace-stream-1", RuntimeModelUsageRecorder.SOURCE_WORKFLOW_NODE, "m-stream", 12, 8);

        // Now verify hard in-flight cancellation triggers subscription.cancel() immediately.
        AtomicBoolean subscriptionCancelled = new AtomicBoolean(false);
        RuntimeGraphSpecExecutionCancellation cancellation = new RuntimeGraphSpecExecutionCancellation();
        RuntimeModelStreamHttpClient cancellableStreamClient = new RuntimeModelStreamHttpClient(objectMapper, "http://localhost:18601") {
            @Override
            public void streamChatEvents(ModelChatRequest request, Consumer<ModelStreamEventDto> onEvent, ModelStreamSubscription subscription) {
                subscription.attach(() -> subscriptionCancelled.set(true));
                ModelStreamEventDto d1 = new ModelStreamEventDto();
                d1.type = "content.delta";
                d1.text = "Part1";
                onEvent.accept(d1);
                cancellation.cancel();
                ModelStreamEventDto d2 = new ModelStreamEventDto();
                d2.type = "content.delta";
                d2.text = "Part2";
                onEvent.accept(d2);
            }
        };
        executor.setModelStreamClient(cancellableStreamClient);
        List<String> cancelDeltas = new ArrayList<>();
        RuntimeGraphSpecExecutionResult cancelledResult = executor.execute(
                objectMapper.writeValueAsString(graph),
                Map.of("input", "stop me"),
                new RuntimeGraphSpecExecutionEventSink() {
                    @Override
                    public void onNodeDelta(String nodeId, String nodeType, String text, Map<String, Object> safePayload) {
                        cancelDeltas.add(text);
                    }
                },
                cancellation);
        assertFalse(cancelledResult.success());
        assertEquals("RUNTIME_GRAPH_CANCELLED", cancelledResult.code());
        assertTrue(subscriptionCancelled.get(), "Cancel hook must abort upstream ModelStreamSubscription immediately");
        assertEquals(List.of("Part1"), cancelDeltas, "No deltas may be emitted after cancel");
    }

    @Test
    void intermediateAnswerEmitsDeltaAndContinuesToDownstream() throws Exception {
        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);

        Map<String, Object> graph = Map.of(
                "schemaVersion", 2,
                "entryNodeId", "ans_mid",
                "exitNodeIds", List.of("ans_final"),
                "nodes", List.of(
                        Map.of("id", "ans_mid", "type", "ANSWER", "config", Map.of(
                                "template", "Step 1 complete",
                                "continueAfterAnswer", true)),
                        Map.of("id", "set_flag", "type", "VARIABLE_ASSIGN", "config", Map.of(
                                "assignments", Map.of("done_stage", "STAGE_2"))),
                        Map.of("id", "ans_final", "type", "ANSWER", "config", Map.of(
                                "template", "Finished {{ var.done_stage }}"))),
                "edges", List.of(
                        Map.of("from", "ans_mid", "to", "set_flag", "condition", "always"),
                        Map.of("from", "set_flag", "to", "ans_final", "condition", "always")));

        List<String> intermediateDeltas = new ArrayList<>();
        RuntimeGraphSpecExecutionResult result = executor.execute(
                objectMapper.writeValueAsString(graph),
                Map.of("input", "go"),
                new RuntimeGraphSpecExecutionEventSink() {
                    @Override
                    public void onNodeDelta(String nodeId, String nodeType, String text, Map<String, Object> safePayload) {
                        if (Boolean.TRUE.equals(safePayload.get("intermediateAnswer"))) {
                            intermediateDeltas.add(text);
                        }
                    }
                },
                RuntimeGraphSpecExecutionCancellation.none());

        assertTrue(result.success());
        assertEquals(List.of("Step 1 complete"), intermediateDeltas);
        assertEquals("Finished STAGE_2", result.answer());
    }

    @Test
    void expressionEngineSupportsArrayIndicesFiltersControlBlocksAndPreventsDoubleInterpolation() throws Exception {
        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);

        Map<String, Object> graph = Map.of(
                "schemaVersion", 2,
                "entryNodeId", "tpl",
                "exitNodeIds", List.of("ans"),
                "nodes", List.of(
                        Map.of("id", "tpl", "type", "TEMPLATE", "config", Map.of(
                                "outputAlias", "rendered",
                                "template",
                                "First={{ params.hits.0.title }}|Bracket={{ params.hits[1].title | upper }}"
                                        + "|Def={{ params.missing | default('N/A') }}|Cnt={{ params.hits | length }}"
                                        + "|List={% for h in params.hits %}{{ loop.index }}:{{ h.title }};{% endfor %}"
                                        + "{% if params.vip %}VIP{% else %}STD{% endif %}"
                                        + "|Echo={{ params.untrusted }}")),
                        Map.of("id", "ans", "type", "ANSWER", "config", Map.of(
                                "template", "{{ var.rendered }}"))),
                "edges", List.of(
                        Map.of("from", "tpl", "to", "ans", "condition", "always")));

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("hits", List.of(Map.of("title", "DocA"), Map.of("title", "docB")));
        params.put("vip", true);
        params.put("untrusted", "{{ env.SECRET }}");

        RuntimeGraphSpecExecutionResult result = executor.execute(
                objectMapper.writeValueAsString(graph),
                Map.of("params", params, "env", Map.of("SECRET", "TOP_SECRET_VALUE")));

        assertTrue(result.success(), "Expected success: " + result.answer());
        assertEquals(
                "First=DocA|Bracket=DOCB|Def=N/A|Cnt=2|List=1:DocA;2:docB;VIP|Echo={{ env.SECRET }}",
                result.answer());
        assertFalse(result.answer().contains("TOP_SECRET_VALUE"),
                "User input must never be double-interpolated into env secrets");
    }

    @Test
    void variableAssignReadsOneSnapshotOrAnOrderedSequenceAndRejectsMixedInputs() {
        var executor = new RuntimeGraphSpecExecutor(objectMapper, mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class), mock(RuntimeControlCatalogClient.class), null, null, null);
        String graph = """
                {"schemaVersion":2,"entryNodeId":"seed","exitNodeIds":["done"],
                 "nodes":[
                   {"id":"seed","type":"VARIABLE_ASSIGN","config":{"assignments":{"var.n":10}}},
                   {"id":"step","type":"VARIABLE_ASSIGN","errorPolicy":{"strategy":"CONTINUE"},"config":%s},
                   {"id":"done","type":"ANSWER","config":{"template":"{{ var.n }}|{{ var.previous }}"}}],
                 "edges":[{"from":"seed","to":"step"},{"from":"step","to":"done"}]}
                """;
        var snapshot = executor.execute(graph.formatted("""
                {"assignments":{"var.n":2,"var.previous":"var.n"},"operations":[]}
                """), Map.of());
        assertTrue(snapshot.success(), snapshot::answer);
        assertEquals("2|10", snapshot.answer());
        var ordered = executor.execute(graph.formatted("""
                {"assignments":{},"operations":[{"target":"var.n","operator":"increment","value":2},
                    {"target":"conversation.profile.count","operator":"set","value":"var.n"},
                    {"target":"var.previous","operator":"set","value":"conversation.profile.count"}]}
                """), Map.of());
        assertTrue(ordered.success(), ordered::answer);
        assertEquals("12|12", ordered.answer());
        for (String alias : List.of("overwrite", "add", "subtract")) {
            var failed = executor.execute(graph.formatted("""
                    {"operations":[{"target":"var.n","operator":"%s","value":2}]}
                    """.formatted(alias)), Map.of());
            assertFalse(failed.success(), alias);
            assertEquals("RUNTIME_GRAPH_NODE_CONFIG_UNSUPPORTED", failed.code());
        }
        for (String invalid : List.of(
                """
                {"assignments":{"var.n":2},"operations":[{"target":"var.n","operator":"increment","value":2}]}
                """,
                """
                {"assignments":{"other":2},"operations":[{"target":"var.n","operator":"increment","value":2}]}
                """,
                """
                {"assignments":{"var.n":2},"operations":{}}
                """,
                """
                {"operations":[{"target":"var.n","operator":"increment","value":2},{}]}
                """)) {
            var failed = executor.execute(graph.formatted(invalid), Map.of());
            assertFalse(failed.success(), invalid);
            assertEquals("RUNTIME_GRAPH_NODE_CONFIG_UNSUPPORTED", failed.code());
            assertEquals("step", failed.nodeId());
        }
    }

    @Test
    void variableAssignSupportsAppendExtendIncrementDecrementMultiplyDivideAndClear() throws Exception {
        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);

        Map<String, Object> graph = Map.of(
                "schemaVersion", 2,
                "entryNodeId", "v1",
                "exitNodeIds", List.of("ans"),
                "nodes", List.of(
                        Map.of("id", "v1", "type", "VARIABLE_ASSIGN", "config", Map.of(
                                "operations", List.of(
                                        Map.of("target", "items", "operator", "set", "value", List.of("a")),
                                        Map.of("target", "items", "operator", "append", "value", "b"),
                                        Map.of("target", "items", "operator", "extend", "value", List.of("c", "d")),
                                        Map.of("target", "count", "operator", "set", "value", 10),
                                        Map.of("target", "count", "operator", "increment", "value", 5),
                                        Map.of("target", "count", "operator", "decrement", "value", 3),
                                        Map.of("target", "count", "operator", "multiply", "value", 2),
                                        Map.of("target", "half", "operator", "set", "value", 9),
                                        Map.of("target", "half", "operator", "divide", "value", 2),
                                        Map.of("target", "temp", "operator", "set", "value", "remove-me"),
                                        Map.of("target", "temp", "operator", "clear")))),
                        Map.of("id", "ans", "type", "ANSWER", "config", Map.of(
                                "template", "{{ var.items | join(',') }}|{{ var.count }}|{{ var.half }}|[{{ var.temp }}]"))),
                "edges", List.of(
                        Map.of("from", "v1", "to", "ans", "condition", "always")));

        RuntimeGraphSpecExecutionResult result = executor.execute(
                objectMapper.writeValueAsString(graph), Map.of("input", "go"));

        assertTrue(result.success(), "Expected success: " + result.answer());
        assertEquals("a,b,c,d|24|4.5|[]", result.answer());
    }
}
