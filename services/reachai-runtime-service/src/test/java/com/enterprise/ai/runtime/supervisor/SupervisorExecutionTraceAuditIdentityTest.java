package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.trace.RuntimeToolCallLogEntity;
import com.enterprise.ai.runtime.trace.RuntimeToolCallLogMapper;
import com.enterprise.ai.runtime.trace.RuntimeTraceSpanMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SupervisorExecutionTraceAuditIdentityTest {

    @Test
    void personalWorkflowAuditKeepsIdentityAndVersionWithoutCapturingArgumentsOrBusinessResults() {
        var logs = mock(RuntimeToolCallLogMapper.class);
        var spans = mock(RuntimeTraceSpanMapper.class);
        var lifecycle = mock(RuntimeRunLifecycleService.class);
        var trace = new SupervisorExecutionTraceService(
                new com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter(spans, logs),
                lifecycle, new ObjectMapper(), new com.enterprise.ai.runtime.trace.RuntimeTraceRootService(spans, new ObjectMapper()),
                new com.enterprise.ai.runtime.trace.RuntimeTraceSpanTerminationService(spans));
        var handle = new SupervisorExecutionTraceService.TraceHandle("personal", "root", 1L, java.time.LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope(null, null, null, "AGENTSCOPE"));
        var person = WorkflowExecutionIdentity.personalAgent("platform-user:7", "bot", 7L);
        trace.workflow(handle, agent(), publishedConfig(), Map.of(), "lookup", "wf", 8L, "v2",
                Map.of("customer", "private-account"), true, "OK", "private-receipt", 2L,
                Map.of("answer", "private-answer"), person);
        var receipt = ArgumentCaptor.forClass(RuntimeToolCallLogEntity.class);
        verify(logs).insert(receipt.capture());
        assertEquals("platform-user:7", receipt.getValue().getUserId());
        assertEquals("{}", receipt.getValue().getArgsJson());
        assertEquals("[个人应用结果已省略]", receipt.getValue().getResultSummary());
        org.junit.jupiter.api.Assertions.assertFalse(receipt.getValue().getRetrievalTraceJson().contains("private"));
        org.junit.jupiter.api.Assertions.assertTrue(receipt.getValue().getRetrievalTraceJson().contains("workflowVersionId"));
    }

    @Test
    void toolCallLogUserIdUsesTrustedIdentityNotBodyAttacker() {
        RuntimeToolCallLogMapper toolLogMapper = mock(RuntimeToolCallLogMapper.class);
        RuntimeTraceSpanMapper spanMapper = mock(RuntimeTraceSpanMapper.class);
        when(spanMapper.insert(any())).thenReturn(1);
        when(toolLogMapper.insert(any())).thenReturn(1);
        RuntimeRunLifecycleService lifecycle = mock(RuntimeRunLifecycleService.class);
        SupervisorExecutionTraceService service = new SupervisorExecutionTraceService(
                new com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter(spanMapper, toolLogMapper),
                lifecycle,
                new ObjectMapper(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService(spanMapper, new ObjectMapper()),
                new com.enterprise.ai.runtime.trace.RuntimeTraceSpanTerminationService(spanMapper));

        SupervisorExecutionTraceService.TraceHandle trace =
                new SupervisorExecutionTraceService.TraceHandle("trace-1", "span-root", 9L,
                        java.time.LocalDateTime.of(2026, 7, 19, 12, 0),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("orders", null, "orders", "AGENTSCOPE"));
        WorkflowExecutionIdentity identity = WorkflowExecutionIdentity.fromAgent("default", 7L, "orders", "42");
        Map<String, Object> input = Map.of("userId", "attacker", "sessionId", "s1");

        service.workflow(trace, agent(), publishedConfig(), input,
                "wf_tool", "wf-1", 11L, "3",
                Map.of("message", "x"), true, "OK", "done", 12L, Map.of(), identity);

        ArgumentCaptor<RuntimeToolCallLogEntity> captor = ArgumentCaptor.forClass(RuntimeToolCallLogEntity.class);
        verify(toolLogMapper).insert(captor.capture());
        assertEquals("42", captor.getValue().getUserId());
        assertEquals("42", captor.getValue().getExternalUserId());
        assertEquals("42", captor.getValue().getGlobalUserId());
    }

    @Test
    void toolCallLogUserIdStaysNullWithoutTrustedIdentity() {
        RuntimeToolCallLogMapper toolLogMapper = mock(RuntimeToolCallLogMapper.class);
        RuntimeTraceSpanMapper spanMapper = mock(RuntimeTraceSpanMapper.class);
        when(spanMapper.insert(any())).thenReturn(1);
        when(toolLogMapper.insert(any())).thenReturn(1);
        SupervisorExecutionTraceService service = new SupervisorExecutionTraceService(
                new com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter(spanMapper, toolLogMapper),
                mock(RuntimeRunLifecycleService.class),
                new ObjectMapper(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService(spanMapper, new ObjectMapper()),
                new com.enterprise.ai.runtime.trace.RuntimeTraceSpanTerminationService(spanMapper));

        SupervisorExecutionTraceService.TraceHandle trace =
                new SupervisorExecutionTraceService.TraceHandle("trace-2", "span-root", 9L,
                        java.time.LocalDateTime.of(2026, 7, 19, 12, 1),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("orders", null, "orders", "AGENTSCOPE"));

        service.workflow(trace, agent(), publishedConfig(), Map.of("userId", "42"),
                "wf_tool", "wf-1", 11L, "3",
                Map.of(), true, "OK", "done", 12L, Map.of(), null);

        ArgumentCaptor<RuntimeToolCallLogEntity> captor = ArgumentCaptor.forClass(RuntimeToolCallLogEntity.class);
        verify(toolLogMapper).insert(captor.capture());
        assertNull(captor.getValue().getUserId());
    }

    @Test
    void embedIdentityWinsOverBodyAttackerForToolCallLog() {
        RuntimeToolCallLogMapper toolLogMapper = mock(RuntimeToolCallLogMapper.class);
        RuntimeTraceSpanMapper spanMapper = mock(RuntimeTraceSpanMapper.class);
        when(spanMapper.insert(any())).thenReturn(1);
        when(toolLogMapper.insert(any())).thenReturn(1);
        SupervisorExecutionTraceService service = new SupervisorExecutionTraceService(
                new com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter(spanMapper, toolLogMapper),
                mock(RuntimeRunLifecycleService.class),
                new ObjectMapper(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService(spanMapper, new ObjectMapper()),
                new com.enterprise.ai.runtime.trace.RuntimeTraceSpanTerminationService(spanMapper));

        SupervisorExecutionTraceService.TraceHandle trace =
                new SupervisorExecutionTraceService.TraceHandle("trace-3", "span-root", 9L,
                        java.time.LocalDateTime.of(2026, 7, 19, 12, 2),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("orders", null, "orders", "AGENTSCOPE"));
        WorkflowExecutionIdentity identity =
                WorkflowExecutionIdentity.fromEmbedSession("default", 7L, "orders", "embed-user");

        service.workflow(trace, agent(), publishedConfig(), Map.of("userId", "attacker"),
                "wf_tool", "wf-1", 11L, "3",
                Map.of(), true, "OK", "done", 12L, Map.of(), identity);

        ArgumentCaptor<RuntimeToolCallLogEntity> captor = ArgumentCaptor.forClass(RuntimeToolCallLogEntity.class);
        verify(toolLogMapper).insert(captor.capture());
        assertEquals("embed-user", captor.getValue().getUserId());
    }

    private RuntimeAgentView agent() {
        return new RuntimeAgentView(
                "agent-1", 7L, "orders", "orders-agent", "Orders Agent", null,
                "PROJECT", null, true,
                91L, 91L, 4, "ARCHIVED", "AGENTSCOPE", 0, null, null, null, null, null, null, null);
    }

    private RuntimeAgentConfigSnapshot publishedConfig() {
        RuntimeAgentConfigSnapshot config = RuntimeAgentConfigSnapshot.builder()
                .id(91L)
                .agentId("agent-1")
                .versionNo(4)
                .status("ARCHIVED")
                .policyProfile("STANDARD")
                .toolCatalogMode("ALLOW_LIST")
                .build();
        return config;
    }
}
