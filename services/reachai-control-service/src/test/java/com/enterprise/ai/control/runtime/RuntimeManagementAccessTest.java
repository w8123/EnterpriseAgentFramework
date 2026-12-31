package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformPrincipal;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.identity.PlatformUserEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeManagementAccessTest {

    private final PlatformRequestAuthorization requestAuthorization =
            mock(PlatformRequestAuthorization.class);
    private final CapabilityProjectOnboardingClient projectClient =
            mock(CapabilityProjectOnboardingClient.class);
    private final RuntimeManagementAccess access =
            new RuntimeManagementAccess(requestAuthorization, projectClient);

    @BeforeEach
    void bindRequest() {
        RequestContextHolder.setRequestAttributes(
                new ServletRequestAttributes(new MockHttpServletRequest()));
    }

    @AfterEach
    void clearRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void projectGrantCannotCrossAgentProjects() {
        PlatformAuthenticatedSession session = session(new PlatformPermissionGrant(
                PlatformPermissions.AGENT_READ, "PROJECT", "sales"));
        when(requestAuthorization.requirePermission(any(), any())).thenReturn(session);

        assertDoesNotThrow(() -> access.requireProject(
                PlatformPermissions.AGENT_READ, null, "sales"));
        assertThrows(ResponseStatusException.class, () -> access.requireProject(
                PlatformPermissions.AGENT_READ, null, "finance"));
    }

    @Test
    void projectIdIsResolvedAndMustMatchTheSuppliedCode() {
        PlatformAuthenticatedSession session = session(new PlatformPermissionGrant(
                PlatformPermissions.WORKFLOW_WRITE, "PROJECT", "orders"));
        when(requestAuthorization.requirePermission(any(), any())).thenReturn(session);
        when(projectClient.getProjectById(9L)).thenReturn(Map.of(
                "projectId", 9L,
                "projectCode", "orders"));

        assertDoesNotThrow(() -> access.requireProject(
                PlatformPermissions.WORKFLOW_WRITE, 9L, "orders"));
        assertThrows(IllegalArgumentException.class, () -> access.requireProject(
                PlatformPermissions.WORKFLOW_WRITE, 9L, "another-project"));
        for (var malformed : java.util.List.of(Map.<String, Object>of("id", 9L, "projectCode", "orders"),
                Map.<String, Object>of("projectCode", "orders"),
                Map.<String, Object>of("id", 8L, "projectId", 9L, "projectCode", "orders"),
                Map.<String, Object>of("projectId", 8L, "projectCode", "orders"))) {
            when(projectClient.getProjectById(9L)).thenReturn(malformed);
            assertThrows(IllegalArgumentException.class, () -> access.requireProject(
                    PlatformPermissions.WORKFLOW_WRITE, 9L, "orders"));
        }
    }

    @Test
    void runOpsDetailUsesItsSummaryProjectScope() {
        PlatformAuthenticatedSession session = session(new PlatformPermissionGrant(
                PlatformPermissions.RUNOPS_READ, "PROJECT", "sales"));

        assertDoesNotThrow(() -> access.requireResponseProject(
                session,
                PlatformPermissions.RUNOPS_READ,
                ResponseEntity.ok(Map.of("summary", Map.of("projectCode", "sales")))));
        assertThrows(ResponseStatusException.class, () -> access.requireResponseProject(
                session,
                PlatformPermissions.RUNOPS_READ,
                ResponseEntity.ok(Map.of("summary", Map.of("projectCode", "finance")))));
    }

    @Test
    void resourceAccessIsAppliedBeforePaginationAndRecheckedForDetailAndActions() {
        var session = session(new PlatformPermissionGrant(PlatformPermissions.WORKFLOW_READ, "PROJECT", "sales"));
        var acl = mock(com.enterprise.ai.control.identity.ResourceAccessService.class);
        access.resourceAccess(acl);
        when(requestAuthorization.requirePermission(any(), any())).thenReturn(session);
        when(acl.actionsById(session, "WORKFLOW")).thenReturn(Map.of("allowed", java.util.Set.of("READ")));
        var allowed = Map.of("id","allowed","keySlug","allowed","name","制度问答");
        var denied = Map.of("id","denied","keySlug","denied","name","制度问答");
        var visible = access.visible(PlatformPermissions.WORKFLOW_READ, ResponseEntity.ok(List.of(
                denied, allowed, Map.of("id","private","projectCode","finance"), Map.of("id","scoped","projectCode","sales"))));
        var result = (Map<?,?>) access.page(visible, "制度", 1, 1).getBody();
        org.junit.jupiter.api.Assertions.assertEquals(1, result.get("total"));
        var row = (Map<?,?>) ((List<?>) result.get("records")).get(0);
        org.junit.jupiter.api.Assertions.assertEquals("allowed", row.get("id"));
        org.junit.jupiter.api.Assertions.assertEquals(List.of("READ"), row.get("resourceActions"));
        when(acl.allows(session, "WORKFLOW", "allowed", "READ")).thenReturn(true, false);
        access.requireResponseProject(session, PlatformPermissions.WORKFLOW_READ, ResponseEntity.ok(allowed));
        assertThrows(ResponseStatusException.class, () -> access.requireResponseProject(
                session, PlatformPermissions.WORKFLOW_READ, ResponseEntity.ok(allowed)));
        assertThrows(ResponseStatusException.class, () -> access.requireResponseProject(
                session, PlatformPermissions.WORKFLOW_PUBLISH, ResponseEntity.ok(allowed)));
        assertThrows(ResponseStatusException.class, () -> access.checkAssignment(
                session, PlatformPermissions.WORKFLOW_WRITE, allowed, Map.of("projectCode","sales")));
    }

    @Test
    void referencesUseTheReferencedResourceAndNeverInferReadFromAnEmptyProject() {
        var session = session(new PlatformPermissionGrant(PlatformPermissions.AGENT_READ, "GLOBAL", "*"));
        var acl = mock(com.enterprise.ai.control.identity.ResourceAccessService.class);
        access.resourceAccess(acl);
        when(acl.allows(session, "AGENT", "mine", "READ")).thenReturn(true);
        org.junit.jupiter.api.Assertions.assertTrue(access.allowsReference(session, PlatformPermissions.AGENT_READ,
                Map.of("agentId", "mine"), "agentId"));
        org.junit.jupiter.api.Assertions.assertFalse(access.allowsReference(session, PlatformPermissions.AGENT_READ,
                Map.of("agentId", "private"), "agentId"));
    }

    @Test
    void independentCreationRegistersOnlyReturnedIdentityAndNeverAcceptsClientId() {
        var actor = session(new PlatformPermissionGrant(PlatformPermissions.AGENT_WRITE, "INDEPENDENT", "*"));
        var acl = mock(com.enterprise.ai.control.identity.ResourceAccessService.class);
        access.resourceAccess(acl);
        when(acl.canCreate(actor,"AGENT")).thenReturn(true);
        access.requireCreate(actor, PlatformPermissions.AGENT_WRITE, Map.of("keySlug","policy"));
        assertThrows(ResponseStatusException.class, () -> access.requireCreate(actor, PlatformPermissions.AGENT_WRITE, Map.of("id","reused")));
        access.decorate(actor, "AGENT", ResponseEntity.ok(Map.of("id","fresh","keySlug","policy")), true);
        org.mockito.Mockito.verify(acl).register(actor, "AGENT", "fresh");
    }

    private PlatformAuthenticatedSession session(PlatformPermissionGrant grant) {
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(7L);
        return new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user),
                "session",
                LocalDateTime.now().plusHours(1),
                List.of("PROJECT_OWNER"),
                List.of(grant.permissionCode()),
                List.of(grant));
    }
}
