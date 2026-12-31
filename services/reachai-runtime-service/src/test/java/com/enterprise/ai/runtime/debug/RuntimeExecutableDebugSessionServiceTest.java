package com.enterprise.ai.runtime.debug;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.event.RuntimeExecutionEvent;
import com.enterprise.ai.runtime.execution.event.RuntimeExecutionEventType;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDebugService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeExecutableDebugSessionServiceTest {
    @Test
    void supersededDebugTargetsDoNotDispatch() {
        for (var target : List.of("AGENT_WORKING_COPY", "EXECUTABLE_WORKING_COPY")) {
            var request = new RuntimeExecutableDebugSessionService.CreateRequest(
                    target, Map.of("graphSpecJson", "{}"), "message", Map.of(), Map.of(), null);
            assertThrows(IllegalArgumentException.class, () -> service.create(OWNER, request));
        }
        var legacy = new RuntimeExecutableDebugSessionService.CreateRequest("WORKFLOW_WORKING_COPY",
                Map.of("graphSpec", Map.of("nodes", List.of())), "message", Map.of(), Map.of(), null);
        assertThrows(IllegalArgumentException.class, () -> service.create(OWNER, legacy));
        verify(workflowDebugService, never()).captureDefinition(any());
    }

    @Test
    void concurrentParentAndChildCancellationDeliversEachRegistrationOnce() throws Exception {
        for (int i = 0; i < 50; i++) {
            var parent = new RuntimeGraphSpecExecutionCancellation();
            var child = RuntimeGraphSpecExecutionCancellation.childOf(parent);
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            var cancel = CompletableFuture.runAsync(parent::cancel);
            child.onCancel(calls::incrementAndGet);
            child.cancel();
            cancel.get(2, TimeUnit.SECONDS);
            assertEquals(1, calls.get());
        }
    }

    private static final com.enterprise.ai.runtime.debug.RuntimeDebugSessionOwner OWNER =
            new com.enterprise.ai.runtime.debug.RuntimeDebugSessionOwner("default", "42");

    private com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase database;
    private RuntimeExecutableDebugSessionMapper mapper;
    private final RuntimeWorkflowDebugService workflowDebugService = mock(RuntimeWorkflowDebugService.class);
    private final ObjectMapper objectMapper = JsonMapper.builder().findAndAddModules().build();
    private RuntimeExecutableDebugSessionService service;

    @org.junit.jupiter.api.BeforeEach
    void capturedDefinitionFixture() throws Exception {
        database = new com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase(
                List.of("runtime_executable_debug_session"), RuntimeExecutableDebugSessionMapper.class);
        mapper = org.mockito.Mockito.spy(database.mapper(RuntimeExecutableDebugSessionMapper.class));
        service = new RuntimeExecutableDebugSessionService(
                new RuntimeDebugSessionStore(mapper, objectMapper, mock(RuntimeDebugExecutionLifecycle.class)),
                workflowDebugService, objectMapper, null, 8000);
        when(workflowDebugService.captureDefinition(any())).thenAnswer(invocation -> {
            RuntimeWorkflowDebugService.DebugRunRequest request = invocation.getArgument(0);
            return new RuntimeWorkflowDebugService.DebugDefinition(null, null, null, "GENERAL", null, null,
                    "GRAPH_SPEC", null, request.graphSpecJson(), null);
        });
    }

    @org.junit.jupiter.api.AfterEach
    void closeDatabase() { if (database != null) database.close(); }

    @Test
    void createRequestRejectsRemovedDraftDefinitionField() {
        assertThrows(Exception.class, () -> objectMapper.readValue("""
                {
                  "targetType":"WORKFLOW_WORKING_COPY",
                  "draftDefinition":{"workflowId":"wf-1"}
                }
                """, RuntimeExecutableDebugSessionService.CreateRequest.class));
    }

    @Test
    void createPersistsSessionAndReturnsFrontendCompatibleView() {
        RuntimeWorkflowDebugService.DebugRunResult run = new RuntimeWorkflowDebugService.DebugRunResult(
                "run-1",
                "trace-1",
                null,
                "WORKFLOW",
                true,
                "COMPLETED",
                "answer ok",
                "answer",
                List.of(),
                null,
                List.of(new RuntimeWorkflowDebugService.DebugStepResult(
                        0, "answer", "ANSWER", "Answer", "SUCCESS", null, null, 0L,
                        Map.of(), Map.of("answer", "answer ok"), null, Map.of(), Map.of(),
                        "execute-node", null, null, null, null, null, null, null)),
                Map.of("lastOutput", "answer ok"),
                null,
                null);
        when(workflowDebugService.startSessionDebug(any(), any(), any(), any(), any())).thenReturn(run);

        RuntimeExecutableDebugSessionService.SessionView view = service.create(OWNER,
                new RuntimeExecutableDebugSessionService.CreateRequest(
                        "WORKFLOW_WORKING_COPY",
                        Map.of("graphSpecJson", "{\"schemaVersion\":2,\"entryNodeId\":\"answer\",\"nodes\":[{\"id\":\"answer\",\"type\":\"ANSWER\"}],\"edges\":[],\"exitNodeIds\":[\"answer\"]}"),
                        "hello",
                        Map.of("channel", "studio"),
                        Map.of(), null));

        ArgumentCaptor<RuntimeExecutableDebugSessionEntity> captor =
                ArgumentCaptor.forClass(RuntimeExecutableDebugSessionEntity.class);
        verify(mapper).insert(captor.capture());
        RuntimeExecutableDebugSessionEntity inserted = captor.getValue();
        assertNotNull(inserted.getId());
        assertEquals(inserted.getId(), view.sessionId());
        assertEquals(inserted.getRunId(), view.runId());
        assertEquals(inserted.getTraceId(), view.traceId());
        assertEquals("WORKFLOW_WORKING_COPY", view.targetType());
        assertEquals("COMPLETED", view.status());
        assertEquals("answer ok", view.answer());
        assertEquals(2, view.messages().size());
        assertEquals("user", view.messages().get(0).role());
        assertEquals("assistant", view.messages().get(1).role());
        assertEquals(1, view.steps().size());
        assertEquals("answer ok", view.stateSnapshot().get("lastOutput"));
    }

    @Test
    void streamCreateReturnsSseEmitter() throws Exception {
        CountDownLatch persisted = new CountDownLatch(1);
        doAnswer(call -> {
            RuntimeExecutableDebugSessionEntity row = (RuntimeExecutableDebugSessionEntity) call.callRealMethod();
            if (row != null && "COMPLETED".equals(row.getStatus())) persisted.countDown();
            return row;
        }).when(mapper).selectById(any());
        when(workflowDebugService.startSessionDebug(any(), any(), any(), any(), any())).thenReturn(
                new RuntimeWorkflowDebugService.DebugRunResult("unused", "unused", null, "WORKFLOW", true,
                        "COMPLETED", "ok", null, List.of(), null, List.of(), Map.of(), null, null));
        org.springframework.web.servlet.mvc.method.annotation.SseEmitter emitter = service.streamCreate(OWNER,
                new RuntimeExecutableDebugSessionService.CreateRequest(
                        "WORKFLOW_WORKING_COPY",
                        Map.of("graphSpecJson", "{\"schemaVersion\":2,\"entryNodeId\":\"answer\",\"nodes\":[{\"id\":\"answer\",\"type\":\"ANSWER\"}],\"edges\":[],\"exitNodeIds\":[\"answer\"]}"),
                        "hello",
                        Map.of(),
                        Map.of(), null));

        assertNotNull(emitter);
        assertTrue(persisted.await(5, TimeUnit.SECONDS));
    }

    @Test
    void submitContinuesWaitingSessionFromCurrentNode() {
        RuntimeExecutableDebugSessionEntity existing = waitingSessionEntity();
        existing.setOwnerTenantId(OWNER.tenantId());
        existing.setOwnerUserId(OWNER.userId());
        mapper.insert(existing);
        RuntimeWorkflowDebugService.DebugRunResult run = new RuntimeWorkflowDebugService.DebugRunResult(
                "run-1",
                "trace-1",
                null,
                "WORKFLOW",
                true,
                "COMPLETED",
                "{approved=true}",
                "confirm",
                List.of(),
                null,
                List.of(),
                Map.of("lastOutput", "{approved=true}"),
                null,
                null);
        when(workflowDebugService.resumeSessionDebug(any(), any(), any(), any(), any())).thenReturn(run);

        RuntimeExecutableDebugSessionService.SessionView view = service.submit(OWNER,
                "session-1",
                new RuntimeExecutableDebugSessionService.SubmitRequest(
                        "submit",
                        Map.of("approved", true),
                        null, "wfi_debug1", "submit-1"));

        ArgumentCaptor<RuntimeWorkflowDebugService.DebugInput> requestCaptor =
                ArgumentCaptor.forClass(RuntimeWorkflowDebugService.DebugInput.class);
        var continuationCaptor = ArgumentCaptor.forClass(RuntimeWorkflowDebugService.DebugContinuation.class);
        verify(workflowDebugService).resumeSessionDebug(any(), requestCaptor.capture(), continuationCaptor.capture(), any(), any());
        assertEquals("confirm", continuationCaptor.getValue().entryNodeId());
        assertEquals("trace-1", continuationCaptor.getValue().run().traceId());
        assertEquals("run-1", continuationCaptor.getValue().run().runId());
        assertNull(requestCaptor.getValue().debugOptions().get("entryNodeId"));
        assertNull(requestCaptor.getValue().debugOptions().get("submittedPayload"));
        @SuppressWarnings("unchecked")
        Map<String, Object> resume = (Map<String, Object>) requestCaptor.getValue().inputParams()
                .get("__interactionResume");
        assertEquals("confirm", resume.get("nodeId"));
        assertEquals("submit", resume.get("action"));
        assertEquals(Map.of("approved", true), resume.get("values"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<UpdateWrapper<RuntimeExecutableDebugSessionEntity>> updateCaptor =
                ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(mapper, atLeastOnce()).update(any(), updateCaptor.capture());
        String sqlSegment = String.valueOf(updateCaptor.getAllValues().get(0).getSqlSegment());
        assertTrue(sqlSegment.contains("SUSPENDED") || sqlSegment.toLowerCase().contains("status"),
                "CAS must constrain status=SUSPENDED revision: " + sqlSegment);
        assertEquals(2, mapper.selectById("session-1").getRevision());
        verify(mapper, never()).updateById(existing);
        assertEquals("COMPLETED", view.status());
        assertEquals("{approved=true}", view.answer());
    }

    @Test
    void concurrentSubmitOnlyOneCallsDebugRun() throws Exception {
        RuntimeExecutableDebugSessionEntity existing = waitingSessionEntity();
        existing.setOwnerTenantId(OWNER.tenantId());
        existing.setOwnerUserId(OWNER.userId());
        mapper.insert(existing);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger debugRuns = new AtomicInteger();
        RuntimeWorkflowDebugService.DebugRunResult run = new RuntimeWorkflowDebugService.DebugRunResult(
                "run-1", "trace-1", null, "WORKFLOW", true, "COMPLETED", "done", "confirm",
                List.of(), null, List.of(), Map.of("lastOutput", "done"), null, null);
        when(workflowDebugService.resumeSessionDebug(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            debugRuns.incrementAndGet();
            started.countDown();
            assertTrue(release.await(3, TimeUnit.SECONDS));
            return run;
        });

        CompletableFuture<Object> first = CompletableFuture.supplyAsync(() -> {
            try {
                return service.submit(OWNER, "session-1", new RuntimeExecutableDebugSessionService.SubmitRequest(
                        "submit", Map.of("approved", true), null, "wfi_debug1", "idem-a"));
            } catch (RuntimeException ex) {
                return ex;
            }
        });
        assertTrue(started.await(3, TimeUnit.SECONDS));
        CompletableFuture<Object> second = CompletableFuture.supplyAsync(() -> {
            try {
                return service.submit(OWNER, "session-1", new RuntimeExecutableDebugSessionService.SubmitRequest(
                        "submit", Map.of("approved", true), null, "wfi_debug1", "idem-b"));
            } catch (RuntimeException ex) {
                return ex;
            }
        });
        release.countDown();
        Object firstResult = first.get(5, TimeUnit.SECONDS);
        Object secondResult = second.get(5, TimeUnit.SECONDS);
        assertEquals(1, debugRuns.get(), "downstream debugRun must execute exactly once");
        assertTrue(firstResult instanceof RuntimeExecutableDebugSessionService.SessionView
                        || secondResult instanceof RuntimeExecutableDebugSessionService.SessionView);
        assertTrue(firstResult instanceof RuntimeException || secondResult instanceof RuntimeException
                        || firstResult instanceof RuntimeExecutableDebugSessionService.SessionView);
    }

    @Test
    void cancelDuringDebugResumeCannotBeOverwrittenByLateCompletion() throws Exception {
        mapper.insert(waitingSessionEntity());
        CountDownLatch debugStarted = new CountDownLatch(1);
        CountDownLatch releaseDebug = new CountDownLatch(1);
        RuntimeWorkflowDebugService.DebugRunResult run = new RuntimeWorkflowDebugService.DebugRunResult(
                "run-1", "trace-1", null, "WORKFLOW", true, "COMPLETED", "done", "confirm",
                List.of(), null, List.of(), Map.of("lastOutput", "done"), null, null);
        when(workflowDebugService.resumeSessionDebug(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            debugStarted.countDown();
            assertTrue(releaseDebug.await(3, TimeUnit.SECONDS));
            return run;
        });

        CompletableFuture<RuntimeExecutableDebugSessionService.SessionView> resume =
                CompletableFuture.supplyAsync(() -> service.submit(OWNER,
                        "session-1",
                        new RuntimeExecutableDebugSessionService.SubmitRequest(
                                "submit", Map.of("approved", true), null, "wfi_debug1", "idem-a")));
        assertTrue(debugStarted.await(3, TimeUnit.SECONDS));

        RuntimeExecutableDebugSessionService.SessionView cancelled = service.cancel(OWNER, "session-1");
        assertEquals("CANCELLED", cancelled.status());
        releaseDebug.countDown();

        RuntimeExecutableDebugSessionService.SessionView resumed = resume.get(5, TimeUnit.SECONDS);
        assertEquals("CANCELLED", resumed.status());
        assertEquals("CANCELLED", service.get(OWNER, "session-1").status());
    }

    @Test
    void sameIdempotencyKeyDifferentPayloadConflicts() {
        RuntimeExecutableDebugSessionEntity existing = waitingSessionEntity();
        existing.setIdempotencyKey("idem-1");
        existing.setSubmittedPayloadJson(
                "{\"action\":\"submit\",\"values\":{\"approved\":true},\"interactionId\":\"wfi_debug1\",\"nodeId\":\"confirm\"}");
        existing.setOwnerTenantId(OWNER.tenantId());
        existing.setOwnerUserId(OWNER.userId());
        mapper.insert(existing);

        assertThrows(IllegalStateException.class, () -> service.submit(OWNER,
                "session-1",
                new RuntimeExecutableDebugSessionService.SubmitRequest(
                        "submit", Map.of("approved", false), null, "wfi_debug1", "idem-1")));
        verify(workflowDebugService, never()).resumeSessionDebug(any(), any(), any(), any(), any());
    }

    @Test
    void duplicateWhileOriginalDebugResumeIsStillRunningDoesNotReportSuccess() {
        RuntimeExecutableDebugSessionEntity existing = waitingSessionEntity();
        existing.setStatus("RESUMING");
        existing.setExecutionDeadlineAt(java.time.LocalDateTime.now().plusMinutes(15));
        existing.setRevision(1);
        existing.setIdempotencyKey("idem-1");
        existing.setSubmittedPayloadJson(
                "{\"action\":\"submit\",\"values\":{\"approved\":true},\"interactionId\":\"wfi_debug1\",\"nodeId\":\"confirm\"}");
        existing.setOwnerTenantId(OWNER.tenantId());
        existing.setOwnerUserId(OWNER.userId());
        mapper.insert(existing);

        IllegalStateException error = assertThrows(IllegalStateException.class, () -> service.submit(OWNER,
                "session-1",
                new RuntimeExecutableDebugSessionService.SubmitRequest(
                        "submit", Map.of("approved", true), null, "wfi_debug1", "idem-1")));

        assertTrue(error.getMessage().contains("in progress"));
        verify(workflowDebugService, never()).resumeSessionDebug(any(), any(), any(), any(), any());
    }

    @Test
    void submitCancelWaitingSessionSetsCancelledWithoutDebugRun() {
        RuntimeExecutableDebugSessionEntity existing = waitingSessionEntity();
        existing.setUiRequestJson("{\"component\":\"confirm\",\"interactionId\":\"ix-1\"}");
        existing.setOwnerTenantId(OWNER.tenantId());
        existing.setOwnerUserId(OWNER.userId());
        mapper.insert(existing);

        RuntimeExecutableDebugSessionService.SessionView view = service.submit(OWNER,
                "session-1",
                new RuntimeExecutableDebugSessionService.SubmitRequest("cancel", Map.of(), null, "ix-1", "cancel-1"));

        assertEquals("CANCELLED", view.status());
        assertNull(view.currentNodeId());
        assertNull(view.uiRequest());
        verify(workflowDebugService, never()).resumeSessionDebug(any(), any(), any(), any(), any());
        assertEquals("CANCELLED", mapper.selectById("session-1").getStatus());
        assertNull(mapper.selectById("session-1").getCurrentNodeId());
    }

    @Test
    void submitCancelEmitSessionEventsWritesTurnCancelledNotFailed() throws Exception {
        RuntimeExecutableDebugSessionEntity existing = waitingSessionEntity();
        existing.setUiRequestJson("{\"component\":\"confirm\",\"interactionId\":\"ix-1\"}");
        existing.setOwnerTenantId(OWNER.tenantId());
        existing.setOwnerUserId(OWNER.userId());
        mapper.insert(existing);

        RuntimeExecutableDebugSessionService.SessionView view = service.submit(OWNER,
                "session-1",
                new RuntimeExecutableDebugSessionService.SubmitRequest("cancel", Map.of(), null, "ix-1", "cancel-1"));

        assertEquals("CANCELLED", view.status());
        assertNull(view.currentNodeId());
        assertNull(view.uiRequest());
        verify(workflowDebugService, never()).resumeSessionDebug(any(), any(), any(), any(), any());
        assertEquals("CANCELLED", mapper.selectById("session-1").getStatus());

        List<String> eventNames = new ArrayList<>();
        List<Object> payloads = new ArrayList<>();
        service.emitTerminalSessionEvents(view, (eventName, data) -> {
            eventNames.add(eventName);
            payloads.add(data);
        });

        assertTrue(eventNames.contains("turn.cancelled"), "SSE must contain turn.cancelled, got " + eventNames);
        assertFalse(eventNames.contains("turn.failed"), "CANCELLED must not emit turn.failed, got " + eventNames);
        assertFalse(eventNames.contains("error"), "CANCELLED must not emit error event");

        int cancelledIndex = eventNames.indexOf("turn.cancelled");
        @SuppressWarnings("unchecked")
        Map<String, Object> cancelledPayload = (Map<String, Object>) payloads.get(cancelledIndex);
        assertEquals("session-1", cancelledPayload.get("sessionId"));
        assertEquals("CANCELLED", cancelledPayload.get("status"));
    }

    @Test
    void streamSubmitCancelProducesTurnCancelledViaProductionSinkPath() throws Exception {
        RuntimeExecutableDebugSessionEntity existing = waitingSessionEntity();
        existing.setUiRequestJson("{\"component\":\"confirm\",\"interactionId\":\"ix-1\"}");
        existing.setOwnerTenantId(OWNER.tenantId());
        existing.setOwnerUserId(OWNER.userId());
        mapper.insert(existing);

        List<String> eventNames = new ArrayList<>();
        AtomicReference<Map<String, Object>> cancelledPayload = new AtomicReference<>();
        service.runStreamSubmit(OWNER, (eventName, data) -> {
            eventNames.add(eventName);
            if ("turn.cancelled".equals(eventName) && data instanceof Map<?, ?> map) {
                Map<String, Object> copy = new LinkedHashMap<>();
                map.forEach((k, v) -> copy.put(String.valueOf(k), v));
                cancelledPayload.set(copy);
            }
        }, "session-1", new RuntimeExecutableDebugSessionService.SubmitRequest("cancel", Map.of(), null, "ix-1", "cancel-1"),
                new RuntimeGraphSpecExecutionCancellation());

        assertTrue(eventNames.contains("turn.cancelled"));
        assertTrue(eventNames.contains("session.completed"));
        assertFalse(eventNames.contains("turn.failed"));
        assertNotNull(cancelledPayload.get());
        assertEquals("session-1", cancelledPayload.get().get("sessionId"));
        assertEquals("CANCELLED", cancelledPayload.get().get("status"));
        verify(workflowDebugService, never()).resumeSessionDebug(any(), any(), any(), any(), any());
    }

    @Test
    void terminalSseEventNameMapping() {
        assertEquals("turn.cancelled", RuntimeExecutableDebugSessionService.terminalSseEventName("CANCELLED"));
        assertEquals("turn.failed", RuntimeExecutableDebugSessionService.terminalSseEventName("FAILED"));
        assertEquals("turn.completed", RuntimeExecutableDebugSessionService.terminalSseEventName("COMPLETED"));
    }

    @Test
    void liveSinkSafeFinalOutputEmitsNodeDeltaAndMessageDeltaOnceEach() throws Exception {
        List<String> eventNames = new ArrayList<>();
        List<Object> payloads = new ArrayList<>();
        var sink = service.liveExecutionSink((eventName, data) -> {
            eventNames.add(eventName);
            payloads.add(data);
        });

        sink.onNodeStarted("llm-final", "LLM", "Final", Map.of(
                "nodeId", "llm-final", "nodeType", "LLM", "publicUserOutput", true));
        sink.onNodeDelta("llm-final", "LLM", "hello", Map.of(
                "nodeId", "llm-final", "nodeType", "LLM", "publicUserOutput", true));
        sink.onNodeCompleted("llm-final", "LLM", "Final", Map.of(
                "nodeId", "llm-final", "nodeType", "LLM", "publicUserOutput", true));

        assertEquals(List.of("node.started", "node.output.delta", "message.delta", "node.completed"), eventNames);
        assertEquals(1, eventNames.stream().filter("node.output.delta"::equals).count());
        assertEquals(1, eventNames.stream().filter("message.delta"::equals).count());
        @SuppressWarnings("unchecked")
        Map<String, Object> messageDelta = (Map<String, Object>) payloads.get(eventNames.indexOf("message.delta"));
        assertEquals("hello", messageDelta.get("text"));
    }

    @Test
    void liveSinkInternalNodeDoesNotEmitPublicMessageDelta() throws Exception {
        List<String> eventNames = new ArrayList<>();
        var sink = service.liveExecutionSink((eventName, data) -> eventNames.add(eventName));

        sink.onNodeStarted("intent", "INTENT_CLASSIFIER", "Intent", Map.of(
                "nodeId", "intent", "nodeType", "INTENT_CLASSIFIER", "publicUserOutput", false));
        sink.onNodeCompleted("intent", "INTENT_CLASSIFIER", "Intent", Map.of(
                "nodeId", "intent", "nodeType", "INTENT_CLASSIFIER", "publicUserOutput", false));

        assertEquals(List.of("node.started", "node.completed"), eventNames);
        assertFalse(eventNames.contains("message.delta"));
        assertFalse(eventNames.contains("node.output.delta"));
    }

    @Test
    void liveSinkAddsTypedRuntimeEventWithoutChangingLegacyCallbacks() {
        List<String> eventNames = new ArrayList<>();
        List<Object> payloads = new ArrayList<>();
        var sink = service.liveExecutionSink((eventName, data) -> {
            eventNames.add(eventName);
            payloads.add(data);
        });
        RuntimeExecutionEvent event = new RuntimeExecutionEvent(
                1, "event-1", 3L, RuntimeExecutionEventType.NODE_COMPLETED,
                "run-1", "trace-1", "workflow-1", 7L,
                "answer", "ANSWER", "Answer", "COMPLETED",
                Instant.now(), 12L, 1, "RUNTIME_GRAPH_EXECUTED",
                Map.of("attempt", 1));

        sink.onExecutionEvent(event);
        sink.onNodeCompleted("answer", "ANSWER", "Answer", Map.of("nodeId", "answer"));

        assertEquals(List.of("runtime.execution.v1", "node.completed"), eventNames);
        assertEquals(event, payloads.get(0));
    }

    @Test
    void shouldCompleteStreamErrorOnlyWhenNotCancelledAndNotCompleted() {
        assertTrue(RuntimeExecutableDebugSessionService.shouldCompleteStreamError(false, false));
        assertFalse(RuntimeExecutableDebugSessionService.shouldCompleteStreamError(true, false));
        assertFalse(RuntimeExecutableDebugSessionService.shouldCompleteStreamError(false, true));
        assertFalse(RuntimeExecutableDebugSessionService.shouldCompleteStreamError(true, true));
    }

    @Test
    void runStreamCreateCancellationEmitsSingleTurnCancelledWithoutFailedOrCompleted() throws Exception {
        RuntimeWorkflowDebugService.DebugRunResult cancelledRun = new RuntimeWorkflowDebugService.DebugRunResult(
                "run-c",
                "trace-c",
                null,
                "WORKFLOW",
                false,
                "CANCELLED",
                "Workflow execution cancelled",
                "n1",
                List.of(),
                null,
                List.of(new RuntimeWorkflowDebugService.DebugStepResult(
                        0, "n1", "USER_INPUT", "one", "SUCCESS", null, null, 0L,
                        Map.of(), Map.of(), null, Map.of(), Map.of(),
                        "execute-node", null, null, null, null, null, null, null)),
                Map.of(),
                "RUNTIME_GRAPH_CANCELLED",
                "Workflow execution cancelled");
        doAnswer(invocation -> {
            RuntimeGraphSpecExecutionEventSink sink = invocation.getArgument(3);
            RuntimeGraphSpecExecutionCancellation cancellation = invocation.getArgument(4);
            sink.onNodeStarted("n1", "USER_INPUT", "one", Map.of("nodeId", "n1"));
            cancellation.cancel();
            sink.onExecutionCancelled(Map.of("currentNodeId", "n1", "code", "RUNTIME_GRAPH_CANCELLED"));
            return cancelledRun;
        }).when(workflowDebugService).startSessionDebug(any(), any(), any(), any(), any());

        List<String> eventNames = new ArrayList<>();
        service.runStreamCreate(OWNER, (eventName, data) -> eventNames.add(eventName),
                new RuntimeExecutableDebugSessionService.CreateRequest(
                        "WORKFLOW_WORKING_COPY",
                        Map.of("graphSpecJson", "{\"schemaVersion\":2,\"entryNodeId\":\"n1\",\"nodes\":[{\"id\":\"n1\",\"type\":\"USER_INPUT\"}],\"edges\":[],\"exitNodeIds\":[\"n1\"]}"),
                        "hello",
                        Map.of(),
                        Map.of(), null),
                new RuntimeGraphSpecExecutionCancellation());

        assertEquals(1, eventNames.stream().filter("turn.cancelled"::equals).count(),
                "exactly one turn.cancelled, got " + eventNames);
        assertFalse(eventNames.contains("turn.failed"), "must not emit turn.failed: " + eventNames);
        assertFalse(eventNames.contains("turn.completed"), "must not emit turn.completed: " + eventNames);
        assertTrue(eventNames.contains("session.completed"), "stream envelope may remain");
        assertTrue(eventNames.indexOf("turn.started") < eventNames.indexOf("turn.cancelled"));
    }

    @Test
    void runStreamCreateAfterCancelDoesNotCallCompleteStreamErrorSemantics() throws Exception {
        AtomicInteger streamErrors = new AtomicInteger();
        RuntimeGraphSpecExecutionCancellation cancellation = new RuntimeGraphSpecExecutionCancellation();
        doAnswer(invocation -> {
            RuntimeGraphSpecExecutionEventSink sink = invocation.getArgument(3);
            RuntimeGraphSpecExecutionCancellation cancel = invocation.getArgument(4);
            sink.onNodeStarted("n1", "LLM", "llm", Map.of("nodeId", "n1"));
            cancel.cancel();
            sink.onExecutionCancelled(Map.of("currentNodeId", "n1"));
            throw new IllegalStateException("post-cancel execution noise");
        }).when(workflowDebugService).startSessionDebug(any(), any(), any(), any(), any());

        try {
            service.runStreamCreate(OWNER, (eventName, data) -> {
                if ("turn.failed".equals(eventName)) {
                    streamErrors.incrementAndGet();
                }
            }, new RuntimeExecutableDebugSessionService.CreateRequest(
                    "WORKFLOW_WORKING_COPY",
                    Map.of("graphSpecJson", "{\"schemaVersion\":2,\"entryNodeId\":\"n1\",\"nodes\":[{\"id\":\"n1\",\"type\":\"LLM\"}],\"edges\":[],\"exitNodeIds\":[\"n1\"]}"),
                    "hello",
                    Map.of(),
                    Map.of(), null), cancellation);
        } catch (IllegalStateException ignored) {
            // 生产 catch 会吞掉；此处直接调用 runStreamCreate 会抛出
        }
        // 生产 catch：cancelled=true 时 shouldCompleteStreamError=false
        assertFalse(RuntimeExecutableDebugSessionService.shouldCompleteStreamError(
                cancellation.isCancelled(), false));
        assertEquals(0, streamErrors.get());
    }

    @Test
    void runStreamCreateRealNodeFailureStillEmitsTurnFailed() throws Exception {
        RuntimeWorkflowDebugService.DebugRunResult failedRun = new RuntimeWorkflowDebugService.DebugRunResult(
                "run-f",
                "trace-f",
                null,
                "WORKFLOW",
                false,
                "FAILED",
                "node boom",
                "n1",
                List.of(),
                null,
                List.of(),
                Map.of(),
                "RUNTIME_GRAPH_LLM_FAILED",
                "node boom");
        when(workflowDebugService.startSessionDebug(any(), any(), any(), any(), any())).thenReturn(failedRun);

        List<String> eventNames = new ArrayList<>();
        service.runStreamCreate(OWNER, (eventName, data) -> eventNames.add(eventName),
                new RuntimeExecutableDebugSessionService.CreateRequest(
                        "WORKFLOW_WORKING_COPY",
                        Map.of("graphSpecJson", "{\"schemaVersion\":2,\"entryNodeId\":\"n1\",\"nodes\":[{\"id\":\"n1\",\"type\":\"LLM\"}],\"edges\":[],\"exitNodeIds\":[\"n1\"]}"),
                        "hello",
                        Map.of(),
                        Map.of(), null),
                new RuntimeGraphSpecExecutionCancellation());

        assertTrue(eventNames.contains("turn.failed"), "got " + eventNames);
        assertFalse(eventNames.contains("turn.cancelled"));
        assertFalse(eventNames.contains("turn.completed"));
        assertEquals(1, eventNames.stream().filter("turn.failed"::equals).count());
    }

    @Test
    void onceBusinessTerminalSinkSuppressesDuplicateTerminals() throws Exception {
        AtomicBoolean sent = new AtomicBoolean(false);
        List<String> names = new ArrayList<>();
        var sink = RuntimeExecutableDebugSessionService.onceBusinessTerminalSink(
                (eventName, data) -> names.add(eventName), sent);
        sink.send("turn.cancelled", Map.of());
        sink.send("turn.cancelled", Map.of());
        sink.send("turn.failed", Map.of());
        sink.send("session.completed", Map.of());
        assertEquals(List.of("turn.cancelled", "session.completed"), names);
    }

    private static RuntimeExecutableDebugSessionEntity waitingSessionEntity() {
        RuntimeExecutableDebugSessionEntity existing = new RuntimeExecutableDebugSessionEntity();
        existing.setId("session-1");
        existing.setOwnerTenantId(OWNER.tenantId());
        existing.setOwnerUserId(OWNER.userId());
        existing.setRunId("run-1");
        existing.setTraceId("trace-1");
        existing.setTargetType("WORKFLOW_WORKING_COPY");
        existing.setStatus("SUSPENDED");
        existing.setRevision(0);
        existing.setCurrentNodeId("confirm");
        existing.setWorkingCopyDefinitionJson("{\"graphSpecJson\":\"{\\\"schemaVersion\\\":2,\\\"entryNodeId\\\":\\\"confirm\\\",\\\"nodes\\\":[{\\\"id\\\":\\\"confirm\\\",\\\"type\\\":\\\"INTERACTION\\\"}],\\\"edges\\\":[],\\\"exitNodeIds\\\":[\\\"confirm\\\"]}\"}");
        existing.setDebugOptionsJson("{}");
        existing.setStateSnapshotJson("{\"input\":\"hello\"}");
        existing.setMessagesJson("[]");
        existing.setStepsJson("[]");
        existing.setUiRequestJson("{\"component\":\"confirm\",\"interactionId\":\"wfi_debug1\",\"nodeId\":\"confirm\"}");
        return existing;
    }

}
