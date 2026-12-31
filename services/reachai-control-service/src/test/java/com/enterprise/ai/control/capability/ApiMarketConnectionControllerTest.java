package com.enterprise.ai.control.capability;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformProjectDirectory;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ApiMarketConnectionControllerTest {
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final PlatformRequestAuthorization auth = mock(PlatformRequestAuthorization.class);
    private final ResourceAccessService access = mock(ResourceAccessService.class);
    private final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    private final PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
    private final ObjectMapper json = new ObjectMapper();
    private final ApiMarketConnectionController controller = new ApiMarketConnectionController(
            auth, access, runtime, new InternalServiceAuthSigner("market-controller-unit-test-only"), audit, json);
    private final PlatformAuthenticatedSession actor = session("pls_local");
    private final Map<String,Object> app = Map.of("appKind","AGENT","appId","a1");
    private final Map<String,Object> command = Map.of("operationId",7,"enabled",true,"grants",List.of(app));

    private static PlatformAuthenticatedSession session(String id) {
        return new PlatformAuthenticatedSession(new PlatformPrincipal(7L,"builder","test"), id, null,
                List.of(), List.of(), List.of());
    }

    @Test
    void optionsRequirePermissionOnThisExactIndependentApp() {
        when(auth.requireAuthenticated(request)).thenReturn(actor);
        when(access.isRegistered("AGENT", "a1")).thenReturn(true);
        assertEquals(403, assertThrows(ResponseStatusException.class, () -> controller.options(request, app)).getStatusCode().value());
        verifyNoInteractions(runtime);
        when(access.allows(actor,"AGENT","a1","WRITE")).thenReturn(true);
        when(runtime.getAgent("a1")).thenReturn(ResponseEntity.ok(Map.of("id","a2")));
        assertThrows(ResponseStatusException.class, () -> controller.options(request, app));
        when(runtime.getAgent("a1")).thenReturn(ResponseEntity.ok(Map.of("id","a1","projectId",5)));
        assertThrows(ResponseStatusException.class, () -> controller.options(request, app));
        verify(runtime,never()).marketConnectionsOptions(anyMap(),any());
    }

    @Test
    void projectAndSdkAgentsUseVerifiedOwnershipAndCannotSelectAnotherProjectsScope() {
        var editor = new PlatformAuthenticatedSession(actor.user(), "pls_user", null, List.of(), List.of(),
                List.of(new PlatformPermissionGrant("agent:write", "PROJECT", "erp")));
        var sdk = Map.of("id","a1","projectId",9,"projectCode","erp","definitionAuthority","SDK");
        when(auth.requireAuthenticated(request)).thenReturn(editor);
        when(runtime.getAgent("a1")).thenReturn(ResponseEntity.ok(sdk));
        when(runtime.marketConnectionsOptions(anyMap(),any())).thenReturn(ResponseEntity.ok(List.of()));
        assertTrue(controller.options(request,app).getStatusCode().is2xxSuccessful());
        when(runtime.getAgent("a1")).thenReturn(ResponseEntity.ok(Map.of("id","a1","projectId",10,"projectCode","crm")));
        assertThrows(ResponseStatusException.class, () -> controller.options(request,app));
        assertThrows(ResponseStatusException.class, () -> controller.options(request,
                Map.of("appKind","PROJECT","appId","9")));
        verify(runtime, times(1)).marketConnectionsOptions(anyMap(), any());
    }

    @Test
    void managerCanShareWithKnownProjectsAllAgentsOrNamedSdkButNotWithUnverifiedTargets() {
        var manager = new PlatformAuthenticatedSession(actor.user(), "pls_manager", null, List.of(), List.of(),
                List.of(new PlatformPermissionGrant("platform:write", "GLOBAL", "*")));
        var projects = mock(PlatformProjectDirectory.class);
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "projects", projects);
        doReturn(ResponseEntity.ok(Map.of("projects",List.of(Map.of("id",9,"projectCode","erp","name","ERP")))))
                .when(projects).listProjects(manager, 0, 100);
        var sdk = Map.of("id","a1","projectId",9,"projectCode","erp","definitionAuthority","SDK");
        when(auth.requireGlobalPermission(request, PlatformPermissions.PLATFORM_WRITE)).thenReturn(manager);
        when(runtime.getAgent("a1")).thenReturn(ResponseEntity.ok(sdk));
        when(runtime.listAgents(null,null)).thenReturn(ResponseEntity.ok(List.of(sdk)));
        var apps = controller.applications(request);
        assertEquals(List.of("ALL_AGENTS","PROJECT","AGENT"), apps.stream().map(a -> a.appKind()).toList());
        var body = new HashMap<>(command);
        body.put("fixedAgentParams", Map.of("queryParams", Map.of("pair","USD-CNY")));
        body.put("grants",List.of(app,Map.of("appKind","PROJECT","appId","9"),
                Map.of("appKind","ALL_AGENTS","appId","enterprise")));
        controller.save(request,body);
        body.put("grants", List.of(Map.of("appKind","PROJECT","appId","10")));
        assertThrows(ResponseStatusException.class, () -> controller.save(request,body));
        body.put("grants", List.of(Map.of("appKind","ALL_AGENTS","appId","other")));
        assertThrows(ResponseStatusException.class, () -> controller.save(request,body));
        verify(runtime,times(1)).marketConnectionsSave(anyMap(),any());
    }

    @Test
    void refusesUnknownGrantsForgedEndpointOrRevisionAndPlatformAutomation() {
        when(auth.requireGlobalPermission(request, PlatformPermissions.PLATFORM_WRITE)).thenReturn(actor);
        assertThrows(ResponseStatusException.class, () -> controller.save(request,command));
        for (String field : List.of("url","token","expectedRevision","id")) {
            var body = new HashMap<>(command);
            body.put(field, 1);
            assertEquals(400,assertThrows(ResponseStatusException.class, () -> controller.save(request,body)).getStatusCode().value());
        }
        when(auth.requireGlobalPermission(request, PlatformPermissions.PLATFORM_WRITE)).thenReturn(session("pai_test"));
        assertThrows(ResponseStatusException.class, () -> controller.list(request,Map.of()));
        verifyNoInteractions(runtime,audit);
    }

    @Test
    void signsOnlyVerifiedAppGrantWithAuthenticatedActor() throws Exception {
        when(auth.requireGlobalPermission(request, PlatformPermissions.PLATFORM_WRITE)).thenReturn(actor);
        when(access.isRegistered("AGENT","a1")).thenReturn(true);
        when(runtime.getAgent("a1")).thenReturn(ResponseEntity.ok(Map.of("id","a1")));
        byte[] bytes = json.writeValueAsBytes(command);
        controller.save(request,command);
        verify(runtime).marketConnectionsSave(argThat(headers ->
                "default".equals(headers.get(InternalServiceAuthHeaders.IDENTITY_TENANT_ID))
                        && "platform-user:7".equals(headers.get(InternalServiceAuthHeaders.IDENTITY_USER_ID))
                        && InternalServiceHmac.bodySha256Hex(bytes).equals(headers.get(InternalServiceAuthHeaders.BODY_SHA256))),
                eq(bytes));
    }
}
