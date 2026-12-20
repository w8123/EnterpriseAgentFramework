package com.enterprise.ai.runtime.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class RuntimeExecutionFeedbackServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void recordsFeedbackAggregatesScoresAndAppendsClientOtlpSpans() {
        var execStore = new RuntimeProjectWorkflowExecutionStore(null, mapper);
        var otel = new RuntimeWorkflowOtelTraceExporter(mapper, "", "");
        var service = new RuntimeExecutionFeedbackService(null, execStore, otel, mapper);

        var view = new RuntimeProjectWorkflowExecutionService.ExecutionView(
                "wfe_test123", "trace_abc", "orders", "wf_1", "order_flow", 1L,
                "COMPLETED", true, false, "RUNTIME_GRAPH_EXECUTED", "ok",
                Map.of("ok", true), "done", "ANSWER", null, null, null,
                Instant.now().toString(), Instant.now().toString());
        execStore.save(10L, "orders", view, null, otel.serializeOtlpTrace(otel.buildOtlpTrace(view, null)));

        var fb1 = service.submitFeedback("orders", "wfe_test123",
                new RuntimeExecutionFeedbackService.SubmitFeedbackRequest(
                        10L, "orders", "correctness", 1.0, "pass", "Exact match", null, "CI_EVAL", "ci-bot"));
        assertNotNull(fb1.feedbackId());
        assertEquals("trace_abc", fb1.traceId());

        service.submitFeedback("orders", "wfe_test123",
                new RuntimeExecutionFeedbackService.SubmitFeedbackRequest(
                        10L, "orders", "correctness", 0.5, "partial", "Minor style issue",
                        Map.of("expectedAnswer", "ok!"), "HUMAN_REVIEW", "alice"));

        Map<String, Object> summary = service.listFeedback("orders", "wfe_test123");
        assertEquals(2, summary.get("count"));
        @SuppressWarnings("unchecked")
        Map<String, Double> avgs = (Map<String, Double>) summary.get("averageScores");
        assertEquals(0.75, avgs.get("correctness"), 1e-6);

        Map<String, Object> spanRes = service.appendClientSpans("orders", 10L, "wfe_test123",
                new RuntimeExecutionFeedbackService.AppendClientSpansRequest(
                        10L, "orders", List.of(
                                new RuntimeExecutionFeedbackService.ClientSpanInput(
                                        "span_client_1", null, "OrderService.precheck", "INTERNAL",
                                        1_700_000_000_000L, 1_700_000_000_045L, "OK",
                                        Map.of("orderNo", "ORD-88")))));
        assertEquals(1, spanRes.get("appendedCount"));
        Map<String, Object> storedTrace = execStore.findOtelTrace("orders", "wfe_test123").orElseThrow();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> clientSpans = (List<Map<String, Object>>) storedTrace.get("clientSpans");
        assertEquals(1, clientSpans.size());
        assertEquals("OrderService.precheck", clientSpans.get(0).get("name"));
        assertEquals(45L, ((Number) clientSpans.get(0).get("durationMs")).longValue());

        // Verify JSON deserialization compatibility with SDK startEpochMs / endEpochMs / error aliases
        String sdkPayloadJson = """
                {
                  "projectId": 10,
                  "projectCode": "orders",
                  "spans": [
                    {
                      "spanId": "span_sdk_new",
                      "parentSpanId": "span_client_1",
                      "name": "PaymentGateway.charge",
                      "kind": "CLIENT",
                      "startEpochMs": 1700000001000,
                      "endEpochMs": 1700000001185,
                      "status": "ERROR",
                      "error": "Upstream gateway 504 timeout",
                      "attributes": {"gateway": "stripe"}
                    },
                    {
                      "spanId": "span_sdk_preserve_exc",
                      "name": "Inventory.reserve",
                      "startEpochMs": 1700000002000,
                      "endEpochMs": 1700000002030,
                      "status": "ERROR",
                      "error": "Generic fallback error",
                      "attributes": {"exception.message": "Explicit SKU out of stock"}
                    }
                  ]
                }
                """;
        RuntimeExecutionFeedbackService.AppendClientSpansRequest parsedSdkReq;
        try {
            parsedSdkReq = mapper.readValue(sdkPayloadJson, RuntimeExecutionFeedbackService.AppendClientSpansRequest.class);
        } catch (Exception ex) {
            throw new AssertionError("Failed to deserialize SDK client spans payload", ex);
        }
        Map<String, Object> sdkSpanRes = service.appendClientSpans("orders", 10L, "wfe_test123", parsedSdkReq);
        assertEquals(2, sdkSpanRes.get("appendedCount"));

        Map<String, Object> updatedTrace = execStore.findOtelTrace("orders", "wfe_test123").orElseThrow();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> allSpans = (List<Map<String, Object>>) updatedTrace.get("clientSpans");
        assertEquals(3, allSpans.size());

        Map<String, Object> chargeSpan = allSpans.get(1);
        assertEquals(185L, ((Number) chargeSpan.get("durationMs")).longValue());
        assertEquals("1700000001000000000", chargeSpan.get("startTimeUnixNano"));
        assertEquals("1700000001185000000", chargeSpan.get("endTimeUnixNano"));
        @SuppressWarnings("unchecked")
        Map<String, Object> chargeAttrs = (Map<String, Object>) chargeSpan.get("attributes");
        assertEquals("stripe", chargeAttrs.get("gateway"));
        assertEquals("Upstream gateway 504 timeout", chargeAttrs.get("exception.message"));

        Map<String, Object> reserveSpan = allSpans.get(2);
        assertEquals(30L, ((Number) reserveSpan.get("durationMs")).longValue());
        @SuppressWarnings("unchecked")
        Map<String, Object> reserveAttrs = (Map<String, Object>) reserveSpan.get("attributes");
        assertEquals("Explicit SKU out of stock", reserveAttrs.get("exception.message"));
    }
}
