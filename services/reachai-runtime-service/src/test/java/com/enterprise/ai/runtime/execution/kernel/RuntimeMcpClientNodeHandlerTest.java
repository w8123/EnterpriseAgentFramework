package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient.HttpExecutionRequest;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient.HttpExecutionResult;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeMcpClientNodeHandlerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private org.mockito.stubbing.Answer<HttpExecutionResult> reply(Map<String, Object> payload, boolean sse) {
        return invocation -> {
            HttpExecutionRequest request = invocation.getArgument(0);
            var response = new java.util.LinkedHashMap<>(payload);
            response.putIfAbsent("id", objectMapper.readTree(request.body()).path("id").asText());
            String body = objectMapper.writeValueAsString(response);
            if (sse) {
                body = "data: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\n"
                        + "data: " + body + "\n\ndata: {\"jsonrpc\":\"2.0\",\"id\":\"other\",\"result\":{}}\n\n";
            }
            return new HttpExecutionResult(true, "RUNTIME_HTTP_EXECUTED", 200, Map.of(), body,
                    sse ? null : response, sse ? "text/event-stream" : "application/json",
                    20L, body.length(), 0, request.url(), false);
        };
    }

    @Test
    void rejectsUnrelatedOrMalformedJsonAndSseResponsesWithoutRetry() throws Exception {
        String graph = """
                {"entryNodeId":"m","exitNodeIds":["m"],"nodes":[{"id":"m","type":"MCP_CALL",
                "config":{"serverUrl":"https://mcp.example.com/v1","toolName":"orders.place"}}]}
                """;
        for (boolean sse : List.of(false, true)) {
            for (Map<String, Object> payload : List.<Map<String, Object>>of(
                    Map.of("jsonrpc", "2.0", "id", "other", "result", Map.of()),
                    Map.of("jsonrpc", "2.0", "id", 23, "error", Map.of("code", 1)),
                    Map.of("jsonrpc", "2.0"), Map.of("jsonrpc", "2.0", "result", "invalid"),
                    Map.of("jsonrpc", "2.0", "result", Map.of(), "error", Map.of()))) {
                var client = mock(WorkflowHttpClient.class);
                when(client.execute(any())).thenAnswer(reply(payload, sse));
                var executor = new RuntimeGraphSpecExecutor(objectMapper, null, null, null, null, client, null);
                assertEquals("RUNTIME_MCP_INVALID_RESPONSE", executor.execute(graph, Map.of()).code());
                verify(client).execute(any());
            }
        }
    }

    @Test
    void rejectsRetiredArgumentAliasesBeforeDispatchEvenWhenMappingIsPresent() {
        var client = mock(WorkflowHttpClient.class);
        var executor = new RuntimeGraphSpecExecutor(objectMapper, null, null, null, null, client, null);
        for (String alias : List.of("arguments", "args")) {
            String graph = """
                    {"entryNodeId":"m","exitNodeIds":["m"],"nodes":[{"id":"m","type":"MCP_CALL",
                    "config":{"serverUrl":"https://mcp.example.com/v1","toolName":"orders.place",
                    "inputMapping":{},"%s":{"quantity":1}}}]}
                    """.formatted(alias);
            var result = executor.execute(graph, Map.of());
            assertFalse(result.success());
            verify(client, org.mockito.Mockito.never()).execute(any());
        }
    }

    @Test
    void executesStreamableHttpJsonAndSseMcpToolCallsWithArgumentsAndCredentials() throws Exception {
        WorkflowHttpClient httpClient = mock(WorkflowHttpClient.class);
        Map<String, Object> jsonRpcResp = Map.of(
                "jsonrpc", "2.0",
                "result", Map.of(
                        "content", List.of(Map.of("type", "text", "text", "查询成功：库存 42 件")),
                        "structuredContent", Map.of("sku", "SKU-100", "stock", 42),
                        "isError", false));
        org.mockito.Mockito.doAnswer(reply(jsonRpcResp, false)).when(httpClient).execute(any());

        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, null, null, null, null, httpClient, null);

        String graphJson = objectMapper.writeValueAsString(Map.of(
                "entryNodeId", "mcp_1",
                "exitNodeIds", List.of("mcp_1"),
                "nodes", List.of(Map.of(
                        "id", "mcp_1",
                        "type", "MCP_CALL",
                        "config", Map.of(
                                "serverUrl", "https://mcp.example.com/v1",
                                "toolName", "inventory.query",
                                "credentialRef", "cred-mcp-token",
                                "timeoutMs", 15000,
                                "inputMapping", Map.of("sku", "{{ params.sku }}", "limit", "5"))))));

        RuntimeGraphSpecExecutionResult result = executor.execute(graphJson, Map.of(
                "params", Map.of("sku", "SKU-100")));

        assertTrue(result.success(), "Expected success, got: " + result.code() + " - " + result.answer());
        assertEquals("查询成功：库存 42 件", result.answer());
        @SuppressWarnings("unchecked")
        Map<String, Object> structured = (Map<String, Object>) result.metadata().get("structuredOutput");
        assertEquals("inventory.query", structured.get("toolName"));
        assertEquals(false, structured.get("isError"));

        ArgumentCaptor<HttpExecutionRequest> captor = ArgumentCaptor.forClass(HttpExecutionRequest.class);
        verify(httpClient).execute(captor.capture());
        HttpExecutionRequest sent = captor.getValue();
        assertEquals("POST", sent.method());
        assertEquals("https://mcp.example.com/v1", sent.url());
        assertEquals("cred-mcp-token", sent.credentialRef());
        assertEquals(15000, sent.timeoutMs());
        assertFalse(sent.followRedirects(), "MCP_CALL must disable HTTP redirect following");
        JsonNode bodyNode = objectMapper.readTree(sent.body());
        assertEquals("2.0", bodyNode.get("jsonrpc").asText());
        assertEquals("tools/call", bodyNode.get("method").asText());
        assertEquals("inventory.query", bodyNode.get("params").get("name").asText());
        assertEquals("SKU-100", bodyNode.get("params").get("arguments").get("sku").asText());

        org.mockito.Mockito.doAnswer(reply(Map.of("jsonrpc", "2.0",
                "result", Map.of("content", List.of(Map.of("type", "text", "text", "SSE OK")))), true)).when(httpClient).execute(any());

        RuntimeGraphSpecExecutionResult sseResult = executor.execute(graphJson, Map.of("params", Map.of("sku", "SKU-100")));
        assertTrue(sseResult.success());
        assertEquals("SSE OK", sseResult.answer());
    }

    @Test
    void failsOnJsonRpcErrorToolIsErrorAndBlocksDuringEval() throws Exception {
        WorkflowHttpClient httpClient = mock(WorkflowHttpClient.class);
        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, null, null, null, null, httpClient, null);

        String graphJson = objectMapper.writeValueAsString(Map.of(
                "entryNodeId", "mcp_1",
                "exitNodeIds", List.of("mcp_1"),
                "nodes", List.of(Map.of(
                        "id", "mcp_1",
                        "type", "MCP_CALL",
                        "config", Map.of(
                                "serverUrl", "https://mcp.example.com/v1",
                                "toolName", "crm.create")))));

        // 1. JSON-RPC error envelope
        Map<String, Object> rpcErr = Map.of("jsonrpc", "2.0", "error", Map.of("code", -32601, "message", "Method not found"));
        org.mockito.Mockito.doAnswer(reply(rpcErr, false)).when(httpClient).execute(any());
        RuntimeGraphSpecExecutionResult rpcFailed = executor.execute(graphJson, Map.of());
        assertFalse(rpcFailed.success());
        assertEquals("RUNTIME_MCP_RPC_ERROR", rpcFailed.code());
        assertTrue(rpcFailed.answer().contains("Method not found"));

        // 2. MCP tool isError = true
        Map<String, Object> toolErr = Map.of("jsonrpc", "2.0", "result", Map.of(
                "content", List.of(Map.of("type", "text", "text", "Permission denied on CRM")),
                "isError", true));
        org.mockito.Mockito.doAnswer(reply(toolErr, false)).when(httpClient).execute(any());
        RuntimeGraphSpecExecutionResult toolFailed = executor.execute(graphJson, Map.of());
        assertFalse(toolFailed.success());
        assertEquals("RUNTIME_MCP_TOOL_ERROR", toolFailed.code());
        assertTrue(toolFailed.answer().contains("Permission denied on CRM"));

        // 3. Eval mode blocks raw external MCP_CALL
        RuntimeEvalExecutionContext evalContext = RuntimeEvalExecutionContext.readOnly("exp-1", "item-1", "fp-1");
        RuntimeGraphSpecExecutionResult evalBlocked = executor.execute(
                graphJson,
                Map.of(),
                RuntimeGraphSpecExecutionEventSink.NOOP,
                RuntimeGraphSpecExecutionCancellation.none(),
                WorkflowExecutionIdentity.untrustedDebug(),
                evalContext);
        assertFalse(evalBlocked.success());
        assertEquals("EVAL_SIDE_EFFECT_BLOCKED", evalBlocked.code());
    }

    @Test
    void enforcesRetryAllowNonIdempotentBeforeRetryingTransientMcpFailures() throws Exception {
        WorkflowHttpClient httpClient = mock(WorkflowHttpClient.class);
        when(httpClient.isRetryableStatus(503)).thenReturn(true);
        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, null, null, null, null, httpClient, null);

        HttpExecutionResult transient503 = new HttpExecutionResult(
                false, "RUNTIME_HTTP_STATUS_503", 503, Map.of(),
                "Service Unavailable", null, "text/plain", 15L, 19, 0,
                "https://mcp.example.com/v1", false);
        Map<String, Object> okRpc = Map.of(
                "jsonrpc", "2.0",
                "result", Map.of("content", List.of(Map.of("type", "text", "text", "RETRY_OK")), "isError", false));

        // 1) Without retryAllowNonIdempotent=true, MCP_CALL must NOT retry even when retry policy is enabled.
        when(httpClient.execute(any())).thenReturn(transient503).thenAnswer(reply(okRpc, false));
        String disallowedRetryGraph = objectMapper.writeValueAsString(Map.of(
                "entryNodeId", "mcp_no_retry",
                "exitNodeIds", List.of("mcp_no_retry"),
                "nodes", List.of(Map.of(
                        "id", "mcp_no_retry",
                        "type", "MCP_CALL",
                        "retry", Map.of("enabled", true, "maxAttempts", 2, "backoffMs", 0),
                        "config", Map.of(
                                "serverUrl", "https://mcp.example.com/v1",
                                "toolName", "order.create")))));
        RuntimeGraphSpecExecutionResult noRetryRes = executor.execute(disallowedRetryGraph, Map.of());
        assertFalse(noRetryRes.success());
        assertEquals("RUNTIME_HTTP_STATUS_503", noRetryRes.code());
        verify(httpClient, org.mockito.Mockito.times(1)).execute(any());

        // 2) With retryAllowNonIdempotent=true, MCP_CALL retries transient 503 and succeeds on attempt 2.
        org.mockito.Mockito.reset(httpClient);
        when(httpClient.isRetryableStatus(503)).thenReturn(true);
        when(httpClient.execute(any())).thenReturn(transient503).thenAnswer(reply(okRpc, false));
        String allowedRetryGraph = objectMapper.writeValueAsString(Map.of(
                "entryNodeId", "mcp_retry",
                "exitNodeIds", List.of("mcp_retry"),
                "nodes", List.of(Map.of(
                        "id", "mcp_retry",
                        "type", "MCP_CALL",
                        "retry", Map.of("enabled", true, "maxAttempts", 2, "backoffMs", 0),
                        "config", Map.of(
                                "serverUrl", "https://mcp.example.com/v1",
                                "toolName", "inventory.query",
                                "retryAllowNonIdempotent", true)))));
        RuntimeGraphSpecExecutionResult retryRes = executor.execute(allowedRetryGraph, Map.of());
        assertTrue(retryRes.success(), retryRes.answer());
        assertEquals("RETRY_OK", retryRes.answer());
        verify(httpClient, org.mockito.Mockito.times(2)).execute(any());
    }
}
