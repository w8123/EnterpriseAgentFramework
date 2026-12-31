package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot;
import com.enterprise.ai.runtime.execution.RuntimeInteractionEventMapper;
import com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalService;
import com.enterprise.ai.runtime.execution.RuntimeInteractionSessionEntity;
import com.enterprise.ai.runtime.execution.RuntimeInteractionSessionMapper;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SupervisorApprovalInteractionServiceTest {

    private final RuntimeInteractionSessionMapper sessionMapper = mock(RuntimeInteractionSessionMapper.class);
    private final RuntimeInteractionEventMapper eventMapper = mock(RuntimeInteractionEventMapper.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RuntimeSupervisorApprovalService approvals =
            new RuntimeSupervisorApprovalService(sessionMapper, eventMapper, objectMapper,
                    mock(com.enterprise.ai.runtime.execution.RuntimeInteractionExpiryTracePort.class), 900);
    private final SupervisorApprovalInteractionService service =
            new SupervisorApprovalInteractionService(approvals, objectMapper,
                    new com.enterprise.ai.runtime.workflow.RuntimeWorkflowInputProtectionService(
                            refs -> java.util.List.of(new com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionQuery.Target(
                                    null, com.enterprise.ai.runtime.workflow.RuntimeWorkflowPublishedVersionView.builder()
                                            .graphSpecSnapshotJson("{\"nodes\":[{\"id\":\"answer\",\"type\":\"ANSWER\"}]}")
                                            .build())),
                            mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowHttpApiService.class), objectMapper));

    @Test
    void confirmationShowsNestedBusinessValuesAndMasksNestedSecrets() {
        var config = RuntimeAgentConfigSnapshot.builder().id(12L).build();
        var tool = RuntimeAgentWorkflowToolSnapshot.builder().toolName("create_customer").riskLevel("WRITE").build();
        var args = Map.<String, Object>of("createReqVO", Map.of(
                "name", "测试客户", "status", 0, "sort", 0, "token", "never-display-this"));
        var created = service.create(new SupervisorExecutionTraceService.TraceHandle("trace", "span", 1L, LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("demoqa", "default", "demoqa", "AGENTSCOPE")),
                agent(), config, tool, Map.of("sessionId", "session-1"), args, "需要确认", trustedIdentity("u-1"));
        String visible = created.uiRequest().toString();
        assertTrue(visible.contains("createReqVO.name=测试客户"));
        assertTrue(visible.contains("createReqVO.status=0"));
        assertTrue(visible.contains("createReqVO.sort=0"));
        assertTrue(visible.contains("createReqVO.token=[已隐藏]"));
        assertFalse(visible.contains("never-display-this"));
        assertEquals(true, ((Map<?, ?>) created.uiRequest().get("extension")).get("approvalBlocked"));
    }

    @Test
    void onlyComparesMatchedFieldsAndRechecksSavedProjectionBeforeConfirming() throws Exception {
        var config = RuntimeAgentConfigSnapshot.builder().id(12L).build();
        var tool = RuntimeAgentWorkflowToolSnapshot.builder().toolName("change_team").riskLevel("WRITE").build();
        var args = Map.<String, Object>of(
                "before", Map.of("id", "team-1", "contact", Map.of("name", "一班"), "omitted", 1),
                "after", Map.of("id", "team-1", "contact", Map.of("name", "二班"), "added", 2));
        var created = service.create(new SupervisorExecutionTraceService.TraceHandle("trace", "span", 1L, LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("demoqa", "default", "demoqa", "AGENTSCOPE")),
                agent(), config, tool, Map.of("sessionId", "session-1"), args, "更名", trustedIdentity("u-1"));
        assertEquals(java.util.List.of("contact.name"),
                ((Map<?, ?>) created.uiRequest().get("data")).get("comparisonKeys"));
        ArgumentCaptor<RuntimeInteractionSessionEntity> captor = ArgumentCaptor.forClass(RuntimeInteractionSessionEntity.class);
        verify(sessionMapper).insert(captor.capture());
        var row = captor.getValue();
        var card = objectMapper.readTree(row.getUiRequestJson());
        var data = (com.fasterxml.jackson.databind.node.ObjectNode) card.path("data");
        data.remove("comparisonKeys");
        row.setUiRequestJson(objectMapper.writeValueAsString(card));
        when(sessionMapper.selectForUpdate(row.getId())).thenReturn(row);
        when(sessionMapper.update(any(), any())).thenReturn(1);
        var missing = assertThrows(IllegalArgumentException.class, () -> prepareResume(row.getId(),
                Map.of("sessionId", "session-1", "uiSubmit", Map.of("action", "confirm"))));
        assertTrue(missing.getMessage().contains("SUPERVISOR_APPROVAL_CONTENT_INCOMPLETE"));
        data.putArray("comparisonKeys").add("id");
        row.setUiRequestJson(objectMapper.writeValueAsString(card));
        var error = assertThrows(IllegalArgumentException.class, () -> prepareResume(row.getId(),
                Map.of("sessionId", "session-1", "uiSubmit", Map.of("action", "confirm"))));
        assertTrue(error.getMessage().contains("SUPERVISOR_APPROVAL_CONTENT_INCOMPLETE"));
        assertTrue(prepareResume(row.getId(), Map.of("sessionId", "session-1", "uiSubmit", Map.of("action", "reject"))).rejected());
    }

    @Test
    void blockedAndUnstructuredInputsDoNotGainAnArgumentComparison() {
        var config = RuntimeAgentConfigSnapshot.builder().id(12L).build();
        var tool = RuntimeAgentWorkflowToolSnapshot.builder().toolName("change").riskLevel("WRITE").build();
        for (var args : java.util.List.of(Map.<String, Object>of("before", Map.of("key", 1), "after", Map.of("key", 2),
                        "token", "never-show"), Map.<String, Object>of("before.name", "一班", "after.name", "二班"))) {
            var created = service.create(new SupervisorExecutionTraceService.TraceHandle("trace", "span", 1L, LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("demoqa", "default", "demoqa", "AGENTSCOPE")),
                    agent(), config, tool, Map.of("sessionId", "session-1"), args, "核对", trustedIdentity("u-1"));
            var data = (Map<?, ?>) created.uiRequest().get("data");
            if (args.containsKey("token")) assertFalse(data.containsKey("comparisonKeys"));
            else assertEquals(java.util.List.of(), data.get("comparisonKeys"));
            assertFalse(created.uiRequest().toString().contains("never-show"));
        }
    }

    @Test
    void persistsApprovalAndResumesOnlyTheConfirmedToolAndArgs() {
        RuntimeAgentConfigSnapshot config = RuntimeAgentConfigSnapshot.builder()
                .id(12L)
                .build();
        RuntimeAgentWorkflowToolSnapshot tool = RuntimeAgentWorkflowToolSnapshot.builder()
                .toolName("update_team")
                .permissionKey("team:write")
                .riskLevel("WRITE")
                .build();
        Map<String, Object> args = Map.of("teamId", "T-1", "name", "一班");
        Map<String, Object> input = Map.of(
                "agentId", "agent-1", "message", "修改班组", "sessionId", "session-1",
                "userId", "forged-body-user");

        SupervisorApprovalInteractionService.ApprovalRequest created = service.create(
                new SupervisorExecutionTraceService.TraceHandle("trace-1", "span-1", 1L, LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("demoqa", "default", "demoqa", "AGENTSCOPE")),
                agent(), config, tool, input, args, "需要确认", trustedIdentity("u-1"));

        ArgumentCaptor<RuntimeInteractionSessionEntity> captor =
                ArgumentCaptor.forClass(RuntimeInteractionSessionEntity.class);
        verify(sessionMapper).insert(captor.capture());
        RuntimeInteractionSessionEntity row = captor.getValue();
        assertTrue(row.getId().startsWith(com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.INTERACTION_PREFIX));
        assertEquals(RuntimeSupervisorApprovalService.SOURCE_TYPE, row.getSourceType());
        assertEquals(RuntimeSupervisorApprovalService.INTERACTION_TYPE, row.getInteractionType());
        assertEquals("agent-1", row.getAgentId());
        assertEquals("u-1", row.getUserId());
        assertEquals("WAITING_USER", row.getStatus());
        assertEquals("update_team", row.getNodeId());
        assertEquals(row.getCreateTime().plusMinutes(30), row.getExpiresAt());
        assertEquals(1800, created.uiRequest().get("ttlSeconds"));
        assertEquals("confirm", ((Map<?, ?>) created.uiRequest()).get("component"));
        assertEquals(false, ((Map<?, ?>) created.uiRequest().get("extension")).get("approvalBlocked"));
        when(sessionMapper.selectForUpdate(row.getId())).thenReturn(row);
        when(sessionMapper.update(any(), any())).thenReturn(1);

        Map<String, Object> submission = Map.of(
                "sessionId", "session-1",
                "userId", "forged-body-user",
                "uiSubmit", Map.of("action", "confirm", "values", Map.of("confirm", true)));
        RuntimeSupervisorApprovalService.ResumeDecision resumed = prepareResume(row.getId(), submission);

        assertTrue(resumed.approved());
        assertFalse(resumed.rejected());
        assertEquals("update_team", resumed.grant().toolName());
        assertEquals("T-1", resumed.grant().approvedArgs().get("teamId"));
        assertEquals("u-1", resumed.grant().approvedBy());
        assertEquals("trace-1", resumed.originalInput().get("traceId"));
        assertEquals("RESUMING", row.getStatus());

        Map<String, Object> result = Map.of(
                "success", true,
                "answer", "done",
                "metadata", Map.of("code", "SUPERVISOR_COMPLETED"));
        assertEquals(result, approvals.completeResume(
                row.getId(), resumed.idempotencyKey(), resumed.submittedPayload(), result));
        assertEquals("COMPLETED", row.getStatus());

        RuntimeSupervisorApprovalService.ResumeDecision replay = prepareResume(row.getId(), submission);
        assertNotNull(replay.replayResult());
        assertEquals(true, replay.replayResult().get("success"));
        assertEquals(true, ((Map<?, ?>) replay.replayResult().get("metadata")).get("idempotentReplay"));
        verify(eventMapper, org.mockito.Mockito.atLeastOnce()).insert(any());
    }

    @Test
    void incompleteHistoricalApprovalCannotBeConfirmedButCanBeRejected() throws Exception {
        RuntimeInteractionSessionEntity row = pendingRow();
        row.setUiRequestJson(objectMapper.writeValueAsString(Map.of("message", "操作参数：teamId=…[已截断]",
                "data", Map.of("arguments", Map.of("teamId", "…[已截断]")))));
        when(sessionMapper.selectForUpdate("spv_1")).thenReturn(row);
        when(sessionMapper.update(any(), any())).thenReturn(1);
        var error = assertThrows(IllegalArgumentException.class, () -> prepareResume("spv_1",
                Map.of("sessionId", "session-1", "uiSubmit", Map.of("action", "confirm"))));
        assertTrue(error.getMessage().contains("SUPERVISOR_APPROVAL_CONTENT_INCOMPLETE"));
        assertEquals("WAITING_USER", row.getStatus());
        assertTrue(prepareResume("spv_1", Map.of("sessionId", "session-1", "uiSubmit", Map.of("action", "reject"))).rejected());
    }

    @Test
    void longOrSecretValuesCannotBeApproved() {
        var config = RuntimeAgentConfigSnapshot.builder().id(12L).build();
        var tool = RuntimeAgentWorkflowToolSnapshot.builder().toolName("update").riskLevel("WRITE").build();
        for (var args : java.util.List.of(Map.<String, Object>of("description", "x".repeat(201)),
                Map.<String, Object>of("password", "private-value"))) {
            var created = service.create(new SupervisorExecutionTraceService.TraceHandle("trace", "span", 1L, LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("demoqa", "default", "demoqa", "AGENTSCOPE")),
                    agent(), config, tool, Map.of("sessionId", "session-1"), args, "需要确认", trustedIdentity("u-1"));
            assertEquals(true, ((Map<?, ?>) created.uiRequest().get("extension")).get("approvalBlocked"));
            assertFalse(created.uiRequest().toString().contains("private-value"));
        }
    }

    @Test
    void rejectsSessionMismatchExpiredAndConflictingDecision() throws Exception {
        RuntimeInteractionSessionEntity row = pendingRow();
        when(sessionMapper.selectForUpdate("spv_1")).thenReturn(row);
        when(sessionMapper.update(any(), any())).thenReturn(1);

        assertThrows(IllegalArgumentException.class, () -> prepareResume(
                "spv_1", Map.of("sessionId", "other", "uiSubmit", Map.of("action", "confirm"))));

        assertThrows(IllegalArgumentException.class, () -> approvals.prepareResume(
                "spv_1", Map.of(
                        "sessionId", "session-1",
                        "userId", "u-1",
                        "uiSubmit", Map.of("action", "confirm")), trustedIdentity("u-2")));
        assertThrows(IllegalArgumentException.class, () -> approvals.prepareResume(
                "spv_1", Map.of(
                        "sessionId", "session-1",
                        "userId", "u-1",
                        "uiSubmit", Map.of("action", "confirm")), null));

        assertThrows(IllegalArgumentException.class, () -> prepareResume(
                "spv_1", Map.of(
                        "sessionId", "session-1",
                        "userId", "u-1",
                        "uiSubmit", Map.of("action", "confirm", "values", Map.of("confirm", false)))));

        row.setExpiresAt(LocalDateTime.now().minusSeconds(1));
        assertThrows(IllegalArgumentException.class, () -> prepareResume(
                "spv_1", Map.of(
                        "sessionId", "session-1",
                        "userId", "u-1",
                        "uiSubmit", Map.of("action", "confirm"))));
        assertEquals("EXPIRED", row.getStatus());
    }

    @Test
    void recordsUserRejectionWithoutIssuingGrant() throws Exception {
        RuntimeInteractionSessionEntity row = pendingRow();
        when(sessionMapper.selectForUpdate("spv_1")).thenReturn(row);
        when(sessionMapper.update(any(), any())).thenReturn(1);

        RuntimeSupervisorApprovalService.ResumeDecision decision = prepareResume(
                "spv_1", Map.of(
                        "sessionId", "session-1",
                        "userId", "u-1",
                        "uiSubmit", Map.of("action", "reject", "values", Map.of("confirm", false))));

        assertFalse(decision.approved());
        assertTrue(decision.rejected());
        assertEquals(null, decision.grant());
        assertEquals("RESUMING", row.getStatus());
    }

    @Test
    void returnsInProgressForSameAttemptAndRejectsDifferentAttempt() throws Exception {
        RuntimeInteractionSessionEntity row = pendingRow();
        when(sessionMapper.selectForUpdate("spv_1")).thenReturn(row);
        when(sessionMapper.update(any(), any())).thenReturn(1);
        Map<String, Object> submission = Map.of(
                "sessionId", "session-1",
                "userId", "u-1",
                "idempotencyKey", "attempt-1",
                "uiSubmit", Map.of("action", "confirm", "values", Map.of("confirm", true)));

        prepareResume("spv_1", submission);
        RuntimeSupervisorApprovalService.ResumeDecision duplicate = prepareResume("spv_1", submission);

        assertEquals(false, duplicate.replayResult().get("success"));
        assertEquals("SUPERVISOR_APPROVAL_RESUMING",
                ((Map<?, ?>) duplicate.replayResult().get("metadata")).get("code"));
        assertThrows(IllegalArgumentException.class, () -> prepareResume(
                "spv_1", Map.of(
                        "sessionId", "session-1",
                        "userId", "u-1",
                        "idempotencyKey", "attempt-2",
                        "uiSubmit", Map.of("action", "confirm", "values", Map.of("confirm", true)))));
    }

    private RuntimeAgentView agent() {
        return new RuntimeAgentView(
                "agent-1", 7L, "demoqa", "team-assistant", "班组助手", null,
                "PROJECT", null, true,
                7L, 7L, 1, "ACTIVE", "AGENTSCOPE", 1, null, null, null, null, null, null, null);
    }

    private RuntimeSupervisorApprovalService.ResumeDecision prepareResume(
            String interactionId,
            Map<String, Object> submission) {
        return approvals.prepareResume(interactionId, submission, trustedIdentity("u-1"));
    }

    private WorkflowExecutionIdentity trustedIdentity(String userId) {
        return WorkflowExecutionIdentity.fromAgent("default", 7L, "demoqa", userId);
    }

    private RuntimeInteractionSessionEntity pendingRow() throws Exception {
        RuntimeInteractionSessionEntity row = new RuntimeInteractionSessionEntity();
        row.setId("spv_1");
        row.setSourceType(RuntimeSupervisorApprovalService.SOURCE_TYPE);
        row.setInteractionType(RuntimeSupervisorApprovalService.INTERACTION_TYPE);
        row.setAgentId("agent-1");
        row.setTraceId("trace-1");
        row.setSessionId("session-1");
        row.setUserId("u-1");
        row.setTenantId("default");
        row.setNodeId("update_team");
        row.setStatus("WAITING_USER");
        row.setRevision(0);
        row.setResumeCheckpointJson(objectMapper.writeValueAsString(Map.of(
                "agentId", "agent-1",
                "projectId", 7L,
                "projectCode", "demoqa",
                "agentConfigVersionId", 12L,
                "toolName", "update_team",
                "permissionKey", "team:write",
                "args", Map.of("teamId", "T-1"),
                "input", Map.of("agentId", "agent-1", "message", "修改班组"))));
        row.setContinuationJson(objectMapper.writeValueAsString(Map.of("agentId", "agent-1")));
        row.setUiRequestJson(objectMapper.writeValueAsString(Map.of("message", "需要确认。操作参数：teamId=T-1",
                "data", Map.of("arguments", Map.of("teamId", "T-1"), "comparisonKeys", java.util.List.of()))));
        row.setExpiresAt(LocalDateTime.now().plusMinutes(10));
        return row;
    }
}
