package com.enterprise.ai.control.knowledge;

import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class KnowledgeProjectIngressControllerTest {

    private final CapabilityProjectRequestVerificationGateway credentialGateway =
            mock(CapabilityProjectRequestVerificationGateway.class);
    private final KnowledgeBizIndexGateway knowledgeGateway = mock(KnowledgeBizIndexGateway.class);
    private final PlatformAuthAuditService auditService = mock(PlatformAuthAuditService.class);
    private final KnowledgeProjectIngressController controller = new KnowledgeProjectIngressController(
            credentialGateway, knowledgeGateway, auditService, new ObjectMapper(), 1_048_576, "default");

    @Test
    void verifiesExactPublicRequestThenForwardsProjectIdentityToKnowledge() {
        String publicPath = "/api/knowledge-ingress/projects/orders/biz-index/orders_idx/batch";
        MockHttpServletRequest request = new MockHttpServletRequest("POST", publicPath);
        byte[] body = "{\"items\":[]}".getBytes(StandardCharsets.UTF_8);
        String digest = InternalServiceHmac.bodySha256Hex(body);
        when(credentialGateway.verify(any())).thenReturn(
                new CapabilityProjectRequestVerificationGateway.VerifiedProject(
                        9L, "orders", 3L));
        when(knowledgeGateway.exchangeProject(
                eq("POST"),
                eq(KnowledgeBizIndexGateway.PROJECT_INTERNAL_ROOT
                        + "/orders/biz-index/orders_idx/batch"),
                eq("orders"), eq("credential:3"), eq("{\"items\":[],\"projectId\":9}".getBytes(StandardCharsets.UTF_8)), eq("application/json")))
                .thenReturn(new KnowledgeBizIndexGateway.GatewayResponse(
                        200, "application/json", "{}".getBytes(StandardCharsets.UTF_8)));

        var response = controller.dispatch(
                request, "orders", "orders_idx",
                "rak_orders", "1700000000000", "nonce", digest, "f".repeat(64), body);

        assertEquals(200, response.getStatusCode().value());
    }

    @Test
    void rejectsBodyDigestMismatchBeforeCredentialOwnerCall() {
        String publicPath = "/api/knowledge-ingress/projects/orders/biz-index/orders_idx/upsert";
        MockHttpServletRequest request = new MockHttpServletRequest("POST", publicPath);
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);

        ResponseStatusException failure = assertThrows(ResponseStatusException.class,
                () -> controller.dispatch(request, "orders", "orders_idx",
                        "rak_orders", "1700000000000", "nonce", "0".repeat(64),
                        "f".repeat(64), body));

        assertEquals(401, failure.getStatusCode().value());
        verifyNoInteractions(credentialGateway, knowledgeGateway);
    }

    @Test
    void onlyProjectCandidateReferencesCanLeaveTheGateway() throws Exception {
        byte[] result = ("""
                {"code":200,"data":{"results":[{"bizId":"A","sourceVersion":"2","score":0.78,
                "matchContent":"private","metadata":{"note":"private"}}],"costMs":7,"other":"private"}}
                """).getBytes(StandardCharsets.UTF_8);
        when(credentialGateway.verify(any())).thenReturn(
                new CapabilityProjectRequestVerificationGateway.VerifiedProject(9L, "orders", 3L));
        when(knowledgeGateway.exchangeProject(eq("POST"),
                eq(KnowledgeBizIndexGateway.PROJECT_INTERNAL_ROOT + "/orders/biz-index/orders_idx/search"),
                eq("orders"), eq("credential:3"), eq("{\"query\":\"x\",\"projectId\":9}".getBytes(StandardCharsets.UTF_8)),
                eq("application/json"))).thenReturn(new KnowledgeBizIndexGateway.GatewayResponse(200, "application/json", result));
        var response = signedSearch("{\"query\":\"x\"}");
        var body = new ObjectMapper().readTree(response.getBody());
        assertEquals("A", body.at("/data/results/0/bizId").asText());
        assertEquals(3, body.at("/data/results/0").size());
        assertFalse(body.toString().contains("private"));
    }

    @Test
    void searchFailureCannotEchoTheDownstreamPayload() throws Exception {
        byte[] privateBody = "{\"code\":400,\"message\":\"private\",\"data\":\"private\"}".getBytes(StandardCharsets.UTF_8);
        when(credentialGateway.verify(any())).thenReturn(
                new CapabilityProjectRequestVerificationGateway.VerifiedProject(9L, "orders", 3L));
        when(knowledgeGateway.exchangeProject(eq("POST"), any(), any(), any(), any(), any()))
                .thenReturn(new KnowledgeBizIndexGateway.GatewayResponse(200, "application/json", privateBody))
                .thenReturn(new KnowledgeBizIndexGateway.GatewayResponse(403, "application/json", privateBody));
        var result = new ObjectMapper().readTree(signedSearch("{\"query\":\"x\"}").getBody());
        assertEquals(400, result.path("code").asInt());
        assertFalse(result.toString().contains("private"));
        var denied = signedSearch("{\"query\":\"x\"}");
        assertEquals(403, denied.getStatusCode().value());
        assertFalse(denied.hasBody());
    }

    @Test
    void rejectsUntrustedProjectAndDuplicateKeysBeforeDispatch() {
        when(credentialGateway.verify(any())).thenReturn(
                new CapabilityProjectRequestVerificationGateway.VerifiedProject(9L, "orders", 3L));
        for (String invalid : java.util.List.of("{\"query\":\"a\",\"projectId\":1}", "{\"query\":\"a\",\"query\":\"b\"}",
                "{\"query\":\"a\",\"consoleTenantId\":\"guest\"}", "{}{}")) {
            assertEquals(400, assertThrows(ResponseStatusException.class, () -> signedSearch(invalid))
                    .getStatusCode().value());
        }
        verifyNoInteractions(knowledgeGateway);
    }

    private org.springframework.http.ResponseEntity<byte[]> signedSearch(String input) {
        byte[] body = input.getBytes(StandardCharsets.UTF_8);
        String path = "/api/knowledge-ingress/projects/orders/biz-index/orders_idx/search";
        return controller.dispatch(new MockHttpServletRequest("POST", path), "orders", "orders_idx", "app",
                "1700000000000", "nonce", InternalServiceHmac.bodySha256Hex(body), "f".repeat(64), body);
    }
}
