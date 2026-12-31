package com.enterprise.ai.control.model;

import com.enterprise.ai.control.client.model.ControlModelCatalogClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformAuthorizationService;
import com.enterprise.ai.control.identity.PlatformBearerAuthService;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformConsoleRoutePolicy;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.identity.PlatformSessionCookieService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ControlModelInstanceControllerTest {
    private final ControlModelCatalogClient owner = mock(ControlModelCatalogClient.class);
    private final PlatformAuthorizationService policies = new PlatformAuthorizationService(null, null, null, null);
    private final PlatformRequestAuthorization authorization = new PlatformRequestAuthorization(policies);
    private final com.enterprise.ai.control.identity.ResourceAccessService access =
            mock(com.enterprise.ai.control.identity.ResourceAccessService.class);
    private final ControlModelInstanceController controller =
            new ControlModelInstanceController(owner, authorization, mock(ModelReferenceSummary.class), access);

    @Test void modelInstanceRoutesUsePlatformSessionNotProtocolCredentials() {
        for (String route : List.of("/model/instances", "/model/instances/model-a"))
            assertEquals(PlatformConsoleRoutePolicy.CredentialDomain.PLATFORM_SESSION,
                    PlatformConsoleRoutePolicy.credentialDomainFor(route));
        assertEquals(PlatformConsoleRoutePolicy.CredentialDomain.PLATFORM_SESSION,
                PlatformConsoleRoutePolicy.credentialDomainFor("/model/chat"));
    }

    @Test void anonymousAndMissingCsrfStopBeforeOwner() throws Exception {
        var bearer = mock(PlatformBearerAuthService.class);
        var cookies = mock(PlatformSessionCookieService.class);
        when(cookies.readSessionTokens(any())).thenReturn(List.of());
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .addInterceptors(new PlatformConsoleAuthInterceptor(bearer, cookies)).build();
        mvc.perform(get("/model/instances")).andExpect(status().isUnauthorized());
        when(cookies.readSessionTokens(any())).thenReturn(List.of("server-session-token"));
        when(bearer.resolveSessionToken("server-session-token")).thenReturn(Optional.of(session(false)));
        mvc.perform(post("/model/instances").contentType("application/json").content("{}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PLATFORM_CSRF_INVALID"));
        verifyNoInteractions(owner);
    }

    @Test void normalCookieAndCsrfCreateThroughModelOwner() throws Exception {
        var bearer = mock(PlatformBearerAuthService.class);
        var cookies = mock(PlatformSessionCookieService.class);
        when(cookies.readSessionTokens(any())).thenReturn(List.of("server-session-token"));
        when(bearer.resolveSessionToken("server-session-token")).thenReturn(Optional.of(session(false)));
        when(owner.create(any())).thenReturn(ResponseEntity.ok(Map.of("code", 200, "data", Map.of("id", "new-model"))));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller)
                .addInterceptors(new PlatformConsoleAuthInterceptor(bearer, cookies)).build();
        mvc.perform(post("/model/instances").header("X-ReachAI-CSRF", "server-session-id")
                .contentType("application/json").content(new ObjectMapper().writeValueAsString(
                        Map.of("name", "Model", "projectCode", "orders", "connection", Map.of("baseUrl", "http://localhost")))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value("new-model"));
        verify(owner).create(argThat(body -> "orders".equals(body.get("projectCode")) && !body.containsKey("roles")));
    }

    @Test void appEditorsOnlySeeAuthorizedActiveModelsAndNoConnectionMaterial() {
        var req = request(false);
        var editor = new PlatformAuthenticatedSession(new com.enterprise.ai.control.identity.PlatformPrincipal(1L,"user","a"),
                "pls_1",null,List.of(),List.of(PlatformPermissions.AGENT_WRITE),
                List.of(new PlatformPermissionGrant(PlatformPermissions.AGENT_WRITE,"INDEPENDENT","*")));
        req.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE,editor);
        when(access.allows(editor,"AGENT","a","WRITE")).thenReturn(true);
        when(access.allowedDependencyIds("AGENT","a","MODEL")).thenReturn(java.util.Set.of("selected","disabled","project"));
        when(access.actionsById(editor,"MODEL")).thenReturn(Map.of("other",java.util.Set.of("USE")));
        when(owner.list(null,"LLM",null,false)).thenReturn(ResponseEntity.ok(Map.of("data",List.of(
                Map.of("id","selected","status","ACTIVE","connection",Map.of("baseUrl","hidden"),"providerAccountId","hidden"),
                Map.of("id","disabled","status","DISABLED"),Map.of("id","project","status","ACTIVE","projectCode","orders"),
                Map.of("id","other","status","ACTIVE")))));
        var response = controller.list(req,Map.of("modelType","LLM","forUse","true","appKind","AGENT","appId","a"));
        assertEquals(List.of(Map.of("id","selected","status","ACTIVE","resourceActions",java.util.Set.of(),
                "applicationUse",true)),response.getBody().get("data"));
        assertEquals(List.of(Map.of("id","other","status","ACTIVE","resourceActions",java.util.Set.of("USE"),
                "applicationUse",false)),controller.list(req,Map.of("modelType","LLM","forUse","true")).getBody().get("data"));
        assertThrows(ResponseStatusException.class,() -> controller.list(req,Map.of("forUse","true","appKind","AGENT","appId","b")));
        assertThrows(ResponseStatusException.class,() -> controller.list(req,Map.of("modelType","LLM")));
        var global = new PlatformAuthenticatedSession(editor.user(),editor.sessionId(),null,List.of(),
                editor.permissions(),List.of(new PlatformPermissionGrant(PlatformPermissions.AGENT_WRITE,"GLOBAL","*")));
        req.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE,global);
        when(access.canCreate(global,"AGENT")).thenReturn(true);
        when(access.isRegistered("AGENT","b")).thenReturn(true);
        assertThrows(ResponseStatusException.class,() -> controller.list(req,Map.of("forUse","true","appKind","AGENT","appId","b")));
        verify(access,never()).allowedDependencyIds("AGENT","b","MODEL");
    }

    @Test void registersCreatedModelsAndOnlyGlobalManagersCanEnrolExistingOnes() {
        var req = request(false);
        var actor = new PlatformAuthenticatedSession(new com.enterprise.ai.control.identity.PlatformPrincipal(4L,"author","a"),
                "pls_4",null,List.of(),List.of(PlatformPermissions.MODEL_MANAGE),
                List.of(new PlatformPermissionGrant(PlatformPermissions.MODEL_MANAGE,"INDEPENDENT","*")));
        req.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE,actor);
        when(access.canCreate(actor,"MODEL")).thenReturn(true);
        when(owner.create(any())).thenReturn(ResponseEntity.ok(Map.of("code",200,"data",Map.of("id","created"))));
        var created = controller.create(req,Map.of("name","new"));
        assertEquals(200, created.getStatusCode().value());
        assertEquals(true, ((Map<?,?>) created.getBody().get("data")).get("resourceRegistered"));
        verify(access).register(actor,"MODEL","created");
        assertThrows(ResponseStatusException.class, () -> controller.registerExisting(req,"existing"));
        var admin = request(true);
        var manager = (PlatformAuthenticatedSession)admin.getAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE);
        when(access.canCreate(manager,"MODEL")).thenReturn(true);
        when(owner.get("existing")).thenReturn(ResponseEntity.ok(Map.of("data", Map.of("id","existing","status","ACTIVE"))));
        var registered = controller.registerExisting(admin,"existing");
        assertEquals(true, ((Map<?,?>) registered.getBody().get("data")).get("resourceRegistered"));
        verify(access).register(manager,"MODEL","existing");
    }

    @Test void unscopedPickerFiltersOtherProjectAndGlobalModels() {
        when(owner.list(null, "LLM", null, false)).thenReturn(ResponseEntity.ok(Map.of("code", 200, "data", List.of(
                Map.of("id", "allowed", "projectCode", "orders"),
                Map.of("id", "hidden-other", "projectCode", "finance", "connection", Map.of("apiKey", "masked")),
                Map.of("id", "hidden-global")))));
        var result = controller.list(request(false), Map.of("modelType", "LLM"));
        assertEquals(List.of(Map.of("id", "allowed", "projectCode", "orders")), result.getBody().get("data"));
        assertFalse(result.getBody().toString().contains("hidden"));
    }

    @Test void globalReaderKeepsModelOwnerMaskedResponse() {
        var items = List.of(Map.of("id", "global-model", "connection", Map.of("apiKey", "***")));
        when(owner.list(null, "LLM", null, false)).thenReturn(ResponseEntity.ok(Map.of("code", 200, "data", items)));
        assertEquals(List.of(Map.of("id", "global-model", "connection", Map.of("apiKey", "***"),
                "resourceRegistered", false)), controller.list(request(true), Map.of("modelType", "LLM")).getBody().get("data"));
    }

    @Test void registrationIsIndependentOfPersonalActionsAndRestrictedToVisibleStandaloneModels() {
        when(owner.list(null, null, null, false)).thenReturn(ResponseEntity.ok(Map.of("data", List.of(
                Map.of("id", "owned"), Map.of("id", "free", "resourceRegistered", true),
                Map.of("id", "scoped", "projectCode", "orders", "resourceRegistered", true)))));
        when(access.registeredResourceIds("MODEL")).thenReturn(java.util.Set.of("owned", "hidden", "scoped"));
        assertEquals(List.of(Map.of("id", "owned", "resourceRegistered", true),
                Map.of("id", "free", "resourceRegistered", false), Map.of("id", "scoped", "projectCode", "orders")),
                controller.list(request(true), Map.of()).getBody().get("data"));
        verify(access).registeredResourceIds("MODEL");
        verify(access, never()).isRegistered(anyString(), anyString());

        when(owner.get("owned")).thenReturn(ResponseEntity.ok(Map.of("data", Map.of("id", "owned"))));
        when(access.isRegistered("MODEL", "owned")).thenReturn(true);
        assertEquals(Map.of("id", "owned", "resourceRegistered", true),
                controller.get(request(true), "owned").getBody().get("data"));
        when(owner.get("free")).thenReturn(ResponseEntity.ok(Map.of("data", Map.of("id", "free"))));
        assertEquals(Map.of("id", "free", "resourceRegistered", false),
                controller.get(request(true), "free").getBody().get("data"));
    }

    @Test void includeArchivedIsPassedToOwnerAndValidated() {
        var items = List.of(Map.of("id", "archived-model", "status", "ARCHIVED"));
        when(owner.list(null, null, null, true)).thenReturn(ResponseEntity.ok(Map.of("code", 200, "data", items)));
        assertEquals(items, controller.list(request(true), Map.of("includeArchived", "true")).getBody().get("data"));
        assertEquals(400, controller.list(request(true), Map.of("includeArchived", "yes")).getStatusCode().value());
    }

    @Test void forgedProjectQueryAndCreateNeverReachOwner() {
        assertThrows(ResponseStatusException.class, () -> controller.list(request(false), Map.of("projectCode", "finance")));
        assertThrows(ResponseStatusException.class, () -> controller.create(request(false), Map.of("projectCode", "finance")));
        assertThrows(ResponseStatusException.class, () -> controller.create(request(false), Map.of("name", "global")));
        verifyNoInteractions(owner);
    }

    @Test void serverOwnerDeterminesGetScopeNotRequestActor() {
        when(owner.get("other-model")).thenReturn(ResponseEntity.ok(Map.of("code", 200,
                "data", Map.of("id", "other-model", "projectCode", "finance"))));
        assertThrows(ResponseStatusException.class, () -> controller.get(request(false), "other-model"));
        when(owner.get("same-model")).thenReturn(ResponseEntity.ok(Map.of("code", 200,
                "data", Map.of("id", "same-model", "projectCode", "orders"))));
        assertEquals("same-model", ((Map<?, ?>)controller.get(request(false), "same-model").getBody().get("data")).get("id"));
    }

    @Test void injectedAuthorityAndUnknownParametersAreRejected() {
        assertEquals(400, controller.create(request(false), Map.of("projectCode", "orders", "roles", List.of("ADMIN"))).getStatusCode().value());
        assertEquals(400, controller.list(request(false), Map.of("platformActorId", "1")).getStatusCode().value());
        assertEquals(400, controller.create(request(false), Map.of("projectCode", 1)).getStatusCode().value());
        assertEquals(400, controller.get(request(false), "../other").getStatusCode().value());
        verifyNoInteractions(owner);
    }

    @Test void incompleteOwnerResponseIsNotSuccessfulEmptyCatalog() {
        when(owner.list(null, "LLM", null, false)).thenReturn(ResponseEntity.ok(Map.of("code", 200)));
        assertEquals(502, controller.list(request(false), Map.of("modelType", "LLM")).getStatusCode().value());
        when(owner.get("model-a")).thenReturn(ResponseEntity.ok(Map.of("code", 200)));
        assertEquals(502, controller.get(request(false), "model-a").getStatusCode().value());
        for (var malformed : List.of(Map.of("projectCode", "orders"), Map.of("id", "different"))) {
            when(owner.get("model-a")).thenReturn(ResponseEntity.ok(Map.of("data", malformed)));
            assertEquals(502, controller.get(request(false), "model-a").getStatusCode().value());
        }
        verifyNoInteractions(access);
    }

    private MockHttpServletRequest request(boolean global) {
        var request = new MockHttpServletRequest();
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session(global));
        return request;
    }
    private PlatformAuthenticatedSession session(boolean global) {
        String scope = global ? "GLOBAL" : "PROJECT", value = global ? "*" : "orders";
        return new PlatformAuthenticatedSession(null, "server-session-id", LocalDateTime.now().plusMinutes(5),
                List.of("BUILDER"), List.of(PlatformPermissions.MODEL_READ, PlatformPermissions.MODEL_MANAGE),
                List.of(new PlatformPermissionGrant(PlatformPermissions.MODEL_READ, scope, value),
                        new PlatformPermissionGrant(PlatformPermissions.MODEL_MANAGE, scope, value)));
    }
}
