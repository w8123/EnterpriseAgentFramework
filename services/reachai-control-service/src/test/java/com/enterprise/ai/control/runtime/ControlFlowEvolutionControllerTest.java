package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.identity.PlatformUserEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ControlFlowEvolutionControllerTest {

    private final RuntimeProxyClient runtimeProxyClient = mock(RuntimeProxyClient.class);
    private final PlatformRequestAuthorization requestAuthorization = mock(PlatformRequestAuthorization.class);
    private final CapabilityProjectOnboardingClient projectClient = mock(CapabilityProjectOnboardingClient.class);
    private final ControlRuntimePublicController controller = new RuntimeControllerFixture(runtimeProxyClient).build();
    private MockHttpServletRequest request;

    @BeforeEach
    void setUp() {
        request = new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        controller.setRuntimeManagementAccess(
                new RuntimeManagementAccess(requestAuthorization, projectClient));
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void overviewAggregatesAuthorizedProjectsBeforeRankingAndPreservesTelemetry() {
        var session = session("alice", List.of(
                new PlatformPermissionGrant(PlatformPermissions.AGENT_READ, "PROJECT", "erp"),
                new PlatformPermissionGrant(PlatformPermissions.AGENT_READ, "PROJECT", "crm"),
                new PlatformPermissionGrant(PlatformPermissions.RUNOPS_READ, "PROJECT", "hr")));
        when(requestAuthorization.requirePermission(any(), eq(PlatformPermissions.AGENT_READ))).thenReturn(session);
        var body = Map.<String, Object>of(
                "projects", List.of(Map.of("projectCode", "erp"), Map.of("projectCode", "crm")),
                "hotspots", List.of(Map.of("projectCode", "erp", "category", "DIRECT_COOL", "runCount", 3)),
                "sopSuggestions", List.of(), "totalConversations", 135, "directRuns", 21, "estimatedSavedTokens", 791,
                "dailyTrend", List.of(Map.of("date", "2026-05-05", "totalRuns", 135)));
        when(runtimeProxyClient.flowEvolutionOverview(List.of("erp", "crm"), 30, true))
                .thenReturn(ResponseEntity.ok(body));

        assertEquals(body, controller.flowEvolutionOverview(null, 30, true).getBody());
    }

    @Test
    void overviewRejectsMixedScopeResultsInsteadOfReconstructingTotalsFromHotspots() {
        var session = session("alice", List.of(
                new PlatformPermissionGrant(PlatformPermissions.AGENT_READ, "PROJECT", "erp")));
        when(requestAuthorization.requirePermission(any(), eq(PlatformPermissions.AGENT_READ))).thenReturn(session);
        when(runtimeProxyClient.flowEvolutionOverview(List.of("erp"), 30, false))
                .thenReturn(ResponseEntity.ok(Map.of("projects", List.of(Map.of("projectCode", "erp")),
                        "hotspots", List.of(Map.of("projectCode", "hr")), "sopSuggestions", List.of(), "totalConversations", 135)));
        var error = assertThrows(ResponseStatusException.class, () -> controller.flowEvolutionOverview(null, 30, false));
        assertEquals(502, error.getStatusCode().value());
    }

    @Test
    void overviewRejectsUnauthorizedExplicitProjectBeforeCallingRuntime() {
        PlatformAuthenticatedSession session = session("alice", List.of(
                new PlatformPermissionGrant(PlatformPermissions.AGENT_READ, "PROJECT", "erp")));
        when(requestAuthorization.requirePermission(any(), eq(PlatformPermissions.AGENT_READ)))
                .thenReturn(session);

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> controller.flowEvolutionOverview("hr", 30, false));

        assertEquals(403, error.getStatusCode().value());
        verify(runtimeProxyClient, never()).flowEvolutionOverview(any(), any(), any());
    }

    private static Map<String, Object> draft() {
        return Map.of("agentId", "agent-erp", "projectCode", "erp", "days", 30,
                "sourceRefs", List.of("bm:201"), "evidenceId", "f".repeat(64));
    }

    @Test
    void crystallizeRejectsIncompleteOrExtraFieldsBeforeReadingTheAgent() {
        var extra = new LinkedHashMap<>(draft());
        extra.put("publishedBy", "injected");
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> controller.crystallizeFlowEvolution(extra)).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> controller.crystallizeFlowEvolution(
                Map.of("agentId", "agent-erp", "sourceRefs", List.of("bm:201")))).getStatusCode().value());
        verify(runtimeProxyClient, never()).getAgent(any());
        verify(runtimeProxyClient, never()).crystallizeFlowEvolution(any());
    }

    @Test
    void crystallizeUsesOnlyTheReviewedEvidenceAndRejectsAnAgentMovedAcrossProjects() {
        PlatformAuthenticatedSession session = session("dev-user", List.of(
                new PlatformPermissionGrant(PlatformPermissions.AGENT_READ, "PROJECT", "erp"),
                new PlatformPermissionGrant(PlatformPermissions.AGENT_WRITE, "PROJECT", "erp"),
                new PlatformPermissionGrant(PlatformPermissions.WORKFLOW_WRITE, "PROJECT", "erp")));
        when(requestAuthorization.requirePermission(any(), any())).thenReturn(session);
        when(runtimeProxyClient.getAgent("agent-erp"))
                .thenReturn(ResponseEntity.ok(Map.of("id", "agent-erp", "projectCode", "hr")))
                .thenReturn(ResponseEntity.ok(Map.of("id", "agent-erp", "projectCode", "erp", "name", "ERP 助手")));
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> controller.crystallizeFlowEvolution(draft())).getStatusCode().value());
        verify(runtimeProxyClient, never()).crystallizeFlowEvolution(any());
        when(runtimeProxyClient.crystallizeFlowEvolution(draft()))
                .thenReturn(ResponseEntity.ok(Map.of("workflowStatus", "DRAFT", "workflowId", "wf-2")));
        assertEquals(200, controller.crystallizeFlowEvolution(draft()).getStatusCode().value());
        verify(runtimeProxyClient).crystallizeFlowEvolution(draft());
    }

    @Test
    void crystallizeRequiresWorkflowWriteInTheAgentProject() {
        when(requestAuthorization.requirePermission(any(), any())).thenReturn(session("dev-user", List.of(
                new PlatformPermissionGrant(PlatformPermissions.AGENT_READ, "PROJECT", "erp"),
                new PlatformPermissionGrant(PlatformPermissions.AGENT_WRITE, "PROJECT", "erp"),
                new PlatformPermissionGrant(PlatformPermissions.WORKFLOW_WRITE, "PROJECT", "hr"))));
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> controller.crystallizeFlowEvolution(draft())).getStatusCode().value());
        verify(runtimeProxyClient, never()).crystallizeFlowEvolution(any());
    }

    @Test
    void updateAutoDraftRejectsPublishingInADifferentProject() {
        var session = session("manager-1", List.of(
                new PlatformPermissionGrant(PlatformPermissions.AGENT_PUBLISH, "PROJECT", "erp"),
                new PlatformPermissionGrant(PlatformPermissions.WORKFLOW_PUBLISH, "PROJECT", "hr"),
                new PlatformPermissionGrant(PlatformPermissions.AGENT_EVALUATE, "PROJECT", "erp")));
        when(requestAuthorization.requirePermission(any(), any())).thenReturn(session);
        var error = assertThrows(ResponseStatusException.class, () ->
                controller.updateFlowEvolutionAutoDraft(request, "erp", Map.of("autoDraftReadonlyFlows", true)));
        assertEquals(403, error.getStatusCode().value());
        verify(runtimeProxyClient, never()).updateFlowEvolutionAutoDraft(any(), any());
    }

    @Test
    void updateAutoDraftEnforcesBothPublishPermissionsAndServerActor() {
        PlatformAuthenticatedSession session = session("manager-1", List.of(
                new PlatformPermissionGrant(PlatformPermissions.AGENT_PUBLISH, "PROJECT", "erp"),
                new PlatformPermissionGrant(PlatformPermissions.WORKFLOW_PUBLISH, "PROJECT", "erp")));
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session);
        when(requestAuthorization.requirePermission(any(), any()))
                .thenReturn(session);
        when(runtimeProxyClient.updateFlowEvolutionAutoDraft(eq("erp"), any()))
                .thenReturn(ResponseEntity.ok(Map.of("projectCode", "erp", "autoDraftReadonlyFlows", true)));

        assertEquals(400, assertThrows(ResponseStatusException.class, () -> controller.updateFlowEvolutionAutoDraft(
                request, "erp", Map.of("autoDraftReadonlyFlows", true, "updatedBy", "forged"))).getStatusCode().value());
        ResponseEntity<Object> response = controller.updateFlowEvolutionAutoDraft(
                request, "erp", Map.of("autoDraftReadonlyFlows", true));

        assertEquals(200, response.getStatusCode().value());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(runtimeProxyClient).updateFlowEvolutionAutoDraft(eq("erp"), captor.capture());
        assertEquals(Boolean.TRUE, captor.getValue().get("autoDraftReadonlyFlows"));
        assertEquals("platform:7:manager-1", captor.getValue().get("updatedBy"));
    }

    private PlatformAuthenticatedSession session(String username, List<PlatformPermissionGrant> grants) {
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(7L);
        user.setUsername(username);
        return new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user),
                "session-7",
                LocalDateTime.now().plusHours(1),
                List.of("MANAGER"),
                grants.stream().map(PlatformPermissionGrant::permissionCode).toList(),
                grants);
    }
}
