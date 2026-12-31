package com.enterprise.ai.control.knowledge;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformAuthorizationService;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformUserEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KnowledgeBizIndexConsoleControllerTest {

    private final KnowledgeBizIndexGateway gateway = mock(KnowledgeBizIndexGateway.class);
    private final PlatformAuthorizationService authorization = new PlatformAuthorizationService(null, null, null, null);
    private final PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final CapabilityProjectOnboardingClient projects = mock(CapabilityProjectOnboardingClient.class);
    private final KnowledgeModelAccess models = mock(KnowledgeModelAccess.class);
    private final KnowledgeBizIndexConsoleController controller = new KnowledgeBizIndexConsoleController(
            gateway, authorization, audit, objectMapper, "default", projects, models);

    @Test
    void listRequiresReadPermissionAndTargetsTheKnowledgeListRoute() {
        PlatformAuthenticatedSession session = globalSession(42L);
        MockHttpServletRequest request = request(session);
        byte[] downstream = "{\"code\":200,\"data\":[]}".getBytes(StandardCharsets.UTF_8);
        when(gateway.exchange("GET", KnowledgeBizIndexGateway.INTERNAL_ROOT + "/list",
                "default", "42", null, null))
                .thenReturn(new KnowledgeBizIndexGateway.GatewayResponse(
                        200, "application/json", downstream));

        var response = controller.list(request);

        assertEquals(200, response.getStatusCode().value());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertArrayEquals(downstream, response.getBody());
        verify(gateway).exchange("GET", KnowledgeBizIndexGateway.INTERNAL_ROOT + "/list",
                "default", "42", null, null);
    }

    @Test
    void projectScopedDeveloperSeesAndMutatesOnlyAuthorizedProjectIndexes() throws Exception {
        PlatformAuthenticatedSession ordersDev = projectSession(9L, "orders");
        MockHttpServletRequest req = request(ordersDev);
        byte[] all = ("{\"code\":200,\"data\":["
                + "{\"indexCode\":\"orders_idx\",\"projectCode\":\"orders\",\"projectId\":42},"
                + "{\"indexCode\":\"retired_idx\",\"projectCode\":\"orders\",\"projectId\":7},"
                + "{\"indexCode\":\"finance_idx\",\"projectCode\":\"finance\"},"
                + "{\"indexCode\":\"global_idx\"}"
                + "]}").getBytes(StandardCharsets.UTF_8);
        when(gateway.exchange("GET", KnowledgeBizIndexGateway.INTERNAL_ROOT + "/list",
                "default", "9", null, null))
                .thenReturn(new KnowledgeBizIndexGateway.GatewayResponse(200, "application/json", all));

        when(projects.getProjectByCode("orders")).thenReturn(Map.of("projectCode", "orders", "projectId", 42L));
        var listResp = controller.list(req);
        var root = objectMapper.readTree(listResp.getBody());
        assertEquals(1, root.path("data").size());
        assertEquals("orders_idx", root.path("data").get(0).path("indexCode").asText());

        byte[] reused = "{\"code\":200,\"data\":{\"projectCode\":\"orders\",\"projectId\":7}}".getBytes(StandardCharsets.UTF_8);
        when(gateway.exchange("GET", KnowledgeBizIndexGateway.INTERNAL_ROOT + "/retired_idx", "default", "9", null, null))
                .thenReturn(new KnowledgeBizIndexGateway.GatewayResponse(200, "application/json", reused));
        assertEquals(403, assertThrows(ResponseStatusException.class, () ->
                controller.detail(req, "retired_idx")).getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class, () ->
                controller.rebuild(req, "retired_idx")).getStatusCode().value());

        // Creating in foreign or unscoped project fails closed with 403
        assertEquals(403, assertThrows(ResponseStatusException.class, () ->
                controller.create(req, objectMapper.readTree("{\"indexCode\":\"fin_idx\",\"projectCode\":\"finance\"}"))
        ).getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class, () ->
                controller.create(req, objectMapper.readTree("{\"indexCode\":\"global_idx\"}"))
        ).getStatusCode().value());

        when(gateway.exchange(eq("POST"), eq(KnowledgeBizIndexGateway.INTERNAL_ROOT),
                eq("default"), eq("9"), any(byte[].class), eq("application/json")))
                .thenReturn(new KnowledgeBizIndexGateway.GatewayResponse(200, "application/json", "{\"code\":200}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(200, controller.create(req, objectMapper.readTree(
                "{\"indexCode\":\"orders_idx\",\"projectCode\":\"orders\",\"embeddingModelInstanceId\":\"e1\"}")).getStatusCode().value());
        verify(models).requireIndexModel(any(), eq("orders"), eq("e1"), eq("EMBEDDING"));
    }

    @Test
    void consoleBindsSourceToVerifiedProjectOnlyOnCreate() throws Exception {
        var request = request(globalSession(42L));
        var input = objectMapper.createObjectNode().put("projectCode", "  orders  ")
                .put("embeddingModelInstanceId", "e1")
                .put("indexCode", "order_lookup").put("sourceSystem", "declared_source");
        when(projects.getProjectByCode("orders")).thenReturn(Map.of("projectCode", "orders", "projectId", 33L));
        var ok = new KnowledgeBizIndexGateway.GatewayResponse(200, "application/json", "{\"code\":200}".getBytes(StandardCharsets.UTF_8));
        String root = KnowledgeBizIndexGateway.INTERNAL_ROOT;
        var create = ArgumentCaptor.forClass(byte[].class);
        var update = ArgumentCaptor.forClass(byte[].class);
        when(gateway.exchange(eq("POST"), eq(root), eq("default"), eq("42"), create.capture(), eq("application/json"))).thenReturn(ok);
        when(gateway.exchange(eq("PUT"), eq(root + "/order_lookup"), eq("default"), eq("42"), update.capture(), eq("application/json"))).thenReturn(ok);
        controller.create(request, input);
        assertEquals("orders", objectMapper.readTree(create.getValue()).path("sourceSystem").asText());
        controller.update(request, "order_lookup", input);
        assertEquals("declared_source", objectMapper.readTree(update.getValue()).path("sourceSystem").asText());
    }

    @Test
    void searchRequiresReadPermissionAndUsesSignedInternalPath() throws Exception {
        PlatformAuthenticatedSession session = globalSession(42L);
        MockHttpServletRequest request = request(session);
        byte[] downstream = "{\"code\":200,\"data\":{\"results\":[]}}".getBytes(StandardCharsets.UTF_8);
        when(gateway.exchange(eq("POST"),
                eq(KnowledgeBizIndexGateway.INTERNAL_ROOT + "/orders/search"),
                eq("default"), eq("42"), any(byte[].class), eq("application/json")))
                .thenReturn(new KnowledgeBizIndexGateway.GatewayResponse(
                        200, "application/json", downstream));

        var response = controller.search(
                request,
                "orders",
                objectMapper.readTree("{\"query\":\"sensitive query is not audited\"}"));

        assertEquals(200, response.getStatusCode().value());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertArrayEquals(downstream, response.getBody());
        verify(audit).record(eq(session), eq("KNOWLEDGE_BIZ_INDEX_SEARCH_REQUESTED"),
                eq("KNOWLEDGE_BUSINESS_INDEX"), any(), eq(Map.of("indexCode", "orders")));
    }

    @Test
    void doesNotTrustControllerCallWithoutAuthenticatedSessionAttribute() {
        MockHttpServletRequest request = new MockHttpServletRequest();

        ResponseStatusException failure = assertThrows(
                ResponseStatusException.class,
                () -> controller.search(request, "orders", objectMapper.readTree("{}")));

        assertEquals(401, failure.getStatusCode().value());
    }

    private static MockHttpServletRequest request(PlatformAuthenticatedSession session) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session);
        return request;
    }

    private static PlatformAuthenticatedSession globalSession(long userId) {
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(userId);
        return new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user),
                "pls_test",
                LocalDateTime.now().plusHours(1),
                List.of("admin"),
                List.of("*"),
                List.of(new PlatformPermissionGrant("*", "GLOBAL", "*")));
    }

    private static PlatformAuthenticatedSession projectSession(long userId, String projectCode) {
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(userId);
        return new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user),
                "pls_project",
                LocalDateTime.now().plusHours(1),
                List.of("PROJECT_MEMBER"),
                List.of("knowledge:read", "knowledge:write"),
                List.of(
                        new PlatformPermissionGrant("knowledge:read", "PROJECT", projectCode),
                        new PlatformPermissionGrant("knowledge:write", "PROJECT", projectCode)));
    }
}
