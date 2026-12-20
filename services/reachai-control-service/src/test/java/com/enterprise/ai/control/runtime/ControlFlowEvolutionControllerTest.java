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
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    private final ControlRuntimePublicController controller = new ControlRuntimePublicController(runtimeProxyClient);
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
    void overviewFiltersUnauthorizedProjectsAndRecountsHotspots() {
        PlatformAuthenticatedSession session = session("alice", List.of(
                new PlatformPermissionGrant(PlatformPermissions.AGENT_READ, "PROJECT", "erp")));
        when(requestAuthorization.requirePermission(any(), eq(PlatformPermissions.AGENT_READ)))
                .thenReturn(session);
        Map<String, Object> runtimeBody = new LinkedHashMap<>();
        runtimeBody.put("projects", List.of(
                Map.of("projectCode", "erp", "autoEnableReadonlyFlows", true),
                Map.of("projectCode", "hr", "autoEnableReadonlyFlows", false)));
        runtimeBody.put("hotspots", List.of(
                Map.of("id", "h1", "projectCode", "erp", "category", "REASONING_HOT"),
                Map.of("id", "h2", "projectCode", "erp", "category", "DIRECT_COOL"),
                Map.of("id", "h3", "projectCode", "hr", "category", "REASONING_HOT"),
                Map.of("id", "h4", "projectCode", "hr", "category", "ERROR_HOT")));
        runtimeBody.put("activeDirectFlowCount", 1);
        runtimeBody.put("pendingHotspotCount", 2);
        runtimeBody.put("errorHotspotCount", 1);
        when(runtimeProxyClient.flowEvolutionOverview(null, 30, true))
                .thenReturn(ResponseEntity.ok(runtimeBody));

        ResponseEntity<Object> response = controller.flowEvolutionOverview(null, 30, true);

        assertEquals(200, response.getStatusCode().value());
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) response.getBody();
        assertEquals(1, ((List<?>) body.get("projects")).size());
        assertEquals(2, ((List<?>) body.get("hotspots")).size());
        assertEquals(1, body.get("activeDirectFlowCount"));
        assertEquals(1, body.get("pendingHotspotCount"));
        assertEquals(0, body.get("errorHotspotCount"));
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

    @Test
    void crystallizeAutoEnableRequiresPublishPermissionsAndAttestsPublishedBy() {
        PlatformAuthenticatedSession session = session("ops-lead", List.of(
                new PlatformPermissionGrant(PlatformPermissions.AGENT_PUBLISH, "PROJECT", "erp"),
                new PlatformPermissionGrant(PlatformPermissions.WORKFLOW_PUBLISH, "PROJECT", "erp")));
        when(requestAuthorization.requirePermission(any(), eq(PlatformPermissions.AGENT_PUBLISH)))
                .thenReturn(session);
        when(runtimeProxyClient.getAgent("agent-erp"))
                .thenReturn(ResponseEntity.ok(Map.of("agentId", "agent-erp", "projectCode", "erp")));
        when(runtimeProxyClient.crystallizeFlowEvolution(any()))
                .thenReturn(ResponseEntity.ok(Map.of("status", "ENABLED", "workflowId", "wf-1")));

        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("agentId", "agent-erp");
        requestBody.put("sourceRefs", List.of("bm:101", "bm:102"));
        requestBody.put("autoEnable", true);
        requestBody.put("publishedBy", "forged-attacker");

        ResponseEntity<Object> response = controller.crystallizeFlowEvolution(requestBody);

        assertEquals(200, response.getStatusCode().value());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(runtimeProxyClient).crystallizeFlowEvolution(captor.capture());
        assertEquals("ops-lead", captor.getValue().get("publishedBy"));
        assertEquals(Boolean.TRUE, captor.getValue().get("autoEnable"));
        assertEquals(List.of("bm:101", "bm:102"), captor.getValue().get("sourceRefs"));
    }

    @Test
    void crystallizeDraftOnlyRequiresWritePermissionsAndOmitsPublishedBy() {
        PlatformAuthenticatedSession session = session("dev-user", List.of(
                new PlatformPermissionGrant(PlatformPermissions.AGENT_WRITE, "PROJECT", "erp"),
                new PlatformPermissionGrant(PlatformPermissions.WORKFLOW_WRITE, "PROJECT", "erp")));
        when(requestAuthorization.requirePermission(any(), eq(PlatformPermissions.AGENT_WRITE)))
                .thenReturn(session);
        when(runtimeProxyClient.getAgent("agent-erp"))
                .thenReturn(ResponseEntity.ok(Map.of("agentId", "agent-erp", "projectCode", "erp")));
        when(runtimeProxyClient.crystallizeFlowEvolution(any()))
                .thenReturn(ResponseEntity.ok(Map.of("status", "DRAFT", "workflowId", "wf-2")));

        controller.crystallizeFlowEvolution(Map.of(
                "agentId", "agent-erp",
                "sourceRefs", List.of("bm:201"),
                "autoEnable", false,
                "publishedBy", "forged"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(runtimeProxyClient).crystallizeFlowEvolution(captor.capture());
        assertFalse(captor.getValue().containsKey("publishedBy"));
        assertEquals(Boolean.FALSE, captor.getValue().get("autoEnable"));
    }

    @Test
    void updateAutoEnableEnforcesEvaluatePermissionAndServerActor() {
        PlatformAuthenticatedSession session = session("manager-1", List.of(
                new PlatformPermissionGrant(PlatformPermissions.AGENT_EVALUATE, "PROJECT", "erp")));
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session);
        when(requestAuthorization.requirePermission(any(), eq(PlatformPermissions.AGENT_EVALUATE)))
                .thenReturn(session);
        when(runtimeProxyClient.updateFlowEvolutionAutoEnable(eq("erp"), any()))
                .thenReturn(ResponseEntity.ok(Map.of("projectCode", "erp", "autoEnableReadonlyFlows", true)));

        ResponseEntity<Object> response = controller.updateFlowEvolutionAutoEnable(
                request, "erp", Map.of("autoEnableReadonlyFlows", true, "updatedBy", "forged"));

        assertEquals(200, response.getStatusCode().value());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(runtimeProxyClient).updateFlowEvolutionAutoEnable(eq("erp"), captor.capture());
        assertEquals(Boolean.TRUE, captor.getValue().get("autoEnableReadonlyFlows"));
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
