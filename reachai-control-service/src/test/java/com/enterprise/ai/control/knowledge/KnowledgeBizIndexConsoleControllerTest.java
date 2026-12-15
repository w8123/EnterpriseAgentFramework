package com.enterprise.ai.control.knowledge;

import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformAuthorizationService;
import com.enterprise.ai.control.identity.PlatformConsoleAuthInterceptor;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformUserEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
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
    private final KnowledgeBizIndexConsoleController controller = new KnowledgeBizIndexConsoleController(
            gateway, authorization, audit, objectMapper, "default");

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
                + "{\"indexCode\":\"orders_idx\",\"projectCode\":\"orders\"},"
                + "{\"indexCode\":\"finance_idx\",\"projectCode\":\"finance\"},"
                + "{\"indexCode\":\"global_idx\"}"
                + "]}").getBytes(StandardCharsets.UTF_8);
        when(gateway.exchange("GET", KnowledgeBizIndexGateway.INTERNAL_ROOT + "/list",
                "default", "9", null, null))
                .thenReturn(new KnowledgeBizIndexGateway.GatewayResponse(200, "application/json", all));

        var listResp = controller.list(req);
        var root = objectMapper.readTree(listResp.getBody());
        assertEquals(1, root.path("data").size());
        assertEquals("orders_idx", root.path("data").get(0).path("indexCode").asText());

        // Creating in foreign or unscoped project fails closed with 403
        assertEquals(403, assertThrows(ResponseStatusException.class, () ->
                controller.create(req, objectMapper.readTree("{\"indexCode\":\"fin_idx\",\"projectCode\":\"finance\"}"))
        ).getStatusCode().value());
        assertEquals(403, assertThrows(ResponseStatusException.class, () ->
                controller.create(req, objectMapper.readTree("{\"indexCode\":\"global_idx\"}"))
        ).getStatusCode().value());

        // Creating in own project succeeds
        when(gateway.exchange(eq("POST"), eq(KnowledgeBizIndexGateway.INTERNAL_ROOT),
                eq("default"), eq("9"), any(byte[].class), eq("application/json")))
                .thenReturn(new KnowledgeBizIndexGateway.GatewayResponse(200, "application/json", "{\"code\":200}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(200, controller.create(req, objectMapper.readTree(
                "{\"indexCode\":\"orders_idx\",\"projectCode\":\"orders\"}")).getStatusCode().value());
    }

    @Test
    void searchRequiresReadPermissionAndUsesSignedInternalPath() throws Exception {
        PlatformAuthenticatedSession session = globalSession(42L);
        MockHttpServletRequest request = request(session);
        byte[] downstream = "{\"code\":200,\"data\":[]}".getBytes(StandardCharsets.UTF_8);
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
