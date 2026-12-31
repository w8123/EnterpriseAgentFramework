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
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KnowledgeDocumentImportControllerTest {

    private final KnowledgeBizIndexGateway gateway = mock(KnowledgeBizIndexGateway.class);
    private final PlatformAuthorizationService authorization = mock(PlatformAuthorizationService.class);
    private final PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
    private final KnowledgeDocumentImportController controller = new KnowledgeDocumentImportController(
            gateway, authorization, audit, new ObjectMapper(), "default");

    @Test
    void recentImportsAreReadWithTheSignedActorAndOwnerScope() throws Exception {
        String path = KnowledgeBizIndexGateway.DOCUMENT_IMPORT_INTERNAL_ROOT + "/knowledge-bases/contracts";
        when(gateway.exchange("GET", path + "/scope", "default", "42", null, null))
                .thenReturn(json("{\"data\":{\"workspaceId\":\"team\",\"scope\":\"PROJECT\",\"projectCode\":\"orders\"}}"));
        var assertion = ArgumentCaptor.forClass(byte[].class);
        when(gateway.exchange(eq("POST"), eq(path + "/recent-jobs"), eq("default"), eq("42"),
                assertion.capture(), eq("application/json"))).thenReturn(json("{\"data\":[]}"));
        assertEquals(200, controller.recent(authenticatedRequest(), "contracts").getStatusCode().value());
        verify(authorization).requireResourcePermission(any(), eq("knowledge:read"), eq("PROJECT"), eq("team"), eq("orders"));
        var data = new ObjectMapper().readTree(assertion.getValue());
        assertEquals("orders", data.path("projectCode").asText());
        assertEquals("team", data.path("workspaceId").asText());
        assertEquals("PROJECT", data.path("resourceScope").asText());
    }

    @Test
    void reparseCannotFallBackToAnOlderServiceThatCommitsAutomatically() {
        String path = KnowledgeBizIndexGateway.DOCUMENT_IMPORT_INTERNAL_ROOT + "/files/f1";
        when(gateway.exchange("GET", path + "/scope", "default", "42", null, null)).thenReturn(
                json("{\"data\":{\"workspaceId\":\"team\",\"scope\":\"PROJECT\",\"projectCode\":\"orders\"}}"));
        when(gateway.exchange(eq("POST"), eq(path + "/reparse-preview"), eq("default"), eq("42"),
                any(), eq("application/json"))).thenReturn(json("{\"code\":200,\"data\":{\"jobId\":\"dij_test\",\"autoCommit\":false}}"));
        assertEquals(200, controller.reparse(authenticatedRequest(), "f1").getStatusCode().value());
        verify(authorization).requireResourcePermission(any(), eq("knowledge:write"), eq("PROJECT"), eq("team"), eq("orders"));
        verify(gateway, never()).exchange(eq("POST"), eq(path + "/reparse"), any(), any(), any(), any());
    }

    @Test
    void mcpReparseRequiresSuccessfulEnvelopeWithJobId() {
        var api = mock(KnowledgeDocumentImportController.class);
        var adapter = new KnowledgeDocumentImportMcpAdapter(api, new ObjectMapper());
        var actor = mock(PlatformAuthenticatedSession.class);
        for (String body : List.of("{\"code\":200}", "{\"data\":{\"jobId\":\"job\"}}",
                "{\"code\":200,\"data\":{}}", "{\"code\":200,\"data\":{\"jobId\":\" \"}}")) {
            when(api.platformReparse(actor, "f1")).thenReturn(
                    org.springframework.http.ResponseEntity.ok(body.getBytes(StandardCharsets.UTF_8)));
            assertEquals(502, adapter.reparse(actor, "f1").getStatusCode().value());
        }
        when(api.platformReparse(actor, "f1")).thenReturn(org.springframework.http.ResponseEntity.ok(
                "{\"code\":200,\"data\":{\"jobId\":\"job\"}}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(200, adapter.reparse(actor, "f1").getStatusCode().value());
    }

    @Test
    void submitResolvesScopeRequiresPermissionAndForwardsSignedAssertion() {
        MockHttpServletRequest request = authenticatedRequest();
        String scopePath = KnowledgeBizIndexGateway.DOCUMENT_IMPORT_INTERNAL_ROOT
                + "/knowledge-bases/contracts/scope";
        when(gateway.exchange("GET", scopePath, "default", "42", null, null))
                .thenReturn(json("{\"code\":200,\"data\":{\"workspaceId\":\"workspace-a\","
                        + "\"projectCode\":\"orders\",\"scope\":\"PROJECT\"}}"));
        when(gateway.exchangeDocumentMultipart(anyString(), eq("default"), eq("42"), any(), any()))
                .thenReturn(json("{\"code\":200,\"data\":{\"jobId\":\"dij_test\"}}"));
        MockMultipartFile file = new MockMultipartFile(
                "file", "contract.pdf", "application/pdf", "pdf".getBytes(StandardCharsets.UTF_8));

        var response = controller.submit(
                request, file, "contracts", null, null, null);

        assertEquals(200, response.getStatusCode().value());
        verify(authorization).requireResourcePermission(
                any(), eq("knowledge:write"), eq("PROJECT"), eq("workspace-a"), eq("orders"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> fields = ArgumentCaptor.forClass(Map.class);
        verify(gateway).exchangeDocumentMultipart(
                eq(KnowledgeBizIndexGateway.DOCUMENT_IMPORT_INTERNAL_ROOT + "/jobs"),
                eq("default"), eq("42"), eq(file), fields.capture());
        assertEquals("workspace-a", fields.getValue().get("workspaceId"));
        assertEquals("orders", fields.getValue().get("projectCode"));
        assertEquals("PROJECT", fields.getValue().get("resourceScope"));
        assertEquals("false", fields.getValue().get("autoCommit"));
        assertNull(fields.getValue().get("chunkStrategy"));
    }

    @Test
    void unsignedControllerCallCannotReachKnowledge() {
        ResponseStatusException failure = assertThrows(ResponseStatusException.class, () -> controller.get(
                new MockHttpServletRequest(), "dij_test", false));

        assertEquals(401, failure.getStatusCode().value());
        verify(gateway, never()).exchange(anyString(), anyString(), anyString(), anyString(), any(), any());
    }

    private static KnowledgeBizIndexGateway.GatewayResponse json(String body) {
        return new KnowledgeBizIndexGateway.GatewayResponse(
                200, "application/json", body.getBytes(StandardCharsets.UTF_8));
    }

    private static MockHttpServletRequest authenticatedRequest() {
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(42L);
        PlatformAuthenticatedSession session = new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user),
                "pls_test",
                LocalDateTime.now().plusHours(1),
                List.of("PROJECT_OWNER"),
                List.of("knowledge:read", "knowledge:write"),
                List.of(new PlatformPermissionGrant("knowledge:write", "PROJECT", "orders")));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session);
        return request;
    }
}
