package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContext;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContextResolver;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionView;
import com.enterprise.ai.runtime.execution.AgentInputSessionService;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.interaction.a2ui.AgentUiTurn;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.runops.RuntimeRunStatus;
import com.enterprise.ai.runtime.trace.RuntimeTraceRootService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SupervisorExecutionTraceAgentInputTest {
    private final RuntimeTraceRootService roots = mock(RuntimeTraceRootService.class);
    private final RuntimeRunLifecycleService runs = mock(RuntimeRunLifecycleService.class);
    private final SupervisorExecutionTraceService traces = new SupervisorExecutionTraceService(
            null, runs, new ObjectMapper(), roots, null);
    private final WorkflowExecutionIdentity caller = WorkflowExecutionIdentity.fromAgent("tenant", 5L, "orders", "user");

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void userCancellationOrEngineChangeClosesTheOriginalTraceWithoutDispatch(boolean cancelled) {
        var resolver = mock(RuntimeAgentExecutionContextResolver.class);
        var engine = mock(SupervisorRuntimeAdapter.class);
        var inputs = mock(AgentInputSessionService.class);
        var execution = new RuntimeAgentExecutionService(resolver, engine, null, null, null, runs);
        execution.setAgentInputs(inputs);
        execution.setAgentInputTrace(traces);
        var agent = new RuntimeAgentExecutionView("agent", 5L, "orders", "orders", "Orders", null,
                "PROJECT", null, true, 7L, null, null, "STUDIO");
        var config = RuntimeAgentConfigSnapshot.builder().id(7L).agentId("agent").status("ACTIVE").build();
        when(resolver.resolve("agent")).thenReturn(Optional.of(
                new RuntimeAgentExecutionContext(agent, config, null, null, null, null, null)));
        when(engine.interactiveEngine()).thenReturn(cancelled ? "original" : "replacement");
        String interaction = AgentInputSessionService.newId();
        when(inputs.resume(any(), eq(interaction), anyMap(), any())).thenAnswer(invocation -> {
            Function<AgentInputSessionService.Reply, Map<String, Object>> callback = invocation.getArgument(3);
            return callback.apply(new AgentInputSessionService.Reply(cancelled, Map.of(),
                    Map.of("engine", "original"), "original-trace"));
        });
        var root = new RuntimeTraceRootService.Handle(9L, "original-trace", "root", LocalDateTime.now().minusMinutes(1),
                new RuntimeTraceRootService.Scope("orders", "tenant", "orders", "AGENTSCOPE"));
        when(roots.resumeSupervisor(root.traceId())).thenReturn(root);
        when(roots.finishBestEffort(eq(root), any())).thenReturn(true);

        var result = execution.execute(Map.of("agentId", "agent", "interactionId", interaction,
                "sessionId", "session", "traceId", "submission-trace",
                AgentUiTurn.KEY, AgentUiTurn.Capability.BASIC_V1), false, null, null, caller);

        assertEquals(true, result.get("success"));
        assertEquals("AGENT_INPUT_CANCELLED", ((Map<?, ?>) result.get("metadata")).get("code"));
        assertEquals(RuntimeRunStatus.CANCELLED, RuntimeRunStatus.fromResult(true, "AGENT_INPUT_CANCELLED"));
        var completion = ArgumentCaptor.forClass(RuntimeTraceRootService.Completion.class);
        verify(roots).finishBestEffort(eq(root), completion.capture());
        assertEquals("CANCELLED", completion.getValue().status());
        assertEquals("AGENT_INPUT_CANCELLED", completion.getValue().code());
        verify(runs).resumeAgent("original-trace");
        verify(runs).finishAgent(eq("original-trace"), eq(false), eq("AGENT_INPUT_CANCELLED"),
                eq(completion.getValue().answer()), anyMap(), eq(completion.getValue().endedAt()),
                eq(caller), anyInt(), eq(root.startedAt()));
        verify(engine, never()).execute(any());
    }

    @Test
    void missingBestEffortSpanStillClosesTheOpenRunWithoutStartingAnotherTrace() {
        traces.cancelAgentInput("trace", "已取消本次查询。", Map.of(), caller);

        verify(roots).resumeSupervisor("trace");
        verifyNoMoreInteractions(roots);
        verify(runs).finishAgent("trace", false, "AGENT_INPUT_CANCELLED", "已取消本次查询。", Map.of(), null, caller);
    }
}
