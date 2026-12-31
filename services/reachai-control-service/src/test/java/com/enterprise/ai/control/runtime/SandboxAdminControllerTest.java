package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.client.runtime.RuntimeSandboxAdminGateway;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformAuthorizationService;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformConsolePermissionPolicy;
import com.enterprise.ai.control.identity.PlatformConsoleRoutePolicy;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SandboxAdminControllerTest {
    private static final String SESSION = PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE;
    private static final String ADMIN = PlatformPermissions.PLATFORM_ADMIN;
    private final ObjectMapper mapper = new ObjectMapper();
    private final String secret = UUID.randomUUID().toString();
    private final AtomicReference<String> captured = new AtomicReference<>();
    private HttpServer server;
    private MockMvc mvc;
    private volatile int code = 200;
    private String optionsResponse;

    @BeforeEach
    void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/runtime/sandbox/admin", exchange -> {
            var headers = exchange.getRequestHeaders();
            byte[] bytes = exchange.getRequestBody().readAllBytes();
            String canonical = InternalServiceHmac.canonical(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    InternalServiceAuthHeaders.CALLER_CONTROL, InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                    "default", "42", headers.getFirst(InternalServiceAuthHeaders.TIMESTAMP),
                    headers.getFirst(InternalServiceAuthHeaders.NONCE), InternalServiceHmac.bodySha256Hex(bytes));
            boolean trusted = InternalServiceHmac.verifyConstantTime(secret, canonical,
                    headers.getFirst(InternalServiceAuthHeaders.SIGNATURE));
            if (trusted) captured.set(new String(bytes, StandardCharsets.UTF_8));
            String body = switch (code) {
                case 200 -> optionsResponse != null ? optionsResponse : """
                        {"revision":7,"workers":[],"environments":[]}
                        """;
                case 409 -> """
                        {"message":"版本冲突"}
                        """;
                default -> """
                        {"message":"raw internal error"}
                        """;
            };
            byte[] reply = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(trusted ? code : 401, reply.length);
            try (var stream = exchange.getResponseBody()) { stream.write(reply); }
        });
        server.start();
        var gateway = new RuntimeSandboxAdminGateway(new InternalServiceAuthSigner(secret), mapper,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/");
        var authorization = new PlatformRequestAuthorization(new PlatformAuthorizationService(null, null, null, null));
        mvc = MockMvcBuilders.standaloneSetup(new SandboxAdminController(authorization, gateway)).build();
    }

    @AfterEach void stop() { server.stop(0); }

    private PlatformAuthenticatedSession session(String scope) {
        return new PlatformAuthenticatedSession(new PlatformPrincipal(42L, "alice", "Alice"), "id", null,
                List.of(), List.of(ADMIN), List.of(new PlatformPermissionGrant(ADMIN, scope, "*")));
    }

    @Test
    void consumerOptionsOmitTaskAndOperatorDataAndComputePermissionsFromGlobalGrants() throws Exception {
        optionsResponse = """
                {"revision":7,"workers":[{"id":"sensitive-worker","status":"UP","dynamicCode":true,
                "components":[{"id":"pandas","available":true},{"id":"node","available":false}]}],
                "environments":[{"id":"default","worker":"sensitive-worker","name":"办公环境","version":1,
                 "lang":["python","node"],"required":["pandas"],"skills":[]}],
                "tasks":[{"user":"sensitive-user"}],"changes":[{"actor":"sensitive-actor"}]}
                """;
        var route = "/api/sandbox/options";
        assertTrue(PlatformConsolePermissionPolicy.ruleFor(route).orElseThrow().requiredAnyOf("GET")
                .contains(PlatformPermissions.WORKFLOW_READ));
        mvc.perform(get(route)).andExpect(status().isUnauthorized());
        var result = mvc.perform(get(route).requestAttr(SESSION, session("PROJECT")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertFalse(result.contains("sensitive"));
        var data = mapper.readTree(result).path("data");
        assertFalse(data.path("canSelect").asBoolean());
        assertFalse(data.path("canGenerate").asBoolean());
        var first = data.path("environments").get(0);
        assertTrue(first.path("ready").asBoolean());
        assertTrue(first.path("dynamicCode").asBoolean());
        assertEquals(1, first.path("lang").size());
        assertEquals("pandas", first.path("components").get(0).asText());
    }

    @Test
    void everyRouteRequiresGlobalPlatformAdministration() throws Exception {
        for (String operation : List.of("overview", "check", "policy", "environments")) {
            String path = "/api/sandbox/" + operation;
            assertEquals(PlatformConsoleRoutePolicy.CredentialDomain.PLATFORM_SESSION,
                    PlatformConsoleRoutePolicy.credentialDomainFor(path));
            var rule = PlatformConsolePermissionPolicy.ruleFor(path).orElseThrow();
            assertEquals(List.of(ADMIN), rule.requiredAnyOf("GET"));
            assertEquals(List.of(ADMIN), rule.requiredAnyOf("POST"));
        }
        mvc.perform(get("/api/sandbox/overview")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/sandbox/check").requestAttr(SESSION, session("PROJECT")))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/sandbox/policy").requestAttr(SESSION, session("PROJECT"))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        assertNull(captured.get());
    }

    @Test
    void customImagesCannotInheritTemplateComponents() throws Exception {
        optionsResponse = """
                {"backend":"opensandbox","revision":7,
                 "workers":[{"id":"default","status":"UP","image":"team/full:v1",
                             "components":[{"id":"python","available":true}]}],
                 "environments":[
                   {"id":"custom","worker":"default","lang":["python"],"image":"team/other:v2"},
                   {"id":"published","worker":"default","name":"已发布办公环境","version":2,
                    "lang":["python","node"],"required":["openpyxl"],"image":"team/office:v1",
                    "verifiedImage":"team/office:v1","verifiedComponents":["python","openpyxl"]}
                 ],
                 "imageInspections":[{"worker":"default","image":"team/full:v1",
                                     "components":[{"id":"python","available":true}]}]}
                """;
        mvc.perform(get("/api/sandbox/options").requestAttr(SESSION, session("GLOBAL")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.environments[0].ready").value(false))
                .andExpect(jsonPath("$.data.environments[0].components").isEmpty())
                .andExpect(jsonPath("$.data.environments[1].ready").value(true))
                .andExpect(jsonPath("$.data.environments[1].lang[0]").value("python"))
                .andExpect(jsonPath("$.data.environments[1].lang.length()").value(1))
                .andExpect(jsonPath("$.data.environments[1].components[1]").value("openpyxl"));
        mvc.perform(post("/api/sandbox/probe-image").requestAttr(SESSION, session("PROJECT"))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/sandbox/probe-image").requestAttr(SESSION, session("GLOBAL"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"worker\":\"default\",\"image\":\"team/other:v2\"}"))
                .andExpect(status().isOk());
        assertEquals("PROBE_IMAGE", mapper.readTree(captured.get()).path("action").asText());
    }

    @Test
    void bindsActorAndOperationToTheTrustedSessionAndRoute() throws Exception {
        var admin = session("GLOBAL");
        mvc.perform(get("/api/sandbox/overview").requestAttr(SESSION, admin))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.revision").value(7))
                .andExpect(header().string("Cache-Control", "no-store"));
        assertEquals("OVERVIEW", mapper.readTree(captured.get()).path("action").asText());
        mvc.perform(post("/api/sandbox/check").requestAttr(SESSION, admin)).andExpect(status().isOk());
        assertEquals("CHECK", mapper.readTree(captured.get()).path("action").asText());
        mvc.perform(post("/api/sandbox/environments").requestAttr(SESSION, admin)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"revision":6,"environment":{"name":"办公增强环境"},"actor":"1","action":"CHECK"}
                        """)).andExpect(status().isOk());
        var body = mapper.readTree(captured.get());
        assertEquals("42", body.path("actor").asText());
        assertEquals("alice", body.path("actorName").asText());
        assertEquals("ENVIRONMENT", body.path("action").asText());
        assertFalse(body.path("payload").has("actor"));
        assertEquals("办公增强环境", body.at("/payload/environment/name").asText());

        mvc.perform(delete("/api/sandbox/environments/env-custom1").param("revision", "7")
                .requestAttr(SESSION, session("PROJECT"))).andExpect(status().isForbidden());
        mvc.perform(delete("/api/sandbox/environments/env-custom1").param("revision", "7")
                .requestAttr(SESSION, admin)).andExpect(status().isOk());
        var deleteBody = mapper.readTree(captured.get());
        assertEquals("42", deleteBody.path("actor").asText());
        assertEquals("DELETE_ENVIRONMENT", deleteBody.path("action").asText());
        assertEquals(7, deleteBody.at("/payload/revision").asInt());
        assertEquals("env-custom1", deleteBody.at("/payload/id").asText());
    }

    @Test
    void preservesVersionConflictAndMasksUpstreamFailures() throws Exception {
        code = 409;
        mvc.perform(put("/api/sandbox/policy").requestAttr(SESSION, session("GLOBAL"))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"revision":2,"policy":{"limit":2}}
                                """)).andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("版本冲突"));
        assertEquals("POLICY", mapper.readTree(captured.get()).path("action").asText());
        code = 503;
        var response = mvc.perform(get("/api/sandbox/overview").requestAttr(SESSION, session("GLOBAL")))
                .andExpect(status().isBadGateway()).andReturn().getResponse();
        assertFalse(response.getContentAsString().contains("raw internal error"));
    }
}
