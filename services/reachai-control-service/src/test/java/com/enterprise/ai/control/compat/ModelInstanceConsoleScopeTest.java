package com.enterprise.ai.control.compat;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.mcp.application.port.McpPlatformModelCatalogPort;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;

import java.net.http.HttpClient;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ModelInstanceConsoleScopeTest {
    private final RestTemplate http = new RestTemplate();
    private final MockRestServiceServer model = MockRestServiceServer.createServer(http);
    private final McpPlatformModelCatalogPort catalog = mock(McpPlatformModelCatalogPort.class);
    private final PlatformAuthenticatedSession session = new PlatformAuthenticatedSession(new PlatformPrincipal(7L, "builder", "Builder"),
            "console", LocalDateTime.now().plusHours(1), List.of(), List.of("model:read", "model:manage"),
            List.of(new PlatformPermissionGrant("model:read", "GLOBAL", "*"), new PlatformPermissionGrant("model:manage", "PROJECT", "orders")));
    private final MockMvc mvc;
    private final com.enterprise.ai.control.identity.ResourceAccessService access =
            mock(com.enterprise.ai.control.identity.ResourceAccessService.class);

    ModelInstanceConsoleScopeTest() {
        var controller = new KnowledgeModelConsoleProxyController(http, HttpClient.newHttpClient(), "http://model");
        controller.configureModelServiceSecret("model-auth-unit-test-secret");
        controller.setModelScope(catalog);
        controller.setResources(access);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void providerBatchRegistersOnlyNewInstances() throws Exception {
        var manager = new PlatformAuthenticatedSession(session.user(),"pls_admin",null,List.of(),List.of("model:manage"),
                List.of(new PlatformPermissionGrant("model:manage","GLOBAL","*")));
        model.expect(requestTo("http://model/model/instances/provider-accounts/acc/instances"))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":200,\"data\":{\"created\":[{\"id\":\"m1\"},{\"id\":\"m2\"}],\"skipped\":[{\"id\":\"previous\"}]}}"));
        mvc.perform(post("/model/instances/provider-accounts/acc/instances")
                .contentType(MediaType.APPLICATION_JSON).content("{}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE,manager)).andExpect(status().isOk());
        verify(access).register(manager,"MODEL","m1");
        verify(access).register(manager,"MODEL","m2");
        verify(access,never()).register(manager,"MODEL","previous");
        model.verify();
    }

    @Test
    void projectManagerCannotEditArchiveOrMoveModelsOutsideTheProject() throws Exception {
        doReturn(ResponseEntity.ok(Map.of("data", instance("global", null)))).when(catalog).get(session, "global");
        doReturn(ResponseEntity.ok(Map.of("data", instance("m1", "orders")))).when(catalog).get(session, "m1");
        mvc.perform(post("/model/instances/global/archive")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session)).andExpect(status().isForbidden());
        mvc.perform(put("/model/instances/m1").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\",\"projectCode\":\"finance\"}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session)).andExpect(status().isForbidden());

        mvc.perform(post("/model/instances/from-template/openai").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session)).andExpect(status().isForbidden());

        mvc.perform(put("/model/instances/provider-accounts/acc-1").contentType(MediaType.APPLICATION_JSON).content("{}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session)).andExpect(status().isForbidden());
        mvc.perform(post("/model/catalog/sync")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session)).andExpect(status().isForbidden());
        // A draft naming another project's saved instance would send its stored key to the draft's address.
        mvc.perform(post("/model/instances/discover-models").contentType(MediaType.APPLICATION_JSON)
                .content("{\"id\":\"global\",\"connection\":{\"baseUrl\":\"https://elsewhere.example\",\"apiKey\":\"******\"}}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session)).andExpect(status().isForbidden());
        mvc.perform(post("/model/instances/test-draft").contentType(MediaType.APPLICATION_JSON).content("{\"id\":{\"x\":1}}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session)).andExpect(status().isBadRequest());
        model.expect(requestTo("http://model/model/instances/provider-accounts/discover")).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body("{\"code\":200}"));
        model.expect(requestTo("http://model/model/instances/test-draft")).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body("{\"code\":200}"));
        model.expect(requestTo("http://model/model/instances/m1/test")).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body("{\"code\":200}"));
        mvc.perform(post("/model/instances/provider-accounts/discover").contentType(MediaType.APPLICATION_JSON).content("{}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session)).andExpect(status().isOk());
        mvc.perform(post("/model/instances/test-draft").contentType(MediaType.APPLICATION_JSON).content("{\"id\":\"m1\"}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session)).andExpect(status().isOk());
        mvc.perform(post("/model/instances/m1/test")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session)).andExpect(status().isOk());
        model.verify();
    }

    @Test
    void connectionProbeRequiresSourceScopeAndCannotOverrideTheEndpoint() throws Exception {
        doReturn(ResponseEntity.ok(Map.of("data", instance("global", null)))).when(catalog).get(session, "global");
        doReturn(ResponseEntity.ok(Map.of("data", instance("m1", "orders")))).when(catalog).get(session, "m1");
        String valid = "{\"modelType\":\"LLM\",\"modelName\":\"qwen-plus\"}";
        mvc.perform(post("/model/instances/global/test-connection-model").contentType(MediaType.APPLICATION_JSON)
                .content(valid).requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isForbidden());
        mvc.perform(post("/model/instances/m1/test-connection-model").contentType(MediaType.APPLICATION_JSON)
                .content("{\"modelType\":\"LLM\",\"modelName\":\"qwen-plus\",\"connection\":{\"baseUrl\":\"https://elsewhere.example\"}}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isBadRequest());
        String create = "{\"name\":\"Chat\",\"modelType\":\"LLM\",\"modelName\":\"qwen-plus\"}";
        mvc.perform(post("/model/instances/global/connection-models").contentType(MediaType.APPLICATION_JSON)
                .content(create).requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isForbidden());
        mvc.perform(post("/model/instances/m1/connection-models").contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Chat\",\"modelType\":\"LLM\",\"modelName\":\"qwen-plus\",\"projectCode\":\"finance\"}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isBadRequest());
        model.expect(requestTo("http://model/model/instances/m1/test-connection-model")).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body("{\"code\":200}"));
        model.expect(requestTo("http://model/model/instances/m1/connection-models")).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body("{\"code\":200,\"data\":{\"id\":\"clone\",\"projectCode\":\"orders\"}}"));
        mvc.perform(post("/model/instances/m1/test-connection-model").contentType(MediaType.APPLICATION_JSON)
                .content(valid).requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isOk());
        mvc.perform(post("/model/instances/m1/connection-models").contentType(MediaType.APPLICATION_JSON)
                .content(create).requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isOk());
        model.verify();
    }

    @Test
    void independentModelWriterMayEditThisModelButCannotReuseItsConnection() throws Exception {
        var editor = independentModelEditor();
        var source = instance("m1", null);
        source.put("modelName", "original");
        source.put("provider", "vendor");
        doReturn(ResponseEntity.ok(Map.of("data", source))).when(catalog).get(editor, "m1");
        when(access.isRegistered("MODEL", "m1")).thenReturn(true);
        when(access.allows(editor, "MODEL", "m1", "WRITE")).thenReturn(true);
        String sessionKey = PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE;
        mvc.perform(post("/model/instances/m1/test-connection-model")
                .contentType(MediaType.APPLICATION_JSON).content("{\"modelType\":\"LLM\",\"modelName\":\"other\"}")
                .requestAttr(sessionKey, editor)).andExpect(status().isForbidden());
        mvc.perform(post("/model/instances/m1/connection-models")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Copy\",\"modelType\":\"LLM\",\"modelName\":\"original\"}")
                .requestAttr(sessionKey, editor)).andExpect(status().isForbidden());
        mvc.perform(post("/model/instances/test-draft")
                .contentType(MediaType.APPLICATION_JSON).content("{\"id\":\"m1\",\"modelName\":\"other\"}")
                .requestAttr(sessionKey, editor)).andExpect(status().isForbidden());
        mvc.perform(put("/model/instances/m1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Edit\",\"provider\":\"other\"}")
                .requestAttr(sessionKey, editor)).andExpect(status().isForbidden());
        verify(access,never()).register(any(),anyString(),anyString());

        model.expect(requestTo("http://model/model/instances/m1")).andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body("{\"code\":200}"));
        mvc.perform(put("/model/instances/m1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Rename\",\"provider\":\"vendor\",\"modelName\":\"original\"}")
                .requestAttr(sessionKey, editor)).andExpect(status().isOk());
        model.verify();
    }

    @Test
    void registeredModelOwnerAndGlobalManagerMayTestAndCopyConnections() throws Exception {
        var owner = independentModelEditor();
        var manager = new PlatformAuthenticatedSession(session.user(),"pls_admin",null,List.of(),List.of("model:manage"),
                List.of(new PlatformPermissionGrant("model:manage","GLOBAL","*")));
        when(access.isRegistered("MODEL", "m1")).thenReturn(true);
        when(access.allows(owner, "MODEL", "m1", "WRITE")).thenReturn(true);
        when(access.allows(owner, "MODEL", "m1", "MANAGE")).thenReturn(true);
        for (var actor : List.of(owner, manager)) {
            doReturn(ResponseEntity.ok(Map.of("data", instance("m1", null)))).when(catalog).get(actor, "m1");
            model.expect(requestTo("http://model/model/instances/m1/test-connection-model"))
                    .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body("{\"code\":200}"));
            model.expect(requestTo("http://model/model/instances/m1/connection-models"))
                    .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON)
                            .body("{\"code\":200,\"data\":{\"id\":\"copy-" + actor.sessionId() + "\"}}"));
        }
        for (var actor : List.of(owner, manager)) {
            mvc.perform(post("/model/instances/m1/test-connection-model")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"modelType\":\"LLM\",\"modelName\":\"other\"}")
                    .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, actor)).andExpect(status().isOk());
            mvc.perform(post("/model/instances/m1/connection-models")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Copy\",\"modelType\":\"LLM\",\"modelName\":\"other\"}")
                    .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, actor)).andExpect(status().isOk());
            verify(access).register(actor, "MODEL", "copy-" + actor.sessionId());
        }
        model.verify();
    }

    private PlatformAuthenticatedSession independentModelEditor() {
        return new PlatformAuthenticatedSession(session.user(), "pls_model", null, List.of(),
                List.of("model:read", "model:manage"), List.of(
                        new PlatformPermissionGrant("model:read","INDEPENDENT","*"),
                        new PlatformPermissionGrant("model:manage","INDEPENDENT","*")));
    }

    @Test
    void singleProjectUserCannotInvokeOtherProjectOrGlobalModelChatOrStreamOrEnumerateProviderAccounts() throws Exception {
        PlatformAuthenticatedSession projectOnlyUser = new PlatformAuthenticatedSession(
                new PlatformPrincipal(99L, "proj-dev", "Project Dev"),
                "console-proj",
                LocalDateTime.now().plusHours(1),
                List.of(),
                List.of("model:read"),
                List.of(new PlatformPermissionGrant("model:read", "PROJECT", "orders")));

        doReturn(ResponseEntity.ok(Map.of("data", instance("m-orders", "orders"))))
                .when(catalog).get(projectOnlyUser, "m-orders");
        doReturn(ResponseEntity.ok(Map.of("data", instance("m-finance", "finance"))))
                .when(catalog).get(projectOnlyUser, "m-finance");
        doReturn(ResponseEntity.ok(Map.of("data", instance("m-global", null))))
                .when(catalog).get(projectOnlyUser, "m-global");

        // 1. Missing or non-string modelInstanceId -> 400 Bad Request
        for (String badBody : List.of("{}", "{\"modelInstanceId\":123}", "{\"modelInstanceId\":\"   \"}")) {
            mvc.perform(post("/model/chat").contentType(MediaType.APPLICATION_JSON).content(badBody)
                    .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, projectOnlyUser))
                    .andExpect(status().isBadRequest());
            mvc.perform(post("/model/chat/stream/events").contentType(MediaType.APPLICATION_JSON).content(badBody)
                    .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, projectOnlyUser))
                    .andExpect(status().isBadRequest());
        }

        // 2. Cross-project model chat & stream (including via fallbackModelInstanceIds) -> 403 Forbidden
        for (String forbiddenBody : List.of(
                "{\"modelInstanceId\":\"m-finance\",\"messages\":[]}",
                "{\"modelInstanceId\":\"m-global\",\"messages\":[]}",
                "{\"modelInstanceId\":\"m-orders\",\"fallbackModelInstanceIds\":[\"m-finance\"],\"messages\":[]}")) {
            mvc.perform(post("/model/chat").contentType(MediaType.APPLICATION_JSON).content(forbiddenBody)
                    .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, projectOnlyUser))
                    .andExpect(status().isForbidden());
            mvc.perform(post("/model/chat/stream/events").contentType(MediaType.APPLICATION_JSON).content(forbiddenBody)
                    .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, projectOnlyUser))
                    .andExpect(status().isForbidden());
        }

        // 3. Single-project user enumerating global provider-accounts (GET / HEAD, root and subpaths) -> 403 Forbidden
        mvc.perform(get("/model/instances/provider-accounts")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, projectOnlyUser))
                .andExpect(status().isForbidden());
        mvc.perform(get("/model/instances/provider-accounts/acc-1")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, projectOnlyUser))
                .andExpect(status().isForbidden());
        mvc.perform(head("/model/instances/provider-accounts")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, projectOnlyUser))
                .andExpect(status().isForbidden());

        // 4. Own-project model chat succeeds; global model:read user reading provider-accounts succeeds
        model.expect(requestTo("http://model/model/chat")).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body("{\"code\":200}"));
        model.expect(requestTo("http://model/model/instances/provider-accounts")).andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body("{\"code\":200,\"data\":[]}"));

        mvc.perform(post("/model/chat").contentType(MediaType.APPLICATION_JSON)
                .content("{\"modelInstanceId\":\"m-orders\",\"messages\":[]}")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, projectOnlyUser))
                .andExpect(status().isOk());
        mvc.perform(get("/model/instances/provider-accounts")
                .requestAttr(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session))
                .andExpect(status().isOk());
        model.verify();
    }

    private static Map<String, Object> instance(String id, String projectCode) {
        var model = new HashMap<String, Object>();
        model.put("id", id); model.put("projectCode", projectCode);
        return model;
    }
}
