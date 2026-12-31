package com.enterprise.ai.runtime.interaction;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.enterprise.ai.runtime.execution.RuntimeInteractionSessionEntity;
import com.enterprise.ai.runtime.execution.RuntimeInteractionSessionMapper;
import com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalService;
import com.enterprise.ai.runtime.execution.RuntimeInteractionEventMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeHumanApprovalServiceTest {

    private final RuntimeInteractionSessionMapper sessionMapper = mock(RuntimeInteractionSessionMapper.class);
    private final ObjectMapper objectMapper = JsonMapper.builder().findAndAddModules().build();
    private final RuntimeHumanApprovalService service =
            new RuntimeHumanApprovalService(new RuntimeSupervisorApprovalService(
                    sessionMapper, mock(RuntimeInteractionEventMapper.class), objectMapper,
                    mock(com.enterprise.ai.runtime.execution.RuntimeInteractionExpiryTracePort.class), 900), objectMapper);

    @Test
    void listPendingHumanApprovalsMapsSupervisorPolicySessions() throws Exception {
        RuntimeInteractionSessionEntity row = pendingRow();
        row.setUiRequestJson("""
                {"type":"CONFIRM_ACTION","component":"confirm","title":"确认修改班组",
                 "message":"是否继续？","interactionId":"spv_confirm-1","actions":[{"key":"reject"},{"key":"confirm"}],
                 "extension":{"kind":"SUPERVISOR_POLICY_APPROVAL","resumeVia":"AGENT_EXECUTE","riskLevel":"WRITE"}}
                """);
        when(sessionMapper.selectList(any())).thenReturn(List.of(row));

        List<RuntimeHumanApprovalService.PendingHumanApprovalView> views =
                service.listPendingHumanApprovals("agent-7", "u-1", 500);

        assertEquals(1, views.size());
        RuntimeHumanApprovalService.PendingHumanApprovalView view = views.get(0);
        assertEquals("spv_confirm-1", view.interactionId());
        assertEquals("trace-1", view.traceId());
        assertEquals("session-1", view.sessionId());
        assertEquals("u-1", view.userId());
        assertEquals("agent-7", view.agentId());
        assertEquals("update_team", view.nodeId());
        assertEquals("WAITING_USER", view.status());
        assertEquals("确认修改班组", view.title());
        assertEquals("是否继续？", view.message());
        assertEquals(Map.of("agentId", "agent-7", "agentConfigVersionId", 7,
                "toolKind", "CAPABILITY", "toolName", "update_team", "permissionKey", "team:update",
                "riskLevel", "WRITE", "resumeVia", "AGENT_EXECUTE"), view.state());
        @SuppressWarnings({"rawtypes", "unchecked"})
        ArgumentCaptor<QueryWrapper<RuntimeInteractionSessionEntity>> queryCaptor =
                (ArgumentCaptor) ArgumentCaptor.forClass(QueryWrapper.class);
        verify(sessionMapper).selectList(queryCaptor.capture());
        String sql = queryCaptor.getValue().getSqlSegment();
        assertTrue(sql.contains("agent_id"));
        assertTrue(sql.contains("user_id"));
        assertTrue(sql.indexOf("agent_id") < sql.indexOf("ORDER BY"));
    }

    private RuntimeInteractionSessionEntity pendingRow() throws Exception {
        RuntimeInteractionSessionEntity row = new RuntimeInteractionSessionEntity();
        row.setId("spv_confirm-1");
        row.setSourceType(RuntimeSupervisorApprovalService.SOURCE_TYPE);
        row.setInteractionType(RuntimeSupervisorApprovalService.INTERACTION_TYPE);
        row.setAgentId("agent-7");
        row.setTraceId("trace-1");
        row.setSessionId("session-1");
        row.setUserId("u-1");
        row.setNodeId("update_team");
        row.setStatus("WAITING_USER");
        row.setRevision(0);
        row.setResumeCheckpointJson(objectMapper.writeValueAsString(Map.ofEntries(
                Map.entry("schema", "reachai.supervisor-policy-approval.v1"), Map.entry("phase", "CONFIRM"),
                Map.entry("agentId", "agent-7"), Map.entry("agentConfigVersionId", 7L),
                Map.entry("projectId", 41L), Map.entry("projectCode", "orders"), Map.entry("toolKind", "CAPABILITY"),
                Map.entry("toolName", "update_team"), Map.entry("permissionKey", "team:update"),
                Map.entry("riskLevel", "WRITE"), Map.entry("args", Map.of("teamId", "T-1")),
                Map.entry("input", Map.of("message", "private")))));
        row.setContinuationJson(objectMapper.writeValueAsString(Map.of(
                "agentId", "untrusted", "agentConfigVersionId", 7,
                "toolKind", "CAPABILITY", "toolName", "update_team", "permissionKey", "team:update",
                "riskLevel", "WRITE", "resumeVia", "AGENT_EXECUTE",
                "args", Map.of("teamId", "T-1"), "originalInput", Map.of("message", "private"))));
        row.setCreateTime(LocalDateTime.now().minusMinutes(3));
        row.setUpdateTime(LocalDateTime.now().minusMinutes(2));
        row.setExpiresAt(LocalDateTime.now().plusMinutes(10));
        return row;
    }
}
