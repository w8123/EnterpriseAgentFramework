package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.CallResult;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.SearchResult;
import com.enterprise.ai.runtime.client.control.RuntimePersonalBusinessClient;
import com.enterprise.ai.runtime.client.control.RuntimePersonalBusinessClient.CallRequest;
import com.enterprise.ai.runtime.client.control.RuntimePersonalBusinessClient.SearchRequest;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.runtime.supervisor.SupervisorProjectCapabilityToolbox.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SupervisorPersonalBusinessTest {
    private static final String ERP = "a".repeat(64);
    private static final String WMS = "b".repeat(64);
    private static final String KEY = "CAPABILITY:query";
    private final RuntimePersonalBusinessClient signed = mock(RuntimePersonalBusinessClient.class);
    private final RuntimeAssistantCapabilityClient ownerClient = mock(RuntimeAssistantCapabilityClient.class);
    private final ObjectMapper json = new ObjectMapper();
    private final SupervisorProjectCapabilityToolbox toolbox = new SupervisorProjectCapabilityToolbox(ownerClient, json);
    private final Host host = mock(Host.class);
    private final WorkflowExecutionIdentity employee = WorkflowExecutionIdentity.personalAgent("platform-user:7", "bot", 20L);

    private AgentBusinessSystem mount(long id, String code, String revision) {
        return new AgentBusinessSystem(id, code, new AgentCapabilityScope(code, "CUSTOM", "READ",
                Map.of(), Set.of(KEY), Set.of()).withPins(Map.of(KEY, List.of(revision))));
    }

    private RuntimeAgentConfigSnapshot config(String strategy, int threshold) throws Exception {
        toolbox.setPersonalClient(signed);
        var settings = Map.of("sourceVersion", 2, "ownerEnabled", false, "systems", List.of(mount(1, "ERP", ERP), mount(2, "WMS", WMS)),
                "strategy", strategy, "threshold", threshold, "interfaces", true);
        return RuntimeAgentConfigSnapshot.builder().agentId("bot").id(20L).status("ACTIVE")
                .toolCatalogMode("PROJECT_CAPABILITIES")
                .configJson(json.writeValueAsString(Map.of("businessDiscovery", settings))).build();
    }

    private SearchResult directory(String revision, String hash) {
        return new SearchResult(true, null, 1, List.of(Map.of("name", "lookup", "revision", revision, "version", hash,
                "riskLevel", "READ", "sourceKind", "CAPABILITY", "sourceRef", "query")));
    }

    private static String text(ToolResultBlock result) {
        return ((TextBlock) result.getOutput().get(0)).getText();
    }

    @Test void hostedAgentExposesOnlyApprovedSourcesAndCarriesTheSameGrantIntoWorkflowTools() throws Exception {
        var access = new com.enterprise.ai.common.agent.HostedAgentAccess("c".repeat(32), "embed-" + "d".repeat(32),
                java.time.Instant.now().plusSeconds(360).getEpochSecond(), List.of("WMS"));
        var hosted = WorkflowExecutionIdentity.hostedAgent("platform-user:7", "bot", 20L, access);
        assertEquals(access, hosted.forWorkflow("stock", 31L).hostAccess());
        var session = toolbox.open(config("SEARCH", 8), hosted, host);
        when(signed.search(any())).thenReturn(directory("12", WMS));
        var found = text(session.invoke(SEARCH_TOOL, Map.of("query", "库存")));
        assertFalse(found.contains("ERP") || found.contains("sys_1_lookup"));
        assertTrue(found.contains("sys_2_lookup"));
        verify(signed).search(argThat(s -> s.projectCode().equals("WMS") && access.equals(s.host())));
        session.invoke(CALL_TOOL, Map.of("name", "sys_1_lookup"));
        verify(signed, never()).call(any());
        when(signed.call(any())).thenReturn(new CallResult(true, false, Map.of("quantity", 3), null,
                null, "child", null, "READ", "CAPABILITY", "query", null, List.of()));
        session.invoke(CALL_TOOL, Map.of("name", "sys_2_lookup", "projectCode", "ERP"));
        verify(signed).call(argThat(c -> c.projectCode().equals("WMS") && access.equals(c.host())));
        verifyNoInteractions(ownerClient);
    }

    @Test void actualSupervisorSessionSeparatesSameNamesVerifiesEveryReadAndRefusesReplay() throws Exception {
        var session = toolbox.open(config("SEARCH", 8), employee, host);
        when(signed.search(any())).thenAnswer(inv -> inv.<SearchRequest>getArgument(0).projectId() == 1
                ? directory("11", ERP) : directory("12", WMS));
        when(signed.call(any())).thenAnswer(inv -> {
            var request = inv.<CallRequest>getArgument(0);
            return new CallResult(true, false, Map.of("quantity", request.projectId() == 1 ? 15 : 0), null,
                    null, "child", null, "READ", "CAPABILITY", "query", null, List.of());
        });
        var found = text(session.invoke(SEARCH_TOOL, Map.of("query", "库存")));
        assertTrue(found.contains("sys_1_lookup") && found.contains("sys_2_lookup"));
        assertTrue(found.contains("ERP") && found.contains("WMS"));
        session.invoke(CALL_TOOL, Map.of("name", "lookup"));
        session.pinnedRead("sys_2_lookup", "12", Map.of(), true);
        assertNull(session.resumableRevision("sys_2_lookup", "12"));
        verify(signed, never()).call(any());
        var erp = text(session.invoke(CALL_TOOL, Map.of("name", "sys_1_lookup", "projectCode", "WMS",
                "platformUserId", 88, "arguments", Map.of("sku", "42"))));
        var wms = text(session.invoke(CALL_TOOL, Map.of("name", "sys_2_lookup", "arguments", Map.of("sku", "42"))));
        assertEquals(15, json.readTree(erp).at("/output/quantity").intValue());
        assertEquals("ERP", json.readTree(erp).path("system").asText());
        assertEquals(0, json.readTree(wms).at("/output/quantity").intValue());
        assertEquals("WMS", json.readTree(wms).path("system").asText());
        doReturn(new CallResult(false, false, Map.of("secret", "forbidden"),
                "REVOKED", "refused", null, null,
                        "READ", "CAPABILITY", "query", null, List.of())).when(signed).call(any());
        var refused = text(session.invoke(CALL_TOOL, Map.of("name", "sys_2_lookup")));
        assertTrue(refused.contains("REVOKED") && !refused.contains("forbidden"));
        var calls = ArgumentCaptor.forClass(CallRequest.class);
        verify(signed, times(3)).call(calls.capture());
        var actual = calls.getAllValues();
        assertEquals(List.of("ERP", "WMS", "WMS"), actual.stream().map(CallRequest::projectCode).toList());
        assertEquals(List.of("11", "12", "12"), actual.stream().map(CallRequest::revision).toList());
        for (var req : actual) {
            assertEquals(7L, req.platformUserId());
            assertEquals("bot", req.id());
            assertEquals("AGENT", req.kind());
            assertEquals("20", req.version());
            assertEquals("lookup", req.toolName());
            assertEquals(Map.of(KEY, List.of(req.projectId() == 1 ? ERP : WMS)), req.scope().pins());
            assertTrue(req.scope().include().isEmpty());
        }
        verifyNoInteractions(ownerClient);
    }

    @Test void assignedSourceCanStillRunIfAnotherIsUnavailableOrChanged() throws Exception {
        when(signed.search(any())).thenAnswer(inv -> inv.<SearchRequest>getArgument(0).projectId() == 1
                ? directory("11", ERP) : new SearchResult(false, "private details", 0, List.of()));
        var session = toolbox.open(config("FULL", 8), employee, host);
        session.prepare(name -> true);
        assertFalse(session.full());
        String found = text(session.invoke(SEARCH_TOOL, Map.of("query", "库存")));
        assertTrue(found.contains("sys_1_lookup") && found.contains("WMS"));
        assertFalse(found.contains("private details"));
        assertNull(session.readRevision("sys_2_lookup"));
        doReturn(directory("12", ERP)).when(signed).search(any());
        session.invoke(SEARCH_TOOL, Map.of("query", "库存"));
        assertNull(session.readRevision("sys_2_lookup"));
        session.invoke(CALL_TOOL, Map.of("name", "sys_2_lookup"));
        verify(signed, never()).call(any());
        when(signed.call(any())).thenReturn(new CallResult(true, false, Map.of("answer", "ok"), null,
                null, null, null, "READ", "CAPABILITY", "query", null, List.of()));
        assertTrue(text(session.invoke(CALL_TOOL, Map.of("name", "sys_1_lookup"))).contains("ok"));
        verifyNoInteractions(ownerClient);
    }

    @Test void autoBudgetIsSharedAndCatalogDoesNotOpenForOtherChannels() throws Exception {
        when(signed.search(any())).thenAnswer(inv -> inv.<SearchRequest>getArgument(0).projectId() == 1
                ? directory("11", ERP) : directory("12", WMS));
        var config = config("AUTO", 1);
        var session = toolbox.open(config, employee, host);
        session.prepare(name -> true);
        assertFalse(session.full());
        assertEquals(0, session.loadedCount());
        var full = toolbox.open(config("FULL", 8), employee, host);
        full.prepare(name -> true);
        assertEquals(2, full.loadedCount());
        assertEquals("12", full.readRevision("sys_2_lookup"));
        assertNull(toolbox.open(config, WorkflowExecutionIdentity.fromAgent("default", null, null, employee.userId()), host));
        assertNull(toolbox.open(config, WorkflowExecutionIdentity.fromEmbedSession("default", 1L, "ERP", "7"), host));
        assertNull(toolbox.open(config, WorkflowExecutionIdentity.fromEmbedSession("default", 3L, "CRM", "7"), host));
        assertThrows(IllegalArgumentException.class,
                () -> toolbox.open(config, WorkflowExecutionIdentity.personalAgent(employee.userId(), "bot", 19L), host));
        verifyNoInteractions(ownerClient);
    }
}
