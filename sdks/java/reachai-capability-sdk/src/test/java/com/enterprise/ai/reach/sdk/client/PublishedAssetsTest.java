package com.enterprise.ai.reach.sdk.client;

import com.enterprise.ai.reach.sdk.workflow.ReachWorkflow;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflowCall;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflowResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class PublishedAssetsTest {
    private HttpServer server;
    private URI base;

    @BeforeEach void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        base = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/reach");
        server.start();
    }

    @AfterEach void stop() { server.stop(0); }

    @Test void employeeToolPreservesRefusalAndTrace() throws IOException {
        AtomicReference<String> bearer = new AtomicReference<>();
        AtomicReference<JsonNode> request = new AtomicReference<>();
        server.createContext("/reach/mcp/employee", exchange -> {
            bearer.set(exchange.getRequestHeaders().getFirst("Authorization"));
            JsonNode body = PublicationHttp.JSON.readTree(exchange.getRequestBody());
            request.set(body);
            ObjectNode rpc = PublicationHttp.JSON.createObjectNode().put("jsonrpc", "2.0").put("id", body.get("id").asText());
            ObjectNode result = rpc.putObject("result").put("isError", true);
            result.putObject("structuredContent").put("errorCode", "MCP_APPROVAL_REQUIRED");
            result.putObject("_meta").put("reachai/runId", "r1").put("reachai/traceId", "t1");
            reply(exchange, rpc);
        });
        ReachAiPublishedTools.CallResult result = ReachAiPublishedTools.employee(base, () -> "employee-token")
                .call("refund", Collections.singletonMap("orderId", 8));
        assertEquals("Bearer employee-token", bearer.get());
        assertEquals(8, request.get().at("/params/arguments/orderId").intValue());
        assertTrue(result.isError());
        assertEquals("MCP_APPROVAL_REQUIRED", result.getErrorCode());
        assertEquals("r1", result.getRunId());
        assertEquals("t1", result.getTraceId());
    }

    @Test void typedBindingWrapsScalarArgumentsAndPreservesErrorsAndApprovals() {
        ReachWorkflow<Integer, String> flow = ReachWorkflow.define("quote", Integer.class, String.class)
                .name("Quote").capability("lookup", "orders:lookup").build();
        AtomicInteger count = new AtomicInteger();
        AtomicReference<JsonNode> arguments = new AtomicReference<>();
        server.createContext("/reach/mcp", exchange -> {
            JsonNode request = PublicationHttp.JSON.readTree(exchange.getRequestBody());
            assertEquals("reachai/workflows/call", request.path("method").asText());
            arguments.set(request.path("params"));
            ObjectNode rpc = PublicationHttp.JSON.createObjectNode().put("jsonrpc", "2.0").set("id", request.get("id"));
            int attempt = count.incrementAndGet();
            ObjectNode result = rpc.putObject("result").put("isError", attempt == 2);
            result.putObject("_meta").put("reachai/runId", "run-1").put("reachai/traceId", "trace-1");
            ObjectNode content = result.putObject("structuredContent");
            if (attempt == 2) content.put("errorCode", "MCP_TOOL_ACCESS_DENIED");
            else if (attempt == 3) content.put("approvalId", 71).put("approvalStatus", "PENDING");
            else content.put("workflowCode", "quote").put("outputContract",
                    attempt == 4 ? "different" : "4WsMDQzc5qSJrRrFu7dTTrPMpns60jgYpkDivOOXoUI")
                    .put("data", "ready");
            reply(exchange, rpc);
        });

        ReachWorkflowCall<Integer, String> call =
                ReachAiPublishedTools.application(base, () -> "application-token").bind(flow, "quote_public");
        ReachWorkflowResult<String> ok = call.run(42);
        assertTrue(ok.isSuccess());
        assertEquals("ready", ok.getOutput());
        assertEquals("run-1", ok.getRunId());
        assertEquals("trace-1", ok.getTraceId());
        assertEquals("quote_public", arguments.get().get("name").asText());
        assertEquals("quote", arguments.get().get("workflowCode").asText());
        String scalarContract = arguments.get().get("inputContract").asText();
        assertEquals(43, scalarContract.length());
        assertEquals("4WsMDQzc5qSJrRrFu7dTTrPMpns60jgYpkDivOOXoUI", arguments.get().get("outputContract").asText());
        assertEquals(42, arguments.get().at("/arguments/value").intValue());
        assertEquals("MCP_TOOL_ACCESS_DENIED", call.run(42).getErrorCode());
        ReachWorkflowResult<String> pending = call.run(42);
        assertTrue(pending.isPending());
        assertFalse(pending.isSuccess());
        assertEquals("71", pending.getApprovalId());
        assertEquals("MCP_WORKFLOW_OUTPUT_CONTRACT_MISMATCH", call.run(42).getErrorCode());

        ReachWorkflow<Integer, String> named = ReachWorkflow.define("quote", Integer.class, String.class)
                .name("Quote").inputName("orderId").capability("lookup", "orders:lookup").build();
        assertTrue(ReachAiPublishedTools.application(base, () -> "application-token")
                .forProject("orders").bind(named).run(73).isSuccess());
        assertFalse(arguments.get().has("name"));
        assertEquals("orders", arguments.get().get("projectCode").asText());
        assertFalse(scalarContract.equals(arguments.get().get("inputContract").asText()));
        assertEquals(73, arguments.get().at("/arguments/orderId").intValue());
        assertFalse(arguments.get().path("arguments").has("value"));
    }

    @Test void unsupportedTypedMethodNeverFallsBackToAnOrdinaryToolCall() {
        AtomicInteger attempts = new AtomicInteger();
        server.createContext("/reach/mcp", exchange -> {
            JsonNode request = PublicationHttp.JSON.readTree(exchange.getRequestBody());
            attempts.incrementAndGet();
            assertEquals("reachai/workflows/call", request.path("method").asText());
            ObjectNode rpc = PublicationHttp.JSON.createObjectNode().put("jsonrpc", "2.0").set("id", request.get("id"));
            rpc.putObject("error").put("code", -32601).put("message", "method not found");
            byte[] response = PublicationHttp.JSON.writeValueAsBytes(rpc);
            exchange.sendResponseHeaders(attempts.get() == 1 ? 400 : 200, response.length);
            try (java.io.OutputStream stream = exchange.getResponseBody()) { stream.write(response); }
        });
        ReachWorkflow<Integer, String> flow = ReachWorkflow.define("quote", Integer.class, String.class)
                .capability("lookup", "orders:lookup").build();
        ReachWorkflowCall<Integer, String> call = ReachAiPublishedTools.application(base, () -> "token").bind(flow, "quote");
        assertEquals("MCP_TRANSPORT_ERROR", call.run(7).getErrorCode());
        assertEquals(1, attempts.get());
        assertEquals("MCP_TRANSPORT_ERROR", call.run(7).getErrorCode());
        assertEquals(2, attempts.get());
    }

    @Test void onlyExplicitPublicReadRefusalsReachTypedAndUntypedCallers() throws IOException {
        ObjectNode refusal = PublicationHttp.JSON.createObjectNode().put("isError", true);
        refusal.putObject("structuredContent").put("errorCode", "CAPABILITY_BUSINESS_REFUSED")
                .put("publicMessage", "无法查询这笔订单。");
        refusal.putObject("_meta").put("reachai/runId", "r-12").put("reachai/traceId", "t-12");
        AtomicReference<ObjectNode> replyBody = new AtomicReference<>(refusal);
        server.createContext("/reach/mcp/employee", exchange -> {
            JsonNode request = PublicationHttp.JSON.readTree(exchange.getRequestBody());
            ObjectNode rpc = PublicationHttp.JSON.createObjectNode().put("jsonrpc", "2.0").set("id", request.get("id"));
            rpc.set("result", replyBody.get());
            reply(exchange, rpc);
        });
        ReachAiPublishedTools tools = ReachAiPublishedTools.employee(base, () -> "employee-token");
        ReachWorkflow<Integer, String> flow = ReachWorkflow.define("quote", Integer.class, String.class)
                .inputName("orderNo").capability("lookup", "orders:lookup").build();
        ReachWorkflowCall<Integer, String> call = tools.bind(flow, "quote");
        assertEquals("无法查询这笔订单。", tools.call("quote", Collections.singletonMap("orderNo", 12)).getPublicMessage());
        ReachWorkflowResult<String> denied = call.run(12);
        assertFalse(denied.isSuccess());
        assertEquals("CAPABILITY_BUSINESS_REFUSED", denied.getErrorCode());
        assertEquals("无法查询这笔订单。", denied.getPublicMessage());
        assertEquals("r-12", denied.getRunId());
        assertEquals("t-12", denied.getTraceId());

        ObjectNode badText = refusal.deepCopy();
        ((ObjectNode) badText.get("structuredContent")).put("publicMessage", "raw\nexception detail");
        replyBody.set(badText);
        assertNull(call.run(12).getPublicMessage());

        ObjectNode wrongCode = refusal.deepCopy();
        ((ObjectNode) wrongCode.get("structuredContent")).put("errorCode", "MCP_WORKFLOW_TOOL_FAILED");
        replyBody.set(wrongCode);
        assertNull(call.run(12).getPublicMessage());
        replyBody.set(refusal.deepCopy().put("isError", false));
        assertNull(tools.call("quote", Collections.singletonMap("orderNo", 12)).getPublicMessage());
    }

    @Test void agentReturnsTaskAndCanReadItWithPublicationIdentity() throws IOException {
        ObjectNode task = PublicationHttp.JSON.createObjectNode().put("id", "task-1");
        task.putObject("status").put("state", "TASK_STATE_SUBMITTED");
        AtomicReference<JsonNode> submitted = new AtomicReference<>();
        AtomicReference<String> key = new AtomicReference<>();
        server.createContext("/reach/a2a/v1/message:send", exchange -> {
            submitted.set(PublicationHttp.JSON.readTree(exchange.getRequestBody()));
            key.set(exchange.getRequestHeaders().getFirst("X-ReachAI-A2A-Key"));
            reply(exchange, PublicationHttp.JSON.createObjectNode().set("task", task));
        });
        server.createContext("/reach/a2a/v1/tasks/task-1", exchange -> reply(exchange, task));
        ReachAiPublishedAgent client = new ReachAiPublishedAgent(base, () -> "agent-key");
        assertEquals(task, client.send("msg-1", "退款政策", "ctx-1"));
        assertEquals("退款政策", submitted.get().at("/message/parts/0/text").asText());
        assertEquals("ctx-1", submitted.get().at("/message/contextId").asText());
        assertEquals("agent-key", key.get());
        assertEquals(task, client.getTask("task-1"));
    }

    @Test void applicationCallDoesNotReplayOrForwardCredentialsOnRedirect() {
        AtomicInteger forwarded = new AtomicInteger();
        server.createContext("/reach/mcp", exchange -> {
            exchange.getResponseHeaders().set("Location", base + "/other");
            exchange.sendResponseHeaders(307, -1);
            exchange.close();
        });
        server.createContext("/reach/other", exchange -> { forwarded.incrementAndGet(); exchange.close(); });
        ReachAiPublishedTools tools = ReachAiPublishedTools.application(base, () -> "private-token");
        assertThrows(IOException.class, () -> tools.call("submit", null));
        assertEquals(0, forwarded.get());
    }

    private static void reply(HttpExchange exchange, JsonNode body) throws IOException {
        byte[] bytes = PublicationHttp.JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try { exchange.getResponseBody().write(bytes); } finally { exchange.close(); }
    }
}
