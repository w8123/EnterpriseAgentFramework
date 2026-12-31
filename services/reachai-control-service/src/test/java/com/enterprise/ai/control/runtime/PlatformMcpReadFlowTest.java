package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAiConnectionService;
import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformAuthorizationService;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.identity.PlatformUserEntity;
import com.enterprise.ai.control.mcp.api.protocol.McpAuditPayloadSanitizer;
import com.enterprise.ai.control.mcp.api.protocol.McpEndpointController;
import com.enterprise.ai.control.mcp.api.protocol.McpProtocolRequestGuard;
import com.enterprise.ai.control.mcp.api.protocol.McpRequestBodyLimitFilter;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeProtocolService;
import com.enterprise.ai.control.mcp.application.platform.McpPlatformProtocolFixture;
import com.enterprise.ai.control.mcp.application.protocol.McpProtocolApplicationService;
import com.enterprise.ai.control.mcp.infrastructure.McpHubProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** JSON-RPC -> delegated identity -> actual console authorization -> Runtime client. */
class PlatformMcpReadFlowTest {
    @Test
    void workflowTrialErrorsExposeOnlyTheVettedNodeDiagnostics() throws Exception {
        var connections = mock(PlatformAiConnectionService.class);
        var trials = mock(com.enterprise.ai.control.mcp.application.port.McpPlatformWorkflowTrialPort.class);
        var json = new ObjectMapper();
        var audit = mock(PlatformAuthAuditService.class);
        var platform = new McpPlatformProtocolFixture()
                .connections(connections)
                .workflowTrials(trials)
                .objectMapper(json)
                .audit(audit)
                .build();
        var business = mock(McpProtocolApplicationService.class);
        var properties = new McpHubProperties(); properties.setEnabled(true);
        var guard = new McpProtocolRequestGuard(properties);
        var endpoint = new McpEndpointController(guard, business, properties, json,
                new McpAuditPayloadSanitizer(json, properties), mock(McpEmployeeProtocolService.class), platform,
                new com.enterprise.ai.control.mcp.api.protocol.McpApprovalApp("", ""),
                mock(com.enterprise.ai.control.identity.PlatformAiManagedCardService.class));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(endpoint)
                .addFilters(new McpRequestBodyLimitFilter(properties, guard, business)).build();
        var user = new PlatformUserEntity(); user.setId(7L);
        var session = new PlatformAuthenticatedSession(PlatformPrincipal.fromUser(user), "pai_19", null,
                List.of("OPERATOR"), List.of("workflow:debug", "capability:invoke"), List.of());
        var actor = new ConnectionIdentity(19L, "CODEX", session);
        String token = "rpi_" + "a".repeat(64);
        when(connections.authenticate(token)).thenReturn(Optional.of(actor));
        org.mockito.Mockito.doReturn(ResponseEntity.status(409).body(Map.of("errorCode", "WORKFLOW_TRIAL_GRAPH_UNSUPPORTED",
                "errorMessage", "草稿包含页面动作", "blockedNodes", List.of(Map.of("nodeId", "page", "nodeName", "打开单据",
                        "nodeType", "PAGE_ACTION", "reason", "可能操作页面", "credential", "private-secret")), "secret", "private-secret")))
                .when(trials).run(any(), any(), any());
        mvc.perform(request(token, """
                {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"reachai_trial",
                "arguments":{"tool":"reachai_workflow_trial_read_only","arguments":{"workflowId":"wf-orders","trialId":"00000000-0000-0000-0000-000000000007",
                "expectedRevision":"saved-r1","inputParams":{}}}}}
                """, true)).andExpect(status().isOk()).andExpect(jsonPath("$.result.isError").value(true))
                .andExpect(jsonPath("$.result.structuredContent.errorCode").value("WORKFLOW_TRIAL_GRAPH_UNSUPPORTED"))
                .andExpect(jsonPath("$.result.structuredContent.details.blockedNodes[0].nodeName").value("打开单据"))
                .andExpect(jsonPath("$.result.structuredContent.details.secret").doesNotExist())
                .andExpect(jsonPath("$.result.structuredContent.details.blockedNodes[0].credential").doesNotExist());
        verify(audit).record(eq(session), eq("PLATFORM_AI_TOOL_STARTED"), eq("PLATFORM_AI_CONNECTION"), eq("19"),
                org.mockito.ArgumentMatchers.argThat(details -> "reachai_workflow_trial_read_only".equals(((Map<?, ?>) details).get("toolName"))));
    }

    @Test
    void workflowReadUsesTheSameProjectAuthorizationAsTheConsole() throws Exception {
        RuntimeProxyClient runtimeClient = mock(RuntimeProxyClient.class);
        var controller = new RuntimeControllerFixture(runtimeClient).build();
        var auth = new PlatformAuthorizationService(null, null, null, null);
        controller.setRuntimeManagementAccess(new RuntimeManagementAccess(new PlatformRequestAuthorization(auth),
                mock(CapabilityProjectOnboardingClient.class)));
        var adapter = new RuntimeMcpPlatformReadAdapter(controller, new RuntimeMcpActorScope(new com.enterprise.ai.control.identity.PlatformDelegatedRequestScope()));
        var connections = mock(PlatformAiConnectionService.class);
        var audit = mock(PlatformAuthAuditService.class);
        var protocol = new McpPlatformProtocolFixture()
                .connections(connections)
                .reads(adapter)
                .objectMapper(new ObjectMapper())
                .audit(audit)
                .build();
        var businessProtocol = mock(McpProtocolApplicationService.class);
        var properties = new McpHubProperties();
        properties.setEnabled(true);
        var guard = new McpProtocolRequestGuard(properties);
        var json = new ObjectMapper();
        var endpoint = new McpEndpointController(guard, businessProtocol, properties, json,
                new McpAuditPayloadSanitizer(json, properties), mock(McpEmployeeProtocolService.class), protocol,
                new com.enterprise.ai.control.mcp.api.protocol.McpApprovalApp("", ""),
                mock(com.enterprise.ai.control.identity.PlatformAiManagedCardService.class));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(endpoint)
                .addFilters(new McpRequestBodyLimitFilter(properties, guard, businessProtocol)).build();
        String token = "rpi_" + "a".repeat(64);
        ConnectionIdentity identity = identity();
        when(connections.authenticate(token)).thenReturn(Optional.of(identity));
        when(runtimeClient.getWorkflow("wf-orders"))
                .thenReturn(ResponseEntity.ok(Map.of("id", "wf-orders", "projectCode", "orders")));
        when(runtimeClient.getWorkflow("wf-billing"))
                .thenReturn(ResponseEntity.ok(Map.of("id", "wf-billing", "projectCode", "billing")));

        mvc.perform(request(token, """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25"}}
                """, false)).andExpect(status().isOk()).andExpect(jsonPath("$.result.protocolVersion").value("2025-11-25"));
        mvc.perform(request(token, """
                {"jsonrpc":"2.0","id":2,"method":"tools/list"}
                """, true)).andExpect(status().isOk())
                .andExpect(jsonPath("$.result.tools.length()").value(8))
                .andExpect(jsonPath("$.result.tools[0].name").value("reachai_context"))
                .andExpect(jsonPath("$.result.tools[4].name").value("reachai_read"));
        mvc.perform(request(token, """
                {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"reachai_read","arguments":{"tool":"reachai_workflow_get","arguments":{"workflowId":"wf-orders"}}}}
                """, true)).andExpect(status().isOk()).andExpect(jsonPath("$.result.isError").value(false))
                .andExpect(jsonPath("$.result.structuredContent.data.id").value("wf-orders"));
        // Even a known operation with a valid target is rejected as a top-level tool.
        mvc.perform(request(token, """
                {"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"reachai_workflow_get","arguments":{"workflowId":"wf-orders"}}}
                """, true)).andExpect(status().isOk()).andExpect(jsonPath("$.error.code").value(-32002))
                .andExpect(jsonPath("$.result").doesNotExist());
        mvc.perform(request(token, """
                {"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"reachai_read","arguments":{"tool":"reachai_workflow_get","arguments":{"workflowId":"wf-billing"}}}}
                """, true)).andExpect(status().isOk()).andExpect(jsonPath("$.error.code").value(-32002));
        verify(audit, times(3)).record(eq(identity.session()), eq("PLATFORM_AI_TOOL_CALLED"),
                eq("PLATFORM_AI_CONNECTION"), eq("19"),
                org.mockito.ArgumentMatchers.argThat(details -> "reachai_workflow_get".equals(((Map<?, ?>) details).get("toolName"))));
    }

    @Test
    void agentCreationUsesRealConsoleProjectAuthorizationAndAuditsBeforeDispatch() throws Exception {
        var runtimeClient = mock(RuntimeProxyClient.class);
        var projects = mock(CapabilityProjectOnboardingClient.class);
        var controller = new RuntimeControllerFixture(runtimeClient).build();
        controller.setRuntimeManagementAccess(new RuntimeManagementAccess(
                new PlatformRequestAuthorization(new PlatformAuthorizationService(null, null, null, null)), projects));
        var actorScope = new RuntimeMcpActorScope(new com.enterprise.ai.control.identity.PlatformDelegatedRequestScope());
        var connections = mock(PlatformAiConnectionService.class);
        var audit = mock(PlatformAuthAuditService.class);
        var platform = new McpPlatformProtocolFixture()
                .connections(connections)
                .reads(new RuntimeMcpPlatformReadAdapter(controller, actorScope))
                .agentAuthoring(new RuntimeMcpPlatformAgentAuthoringAdapter(controller.authoring(), actorScope))
                .objectMapper(new ObjectMapper())
                .audit(audit)
                .build();
        var business = mock(McpProtocolApplicationService.class);
        var properties = new McpHubProperties(); properties.setEnabled(true);
        var guard = new McpProtocolRequestGuard(properties); var json = new ObjectMapper();
        var endpoint = new McpEndpointController(guard, business, properties, json,
                new McpAuditPayloadSanitizer(json, properties), mock(McpEmployeeProtocolService.class), platform,
                new com.enterprise.ai.control.mcp.api.protocol.McpApprovalApp("", ""),
                mock(com.enterprise.ai.control.identity.PlatformAiManagedCardService.class));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(endpoint)
                .addFilters(new McpRequestBodyLimitFilter(properties, guard, business)).build();
        String token = "rpi_" + "a".repeat(64);
        PlatformUserEntity user = new PlatformUserEntity(); user.setId(7L); user.setUsername("operator");
        var session = new PlatformAuthenticatedSession(PlatformPrincipal.fromUser(user), "pai_19", LocalDateTime.now().plusDays(1),
                List.of("OPERATOR"), List.of("agent:write"), List.of(new PlatformPermissionGrant("agent:write", "PROJECT", "orders")));
        when(connections.authenticate(token)).thenReturn(Optional.of(new ConnectionIdentity(19L, "CODEX", session)));
        when(projects.getProjectById(12L)).thenReturn(Map.of("projectId", 12L, "projectCode", "orders"));
        when(projects.getProjectById(13L)).thenReturn(Map.of("projectId", 13L, "projectCode", "billing"));
        when(runtimeClient.createAgent(any())).thenAnswer(invocation -> ResponseEntity.ok(invocation.getArgument(0)));
        mvc.perform(request(token, """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25"}}
                """, false)).andExpect(status().isOk());
        mvc.perform(request(token, """
                {"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"reachai_write_draft","arguments":{"tool":"reachai_agent_create","arguments":{
                "agentId":"1234567890abcdef1234567890abcdef","name":"订单助手","keySlug":"orders-assistant","projectId":12,"projectCode":"orders"}}}}
                """, true)).andExpect(status().isOk()).andExpect(jsonPath("$.result.isError").value(false))
                .andExpect(jsonPath("$.result.structuredContent.data.name").value("订单助手"));
        mvc.perform(request(token, """
                {"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"reachai_write_draft","arguments":{"tool":"reachai_agent_create","arguments":{
                "agentId":"1234567890abcdef1234567890abcde0","name":"other","keySlug":"other-agent","projectId":13,"projectCode":"billing"}}}}
                """, true)).andExpect(status().isOk()).andExpect(jsonPath("$.error.code").value(-32002));
        mvc.perform(request(token, """
                {"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"reachai_agent_create","arguments":{
                "agentId":"1234567890abcdef1234567890abcded","name":"direct","keySlug":"direct","projectId":12,"projectCode":"orders"}}}
                """, true)).andExpect(status().isOk()).andExpect(jsonPath("$.error.code").value(-32002));
        verify(runtimeClient, times(1)).createAgent(any());
        verify(audit, times(2)).record(eq(session), eq("PLATFORM_AI_TOOL_STARTED"),
                eq("PLATFORM_AI_CONNECTION"), eq("19"), any());
    }

    private static MockHttpServletRequestBuilder request(String token, String body, boolean version) {
        var request = post("/mcp/platform").contentType(MediaType.APPLICATION_JSON)
                .header("Accept", "application/json, text/event-stream")
                .header("Authorization", "Bearer " + token).content(body);
        if (version) request.header("MCP-Protocol-Version", "2025-11-25");
        return request;
    }

    private static ConnectionIdentity identity() {
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(7L);
        user.setUsername("operator");
        var grant = new PlatformPermissionGrant("workflow:read", "PROJECT", "orders");
        var session = new PlatformAuthenticatedSession(PlatformPrincipal.fromUser(user), "pai_19",
                LocalDateTime.now().plusDays(1), List.of("OPERATOR"), List.of("workflow:read"), List.of(grant));
        return new ConnectionIdentity(19L, "CODEX", session);
    }
}
