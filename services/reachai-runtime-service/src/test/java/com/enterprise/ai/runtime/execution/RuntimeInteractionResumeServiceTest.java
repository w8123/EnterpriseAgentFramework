package com.enterprise.ai.runtime.execution;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.checkpoint.WorkflowCheckpointCodec;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeInteractionResumeServiceTest {

    private final RuntimeInteractionSessionMapper sessionMapper = mock(RuntimeInteractionSessionMapper.class);
    private final RuntimeInteractionEventMapper eventMapper = mock(RuntimeInteractionEventMapper.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RuntimeGraphSpecExecutor graphSpecExecutor = new RuntimeGraphSpecExecutor(
            objectMapper,
            request -> new RuntimeModelServiceClient.ModelChatResult(200, "ok",
                    new RuntimeModelServiceClient.ModelChatData("model answer", "model-1", "openai", null, null, null,
                            "stop")),
            mock(RuntimeCapabilityCatalogClient.class),
            mock(com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.class), null, null, null);
    private RuntimeWorkflowInteractionSessionService sessionService;
    private RuntimeInteractionExpiryProcessor expiryProcessor;
    private RuntimeInteractionResumeService service;
    private final RuntimeInteractionResumeService.SupervisorPlanValidator planValidator =
            mock(RuntimeInteractionResumeService.SupervisorPlanValidator.class);

    @BeforeEach
    void setUp() {
        sessionService = new RuntimeWorkflowInteractionSessionService(sessionMapper, eventMapper, objectMapper);
        expiryProcessor = mock(RuntimeInteractionExpiryProcessor.class);
        when(expiryProcessor.expireOne(any(), any())).thenReturn(true);
        service = new RuntimeInteractionResumeService(
                sessionService,
                graphSpecExecutor,
                objectMapper,
                expiryProcessor);
        service.setSupervisorPlanValidator(planValidator);
    }

    @Test
    void cancellationGivesUserFacingAnswerAndPreservesProtocolStatus() {
        var session = waitingSession();
        session.setContinuationJson("{\"continuationSchemaVersion\":3}");
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);
        when(sessionMapper.update(any(), any())).thenReturn(1);
        Map<String, Object> result = service.resume("wfi_session1", Map.of(
                "action", "cancel", "idempotencyKey", "cancel-1"), owner());
        assertEquals(true, result.get("success"));
        assertEquals("CANCELLED", result.get("status"));
        assertEquals("RUNTIME_GRAPH_CANCELLED", result.get("code"));
        assertEquals("已取消本次操作。", result.get("answer"));
        org.mockito.Mockito.verifyNoInteractions(planValidator);
    }

    @Test
    void resumesFromGraphSpecSnapshotNotLatestWorkflow() {
        RuntimeInteractionSessionEntity session = waitingSession();
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);
        when(sessionMapper.update(any(), any())).thenReturn(1);

        Map<String, Object> result = service.resume("wfi_session1", Map.of(
                "values", Map.of("q", "hello"),
                "idempotencyKey", "idem-1"), owner());

        assertEquals(true, result.get("success"));
        assertEquals("RUNTIME_GRAPH_EXECUTED", result.get("code"));
        assertEquals("got:hello", result.get("answer"));
        assertEquals("COMPLETED", result.get("status"));
        assertEquals("trace-1", result.get("traceId"));
        assertEquals("run-1", result.get("runId"));
        assertFalse(result.containsKey("finalState"));
        assertFalse(result.containsKey("resumeCheckpoint"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "{\"sopSequence\":{\"steps\":[]}}",
            "{\"engine\":\"AGENTSCOPE\",\"plannedWorkflowToolNames\":[\"gate\",\"next\"],\"plannedWorkflowCursor\":0}"
    })
    void rejectedApprovalMayFinishItsOwnGraphButCannotReleaseTheNextSop(String continuation) {
        RuntimeInteractionSessionEntity session = waitingSession();
        session.setInteractionType("CONFIRM_ACTION");
        session.setContinuationJson(continuation);
        session.setGraphSpecSnapshotJson("""
                {"schemaVersion":2,"entryNodeId":"form","exitNodeIds":["accepted","declined"],
                 "nodes":[{"id":"form","type":"HUMAN_APPROVAL","config":{"title":"请核实"}},
                   {"id":"accepted","type":"ANSWER","config":{"template":"同意"}},
                   {"id":"declined","type":"ANSWER","config":{"template":"拒绝"}}],
                 "edges":[{"from":"form","to":"accepted","condition":"route:approved"},
                          {"from":"form","to":"declined","condition":"route:rejected"}]}
                """);
        checkpoint(session, Map.of());
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);
        when(sessionMapper.update(any(), any())).thenReturn(1);
        var result = service.resume(session.getId(), Map.of("action","reject","idempotencyKey","deny"), owner());
        assertEquals(true, result.get("success"));
        assertEquals("拒绝", result.get("answer"));
        assertEquals(true, ((Map<?,?>)result.get("continuation")).get("sopStopped"));
    }

    @Test
    void rejectsNullOwnershipForWorkflow() {
        RuntimeInteractionSessionEntity session = waitingSession();
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);

        Map<String, Object> result = service.resume("wfi_session1", Map.of("values", Map.of("q", "x")));

        assertEquals(false, result.get("success"));
        assertEquals("RUNTIME_INTERACTION_FORBIDDEN", result.get("code"));
        verify(sessionMapper, never()).update(any(), any());
    }

    @Test
    void invalidSupervisorPlanFailsBeforeClaimOrCheckpointExecution() {
        var session = waitingSession();
        session.setContinuationJson("{\"continuationSchemaVersion\":3,\"waitingToolName\":\"old\"}");
        when(sessionMapper.selectById(session.getId())).thenReturn(session);
        var executor = mock(RuntimeGraphSpecExecutor.class);
        var resume = new RuntimeInteractionResumeService(sessionService, executor, objectMapper, expiryProcessor);
        resume.setSupervisorPlanValidator(planValidator);
        var saved = sessionService.readMap(session.getContinuationJson());
        org.mockito.Mockito.doThrow(new IllegalArgumentException("unsupported version"))
                .when(planValidator).validate(saved, "wf-1", 9L, "trace-1");
        var result = resume.resume(session.getId(), Map.of("values", Map.of("q","x"),
                "continuationSchemaVersion",4,"idempotencyKey","bad-plan"), owner());
        assertEquals("RUNTIME_INTERACTION_CONTINUATION_INVALID", result.get("code"));
        verify(planValidator).validate(saved, "wf-1", 9L, "trace-1");
        verify(sessionMapper, never()).update(any(), any());
        org.mockito.Mockito.verifyNoInteractions(executor, eventMapper);
    }

    @Test
    void revokedEngineIsRejectedBeforeClaimingTheSavedWorkflow() {
        var session = waitingSession();
        session.setContinuationJson("""
                {"agentId":"agent-1","agentConfigVersionId":7,"engine":"CODEX_CLI","engineBinding":"saved"}
                """);
        when(sessionMapper.selectById(session.getId())).thenReturn(session);
        var validator = mock(RuntimeAgentResumeValidationPort.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"agentResumeValidation",validator);
        org.mockito.Mockito.doThrow(new IllegalArgumentException("profile revoked")).when(validator)
                .requireEngine("agent-1",7L,"wf-1",9L,"CODEX_CLI","saved",session.getAppId());
        var result = service.resume(session.getId(), Map.of("values", Map.of("q","x"),
                "engine","AGENTSCOPE","engineBinding","forged","idempotencyKey","revoked-1"),owner());
        assertEquals("AGENT_RESOURCE_ACCESS_DENIED",result.get("code"));
        verify(validator).requireEngine("agent-1",7L,"wf-1",9L,"CODEX_CLI","saved",session.getAppId());
        verify(sessionMapper, never()).update(any(),any());
        verify(eventMapper, never()).insert(any(RuntimeInteractionEventEntity.class));
    }

    @Test
    void missingWorkflowSnapshotFailsBeforeAnyGraphExecution() {
        RuntimeInteractionSessionEntity session = waitingSession();
        session.setGraphSpecSnapshotJson(null);
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);
        when(sessionMapper.update(any(), any())).thenReturn(1);
        RuntimeGraphSpecExecutor executor = mock(RuntimeGraphSpecExecutor.class);
        RuntimeInteractionResumeService snapshotOnly = new RuntimeInteractionResumeService(
                sessionService, executor, objectMapper, expiryProcessor);
        Map<String, Object> result = snapshotOnly.resume("wfi_session1", Map.of(
                "values", Map.of("q", "x"), "idempotencyKey", "missing-snapshot"), owner());
        assertEquals(false, result.get("success"));
        assertEquals("RUNTIME_INTERACTION_GRAPH_MISSING", result.get("code"));
        org.mockito.Mockito.verifyNoInteractions(executor);
    }

    @Test
    void ownershipMatrixRejectsWrongSessionAppTenantUser() {
        RuntimeInteractionSessionEntity session = waitingSession();
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);

        assertForbidden(service.resume("wfi_session1", Map.of("values", Map.of("q", "x")),
                owner("app-1", "tenant-a", "chat-wrong", "user-1")));
        assertForbidden(service.resume("wfi_session1", Map.of("values", Map.of("q", "x")),
                owner("app-wrong", "tenant-a", "chat-1", "user-1")));
        assertForbidden(service.resume("wfi_session1", Map.of("values", Map.of("q", "x")),
                owner("app-1", "tenant-wrong", "chat-1", "user-1")));
        assertForbidden(service.resume("wfi_session1", Map.of("values", Map.of("q", "x")),
                owner("app-1", "tenant-a", "chat-1", "user-wrong")));
    }

    @Test
    void missingTenantOnEitherSideCannotAuthorizeResumeOrReplay() {
        var session = waitingSession();
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);
        var request = Map.<String, Object>of("values", Map.of("q", "x"), "idempotencyKey", "same");
        var missingTenant = owner("app-1", null, "chat-1", "user-1");
        assertForbidden(service.resume("wfi_session1", request, missingTenant));
        session.setStatus("COMPLETED");
        session.setIdempotencyKey("same");
        session.setSubmittedPayloadJson(sessionService.writeJson(Map.of("submissionSchemaVersion", 1,
                "action", "submit", "values", Map.of("q", "x"))));
        session.setResultJson(sessionService.writeJson(Map.of("resumeResultSchemaVersion", 1, "response",
                Map.of("success", true, "code", "OK", "status", "COMPLETED", "waiting", false))));
        assertForbidden(service.resume("wfi_session1", request, missingTenant));
        session.setTenantId(null);
        assertForbidden(service.resume("wfi_session1", request, owner()));
        assertForbidden(service.resume("wfi_session1", request, missingTenant));
        verify(sessionMapper, never()).update(any(), any());
    }

    @Test
    void rejectsOwnershipMismatch() {
        RuntimeInteractionSessionEntity session = waitingSession();
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);

        Map<String, Object> result = service.resume("wfi_session1",
                Map.of("values", Map.of("q", "x")),
                owner("app-b", "tenant-a", "chat-1", "user-1"));

        assertEquals(false, result.get("success"));
        assertEquals("RUNTIME_INTERACTION_FORBIDDEN", result.get("code"));
        verify(sessionMapper, never()).update(any(), any());
    }

    @Test
    void rejectsMissingPayloadEvenWhenCheckpointMetadataIsCurrent() {
        RuntimeInteractionSessionEntity session = waitingSession();
        session.setResumeCheckpointJson("");
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);
        when(sessionMapper.update(any(), any())).thenReturn(1);

        var result = service.resume("wfi_session1", Map.of("values", Map.of("q", "x")), owner());

        assertEquals(false, result.get("success"));
        assertEquals("RUNTIME_CHECKPOINT_INVALID", result.get("code"));
    }

    @Test
    void rejectsExpiredSession() {
        RuntimeInteractionSessionEntity session = waitingSession();
        session.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);

        Map<String, Object> result = service.resume("wfi_session1", Map.of("values", Map.of("q", "x")), owner());

        assertEquals(false, result.get("success"));
        assertEquals("RUNTIME_INTERACTION_EXPIRED", result.get("code"));
    }

    @Test
    void concurrentClaimOnlyOneWins() {
        RuntimeInteractionSessionEntity session = waitingSession();
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);
        AtomicInteger updates = new AtomicInteger();
        // The first attempt now has two guarded updates: claim and terminal publication.
        when(sessionMapper.update(any(), any())).thenAnswer(invocation -> updates.getAndIncrement() < 2 ? 1 : 0);

        Map<String, Object> first = service.resume("wfi_session1", Map.of(
                "values", Map.of("q", "a"),
                "idempotencyKey", "k1"), owner());
        RuntimeInteractionSessionEntity latest = waitingSession();
        latest.setStatus("COMPLETED");
        latest.setIdempotencyKey("k1");
        latest.setSubmittedPayloadJson(sessionService.writeJson(Map.of(
                "submissionSchemaVersion", 1, "action", "submit", "values", Map.of("q", "a"))));
        latest.setResultJson(sessionService.writeJson(Map.of("resumeResultSchemaVersion", 1, "response", first)));
        when(sessionMapper.selectById("wfi_session1")).thenReturn(latest);
        Map<String, Object> second = service.resume("wfi_session1", Map.of(
                "values", Map.of("q", "a"),
                "idempotencyKey", "k1"), owner());

        assertEquals(true, first.get("success"));
        assertEquals(true, second.get("idempotentReplay"));
        ArgumentCaptor<UpdateWrapper<RuntimeInteractionSessionEntity>> captor =
                ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(sessionMapper, atLeastOnce()).update(any(), captor.capture());
        String sql = String.valueOf(captor.getAllValues().get(0).getSqlSegment());
        assertTrue(sql.contains("status") || sql.toLowerCase().contains("waiting"),
                "CAS update must constrain status/revision, got: " + sql);
    }

    @Test
    void missingOrDamagedEnvelopesNeverBecomeASuccessfulReplay() {
        var row = waitingSession();
        row.setStatus("COMPLETED");
        row.setIdempotencyKey("same");
        when(sessionMapper.selectById(row.getId())).thenReturn(row);
        var request = Map.<String, Object>of("values", Map.of("q", "a"), "idempotencyKey", "same");
        row.setResultJson(sessionService.writeJson(Map.of("resumeResultSchemaVersion", 1, "response",
                Map.of("success", true, "code", "OK", "status", "COMPLETED", "waiting", false))));
        row.setSubmittedPayloadJson("{\"q\":\"a\"}");
        assertEquals("RUNTIME_INTERACTION_CONFLICT", service.resume(row.getId(), request, owner()).get("code"));
        row.setSubmittedPayloadJson(sessionService.writeJson(Map.of("submissionSchemaVersion", 1,
                "action", "submit", "values", Map.of("q", "a"))));
        for (String receipt : List.of("null", "{", "{}", "{\"success\":true}",
                "{\"resumeResultSchemaVersion\":1,\"response\":{\"success\":true}}",
                "{\"resumeResultSchemaVersion\":2,\"response\":{}}")) {
            row.setResultJson(receipt);
            var response = service.resume(row.getId(), request, owner());
            assertEquals(false, response.get("success"));
            assertEquals("RUNTIME_INTERACTION_CONFLICT", response.get("code"));
        }
        verify(sessionMapper, never()).update(any(), any());
    }

    @Test
    void differentPayloadSameIdempotencyKeyConflicts() {
        RuntimeInteractionSessionEntity session = waitingSession();
        session.setIdempotencyKey("k1");
        session.setSubmittedPayloadJson(sessionService.writeJson(Map.of(
                "submissionSchemaVersion", 1, "action", "submit", "values", Map.of("q", "a"))));
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);
        when(sessionMapper.update(any(), any())).thenReturn(0);

        Map<String, Object> result = service.resume("wfi_session1", Map.of(
                "values", Map.of("q", "b"),
                "idempotencyKey", "k1"), owner());

        assertEquals(false, result.get("success"));
        assertEquals("RUNTIME_INTERACTION_CONFLICT", result.get("code"));
    }

    @Test
    void duplicateWhileOriginalResumeIsStillRunningDoesNotReportExecutionSuccess() {
        RuntimeInteractionSessionEntity session = waitingSession();
        session.setStatus("RESUMING");
        session.setRevision(1);
        session.setIdempotencyKey("k1");
        session.setSubmittedPayloadJson(sessionService.writeJson(Map.of(
                "submissionSchemaVersion", 1, "action", "submit", "values", Map.of("q", "a"))));
        session.setResultJson(null);
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);

        Map<String, Object> result = service.resume("wfi_session1", Map.of(
                "values", Map.of("q", "a"),
                "idempotencyKey", "k1"), owner());

        assertEquals(false, result.get("success"));
        assertEquals("RUNTIME_INTERACTION_CONFLICT", result.get("code"));
        assertEquals("RESUMING", result.get("status"));
        verify(sessionMapper, never()).update(any(), any());
    }

    @Test
    void validationFailureRollsBackToWaiting() {
        RuntimeInteractionSessionEntity session = waitingSession();
        session.setGraphSpecSnapshotJson("""
                {"schemaVersion":2,"entryNodeId":"form","exitNodeIds":["form"],"nodes":[{"id":"form","type":"INTERACTION","config":{
                  "interactionType":"COLLECT_INPUT",
                  "fields":[{"key":"q","required":true}]
                }}]}
                """);
        checkpoint(session, Map.of());
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);
        when(sessionMapper.update(any(), any())).thenReturn(1);

        Map<String, Object> result = service.resume("wfi_session1", Map.of(
                "values", Map.of(),
                "idempotencyKey", "bad-1"), owner());

        assertEquals(false, result.get("success"));
        assertEquals(true, result.get("validationFailed"));
        assertEquals("WAITING_USER", result.get("status"));
        assertTrue(result.get("uiRequest") instanceof Map<?, ?>);
        assertNull(result.get("finalState"));
        verify(sessionMapper, atLeastOnce()).update(any(), any());
    }

    @Test
    void preservesSnapshotOutputsAcrossResume() {
        RuntimeInteractionSessionEntity session = waitingSession();
        session.setGraphSpecSnapshotJson("""
                {
                  "schemaVersion":2,
                  "entryNodeId":"form",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"form","type":"INTERACTION","config":{
                      "interactionType":"COLLECT_INPUT",
                      "fields":[{"key":"q","required":true}]
                    }},
                    {"id":"answer","type":"ANSWER","config":{"template":"{{ nodeOutput.tool.echo }}:{{ q }}"}}
                  ],
                  "edges":[{"from":"form","to":"answer"}]
                }
                """);
        checkpoint(session, Map.of("lastOutput", Map.of("echo","tool-once"), "nodeOutput", Map.of("tool", Map.of("echo","tool-once")), "__pendingInteractionId","wfi_session1", "__pendingInteractionNodeId","form"));
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);
        when(sessionMapper.update(any(), any())).thenReturn(1);

        Map<String, Object> result = service.resume("wfi_session1", Map.of(
                "values", Map.of("q", "user"),
                "idempotencyKey", "snap-1"), owner());

        assertEquals(true, result.get("success"));
        assertEquals("tool-once:user", result.get("answer"));
        assertEquals("trace-1", result.get("traceId"));
        assertEquals("run-1", result.get("runId"));
    }

    @Test
    void returnsContinuationOnCompletedWorkflowResume() {
        var validator = mock(RuntimeAgentResumeValidationPort.class);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "agentResumeValidation", validator);
        RuntimeInteractionSessionEntity session = waitingSession();
        session.setContinuationJson("""
                {
                  "agentId":"agent-1",
                  "agentConfigVersionId":12,
                  "workflowId":"wf-1", "workflowVersionId":9, "engine":"AGENTSCOPE",
                  "waitingToolName":"wf_tool",
                  "traceId":"trace-1",
                  "runId":"run-1",
                  "completedWorkflowToolNames":[],
                  "continuationSchemaVersion":4,
                  "plannedWorkflowToolNames":["wf_tool"],"plannedWorkflowCursor":0,"planNo":1,
                  "completedPlanPositions":[],"blockedWorkflowToolNames":[],
                  "executionCallCounts":{"workflow":1,"a2a":0,"managed":0,"handoff":0},
                  "recordedPlan":{"steps":["call wf_tool"],"workflowToolNames":["wf_tool"],"planNo":1,"kind":"PLAN"}
                }
                """);
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);
        when(sessionMapper.update(any(), any())).thenReturn(1);

        Map<String, Object> result = service.resume("wfi_session1", Map.of(
                "values", Map.of("q", "hello"),
                "idempotencyKey", "cont-1"), owner());

        assertEquals(true, result.get("success"));
        assertTrue(result.get("continuation") instanceof Map<?, ?>);
        @SuppressWarnings("unchecked")
        Map<String, Object> continuation = (Map<String, Object>) result.get("continuation");
        assertEquals("agent-1", continuation.get("agentId"));
        assertEquals("trace-1", continuation.get("traceId"));
        verify(validator).requireEngine("agent-1", 12L, "wf-1", 9L, "AGENTSCOPE", null, session.getAppId());
    }

    @Test
    void rejectsTamperedV1CheckpointBeforeExecutingResume() {
        RuntimeInteractionSessionEntity session = waitingSession();
        WorkflowCheckpointCodec.EncodedCheckpoint encoded = sessionService.encodeCheckpoint(
                Map.of("traceId", "trace-1", "runId", "run-1"),
                session.getGraphSpecSnapshotJson(), session.getNodeId());
        sessionService.applyCheckpoint(session, encoded);
        session.setResumeCheckpointJson(encoded.json().replace("run-1", "run-X"));
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);
        when(sessionMapper.update(any(), any())).thenReturn(1);

        Map<String, Object> result = service.resume("wfi_session1", Map.of(
                "values", Map.of("q", "must-not-run"),
                "idempotencyKey", "tampered-1"), owner());

        assertEquals(false, result.get("success"));
        assertEquals("RUNTIME_CHECKPOINT_DIGEST_MISMATCH", result.get("code"));
    }

    @Test
    void requestContextCannotOverwritePersistedWorkflowStateAfterCheckpointValidation() {
        RuntimeInteractionSessionEntity session = waitingSession();
        session.setGraphSpecSnapshotJson(session.getGraphSpecSnapshotJson()
                .replace("got:{{ q }}", "{{ savedValue }}:{{ q }}"));
        checkpoint(session, Map.of("savedValue", "before-pause"));
        when(sessionMapper.selectById("wfi_session1")).thenReturn(session);
        when(sessionMapper.update(any(), any())).thenReturn(1);

        Map<String, Object> result = service.resume("wfi_session1", Map.of(
                "values", Map.of("q", "submitted"),
                "context", Map.of("savedValue", "request-override"),
                "idempotencyKey", "preserve-snapshot-1"), owner());

        assertEquals(true, result.get("success"));
        assertEquals("before-pause:submitted", result.get("answer"));
    }

    private static void assertForbidden(Map<String, Object> result) {
        assertEquals(false, result.get("success"));
        assertEquals("RUNTIME_INTERACTION_FORBIDDEN", result.get("code"));
    }

    private static RuntimeInteractionResumeService.Ownership owner() {
        return owner("app-1", "tenant-a", "chat-1", "user-1");
    }

    private static RuntimeInteractionResumeService.Ownership owner(String appId, String tenantId,
                                                                  String sessionId, String userId) {
        return new RuntimeInteractionResumeService.Ownership(appId, sessionId,
                com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity.fromAgent(tenantId, null, appId, userId));
    }

    private RuntimeInteractionSessionEntity waitingSession() {
        RuntimeInteractionSessionEntity session = new RuntimeInteractionSessionEntity();
        session.setId("wfi_session1");
        session.setSourceType("WORKFLOW");
        session.setRunId("run-1");
        session.setTraceId("trace-1");
        session.setWorkflowId("wf-1");
        session.setWorkflowVersionId(9L);
        session.setNodeId("form");
        session.setInteractionType("COLLECT_INPUT");
        session.setStatus("WAITING_USER");
        session.setRevision(0);
        session.setUiRequestJson("{\"interactionId\":\"wfi_session1\",\"component\":\"form\",\"nodeId\":\"form\"}");
        session.setSessionId("chat-1");
        session.setAppId("app-1");
        session.setTenantId("tenant-a");
        session.setUserId("user-1");
        session.setCreateTime(LocalDateTime.now());
        session.setUpdateTime(LocalDateTime.now());
        session.setExpiresAt(LocalDateTime.now().plusHours(1));
        session.setGraphSpecSnapshotJson("""
                {
                  "schemaVersion":2,
                  "entryNodeId":"form",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"form","type":"INTERACTION","config":{
                      "interactionType":"COLLECT_INPUT",
                      "fields":[{"key":"q","required":true}]
                    }},
                    {"id":"answer","type":"ANSWER","config":{"template":"got:{{ q }}"}}
                  ],
                  "edges":[{"from":"form","to":"answer"}]
                }
                """);
        checkpoint(session, Map.of());
        return session;
    }

    private void checkpoint(RuntimeInteractionSessionEntity session, Map<String, Object> values) {
        var state = new java.util.LinkedHashMap<String, Object>(values);
        state.put("__workflowInvocationScope", Map.of("runId", "00000000-0000-0000-0000-000000000001", "path", ""));
        state.put("runId", "run-1");
        state.put("traceId", "trace-1");
        sessionService.applyCheckpoint(session, sessionService.encodeCheckpoint(
                state, session.getGraphSpecSnapshotJson(), session.getNodeId()));
    }
}
