package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.planner.PlannerSettings;
import com.enterprise.ai.runtime.planner.ReadPlanner;
import com.enterprise.ai.runtime.planner.ReadPlannerProtocol;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContext;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContextResolver;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionView;
import com.enterprise.ai.runtime.execution.AgentInputSessionService;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.interaction.a2ui.AgentUiTurn;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CodexInteractiveRoutingTest {
    private final SupervisorRuntimeAdapter builtin = mock(SupervisorRuntimeAdapter.class);
    private final SupervisorRuntimeAdapter external = mock(SupervisorRuntimeAdapter.class);
    private final AgentInputSessionService sessions = mock(AgentInputSessionService.class);
    private final SupervisorExecutionTraceService traces = mock(SupervisorExecutionTraceService.class);
    private final WorkflowExecutionIdentity actor = WorkflowExecutionIdentity.fromEmbedSession("tenant", 7L, "events", "staff");

    private InteractiveSupervisorRoutes routes(String pair) {
        var provider = new ReadPlanner.Provider() {
            public String type() { return "test"; }
            public String engine() { return "CODEX_CLI"; }
            public ReadPlanner create(Map<String,String> options) { return mock(ReadPlanner.class); }
        };
        var profile = new PlannerSettings.Profile("test", "Codex", List.of(pair.split(",", -1)),
                true, Map.of(), PlannerSettings.Limits.defaults());
        var routes = spy(new InteractiveSupervisorRoutes(null, new ObjectMapper(),
                List.of(provider), new PlannerSettings(Map.of("test", profile))));
        doAnswer(invocation -> invocation.callRealMethod() instanceof ConfiguredReadAdapter
                ? external : invocation.getArgument(2)).when(routes).select(any(), any(), any());
        return routes;
    }

    private RuntimeAgentExecutionService service(String pair) {
        var resolver = mock(RuntimeAgentExecutionContextResolver.class);
        var view = new RuntimeAgentExecutionView("a1", 7L, "events", "venues", "Venues", null,
                "PROJECT", null, true, 9L, null, null, "STUDIO");
        var config = RuntimeAgentConfigSnapshot.builder().agentId("a1").id(9L).versionNo(1).status("ACTIVE").build();
        when(resolver.resolve("venues")).thenReturn(Optional.of(
                new RuntimeAgentExecutionContext(view, config, List.of(), List.of(), List.of(), List.of(), null)));
        var service = new RuntimeAgentExecutionService(resolver, builtin, null, null, null, mock(RuntimeRunLifecycleService.class));
        when(builtin.interactiveEngine()).thenReturn("AGENTSCOPE");
        when(external.interactiveEngine()).thenReturn("CODEX_CLI");
        var result = new SupervisorRuntimeAdapter.SupervisorResult(true, "OK", "done", "trace", List.of(), Map.of(), null);
        when(builtin.execute(any())).thenReturn(result);
        when(external.execute(any())).thenReturn(result);
        service.setAgentInputs(sessions);
        service.setAgentInputTrace(traces);
        if (pair != null) service.setInteractiveRoutes(routes(pair));
        return service;
    }

    @Test void routesOnlyExactServerBoundAndNegotiatedAgents() {
        var negotiated = Map.<String,Object>of("agentId", "venues", "sessionId", "chat", "message", "检索",
                "runtimeType", "CODEX_CLI", "projectCode", "other", AgentUiTurn.KEY, AgentUiTurn.Capability.BASIC_V1);
        service(null).execute(negotiated, false, null, null, actor);
        service("other/venues,events/rooms").execute(negotiated, false, null, null, actor);
        var optedIn = service("events/venues");
        optedIn.execute(Map.of("agentId", "venues", "sessionId", "chat", "message", "检索",
                AgentUiTurn.KEY, "BASIC_V1", "engine", "CODEX_CLI"), false, null, null, actor);
        verify(external, never()).execute(any());
        verify(builtin, times(3)).execute(any());
        optedIn.execute(negotiated, false, null, null, actor);
        verify(external).execute(any());
        for (String invalid : List.of("", "*", "events/*", "events", "events/rooms,")) {
            assertThrows(IllegalArgumentException.class, () -> routes(invalid));
        }
    }

    @Test void changingEnginesClosesOldWaitAndNeverReplansOrDispatchesTheRead() {
        var service = service("events/venues");
        String id = AgentInputSessionService.newId();
        when(sessions.resume(any(), eq(id), any(), any())).thenAnswer(inv -> {
            Function<AgentInputSessionService.Reply, Map<String,Object>> callback = inv.getArgument(3);
            return callback.apply(new AgentInputSessionService.Reply(false, Map.of(),
                    Map.of("engine", "AGENTSCOPE"), "original"));
        });
        var response = service.execute(Map.of("agentId", "venues", "sessionId", "chat",
                "interactionId", id, "runtimeType", "AGENTSCOPE", AgentUiTurn.KEY, AgentUiTurn.Capability.BASIC_V1),
                false, null, null, actor);
        assertEquals("AGENT_INPUT_CANCELLED", ((Map<?,?>)response.get("metadata")).get("code"));
        verify(traces).cancelAgentInput(eq("original"), any(), any(), eq(actor));
        verify(builtin, never()).execute(any());
        verify(external, never()).execute(any());
    }

    @Test void rejectsUnexpectedOperationsDuplicateFieldsAndInjectedUi() throws Exception {
        var mapper = new ObjectMapper();
        for (var payload : List.of(Map.of("action", "run", "arguments", "{}", "answer", ""),
                Map.of("action", "read", "arguments", "{\"name\":\"t\",\"arguments\":{},\"revision\":\"9\"}", "answer", ""),
                Map.of("action", "search", "arguments", "{\"query\":\"a\",\"query\":\"b\"}", "answer", ""),
                Map.of("action", "ask", "arguments", "{\"components\":[]}", "answer", ""),
                Map.of("action", "present", "arguments", "{\"rows\":[1]}", "answer", ""))) {
            var reply = new ReadPlanner.Reply(mapper.writeValueAsString(payload), 1, 1);
            assertThrows(IllegalArgumentException.class, () -> ReadPlannerProtocol.parse(reply));
        }
    }
}
