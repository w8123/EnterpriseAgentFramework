package com.enterprise.ai.runtime.runops;

import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsDetailView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsSummaryView;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeRunOpsReplayServiceTest {

    private final RuntimeRunOpsQueryService queryService = mock(RuntimeRunOpsQueryService.class);
    private final RuntimeRunReplayExecutionPort executionService = mock(RuntimeRunReplayExecutionPort.class);
    private final RuntimeRunOpsReplayService service = new RuntimeRunOpsReplayService(queryService, executionService);
    private final WorkflowExecutionIdentity operator =
            WorkflowExecutionIdentity.fromAgent("operator-tenant", null, null, "platform:7:operator");

    @Test
    void missingAndUntrustedIdentitiesCannotReadOrReplayRuns() {
        var command = new RuntimeRunOpsReplayService.ReplayRequest("replacement", null, List.of());
        assertThrows(IllegalArgumentException.class, () -> service.replay("trace", command, null));
        assertThrows(IllegalArgumentException.class, () -> service.replay("trace", command, WorkflowExecutionIdentity.untrustedDebug()));
        org.mockito.Mockito.verifyNoInteractions(queryService, executionService);
    }

    @Test
    void replayUsesMessageOverrideAndExactPublishedConfigWithoutSnapshotSwitch() {
        assertEquals(
                List.of("messageOverride", "sessionId", "roles"),
                java.util.Arrays.stream(RuntimeRunOpsReplayService.ReplayRequest.class.getRecordComponents())
                        .map(java.lang.reflect.RecordComponent::getName)
                        .toList());
        when(queryService.detail("trace-1")).thenReturn(detail("查询班组信息", 11L));
        when(executionService.executePublishedAgent(eq("agent-1"), eq(11L), any(), eq(operator)))
                .thenReturn(Map.of(
                        "success", true,
                        "answer", "第一条班组信息",
                        "metadata", Map.of("traceId", "trace-replay")));

        RuntimeRunOpsReplayService.ReplayResult result = service.replay(
                "trace-1",
                new RuntimeRunOpsReplayService.ReplayRequest(
                        "替代输入", "session-replay", List.of("operator")), operator);

        assertEquals("trace-replay", result.replayTraceId());
        assertEquals(11L, result.agentConfigVersionId());
        assertEquals(3, result.agentConfigVersion());
        assertEquals("替代输入", result.message());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> requestCaptor = ArgumentCaptor.forClass(Map.class);
        verify(executionService).executePublishedAgent(
                eq("agent-1"), eq(11L), requestCaptor.capture(), eq(operator));
        Map<String, Object> request = requestCaptor.getValue();
        assertEquals("REPLAY", request.get("entryType"));
        assertEquals("trace-1", request.get("replayOfTraceId"));
        assertEquals("替代输入", request.get("message"));
        assertEquals(List.of("operator"), request.get("roles"));
        assertFalse(request.containsKey("useSnapshot"));
        Map<?, ?> metadata = (Map<?, ?>) request.get("metadata");
        assertEquals("REPLAY", metadata.get("entryType"));
        assertEquals("trace-1", metadata.get("replayOfTraceId"));
        assertFalse(metadata.containsKey("useSnapshot"));
        assertFalse(metadata.containsKey("replayUseSnapshot"));
    }

    @Test
    void trustedReplayUsesCurrentOperatorInsteadOfOriginalBusinessUserOrSuppliedUser() {
        when(queryService.detail("trace-1")).thenReturn(detail("[omitted]", 11L));
        var identity = WorkflowExecutionIdentity.fromAgent("operator-tenant", null, null, "platform:7:operator");
        when(executionService.executePublishedAgent(eq("agent-1"), eq(11L), any(), eq(identity)))
                .thenReturn(Map.of("success", true, "answer", "2", "metadata", Map.of("traceId", "replay-2")));
        var result = service.replay("trace-1", new RuntimeRunOpsReplayService.ReplayRequest(
                "只读查询", "replay-session", List.of("PROJECT_OWNER")), identity);
        assertEquals("platform:7:operator", result.userId());
        assertEquals(11L, result.agentConfigVersionId());
        ArgumentCaptor<Map<String, Object>> body = ArgumentCaptor.forClass(Map.class);
        verify(executionService).executePublishedAgent(eq("agent-1"), eq(11L), body.capture(), eq(identity));
        assertEquals("platform:7:operator", body.getValue().get("userId"));
        assertEquals("operator-tenant", body.getValue().get("tenantId"));
        assertEquals("trace-1", body.getValue().get("replayOfTraceId"));
    }

    @Test
    void replayRequiresMessageOverrideBecauseRuntimeRunInputIsSanitized() {
        when(queryService.detail("trace-1")).thenReturn(detail("{\"inputType\":\"message\"}", 11L));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.replay("trace-1", new RuntimeRunOpsReplayService.ReplayRequest(
                        null, null, List.of()), operator));

        assertEquals("Replay input is not persisted; provide messageOverride to replay this run", ex.getMessage());
    }

    @Test
    void replayRejectsRunWithoutExactConfigVersion() {
        when(queryService.detail("trace-1")).thenReturn(detail("hello", null));

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> service.replay("trace-1", null, operator));

        assertEquals("Replay source has no published Agent config version: trace-1", ex.getMessage());
    }

    @Test
    void personalRunCannotBeReplayedEvenWithReplacementText() {
        when(queryService.detail("trace-1")).thenReturn(detail("omitted", 11L, "PERSONAL_APP"));
        var error = assertThrows(IllegalArgumentException.class, () -> service.replay("trace-1",
                new RuntimeRunOpsReplayService.ReplayRequest("new question", null, null), operator));
        assertEquals("个人应用需要由当前员工重新发起，不能从运行记录重放", error.getMessage());
        org.mockito.Mockito.verifyNoInteractions(executionService);
    }

    private RuntimeRunOpsDetailView detail(String inputSummary, Long configVersionId) {
        return detail(inputSummary, configVersionId, "DEBUG");
    }

    private RuntimeRunOpsDetailView detail(String inputSummary, Long configVersionId, String entry) {
        RuntimeRunOpsSummaryView summary = new RuntimeRunOpsSummaryView(
                "trace-1",
                "AGENT",
                entry,
                "COMPLETED",
                null,
                "demoqa",
                "tenant-1",
                "session-1",
                "user-1",
                "agent-1",
                "team-assistant",
                "班组助手",
                configVersionId,
                3,
                null,
                null,
                null,
                null,
                null,
                "AGENTSCOPE",
                inputSummary,
                "answer",
                null,
                null,
                LocalDateTime.parse("2026-07-14T08:00:00"),
                LocalDateTime.parse("2026-07-14T08:00:01"),
                1000,
                10,
                1,
                0,
                0,
                0,
                0,
                0,
                null,
                Map.of());
        return new RuntimeRunOpsDetailView(
                summary, List.of(), List.of(), List.of(), null, List.of(), List.of());
    }
}
