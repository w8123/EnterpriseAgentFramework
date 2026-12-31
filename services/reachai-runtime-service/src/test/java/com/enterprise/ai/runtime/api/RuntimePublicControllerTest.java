package com.enterprise.ai.runtime.api;

import com.enterprise.ai.runtime.route.RuntimeRouteEvaluationService;
import com.enterprise.ai.runtime.route.RuntimeRouteEvaluationView;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.supervisor.RuntimeAgentExecutionService;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsQueryService;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsComparisonView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsDiagnosticsView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsDetailView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsSummaryView;
import com.enterprise.ai.runtime.trace.RuntimeTraceDetailView;
import com.enterprise.ai.runtime.trace.RuntimeTraceNodeView;
import com.enterprise.ai.runtime.trace.RuntimeTraceQueryService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.io.IOException;
import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RuntimePublicControllerTest {

    @Test
    void keepsPublicRuntimeRouteShapeOnRuntimeService() throws Exception {
        Method executeAgent = RuntimePublicController.class
                .getDeclaredMethod("executeAgent", Map.class);
        Method executeAgentDetailed = RuntimePublicController.class
                .getDeclaredMethod("executeAgentDetailed", Map.class);
        Method executeAgentStream = RuntimePublicController.class
                .getDeclaredMethod("executeAgentStream", Map.class);
        Method clearAgentSession = RuntimePublicController.class
                .getDeclaredMethod("clearAgentSession", String.class);
        Method routeEvaluation = RuntimePublicController.class.getDeclaredMethod("routeEvaluation", int.class);
        Method getTrace = RuntimePublicController.class.getDeclaredMethod("getTrace", String.class);
        Method runOpsDetail = RuntimePublicController.class.getDeclaredMethod("runOpsDetail", String.class);
        Method runOpsRecent = RuntimePublicController.class
                .getDeclaredMethod("runOpsRecent", String.class, String.class, String.class, String.class,
                        String.class, String.class, String.class, String.class, int.class, int.class);
        Method runOpsOverview = RuntimePublicController.class
                .getDeclaredMethod("runOpsOverview", List.class, int.class);
        Method runOpsDiagnostics = RuntimePublicController.class
                .getDeclaredMethod("runOpsDiagnostics", String.class, String.class, String.class, String.class,
                        String.class, String.class, String.class, int.class, int.class);
        Method runOpsCompare = RuntimePublicController.class
                .getDeclaredMethod("runOpsCompare", String.class, String.class);

        assertArrayEquals(new String[] {"/api/runtime/agents/execute"},
                executeAgent.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/runtime/agents/execute/detailed"},
                executeAgentDetailed.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/runtime/agents/execute/stream"},
                executeAgentStream.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[] {"/api/runtime/agents/sessions/{sessionId}"},
                clearAgentSession.getAnnotation(DeleteMapping.class).value());
        assertArrayEquals(new String[] {"/api/runtime/agents/route-evaluation"},
                routeEvaluation.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/traces/{traceId}"}, getTrace.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/runops/traces/{traceId}"}, runOpsDetail.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/runops/traces/recent"}, runOpsRecent.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/runops/overview"}, runOpsOverview.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/runops/diagnostics"}, runOpsDiagnostics.getAnnotation(GetMapping.class).value());
        assertArrayEquals(new String[] {"/api/runops/traces/{traceId}/compare/{candidateTraceId}"},
                runOpsCompare.getAnnotation(GetMapping.class).value());
    }

    @Test
    void toExecutionErrorPayloadKeepsCodeTraceAndOmitsReasoning() {
        Map<String, Object> result = Map.of(
                "success", false,
                "answer", "模型在生成最终答案前达到最大输出长度，请提高最大输出或关闭思考模式后重试。",
                "sessionId", "s1",
                "metadata", Map.of(
                        "code", "MODEL_OUTPUT_TOKEN_LIMIT",
                        "traceId", "t1",
                        "model", Map.of(
                                "finishReason", "length",
                                "modelInstanceId", "seed-deepseek-v4-flash",
                                "reasoningContent", "secret-chain",
                                "usage", Map.of("completionTokens", 4096),
                                "eventCounts", Map.of("reasoningDeltaCount", 3)
                        )));
        Map<String, Object> payload = AgentExecutionResponse.toExecutionErrorPayload(
                result, Map.of("sessionId", "s1"));

        assertEquals("MODEL_OUTPUT_TOKEN_LIMIT", payload.get("code"));
        assertEquals("t1", payload.get("traceId"));
        assertEquals("s1", payload.get("sessionId"));
        assertTrue(String.valueOf(payload.get("message")).contains("最大输出长度"));
        assertFalse(String.valueOf(payload).contains("secret-chain"));
        @SuppressWarnings("unchecked")
        Map<String, Object> metadata = (Map<String, Object>) payload.get("metadata");
        assertEquals("length", metadata.get("finishReason"));
        assertEquals("seed-deepseek-v4-flash", metadata.get("modelInstanceId"));
    }

    @Test
    void isExecutionFailureDetectsSuccessFalse() {
        assertTrue(AgentExecutionResponse.isExecutionFailure(Map.of("success", false)));
        assertFalse(AgentExecutionResponse.isExecutionFailure(Map.of("success", true)));
    }

    @Test
    void isSupervisorCancelledReadsMetadataCode() {
        assertTrue(AgentExecutionResponse.isSupervisorCancelled(Map.of(
                "success", false,
                "metadata", Map.of("code", "SUPERVISOR_CANCELLED"))));
        assertFalse(AgentExecutionResponse.isSupervisorCancelled(Map.of(
                "success", false,
                "metadata", Map.of("code", "AGENT_EXECUTION_FAILED"))));
    }

    @Test
    void executeAgentStreamRegistersLifecycleCancelBeforeAsyncStart() throws Exception {
        assertStreamCallbackCancelsRequest("completionCallback");
    }

    @Test
    void executeAgentStreamTimeoutCallbackCancelsRequest() throws Exception {
        assertStreamCallbackCancelsRequest("timeoutCallback");
    }

    @Test
    void executeAgentStreamErrorCallbackCancelsRequest() throws Exception {
        assertStreamCallbackCancelsRequest("errorCallback");
    }

    private void assertStreamCallbackCancelsRequest(String callbackName) throws Exception {
        var executionService = mock(RuntimeAgentExecutionService.class);
        var started = new CompletableFuture<RuntimeAgentExecutionCancellation>();
        var release = new CountDownLatch(1);
        var cancelledSeen = new CompletableFuture<Boolean>();
        when(executionService.execute(any(), eq(true), any(), any())).thenAnswer(invocation -> {
            RuntimeAgentExecutionCancellation cancellation = invocation.getArgument(3);
            started.complete(cancellation);
            cancelledSeen.complete(release.await(10, TimeUnit.SECONDS) && cancellation.isCancelled());
            return Map.of("success", true, "answer", "ok",
                    "metadata", Map.of("code", "SUPERVISOR_COMPLETED", "contentStreamed", true));
        });

        var executor = new AgentStreamExecutor(1);
        try {
            var controller = streamController(executionService, mock(SseHeartbeatSupport.class), executor);
            var response = controller.executeAgentStream(Map.of("agentId", "a1", "message", "hi"));
            assertEquals(HttpStatus.OK, response.getStatusCode());
            SseEmitter emitter = response.getBody();
            assertNotNull(emitter);
            assertEquals("no", response.getHeaders().getFirst("X-Accel-Buffering"));
            var cancellation = started.get(5, TimeUnit.SECONDS);
            assertNotNull(cancellation);
            assertFalse(cancellation.isCancelled());

            // Without a servlet container, drive the registered callback while execution is in flight.
            Object callback = registeredCallback(emitter, callbackName);
            if ("errorCallback".equals(callbackName)) {
                @SuppressWarnings("unchecked")
                var error = (java.util.function.Consumer<Throwable>) callback;
                error.accept(new IOException("client disconnected"));
            } else {
                ((Runnable) callback).run();
            }
            assertTrue(cancellation.isCancelled(), callbackName + " must cancel the request");
            release.countDown();
            assertTrue(cancelledSeen.get(5, TimeUnit.SECONDS), "the executing agent must observe cancellation");
        } finally {
            release.countDown();
            executor.destroy();
        }
    }

    @Test
    void streamRegistersCallbacksBeforeSubmissionAndDoesNotRunRejectedTurns() {
        var executionService = mock(RuntimeAgentExecutionService.class);
        var heartbeat = mock(SseHeartbeatSupport.class);
        var executor = mock(AgentStreamExecutor.class);
        when(executor.tryStart(any())).thenAnswer(invocation -> {
            var emitter = ArgumentCaptor.forClass(SseEmitter.class);
            verify(heartbeat).start(emitter.capture(), eq(8000L), any());
            for (String name : List.of("completionCallback", "timeoutCallback", "errorCallback")) {
                registeredCallback(emitter.getValue(), name);
            }
            return false;
        });

        var response = streamController(executionService, heartbeat, executor)
                .executeAgentStream(Map.of("agentId", "a1", "message", "hi"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        assertNull(response.getBody());
        verify(executor).tryStart(any());
        verifyNoInteractions(executionService);
    }

    private static RuntimePublicController streamController(RuntimeAgentExecutionService executionService,
                                                            SseHeartbeatSupport heartbeat, AgentStreamExecutor executor) {
        return new RuntimePublicController(mock(RuntimeTraceQueryService.class), executionService,
                mock(RuntimeRouteEvaluationService.class), mock(RuntimeRunOpsQueryService.class),
                heartbeat, 8000L, executor);
    }

    private static Object registeredCallback(SseEmitter emitter, String fieldName) throws ReflectiveOperationException {
        var field = ResponseBodyEmitter.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        Object callback = field.get(emitter);
        assertNotNull(callback, fieldName + " must exist");
        var delegates = callback.getClass().getDeclaredField("delegates");
        delegates.setAccessible(true);
        assertTrue(delegates.get(callback) instanceof List<?> list && !list.isEmpty(),
                fieldName + " must be registered before async start");
        return callback;
    }

    @Test
    void executeAgentDelegatesToRuntimeAgentExecutionService() {
        RuntimeAgentExecutionService executionService = mock(RuntimeAgentExecutionService.class);
        RuntimePublicController controller = controller(mock(RuntimeTraceQueryService.class), executionService);
        Map<String, Object> request = Map.of("agentId", "orders-bot", "message", "hello");
        Map<String, Object> expected = Map.of(
                "success", true,
                "answer", "hello from Runtime GraphSpec",
                "metadata", Map.of("code", "RUNTIME_GRAPH_EXECUTED"));
        when(executionService.execute(request, false)).thenReturn(expected);

        ResponseEntity<Map<String, Object>> response = controller.executeAgent(request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(expected, response.getBody());
        verify(executionService).execute(request, false);
    }

    @Test
    void executeAgentDetailedDelegatesToRuntimeAgentExecutionService() {
        RuntimeAgentExecutionService executionService = mock(RuntimeAgentExecutionService.class);
        RuntimePublicController controller = controller(mock(RuntimeTraceQueryService.class), executionService);
        Map<String, Object> request = Map.of("agentId", "orders-bot", "message", "hello");
        Map<String, Object> expected = Map.of(
                "success", true,
                "answer", "hello from Runtime GraphSpec",
                "steps", List.of(Map.of("name", "resolve-workflow", "detail", "wf-orders")),
                "metadata", Map.of("code", "RUNTIME_GRAPH_EXECUTED"));
        when(executionService.execute(request, true)).thenReturn(expected);

        ResponseEntity<Map<String, Object>> response = controller.executeAgentDetailed(request);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(expected, response.getBody());
        verify(executionService).execute(request, true);
    }

    @Test
    void sessionOwnershipConflictReturnsConflictStatus() {
        RuntimeAgentExecutionService executionService = mock(RuntimeAgentExecutionService.class);
        RuntimePublicController controller = controller(mock(RuntimeTraceQueryService.class), executionService);
        Map<String, Object> request = Map.of("agentId", "orders-bot", "sessionId", "owned-session");
        Map<String, Object> expected = Map.of(
                "success", false,
                "answer", "sessionId already belongs to another identity",
                "metadata", Map.of("code", "RUNTIME_SESSION_OWNERSHIP_CONFLICT"));
        when(executionService.execute(request, false)).thenReturn(expected);

        ResponseEntity<Map<String, Object>> response = controller.executeAgent(request);

        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertEquals(expected, response.getBody());
    }

    @Test
    void publicSessionClearFailsClosedWithoutTrustedIdentity() {
        RuntimeAgentExecutionService executionService = mock(RuntimeAgentExecutionService.class);
        RuntimePublicController controller = controller(mock(RuntimeTraceQueryService.class), executionService);

        ResponseEntity<Void> response = controller.clearAgentSession("session-1");

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        verify(executionService, never()).clearSession(eq("session-1"), any());
    }

    @Test
    void delegatesTraceDetailToRuntimeTraceQueryService() {
        RuntimeTraceQueryService traceQueryService = mock(RuntimeTraceQueryService.class);
        RuntimePublicController controller = controller(traceQueryService);
        RuntimeTraceDetailView detail = new RuntimeTraceDetailView("trace-1", List.of(new RuntimeTraceNodeView(
                1L,
                "runtime_tool_call_log",
                "trace-1",
                "Order Agent",
                "order.lookup",
                null,
                null,
                null,
                null,
                null,
                "{}",
                "ok",
                true,
                null,
                12,
                30,
                LocalDateTime.parse("2026-06-29T12:00:00")
        )));
        when(traceQueryService.getTraceDetail("trace-1")).thenReturn(Optional.of(detail));

        ResponseEntity<?> response = controller.getTrace("trace-1");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(detail, response.getBody());
        verify(traceQueryService).getTraceDetail("trace-1");
    }

    @Test
    void returnsNotFoundWhenTraceDoesNotExist() {
        RuntimeTraceQueryService traceQueryService = mock(RuntimeTraceQueryService.class);
        RuntimePublicController controller = controller(traceQueryService);
        when(traceQueryService.getTraceDetail("missing")).thenReturn(Optional.empty());

        ResponseEntity<?> response = controller.getTrace("missing");

        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
    }

    @Test
    void delegatesRouteEvaluationToRuntimeRouteEvaluationService() {
        RuntimeTraceQueryService traceQueryService = mock(RuntimeTraceQueryService.class);
        RuntimeRouteEvaluationService routeEvaluationService = mock(RuntimeRouteEvaluationService.class);
        RuntimePublicController controller =
                new RuntimePublicController(
                        traceQueryService,
                        mock(RuntimeAgentExecutionService.class),
                        routeEvaluationService,
                        mock(RuntimeRunOpsQueryService.class),
                        mock(SseHeartbeatSupport.class), 8000L, mock(AgentStreamExecutor.class));
        RuntimeRouteEvaluationView expected = new RuntimeRouteEvaluationView(
                30,
                11,
                7,
                Map.of("GENERAL_CHAT", 5L),
                Map.of("agent-a", 2L),
                true,
                "keep collecting trace");
        when(routeEvaluationService.evaluate(30)).thenReturn(expected);

        ResponseEntity<RuntimeRouteEvaluationView> response = controller.routeEvaluation(30);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(expected, response.getBody());
        verify(routeEvaluationService).evaluate(30);
    }

    @Test
    void delegatesRunOpsDetailToRuntimeRunOpsQueryService() {
        RuntimeRunOpsQueryService runOpsQueryService = mock(RuntimeRunOpsQueryService.class);
        RuntimePublicController controller = new RuntimePublicController(
                mock(RuntimeTraceQueryService.class),
                mock(RuntimeAgentExecutionService.class),
                mock(RuntimeRouteEvaluationService.class),
                runOpsQueryService,
                mock(SseHeartbeatSupport.class), 8000L, mock(AgentStreamExecutor.class));
        RuntimeRunOpsDetailView expected = new RuntimeRunOpsDetailView(
                runOpsSummary("trace-1"), List.of(), List.of(), List.of(), null, List.of(), List.of());
        when(runOpsQueryService.detail("trace-1")).thenReturn(expected);

        ResponseEntity<?> response = controller.runOpsDetail("trace-1");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(expected, response.getBody());
        verify(runOpsQueryService).detail("trace-1");
    }

    @Test
    void returnsBadRequestWhenRunOpsDetailIsMissing() {
        RuntimeRunOpsQueryService runOpsQueryService = mock(RuntimeRunOpsQueryService.class);
        RuntimePublicController controller = new RuntimePublicController(
                mock(RuntimeTraceQueryService.class),
                mock(RuntimeAgentExecutionService.class),
                mock(RuntimeRouteEvaluationService.class),
                runOpsQueryService,
                mock(SseHeartbeatSupport.class), 8000L, mock(AgentStreamExecutor.class));
        when(runOpsQueryService.detail("missing")).thenThrow(new IllegalArgumentException("RunOps 运行记录不存在: missing"));

        ResponseEntity<?> response = controller.runOpsDetail("missing");

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(new RuntimePublicController.ApiErrorResponse(
                "RunOps 运行记录不存在: missing"), response.getBody());
    }

    @Test
    void delegatesRunOpsRecentToRuntimeRunOpsQueryService() {
        RuntimeRunOpsQueryService runOpsQueryService = mock(RuntimeRunOpsQueryService.class);
        RuntimePublicController controller = new RuntimePublicController(
                mock(RuntimeTraceQueryService.class),
                mock(RuntimeAgentExecutionService.class),
                mock(RuntimeRouteEvaluationService.class),
                runOpsQueryService,
                mock(SseHeartbeatSupport.class), 8000L, mock(AgentStreamExecutor.class));
        List<RuntimeRunOpsSummaryView> expected = List.of(runOpsSummary("trace-1"));
        when(runOpsQueryService.recent(
                "demoqa", "COMPLETED", "AGENT", "DEBUG", "agent-1", "user-1", "session-1", null, 25, 14))
                .thenReturn(expected);

        ResponseEntity<List<RuntimeRunOpsSummaryView>> response = controller.runOpsRecent(
                "demoqa", "COMPLETED", "AGENT", "DEBUG", "agent-1", "user-1", "session-1", null, 25, 14);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(expected, response.getBody());
        verify(runOpsQueryService).recent(
                "demoqa", "COMPLETED", "AGENT", "DEBUG", "agent-1", "user-1", "session-1", null, 25, 14);
    }

    @Test
    void delegatesRunOpsCompareToRuntimeRunOpsQueryService() {
        RuntimeRunOpsQueryService runOpsQueryService = mock(RuntimeRunOpsQueryService.class);
        RuntimePublicController controller = new RuntimePublicController(
                mock(RuntimeTraceQueryService.class),
                mock(RuntimeAgentExecutionService.class),
                mock(RuntimeRouteEvaluationService.class),
                runOpsQueryService,
                mock(SseHeartbeatSupport.class), 8000L, mock(AgentStreamExecutor.class));
        RuntimeRunOpsComparisonView expected = new RuntimeRunOpsComparisonView(
                runOpsSummary("baseline"), runOpsSummary("candidate"), List.of(), List.of(), List.of(), List.of());
        when(runOpsQueryService.compare("baseline", "candidate")).thenReturn(expected);

        ResponseEntity<?> response = controller.runOpsCompare("baseline", "candidate");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(expected, response.getBody());
        verify(runOpsQueryService).compare("baseline", "candidate");
    }

    @Test
    void delegatesRunOpsDiagnosticsToRuntimeRunOpsQueryService() {
        RuntimeRunOpsQueryService runOpsQueryService = mock(RuntimeRunOpsQueryService.class);
        RuntimePublicController controller = new RuntimePublicController(
                mock(RuntimeTraceQueryService.class),
                mock(RuntimeAgentExecutionService.class),
                mock(RuntimeRouteEvaluationService.class),
                runOpsQueryService,
                mock(SseHeartbeatSupport.class), 8000L, mock(AgentStreamExecutor.class));
        RuntimeRunOpsDiagnosticsView expected = new RuntimeRunOpsDiagnosticsView(List.of(), List.of());
        when(runOpsQueryService.diagnostics(
                "demoqa", "FAILED", "AGENT", "EMBED", "agent-1", "user-1", null, 25, 14))
                .thenReturn(expected);

        ResponseEntity<RuntimeRunOpsDiagnosticsView> response = controller.runOpsDiagnostics(
                "demoqa", "FAILED", "AGENT", "EMBED", "agent-1", "user-1", null, 25, 14);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(expected, response.getBody());
        verify(runOpsQueryService).diagnostics(
                "demoqa", "FAILED", "AGENT", "EMBED", "agent-1", "user-1", null, 25, 14);
    }

    @Test
    void unsignedRuntimeReplayEndpointIsAbsent() {
        assertFalse(java.util.Arrays.stream(RuntimePublicController.class.getDeclaredMethods())
                .map(method -> method.getAnnotation(PostMapping.class))
                .filter(java.util.Objects::nonNull)
                .flatMap(mapping -> java.util.Arrays.stream(mapping.value()))
                .anyMatch(path -> path.endsWith("/replay")));
    }

    private RuntimePublicController controller(RuntimeTraceQueryService traceQueryService) {
        return controller(traceQueryService, mock(RuntimeAgentExecutionService.class));
    }

    private RuntimePublicController controller(RuntimeTraceQueryService traceQueryService,
                                                           RuntimeAgentExecutionService executionService) {
        return new RuntimePublicController(
                traceQueryService,
                executionService,
                mock(RuntimeRouteEvaluationService.class),
                mock(RuntimeRunOpsQueryService.class),
                mock(SseHeartbeatSupport.class), 8000L, mock(AgentStreamExecutor.class));
    }

    private RuntimeRunOpsSummaryView runOpsSummary(String traceId) {
        return new RuntimeRunOpsSummaryView(
                traceId,
                "AGENT",
                "DEBUG",
                "COMPLETED",
                null,
                "orders",
                "tenant-1",
                "session-1",
                "user-1",
                "agent-1",
                "orders-agent",
                "Order Agent",
                1L,
                1,
                null,
                null,
                null,
                null,
                null,
                "AGENTSCOPE",
                "hello",
                "answer",
                null,
                null,
                LocalDateTime.parse("2026-06-29T12:00:00"),
                LocalDateTime.parse("2026-06-29T12:00:03"),
                3000,
                10,
                1,
                0,
                0,
                0,
                0,
                0,
                null,
                Map.of());
    }
    @Test
    void publicAndTrustedTurnsUseTheSameHttpStatusAndTerminalEvents() {
        for (var expected : Map.of("RUNTIME_INTERACTION_NOT_FOUND", 404,
                "RUNTIME_INTERACTION_CANCELLED", 400, "RUNTIME_INTERACTION_CONFLICT", 409,
                "RUNTIME_INTERACTION_EXPIRED", 410, "RUNTIME_INTERACTION_FORBIDDEN", 403).entrySet()) {
            var result = Map.<String, Object>of("success", false, "code", expected.getKey(),
                    "metadata", Map.of("code", "UNRELATED"), "answer", "failed");
            assertEquals(expected.getValue(), AgentExecutionResponse.responseForAgentResult(result).getStatusCode().value());
            for (boolean diagnostics : new boolean[]{true, false}) {
                var events = new java.util.ArrayList<String>();
                AgentExecutionResponse.emitTerminal(result, Map.of(), diagnostics, (event, data) -> {
                    events.add(event);
                    assertEquals(expected.getKey(), ((Map<?,?>) data).get("code"));
                });
                assertEquals(java.util.List.of("execution.error"), events);
                events.clear();
                AgentExecutionResponse.emitTerminal(Map.of("success", false, "code", "SUPERVISOR_CANCELLED"),
                        Map.of(), diagnostics, (event, data) -> events.add(event));
                assertTrue(events.isEmpty());
                AgentExecutionResponse.emitTerminal(Map.of("success", false, "uiRequest", Map.of(),
                        "metadata", Map.of("code", "AGENT_INPUT_REQUIRED")), Map.of(), diagnostics,
                        (event, data) -> events.add(event));
                assertEquals(java.util.List.of("ui.requested", "turn.waiting", "execution.completed"), events);
            }
        }
    }
}
