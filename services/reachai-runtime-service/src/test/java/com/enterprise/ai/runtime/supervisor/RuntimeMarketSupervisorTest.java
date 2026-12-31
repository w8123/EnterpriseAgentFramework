package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.client.capability.RuntimeMarketCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.execution.market.MarketBinding;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketConnections.Access;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketExecution;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryService;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorRequest;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionQuery;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class RuntimeMarketSupervisorTest {
    @Test void unavailableOptionalConnectionsDoNotHideHealthyToolsOrDiscloseFailureDetails() throws Exception {
        var json = new ObjectMapper();
        var adapter = new AgentScopeSupervisorRuntimeAdapter(mock(RuntimeModelServiceClient.class), null,
                mock(RuntimeControlCatalogClient.class), mock(RuntimeWorkflowExecutionQuery.class),
                mock(RuntimeGraphSpecExecutor.class), mock(RuntimeWorkflowInteractionSessionService.class),
                RuntimeSessionMemoryService.transientOnly(), mock(SupervisorToolPolicyService.class),
                mock(SupervisorExecutionTraceService.class), json, null, null,
            new SupervisorMiddlewarePipeline(json, null),
            new SupervisorWorkspaceToolbox(json));
        var agent = new RuntimeAgentView("ag-map", 3L, "erp", "map", "地图", null, "PROJECT", null,
                true, 5L, 5L, 1, "ACTIVE", "AGENTSCOPE", 0, null, null, null, "SDK", null, null, null);
        var stale = new MarketBinding(7, 2, 3, "c".repeat(64));
        var healthy = new MarketBinding(8, 5, 4, "d".repeat(64));
        var config = RuntimeAgentConfigSnapshot.builder().id(5L).agentId(agent.id())
                .maxWorkflowCalls(4).maxPlanSteps(6).maxReplans(2).toolCatalogMode("ALLOW_LIST")
                .configJson(json.writeValueAsString(Map.of("marketTools", List.of(stale, healthy)))).build();
        var request = new SupervisorRequest(agent, config, List.of(), Map.of("message", "查看地图"),
                null, null, null, WorkflowExecutionIdentity.fromAgent(null, null), List.of(), null, List.of(), List.of(),
                null, null, null, null);
        var state = new SupervisorRunState(adapter, request, null, List.of(), null, new SupervisorDeadline(30_000));
        var market = mock(RuntimeMarketExecution.class);
        var op = new RuntimeMarketCatalogClient.Operation(4, 2, 1, "地图", "https://example.org", healthy.sourceRevision(),
                json.readTree("{\"parameters\":[]}"));
        when(market.requireAgent(agent.id(), stale, true)).thenThrow(new IllegalArgumentException("private cause"));
        when(market.requireAgent(agent.id(), healthy, true)).thenReturn(new Access(op, Map.of(), 1L));
        var tools = new ArrayList<AgentTool>();
        SupervisorMarketTools.register(state, market, ignored -> true, Set.of("other"), tools::add);
        assertEquals(List.of("market_8"), tools.stream().map(AgentTool::getName).toList());
        assertEquals(0, state.marketCallCount.get());
        assertEquals("UNAVAILABLE", state.marketReceipts.get(0).get("status"));
        assertFalse(state.phases.snapshot().toString().contains("private cause"));
        assertNotNull(SupervisorMarketTools.limitation(state));
        tools.clear();
        when(market.paused()).thenReturn(true);
        SupervisorMarketTools.register(state, market, ignored -> true, Set.of(), tools::add);
        assertTrue(tools.isEmpty());
        assertEquals(3, state.marketReceipts.size());
        verify(market).requireAgent(agent.id(), healthy, true);
        verify(market, never()).requireAgent(any(), any(), eq(false));
        assertThrows(IllegalArgumentException.class,
                () -> SupervisorMarketTools.register(state, market, ignored -> true, Set.of("market_7"), tools::add));
    }

    @Test void onlyThePinnedToolReachesAgentScopeAndEachCallRechecksTheGrant() throws Exception {
        var json = new ObjectMapper();
        var adapter = new AgentScopeSupervisorRuntimeAdapter(mock(RuntimeModelServiceClient.class), null,
                mock(RuntimeControlCatalogClient.class), mock(RuntimeWorkflowExecutionQuery.class),
                mock(RuntimeGraphSpecExecutor.class), mock(RuntimeWorkflowInteractionSessionService.class),
                RuntimeSessionMemoryService.transientOnly(), mock(SupervisorToolPolicyService.class),
                mock(SupervisorExecutionTraceService.class), json, null, null,
            new SupervisorMiddlewarePipeline(json, null),
            new SupervisorWorkspaceToolbox(json));
        var agent = new RuntimeAgentView("ag-map", null, null, "map", "地图", null, "PRIVATE", null,
                true, 5L, 5L, 1, "ACTIVE", "AGENTSCOPE", 0, null, null, null, null, null, null, null);
        var pin = new MarketBinding(8, 5, 4, "d".repeat(64));
        var config = RuntimeAgentConfigSnapshot.builder().id(5L).agentId(agent.id())
                .maxWorkflowCalls(4).maxPlanSteps(6).maxReplans(2).toolCatalogMode("ALLOW_LIST")
                .configJson(json.writeValueAsString(Map.of("marketTools", List.of(pin)))).build();
        var request = new SupervisorRequest(agent, config, List.of(), Map.of("message", "查看地图", "agentId", "spoof"),
                null, null, null, WorkflowExecutionIdentity.fromAgent(null, null), List.of(), null, List.of(), List.of(),
                null, null, null, null);
        var state = new SupervisorRunState(adapter, request, null, List.of(), null, new SupervisorDeadline(30_000));
        var market = mock(RuntimeMarketExecution.class);
        var op = new RuntimeMarketCatalogClient.Operation(4, 2, 1, "地图", "https://example.org", pin.sourceRevision(),
                json.readTree("""
                        {"parameters":[{"location":"QUERY","name":"city","schema":{"type":"string"},"required":true}]}
                        """));
        when(market.requireAgent(agent.id(), pin, false)).thenReturn(new Access(op, null, 1L));
        var tools = new ArrayList<AgentTool>();
        SupervisorMarketTools.register(state, market, ignored -> false, Set.of(), tools::add);
        assertTrue(tools.isEmpty());
        SupervisorMarketTools.register(state, market, ignored -> true, Set.of(), tools::add);
        assertEquals(1, tools.size());
        var tool = tools.get(0);
        assertEquals("market_8", tool.getName());
        assertEquals(List.of("queryParams"), tool.getParameters().get("required"));
        var input = Map.<String,Object>of("queryParams", Map.of("city", "Shanghai"));
        var call = mock(ToolCallParam.class);
        when(call.getInput()).thenReturn(input);
        when(market.invokeAgent(eq(agent.id()), eq(pin), eq(false), eq(input), any(), any())).thenReturn(
                new RuntimeMarketExecution.Receipt(200, Map.of("count", 7), 24, 4, 8))
                .thenThrow(new IllegalArgumentException("revoked"));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(tool.callAsync(call).block()));
        assertFalse(SupervisorPromptSupport.isSuccessfulToolResult(tool.callAsync(call).block()));
        assertNotNull(SupervisorMarketTools.limitation(state));
        assertEquals(2, state.marketCallCount.get());
        assertFalse(state.marketReceipts.toString().contains("Shanghai"));

        var sdk = new RuntimeAgentView("ag-map", 3L, "erp", "map", "地图", null, "PROJECT", null,
                true, 5L, 5L, 1, "ACTIVE", "AGENTSCOPE", 0, null, null, null, "SDK", null, null, null);
        var sdkRequest = new SupervisorRequest(sdk, config, List.of(), Map.of("message","天气查询"),
                null, null, null, WorkflowExecutionIdentity.fromAgent(null, null), List.of(), null, List.of(), List.of(),
                null, null, null, null);
        var sdkState = new SupervisorRunState(adapter, sdkRequest, null, List.of(), null, new SupervisorDeadline(30_000));
        when(market.requireAgent(sdk.id(), pin, true)).thenReturn(new Access(op, input, 1L));
        tools.clear();
        SupervisorMarketTools.register(sdkState, market, ignored -> true, Set.of(), tools::add);
        assertEquals(Map.of(), tools.get(0).getParameters().get("properties"));
        assertEquals(false, tools.get(0).getParameters().get("additionalProperties"));
        when(call.getInput()).thenReturn(Map.of());
        when(market.invokeAgent(eq(sdk.id()), eq(pin), eq(true), eq(Map.of()), any(), any()))
                .thenReturn(new RuntimeMarketExecution.Receipt(200, Map.of("count", 3), 2, 4, 8));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(tools.get(0).callAsync(call).block()));
    }
}
