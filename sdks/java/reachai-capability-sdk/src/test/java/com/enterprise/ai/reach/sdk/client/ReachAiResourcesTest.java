package com.enterprise.ai.reach.sdk.client;

import com.enterprise.ai.reach.sdk.auth.ReachAiProjectRequestSigner;
import com.enterprise.ai.reach.sdk.auth.ReachAiSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;

import static org.junit.jupiter.api.Assertions.*;

class ReachAiResourcesTest {
    @Test
    void mediaCallsUseProjectAliasesFileHandlesAndRawAudio() throws Exception {
        ObjectMapper json = new ObjectMapper();
        ReachAiResources resources = new ReachAiResources(() -> config("http://example.invalid"), (url, headers, body) -> {
            assertNotNull(headers.get("X-ReachAI-Signature"));
            com.fasterxml.jackson.databind.JsonNode payload = json.readTree(body);
            if (url.endsWith("/model/capabilities")) return "{\"code\":200,\"data\":[{\"alias\":\"scan\"}]}";
            if (url.endsWith("/model/files")) {
                assertEquals("scan", payload.path("alias").asText());
                assertEquals("AQIDBA==", payload.path("data").asText());
                return "{\"code\":200,\"data\":{\"fileRef\":\"reachai-media://test\"}}";
            }
            assertTrue(url.endsWith("/model/media"));
            if ("TTS".equals(payload.path("operation").asText())) {
                assertEquals("read", payload.path("alias").asText());
                return "{\"code\":200,\"data\":{\"data\":\"AQIDBA==\"}}";
            }
            assertFalse(payload.has("data"));
            assertEquals("reachai-media://test", payload.path("fileRef").asText());
            return "{\"code\":200,\"data\":{\"text\":\"ok\"}}";
        });
        assertEquals("scan", resources.listAvailableModels().get(0).path("alias").asText());
        byte[] bytes = {1, 2, 3, 4};
        String ref = resources.uploadModelFile("scan", bytes, "image/png");
        assertEquals("ok", resources.ocr("scan", ref).path("text").asText());
        assertArrayEquals(bytes, resources.synthesizeSpeech("read", "ok", null));
    }

    @Test
    void signsExactWireBytesAndReadsTypedJsonUsingTheDefaultJavaTransport() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String path = "/api/project-resources/orders/model/generate";
        server.createContext(path, exchange -> {
            String body;
            try (Scanner input = new Scanner(exchange.getRequestBody(), "UTF-8").useDelimiter("\\A")) {
                body = input.next();
            }
            String digest = ReachAiProjectRequestSigner.bodySha256Hex(body.getBytes(StandardCharsets.UTF_8));
            String timestamp = exchange.getRequestHeaders().getFirst("X-ReachAI-Timestamp");
            String nonce = exchange.getRequestHeaders().getFirst("X-ReachAI-Nonce");
            String signature = ReachAiSigner.sign("secret", ReachAiProjectRequestSigner.canonical(
                    "POST", path, "orders", "key", timestamp, nonce, digest));
            boolean signed = signature.equals(exchange.getRequestHeaders().getFirst("X-ReachAI-Signature"))
                    && "订单".equals(new ObjectMapper().readTree(body).path("prompt").textValue());
            byte[] result = "{\"code\":200,\"data\":{\"text\":\"ok\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(signed ? 200 : 401, result.length);
            try (OutputStream stream = exchange.getResponseBody()) { stream.write(result); }
        });
        server.start();
        try {
            ReachAiResources resources = new ReachAiResources(config("http://127.0.0.1:" + server.getAddress().getPort()));
            assertEquals("ok", resources.generateJson("summary", "订单", Summary.class).text);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void returnsEvidenceAndRejectsUnsuccessfulEnvelopes() {
        ReachAiClientConfig config = config("http://example.invalid");
        ReachAiResources resources = new ReachAiResources(() -> config, (url, headers, body) ->
                url.endsWith("/knowledge/search") ? "{\"code\":200,\"data\":[{\"fileId\":\"f1\",\"content\":\"ok\"}]}"
                        : "{\"code\":500,\"data\":null}");
        assertEquals("f1", resources.search("policies", "q", 1).get(0).getFileId());
        assertThrows(IllegalStateException.class, () -> resources.generate("summary", "x"));
    }

    @Test
    void supportsChatToolCallsStructuredSchemaStreamEmbedAndRerank() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ReachAiClientConfig config = config("http://example.invalid");
        java.util.List<String> capturedPayloads = new java.util.ArrayList<String>();

        ReachAiResources resources = new ReachAiResources(
                () -> config,
                (url, headers, body) -> {
                    String payload = new String(body, StandardCharsets.UTF_8);
                    capturedPayloads.add(url + " -> " + payload);
                    if (url.endsWith("/model/chat")) {
                        com.fasterxml.jackson.databind.JsonNode root = mapper.readTree(payload);
                        if ("json_schema".equals(root.path("responseFormat").asText())) {
                            assertEquals(1, root.path("schemaRepairRetries").asInt());
                            assertTrue(root.path("jsonSchema").path("properties").has("text"));
                            return "{\"code\":200,\"data\":{\"content\":\"{\\\"text\\\":\\\"结构化摘要\\\"}\","
                                    + "\"structuredOutput\":{\"text\":\"结构化摘要\"},\"schemaRepairAttempts\":1,"
                                    + "\"finishReason\":\"stop\",\"usage\":{\"promptTokens\":12,\"completionTokens\":6,\"totalTokens\":18}}}";
                        }
                        assertEquals("lookup_order", root.path("tools").get(0).path("function").path("name").asText());
                        return "{\"code\":200,\"data\":{\"content\":\"\",\"finishReason\":\"tool_calls\","
                                + "\"toolCalls\":[{\"id\":\"call_1\",\"type\":\"function\","
                                + "\"function\":{\"name\":\"lookup_order\",\"arguments\":\"{\\\"orderId\\\":\\\"ORD-8\\\"}\"}}]}}";
                    }
                    if (url.endsWith("/model/embed")) {
                        return "{\"code\":200,\"data\":{\"model\":\"bge-m3\",\"provider\":\"local\",\"dimension\":3,"
                                + "\"embeddings\":[[0.125,0.5,-0.25]]}}";
                    }
                    if (url.endsWith("/model/rerank")) {
                        return "{\"code\":200,\"data\":{\"model\":\"bge-reranker\",\"results\":["
                                + "{\"index\":1,\"score\":0.95,\"document\":\"退货新规\"},"
                                + "{\"index\":0,\"score\":0.31,\"document\":\"旧说明\"}]}}";
                    }
                    throw new IllegalStateException("Unexpected URL: " + url);
                },
                (url, headers, body, consumer) -> {
                    assertTrue(url.endsWith("/model/chat/stream"));
                    consumer.onEvent("message", "{\"type\":\"reasoning.delta\",\"text\":\"思考中\"}");
                    consumer.onEvent("message", "{\"type\":\"content.delta\",\"text\":\"你好\"}");
                    consumer.onEvent("message", "{\"type\":\"tool_call.delta\",\"toolCall\":{\"index\":0,\"id\":\"tc_1\",\"name\":\"lookup_order\",\"arguments\":\"{}\"}}");
                    consumer.onEvent("message", "{\"type\":\"usage\",\"usage\":{\"promptTokens\":5,\"completionTokens\":2,\"totalTokens\":7}}");
                    consumer.onEvent("message", "{\"type\":\"completed\",\"finishReason\":\"stop\"}");
                });

        ReachAiResources.ToolDefinition orderTool = ReachAiResources.ToolDefinition.fromInputType(
                "lookup_order", "查询订单", OrderLookupInput.class);
        ReachAiResources.ChatCompletion toolTurn = resources.chat(
                "assistant",
                java.util.Arrays.asList(
                        ReachAiResources.ChatMessage.system("你是助手"),
                        ReachAiResources.ChatMessage.user("查 ORD-8")),
                ReachAiResources.ChatOptions.defaults().bindTools(orderTool).temperature(0.2));
        assertTrue(toolTurn.hasToolCalls());
        assertEquals("lookup_order", toolTurn.getToolCalls().get(0).getName());
        assertEquals("ORD-8", toolTurn.getToolCalls().get(0).parseArguments().get("orderId"));

        Summary structured = resources.chatStructured(
                "assistant",
                java.util.Collections.singletonList(ReachAiResources.ChatMessage.user("生成摘要")),
                Summary.class);
        assertEquals("结构化摘要", structured.text);

        final StringBuilder contentBuf = new StringBuilder();
        final StringBuilder reasoningBuf = new StringBuilder();
        final java.util.List<String> finishReasons = new java.util.ArrayList<String>();
        resources.streamChat(
                "assistant",
                java.util.Collections.singletonList(ReachAiResources.ChatMessage.user("hi")),
                ReachAiResources.ChatOptions.defaults(),
                new ReachAiResources.ChatStreamListener() {
                    @Override
                    public void onContentDelta(String text) { contentBuf.append(text); }
                    @Override
                    public void onReasoningDelta(String text) { reasoningBuf.append(text); }
                    @Override
                    public void onCompleted(String finishReason) { finishReasons.add(finishReason); }
                });
        assertEquals("你好", contentBuf.toString());
        assertEquals("思考中", reasoningBuf.toString());
        assertEquals(java.util.Collections.singletonList("stop"), finishReasons);

        java.util.List<Float> vector = resources.embedOne("embedder", "订单退货");
        assertEquals(3, vector.size());
        assertEquals(0.5f, vector.get(1).floatValue(), 0.0001f);

        java.util.List<ReachAiResources.RerankItem> reranked = resources.rerank(
                "reranker", "退货政策", java.util.Arrays.asList("旧说明", "退货新规"), Integer.valueOf(2));
        assertEquals(2, reranked.size());
        assertEquals(1, reranked.get(0).getIndex());
        assertEquals("退货新规", reranked.get(0).getDocument());
    }

    @Test
    void workflowStreamListenerDispatchesReasoningDeltaAndCustomProgressEvents() {
        ReachAiClientConfig config = config("http://example.invalid");
        ReachWorkflowClient wfClient = new ReachWorkflowClient(
                () -> config,
                (method, url, headers, body) -> "{\"code\":200,\"data\":{}}",
                (url, headers, body, consumer) -> {
                    consumer.onEvent("node.reasoning.delta", "{\"nodeId\":\"llm_1\",\"nodeType\":\"LLM\",\"text\":\"推理步骤\"}");
                    consumer.onEvent("node.progress", "{\"nodeId\":\"llm_1\",\"nodeType\":\"LLM\",\"phase\":\"tool_call.started\",\"tool\":\"orders.query\"}");
                    consumer.onEvent("message.delta", "{\"nodeId\":\"llm_1\",\"text\":\"最终回复\"}");
                    consumer.onEvent("execution.completed", "{\"executionId\":\"wfe_9\",\"status\":\"COMPLETED\",\"success\":true,\"answer\":\"最终回复\"}");
                });

        final java.util.List<String> reasoning = new java.util.ArrayList<String>();
        final java.util.List<String> phases = new java.util.ArrayList<String>();
        final java.util.List<String> deltas = new java.util.ArrayList<String>();
        wfClient.stream("wf-demo", java.util.Collections.<String, Object>singletonMap("input", "hi"),
                new ReachWorkflowClient.StreamListener() {
                    @Override
                    public void onReasoningDelta(String nodeId, String text) {
                        reasoning.add(nodeId + ":" + text);
                    }

                    @Override
                    public void onProgress(String nodeId, String nodeType, java.util.Map<String, Object> progress) {
                        phases.add(nodeId + ":" + nodeType + ":" + progress.get("phase"));
                    }

                    @Override
                    public void onDelta(String text) {
                        deltas.add(text);
                    }
                });
        assertEquals(java.util.Collections.singletonList("llm_1:推理步骤"), reasoning);
        assertEquals(java.util.Collections.singletonList("llm_1:LLM:tool_call.started"), phases);
        assertEquals(java.util.Collections.singletonList("最终回复"), deltas);
    }

    public static class OrderLookupInput { public String orderId; }

    public static class Summary { public String text; }

    private static ReachAiClientConfig config(String endpoint) {
        return ReachAiClientConfig.builder().endpoint(endpoint).projectCode("orders").appKey("key").appSecret("secret").build();
    }
}
