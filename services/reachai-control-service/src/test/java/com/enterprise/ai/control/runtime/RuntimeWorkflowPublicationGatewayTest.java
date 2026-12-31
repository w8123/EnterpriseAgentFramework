package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.internalauth.InternalServiceAuthRequestAttributes;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class RuntimeWorkflowPublicationGatewayTest {
    @Test void signsServerDerivedOwnerAndRequiresBothPermissionsInThatProject() throws Exception {
        var runtime = mock(RuntimeProxyClient.class);
        var projects = mock(CapabilityProjectOnboardingClient.class);
        MockHttpServletRequest httpRequest = new MockHttpServletRequest();
        AtomicReference<Object> seenActorAttr = new AtomicReference<>();
        when(projects.getProjectById(12L)).thenAnswer(inv -> {
            seenActorAttr.set(httpRequest.getAttribute(InternalServiceAuthRequestAttributes.PLATFORM_SESSION_ACTOR_ID));
            return Map.of("projectId", 12L, "projectCode", "orders");
        });
        when(runtime.getWorkflow("wf-1")).thenReturn(ResponseEntity.ok(Map.of("id", "wf-1", "projectId", 12, "projectCode", "orders")));
        var access = new RuntimeManagementAccess(new PlatformRequestAuthorization(new PlatformAuthorizationService(null, null, null, null)), projects);
        var json = new ObjectMapper();
        var gateway = new RuntimeWorkflowPublicationGateway(runtime, access, new InternalServiceAuthSigner("fixture-signing-key-at-least-32-bytes"), json);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(httpRequest));
        try {
            var split = actor("billing");
            assertEquals(403, assertThrows(ResponseStatusException.class,
                    () -> gateway.context(split, "wf-1", "revision", "v1", null)).getStatusCode().value());
            assertEquals("42", seenActorAttr.get(), "PLATFORM_SESSION_ACTOR_ID must be bound during Capability Feign call");
            assertNull(httpRequest.getAttribute(InternalServiceAuthRequestAttributes.PLATFORM_SESSION_ACTOR_ID),
                    "PLATFORM_SESSION_ACTOR_ID must be restored after gateway call");
            var owner = actor("orders");
            when(runtime.workflowPublicationContext(any(), any())).thenAnswer(call -> {
                Map<String, String> headers = call.getArgument(0);
                Map<?, ?> command = json.readValue((byte[]) call.getArgument(1), Map.class);
                assertEquals("42", headers.get(InternalServiceAuthHeaders.IDENTITY_USER_ID));
                assertEquals("orders", headers.get(InternalServiceAuthHeaders.IDENTITY_TENANT_ID));
                assertEquals(12, command.get("projectId"));
                assertEquals(1, command.get("contractVersion"));
                assertFalse(command.containsKey("publishedBy"));
                return ResponseEntity.ok(Map.of("publicationDigest", "a".repeat(64)));
            });
            assertEquals(200, gateway.context(owner, "wf-1", "revision", "v1", null).getStatusCode().value());
            assertEquals(409, assertThrows(ResponseStatusException.class,
                    () -> gateway.publish(owner, "wf-1", "revision", "v1", null, 13L, "billing", "a".repeat(64))).getStatusCode().value());
            when(runtime.publishApprovedWorkflow(any(), any())).thenReturn(ResponseEntity.ok(Map.of("workflowId", "wf-1")));
            assertEquals(200, gateway.publish(owner, "wf-1", "revision", "v1", null, 12L, "orders", "a".repeat(64)).getStatusCode().value());
            verify(runtime, times(1)).publishApprovedWorkflow(any(), any());
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    private static PlatformAuthenticatedSession actor(String readProject) {
        return new PlatformAuthenticatedSession(new PlatformPrincipal(42L, "operator", "操作员"), "session", null,
                List.of(), List.of("workflow:read", "workflow:publish"), List.of(
                new PlatformPermissionGrant("workflow:read", "PROJECT", readProject),
                new PlatformPermissionGrant("workflow:publish", "PROJECT", "orders")));
    }
}
