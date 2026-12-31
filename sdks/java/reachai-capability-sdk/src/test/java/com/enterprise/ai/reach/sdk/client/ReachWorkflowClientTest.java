package com.enterprise.ai.reach.sdk.client;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReachWorkflowClientTest {

    private final ReachAiClientConfig config = ReachAiClientConfig.builder()
            .endpoint("https://reachai.example.com")
            .projectCode("erp")
            .appKey("ak-1")
            .appSecret("secret-1")
            .build();

    @Test
    void runSignalAndCancelSendSignedProjectRequestsAndParseStructuredOutput() {
        List<String> calls = new ArrayList<String>();
        ReachWorkflowClient client = new ReachWorkflowClient(
                () -> config,
                (method, url, headers, body) -> {
                    calls.add(method + " " + url);
                    assertNotNull(headers.get("X-ReachAI-App-Key"));
                    assertNotNull(headers.get("X-ReachAI-Signature"));
                    assertNotNull(headers.get("X-ReachAI-Body-SHA256"));
                    if (url.endsWith("/run")) {
                        return "{\"code\":200,\"data\":{\"executionId\":\"wfe_001\",\"status\":\"WAITING_INPUT\",\"success\":true,\"waiting\":true,\"interactionId\":\"ix_99\",\"nodeId\":\"approve_1\",\"nodeType\":\"HUMAN_APPROVAL\"}}";
                    }
                    if (url.endsWith("/executions/wfe_001/signal")) {
                        return "{\"code\":200,\"data\":{\"executionId\":\"wfe_001\",\"status\":\"COMPLETED\",\"success\":true,\"waiting\":false,\"answer\":\"Approved\",\"structuredOutput\":{\"approved\":true,\"ticketNo\":\"T-7\"}}}";
                    }
                    if (url.endsWith("/executions/wfe_001/cancel")) {
                        return "{\"code\":200,\"data\":{\"executionId\":\"wfe_001\",\"status\":\"CANCELLED\",\"success\":false,\"waiting\":false}}";
                    }
                    return "{\"code\":200,\"data\":{\"executionId\":\"wfe_001\",\"status\":\"RUNNING\",\"success\":true,\"waiting\":false}}";
                },
                null);

        ReachWorkflowClient.WorkflowExecutionResult waiting = client.run(
                "refund-approval", Collections.<String, Object>singletonMap("orderId", "O-100"));
        assertTrue(waiting.isWaiting());
        assertEquals("wfe_001", waiting.getExecutionId());
        assertEquals("ix_99", waiting.getInteractionId());

        ReachWorkflowClient.WorkflowExecutionResult resumed = client.approve("wfe_001", "Looks good", "idem-1");
        assertEquals("COMPLETED", resumed.getStatus());
        assertEquals("Approved", resumed.getAnswer());
        ApprovalDto dto = resumed.structuredOutputAs(ApprovalDto.class);
        assertNotNull(dto);
        assertTrue(dto.approved);
        assertEquals("T-7", dto.ticketNo);

        ReachWorkflowClient.WorkflowExecutionResult cancelled = client.cancel("wfe_001");
        assertEquals("CANCELLED", cancelled.getStatus());

        assertEquals(3, calls.size());
        assertEquals("POST https://reachai.example.com/api/project-workflows/erp/run", calls.get(0));
        assertEquals("POST https://reachai.example.com/api/project-workflows/erp/executions/wfe_001/signal", calls.get(1));
        assertEquals("POST https://reachai.example.com/api/project-workflows/erp/executions/wfe_001/cancel", calls.get(2));
    }

    @Test
    void streamDispatchesIncrementalDeltasAndTerminalCompletion() {
        ReachWorkflowClient client = new ReachWorkflowClient(
                () -> config,
                (method, url, headers, body) -> "{}",
                (url, headers, body, consumer) -> {
                    assertEquals("https://reachai.example.com/api/project-workflows/erp/stream", url);
                    consumer.onEvent("node.started", "{\"nodeId\":\"llm_1\",\"nodeType\":\"LLM\"}");
                    consumer.onEvent("message.delta", "{\"text\":\"Hello \"}");
                    consumer.onEvent("message.delta", "{\"text\":\"ReachAI\"}");
                    consumer.onEvent("execution.completed",
                            "{\"executionId\":\"wfe_stream_1\",\"status\":\"COMPLETED\",\"success\":true,\"waiting\":false,\"answer\":\"Hello ReachAI\"}");
                });

        StringBuilder streamed = new StringBuilder();
        AtomicReference<ReachWorkflowClient.WorkflowExecutionResult> terminal = new AtomicReference<ReachWorkflowClient.WorkflowExecutionResult>();
        client.stream("chat-flow", Collections.<String, Object>singletonMap("query", "hi"),
                new ReachWorkflowClient.StreamListener() {
                    @Override
                    public void onDelta(String text) {
                        streamed.append(text);
                    }

                    @Override
                    public void onCompleted(ReachWorkflowClient.WorkflowExecutionResult result) {
                        terminal.set(result);
                    }
                });

        assertEquals("Hello ReachAI", streamed.toString());
        assertNotNull(terminal.get());
        assertEquals("wfe_stream_1", terminal.get().getExecutionId());
    }

    @Test
    void reconnectReturnsOriginalExecutionAndAwaitsWorkerCancellation() {
        final java.util.concurrent.atomic.AtomicInteger polls = new java.util.concurrent.atomic.AtomicInteger();
        ReachWorkflowClient client = new ReachWorkflowClient(
                () -> config,
                (method, url, headers, body) -> {
                    assertTrue(url.endsWith("/executions/wfe_existing"));
                    String status = polls.incrementAndGet() == 1 ? "CANCELLING" : "CANCELLED";
                    return "{\"code\":200,\"data\":{\"executionId\":\"wfe_existing\",\"status\":\"" + status + "\"}}";
                },
                (url, headers, body, consumer) -> consumer.onEvent("execution.snapshot",
                        "{\"executionId\":\"wfe_existing\",\"status\":\"RUNNING\"}"));
        AtomicReference<ReachWorkflowClient.WorkflowExecutionResult> snapshot = new AtomicReference<>();
        client.stream("chat-flow", Collections.emptyMap(), ReachWorkflowClient.RunOptions.defaults().idempotencyKey("key"),
                new ReachWorkflowClient.StreamListener() {
                    @Override
                    public void onSnapshot(ReachWorkflowClient.WorkflowExecutionResult result) {
                        snapshot.set(result);
                    }
                });
        assertEquals("RUNNING", snapshot.get().getStatus());
        assertEquals("CANCELLED", client.awaitCompletion(snapshot.get().getExecutionId(), 50L, 5000L).getStatus());
        assertEquals(2, polls.get());
    }

    @Test
    void supportsIdempotencyBusinessKeyAwaitCompletionAndOrderedBatchExecution() {
        final java.util.concurrent.atomic.AtomicInteger polls = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.List<String> payloads = Collections.synchronizedList(new ArrayList<String>());

        ReachWorkflowClient client = new ReachWorkflowClient(
                () -> config,
                (method, url, headers, body) -> {
                    String bodyStr = body == null ? "" : new String(body, java.nio.charset.StandardCharsets.UTF_8);
                    payloads.add(bodyStr);
                    if (url.endsWith("/executions/wfe_async_1")) {
                        int n = polls.incrementAndGet();
                        if (n == 1) {
                            return "{\"code\":200,\"data\":{\"executionId\":\"wfe_async_1\",\"status\":\"RUNNING\",\"success\":true,\"waiting\":false}}";
                        }
                        return "{\"code\":200,\"data\":{\"executionId\":\"wfe_async_1\",\"status\":\"COMPLETED\",\"success\":true,\"waiting\":false,\"answer\":\"done\",\"idempotencyKey\":\"job-1\",\"businessKey\":\"ORD-1\"}}";
                    }
                    if (bodyStr.contains("\"bad\"")) {
                        throw new java.io.IOException("simulated item failure");
                    }
                    return "{\"code\":200,\"data\":{\"executionId\":\"wfe_b\",\"status\":\"COMPLETED\",\"success\":true,\"waiting\":false,\"answer\":\"ok\"}}";
                },
                null);

        ReachWorkflowClient.WorkflowExecutionResult awaited = client.awaitCompletion("wfe_async_1", 50L, 5_000L);
        assertEquals("COMPLETED", awaited.getStatus());
        assertEquals("job-1", awaited.getIdempotencyKey());
        assertEquals("ORD-1", awaited.getBusinessKey());
        assertEquals(2, polls.get());

        List<Map<String, Object>> batch = java.util.Arrays.asList(
                Collections.<String, Object>singletonMap("item", "good-0"),
                Collections.<String, Object>singletonMap("item", "bad"),
                Collections.<String, Object>singletonMap("item", "good-2"));
        List<ReachWorkflowClient.BatchItemResult> results = client.runBatch(
                "invoice-audit",
                batch,
                2,
                ReachWorkflowClient.RunOptions.defaults().idempotencyKey("batch-9").businessKey("BILL"));

        assertEquals(3, results.size());
        assertEquals(0, results.get(0).getIndex());
        assertTrue(results.get(0).isSuccess());
        assertEquals(1, results.get(1).getIndex());
        assertTrue(!results.get(1).isSuccess());
        assertEquals(2, results.get(2).getIndex());
        assertTrue(results.get(2).isSuccess());

        String joinedPayloads = payloads.toString();
        assertTrue(joinedPayloads.contains("\"idempotencyKey\":\"batch-9#0\""));
        assertTrue(joinedPayloads.contains("\"businessKey\":\"BILL#2\""));
    }

    @Test
    void queryByBusinessKeyGetTraceWebhookOptionsAndSignatureVerification() {
        List<String> calls = new ArrayList<String>();
        ReachWorkflowClient client = new ReachWorkflowClient(
                () -> config,
                (method, url, headers, body) -> {
                    calls.add(method + " " + url + " " + new String(body, StandardCharsets.UTF_8));
                    if (url.endsWith("/run")) {
                        return "{\"code\":200,\"data\":{\"executionId\":\"wfe_cb\",\"traceId\":\"t_cb\",\"status\":\"COMPLETED\",\"success\":true,\"businessKey\":\"PO-100\"}}";
                    }
                    if (url.endsWith("/executions/query")) {
                        return "{\"code\":200,\"data\":{\"projectCode\":\"erp\",\"businessKey\":\"PO-100\",\"items\":[{\"executionId\":\"wfe_cb\",\"status\":\"COMPLETED\",\"success\":true,\"businessKey\":\"PO-100\"}]}}";
                    }
                    if (url.endsWith("/executions/wfe_cb/trace")) {
                        return "{\"code\":200,\"data\":{\"resourceSpans\":[{\"scopeSpans\":[{\"spans\":[{\"traceId\":\"0123456789abcdef0123456789abcdef\"}]}]}]}}";
                    }
                    throw new IllegalStateException("Unexpected url: " + url);
                },
                (url, headers, body, consumer) -> {
                });

        ReachWorkflowClient.WorkflowExecutionResult res = client.run("po-audit",
                Collections.<String, Object>singletonMap("po", "PO-100"),
                ReachWorkflowClient.RunOptions.defaults()
                        .businessKey("PO-100")
                        .callbackUrl("https://erp.example.com/hooks/reachai")
                        .callbackSecret("whsec_demo")
                        .webhookFormat("feishu"));
        assertEquals("wfe_cb", res.getExecutionId());
        assertTrue(calls.get(0).contains("\"callbackUrl\":\"https://erp.example.com/hooks/reachai\""));
        assertTrue(calls.get(0).contains("\"webhookFormat\":\"feishu\""));

        List<ReachWorkflowClient.WorkflowExecutionResult> list = client.listByBusinessKey("PO-100", 10);
        assertEquals(1, list.size());
        assertEquals("wfe_cb", list.get(0).getExecutionId());

        com.fasterxml.jackson.databind.JsonNode trace = client.getTrace("wfe_cb");
        assertTrue(trace.has("resourceSpans"));

        // Verify constant-time HMAC-SHA256 webhook signature helper
        String ts = "1733456789";
        String raw = "{\"event\":\"workflow.completed\",\"executionId\":\"wfe_cb\"}";
        String validSig;
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec("whsec_demo".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] d = mac.doFinal((ts + "\n" + raw).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : d) {
                int v = b & 0xFF;
                if (v < 16) hex.append('0');
                hex.append(Integer.toHexString(v));
            }
            validSig = "sha256=" + hex.toString();
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
        assertTrue(ReachWorkflowClient.verifyWebhookSignature("whsec_demo", ts, raw, validSig));
        assertTrue(!ReachWorkflowClient.verifyWebhookSignature("wrong_secret", ts, raw, validSig));
        assertTrue(!ReachWorkflowClient.verifyWebhookSignature("whsec_demo", ts, raw + "!", validSig));
    }

    static class TypedService {
        @com.enterprise.ai.reach.sdk.annotation.ReachCapability(name = "approval.check")
        public ApprovalDto check(@com.enterprise.ai.reach.sdk.annotation.ReachParam(name = "ticketNo") String ticketNo) {
            throw new AssertionError("host only");
        }
    }

    @Test
    void runTypedSupportsDtosPendingApprovalBusinessRefusalAndConversationId() {
        TypedService service = new TypedService();
        com.enterprise.ai.reach.sdk.workflow.ReachWorkflow<String, ApprovalDto> wf =
                com.enterprise.ai.reach.sdk.workflow.ReachWorkflow.define("approval-check", String.class, ApprovalDto.class)
                        .inputName("ticketNo")
                        .step("check", service::check)
                        .build();

        final int[] step = {0};
        ReachWorkflowClient client = new ReachWorkflowClient(
                () -> config,
                (method, url, headers, body) -> {
                    String payload = new String(body, StandardCharsets.UTF_8);
                    assertTrue(payload.contains("\"conversationId\":\"conv-1\""));
                    int current = step[0]++;
                    if (current == 0) {
                        return "{\"code\":200,\"data\":{\"executionId\":\"e1\",\"traceId\":\"t1\",\"status\":\"COMPLETED\","
                                + "\"success\":true,\"waiting\":false,\"structuredOutput\":{\"approved\":true,\"ticketNo\":\"TK-1\"}}}";
                    }
                    if (current == 1) {
                        return "{\"code\":200,\"data\":{\"executionId\":\"e2\",\"traceId\":\"t2\",\"status\":\"WAITING_INPUT\","
                                + "\"success\":true,\"waiting\":true,\"interactionId\":\"int-9\"}}";
                    }
                    if (current == 2) {
                        return "{\"code\":200,\"data\":{\"executionId\":\"ep\",\"status\":\"WAITING_INPUT\","
                                + "\"success\":true,\"waiting\":true,\"code\":\"WORKFLOW_BREAKPOINT_PAUSED\"}}";
                    }
                    if (current == 3) {
                        return "{\"code\":200,\"data\":{\"executionId\":\"ex\",\"status\":\"WAITING_INPUT\",\"waiting\":true}}";
                    }
                    return "{\"code\":200,\"data\":{\"executionId\":\"e3\",\"traceId\":\"t3\",\"status\":\"FAILED\","
                            + "\"success\":false,\"waiting\":false,\"code\":\"CAPABILITY_BUSINESS_REFUSED\","
                            + "\"errorMessage\":\"无法查询该单据，请核对单号。\"}}";
                },
                (url, headers, body, consumer) -> { });

        ReachWorkflowClient.RunOptions opts = ReachWorkflowClient.RunOptions.defaults().conversationId("conv-1");
        com.enterprise.ai.reach.sdk.workflow.ReachWorkflowResult<ApprovalDto> ok = client.runTyped(wf, "TK-1", opts);
        assertTrue(ok.isSuccess());
        assertEquals("TK-1", ok.getOutput().ticketNo);

        com.enterprise.ai.reach.sdk.workflow.ReachWorkflowResult<ApprovalDto> pending = client.runTyped(wf, "TK-2", opts);
        assertTrue(pending.isPending());
        assertEquals("int-9", pending.getInteractionId());
        assertEquals("INTERACTION", pending.getWaitingKind().name());
        assertEquals(null, pending.getApprovalId());
        com.enterprise.ai.reach.sdk.workflow.ReachWorkflowResult<ApprovalDto> paused = client.runTyped(wf, "TK-2", opts);
        assertTrue(paused.isPending());
        assertEquals("BREAKPOINT", paused.getWaitingKind().name());
        assertEquals("ep", paused.getRunId());
        assertEquals(null, paused.getApprovalId());
        assertEquals("WORKFLOW_WAITING_ID_MISSING", client.runTyped(wf, "TK-2", opts).getErrorCode());

        com.enterprise.ai.reach.sdk.workflow.ReachWorkflowResult<ApprovalDto> refused = client.runTyped(wf, "TK-3", opts);
        assertTrue(!refused.isSuccess());
        assertEquals("CAPABILITY_BUSINESS_REFUSED", refused.getErrorCode());
        assertEquals("无法查询该单据，请核对单号。", refused.getPublicMessage());
    }

    public static class ApprovalDto {
        public boolean approved;
        public String ticketNo;
    }
}
