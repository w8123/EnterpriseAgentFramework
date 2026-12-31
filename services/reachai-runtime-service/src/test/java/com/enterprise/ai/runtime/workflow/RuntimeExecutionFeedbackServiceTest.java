package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.enterprise.ai.runtime.workflow.RuntimeExecutionFeedbackService.AppendClientSpansRequest;
import com.enterprise.ai.runtime.workflow.RuntimeExecutionFeedbackService.ClientSpanInput;
import com.enterprise.ai.runtime.workflow.RuntimeExecutionFeedbackService.FeedbackView;
import com.enterprise.ai.runtime.workflow.RuntimeExecutionFeedbackService.SubmitFeedbackRequest;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

class RuntimeExecutionFeedbackServiceTest {

    @org.junit.jupiter.api.extension.RegisterExtension
    final WorkflowPersistenceFixture persistence = new WorkflowPersistenceFixture();


    private final ObjectMapper mapper = new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    private final RuntimeProjectWorkflowExecutionStore execStore = persistence.executionStore(mapper);
    private final RuntimeWorkflowOtelTraceExporter otel = new RuntimeWorkflowOtelTraceExporter(mapper, "", "");
    private final RuntimeExecutionFeedbackMapper feedback = mock(RuntimeExecutionFeedbackMapper.class);
    private final RuntimeExecutionFeedbackService service = new RuntimeExecutionFeedbackService(feedback, execStore, otel, mapper);

    @BeforeEach
    void seedOfflineExecution() {
        var view = new RuntimeProjectWorkflowExecutionService.ExecutionView(
                "wfe_test123", "trace_abc", "orders", "wf_1", "order_flow", 1L,
                "COMPLETED", true, false, "RUNTIME_GRAPH_EXECUTED", "ok",
                Map.of("ok", true), "done", "ANSWER", null, null, null,
                Instant.now().toString(), Instant.now().toString());
        execStore.save(10L, "orders", view, null, otel.serializeOtlpTrace(otel.buildOtlpTrace(view, null)));
    }

    @Test
    void requiresFeedbackMapper() {
        assertThrows(NullPointerException.class, () -> new RuntimeExecutionFeedbackService(null, execStore, otel, mapper));
    }

    @Test
    void onlyConfirmedFeedbackSurvivesWriteAndReadFailures() throws Exception {
        try (var db = new RuntimeQueryTestDatabase(List.of("runtime_execution_feedback"), RuntimeExecutionFeedbackMapper.class)) {
            var real = db.mapper(RuntimeExecutionFeedbackMapper.class);
            var flaky = mock(RuntimeExecutionFeedbackMapper.class, delegatesTo(real));
            var writer = new RuntimeExecutionFeedbackService(flaky, execStore, otel, mapper);
            var reader = new RuntimeExecutionFeedbackService(real, execStore, otel, mapper);
            var first = writer.submitFeedback("orders", "wfe_test123", new SubmitFeedbackRequest(
                    10L, "orders", "correctness", 1.0, "pass", "Exact match", null, "CI_EVAL", "ci-bot"));
            assertNotNull(first.feedbackId());
            assertEquals("trace_abc", first.traceId());
            var next = new SubmitFeedbackRequest(10L, "orders", "correctness", 0.5, "partial", "Minor style issue",
                    Map.of("expectedAnswer", "ok!"), "HUMAN_REVIEW", "alice");

            var outage = new DataAccessResourceFailureException("unavailable");
            doThrow(outage).doReturn(0).when(flaky).insert(any(RuntimeExecutionFeedbackEntity.class));
            for (int i = 0; i < 2; i++) {
                assertEquals(503, assertThrows(ExecutionException.class,
                        () -> writer.submitFeedback("orders", "wfe_test123", next)).status());
            }
            doThrow(outage).when(flaky).selectList(any());
            assertEquals(503, assertThrows(ExecutionException.class,
                    () -> writer.listFeedback("orders", "wfe_test123")).status());
            assertEquals(1, reader.listFeedback("orders", "wfe_test123").get("count"));
            doReturn(List.of()).when(flaky).selectList(any());
            assertEquals(0, writer.listFeedback("orders", "wfe_test123").get("count"));

            var second = reader.submitFeedback("orders", "wfe_test123", next);
            var foreign = real.selectById(second.feedbackId());
            foreign.setFeedbackId("wffb_other");
            foreign.setProjectCode("other");
            real.insert(foreign);
            var summary = reader.listFeedback("orders", "wfe_test123");
            assertEquals(2, summary.get("count"));
            assertEquals(Map.of("correctness", 0.75), summary.get("averageScores"));
            @SuppressWarnings("unchecked")
            var items = (List<FeedbackView>) summary.get("items");
            assertEquals(next.correction(), items.stream().filter(f -> second.feedbackId().equals(f.feedbackId()))
                    .findFirst().orElseThrow().correction());
            assertEquals(404, assertThrows(ExecutionException.class,
                    () -> reader.listFeedback("other", "wfe_test123")).status());
        }
    }

    @Test
    void appendsCurrentSdkSpansAndDerivesDurationsFromEpochMillis() throws Exception {
        Map<String, Object> spanRes = service.appendClientSpans("orders", 10L, "wfe_test123",
                new AppendClientSpansRequest(
                        10L, "orders", List.of(
                                new ClientSpanInput(
                                        "span_client_1", null, "OrderService.precheck", "INTERNAL",
                                        1_700_000_000_000L, 1_700_000_000_045L, "OK",
                                        Map.of("orderNo", "ORD-88"), null))));
        assertEquals(1, spanRes.get("appendedCount"));
        Map<String, Object> storedTrace = execStore.findOtelTrace("orders", "wfe_test123").orElseThrow();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> clientSpans = (List<Map<String, Object>>) storedTrace.get("clientSpans");
        assertEquals(1, clientSpans.size());
        assertEquals("OrderService.precheck", clientSpans.get(0).get("name"));
        assertEquals(45L, ((Number) clientSpans.get(0).get("durationMs")).longValue());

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
                      "startTimeEpochMs": 1700000001000,
                      "endTimeEpochMs": 1700000001185,
                      "durationMs": 999,
                      "status": "ERROR",
                      "error": "Upstream gateway 504 timeout",
                      "attributes": {"gateway": "stripe"}
                    },
                    {
                      "spanId": "span_sdk_preserve_exc",
                      "name": "Inventory.reserve",
                      "startTimeEpochMs": 1700000002000,
                      "endTimeEpochMs": 1700000002030,
                      "status": "ERROR",
                      "error": "Generic fallback error",
                      "attributes": {"exception.message": "Explicit SKU out of stock"}
                    }
                  ]
                }
                """;
        var parsedSdkReq = mapper.readValue(sdkPayloadJson, AppendClientSpansRequest.class);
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

    @ParameterizedTest
    @ValueSource(strings = {
            "\"startEpochMs\":100,\"endEpochMs\":120",
            "\"startTimeEpochMs\":100,\"endTimeEpochMs\":120,\"startEpochMs\":110",
            "\"startTimeEpochMs\":100,\"endTimeEpochMs\":120,\"endEpochMs\":130",
            "\"startTimeEpochMs\":100,\"endTimeEpochMs\":120,\"errorMessage\":\"timeout\""
    })
    void rejectsLegacyFieldsEvenAlongsideValidFieldsWithLenientJackson(String fields) {
        String body = """
                {"spans":[{"name":"test", %s}]}
                """.formatted(fields);
        assertThrows(JsonMappingException.class, () -> mapper.readValue(body, AppendClientSpansRequest.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"name\":\"bad\"}", "{\"name\":\"bad\",\"startTimeEpochMs\":100}", "{\"name\":\"bad\",\"endTimeEpochMs\":120}",
            "{\"name\":\"bad\",\"startTimeEpochMs\":0,\"endTimeEpochMs\":120}",
            "{\"name\":\"bad\",\"startTimeEpochMs\":130,\"endTimeEpochMs\":120}",
            "{\"name\":\"bad\",\"startTimeEpochMs\":100,\"endTimeEpochMs\":9223372036855}"
    })
    void rejectsEntireBatchOnMissingInvalidOrOverflowingTime(String fields) throws Exception {
        var request = new AppendClientSpansRequest(10L, "orders",
                List.of(minimalSpan(), mapper.readValue(fields, ClientSpanInput.class)));
        var error = assertThrows(ExecutionException.class,
                () -> service.appendClientSpans("orders", 10L, "wfe_test123", request));
        assertEquals(400, error.status());
        assertEquals("CLIENT_SPAN_TIME_INVALID", error.code());
        assertFalse(execStore.findOtelTrace("orders", "wfe_test123").orElseThrow().containsKey("clientSpans"));
    }

    @Test
    void acceptsZeroDurationAndOptionalFieldsAndKeepsCapacityLimits() {
        var request = new AppendClientSpansRequest(10L, "orders", Collections.nCopies(64, minimalSpan()));
        var tooMany = new AppendClientSpansRequest(10L, "orders", Collections.nCopies(65, minimalSpan()));
        assertEquals(400, assertThrows(ExecutionException.class,
                () -> service.appendClientSpans("orders", 10L, "wfe_test123", tooMany)).status());
        for (int i = 0; i < 4; i++) {
            assertEquals(64, service.appendClientSpans("orders", 10L, "wfe_test123", request).get("appendedCount"));
        }
        var full = service.appendClientSpans("orders", 10L, "wfe_test123", request);
        assertEquals(0, full.get("appendedCount"));
        assertEquals(256, full.get("totalClientSpans"));
        var spans = (List<?>) execStore.findOtelTrace("orders", "wfe_test123").orElseThrow().get("clientSpans");
        var first = (Map<?, ?>) spans.get(0);
        assertEquals(0, first.get("durationMs"));
        assertEquals("OK", first.get("status"));
        assertEquals("CLIENT", first.get("kind"));
        assertNotNull(first.get("spanId"));
        assertFalse(first.containsKey("attributes"));
    }

    @Test
    void neverAcknowledgesUnconfirmedTraceWritesOrUsesStaleExecutionOnReadFailure() throws Exception {
        try (var db = new RuntimeQueryTestDatabase(List.of("runtime_project_workflow_execution"),
                RuntimeProjectWorkflowExecutionMapper.class)) {
            var real = db.mapper(RuntimeProjectWorkflowExecutionMapper.class);
            var flaky = mock(RuntimeProjectWorkflowExecutionMapper.class, delegatesTo(real));
            var store = new RuntimeProjectWorkflowExecutionStore(flaky, mapper);
            var writer = new RuntimeExecutionFeedbackService(feedback, store, otel, mapper);
            var view = execStore.findById("orders", "wfe_test123").orElseThrow();
            store.save(10L, "orders", view, null, null);
            var request = new AppendClientSpansRequest(10L, "orders", List.of(minimalSpan()));
            assertEquals(1, writer.appendClientSpans("orders", 10L, "wfe_test123", request).get("appendedCount"));
            var saved = real.selectById("wfe_test123").getOtelTraceJson();
            assertEquals(1, mapper.readTree(saved).get("clientSpans").size());

            var outage = new DataAccessResourceFailureException("unavailable");
            doReturn(0).doThrow(outage).when(flaky).update(isNull(), any());
            for (int i = 0; i < 2; i++) {
                assertEquals(503, assertThrows(ExecutionException.class,
                        () -> writer.appendClientSpans("orders", 10L, "wfe_test123", request)).status());
            }
            doThrow(outage).when(flaky).selectById("wfe_test123");
            assertEquals(503, assertThrows(ExecutionException.class,
                    () -> writer.appendClientSpans("orders", 10L, "wfe_test123", request)).status());
            assertEquals(503, assertThrows(ExecutionException.class,
                    () -> writer.listFeedback("orders", "wfe_test123")).status());
            var traceUnavailable = assertThrows(ExecutionException.class,
                    () -> store.findOtelTrace("orders", "wfe_test123"));
            assertEquals(503, traceUnavailable.status());
            assertEquals("WORKFLOW_EXECUTION_STORE_UNAVAILABLE", traceUnavailable.code());
            assertEquals(saved, real.selectById("wfe_test123").getOtelTraceJson());

            // Restore reads on the same store only after verifying it refuses stale data during the outage.
            doAnswer(delegatesTo(real)).when(flaky).selectById("wfe_test123");
            assertEquals(1, ((List<?>) store.findOtelTrace("orders", "wfe_test123").orElseThrow().get("clientSpans")).size());
        }
    }

    @Test
    void doesNotReplaceTraceWhenReadingOrSerializingJsonFails() {
        var request = new AppendClientSpansRequest(10L, "orders", List.of(minimalSpan()));
        var original = execStore.findOtelTrace("orders", "wfe_test123").orElseThrow();
        var writer = new RuntimeExecutionFeedbackService(feedback, execStore,
                mock(RuntimeWorkflowOtelTraceExporter.class), mapper);
        assertEquals(503, assertThrows(ExecutionException.class,
                () -> writer.appendClientSpans("orders", 10L, "wfe_test123", request)).status());
        assertEquals(original, execStore.findOtelTrace("orders", "wfe_test123").orElseThrow());

        var view = execStore.findById("orders", "wfe_test123").orElseThrow();
        execStore.save(10L, "orders", view, null, "{broken");
        assertEquals(503, assertThrows(ExecutionException.class,
                () -> service.appendClientSpans("orders", 10L, "wfe_test123", request)).status());
        assertEquals("{broken", execStore.requireFeedbackTarget("orders", "wfe_test123").traceJson());
    }

    private static ClientSpanInput minimalSpan() {
        return new ClientSpanInput(null, null, "client.span", null, 100L, 100L, null, null, null);
    }
}
