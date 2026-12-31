package com.enterprise.ai.internalauth;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class KnowledgeProjectIngressAuthFilterTest {

    private static final String SECRET = "knowledge-project-ingress-test-secret-32bytes";
    private static final String PATH =
            "/internal/knowledge/project-ingress/projects/orders/biz-index/orders_idx/batch";

    @Test
    void projectLimitIsIndependentOfTheConsoleLimit() throws Exception {
        var nonces = mock(KnowledgeInternalNonceStore.class);
        when(nonces.tryConsume(any(), any(), any())).thenReturn(true);
        var filter = new KnowledgeInternalAuthFilter(SECRET, "", 300, 4096, 1, nonces,
                new com.fasterxml.jackson.databind.ObjectMapper(), new org.springframework.mock.env.MockEnvironment());
        var response = new MockHttpServletResponse();
        var chain = new CapturingChain();
        filter.doFilter(signed("{}".getBytes(StandardCharsets.UTF_8), "orders", "credential:3"), response, chain);
        assertEquals(413, response.getStatus());
        org.junit.jupiter.api.Assertions.assertNull(chain.body);
    }

    @Test
    void acceptsSignedProjectIdentityAndReplaysExactBody() throws Exception {
        KnowledgeInternalNonceStore nonceStore = mock(KnowledgeInternalNonceStore.class);
        when(nonceStore.tryConsume(eq(InternalServiceAuthHeaders.CALLER_CONTROL),
                any(), any(Duration.class))).thenReturn(true);
        KnowledgeInternalAuthFilter filter = new KnowledgeInternalAuthFilter(
                SECRET, "", 300, 104_857_600, 10_485_760, nonceStore,
                new com.fasterxml.jackson.databind.ObjectMapper(), new org.springframework.mock.env.MockEnvironment());
        byte[] body = "{\"items\":[]}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = signed(body, "orders", "credential:3");
        MockHttpServletResponse response = new MockHttpServletResponse();
        CapturingChain chain = new CapturingChain();

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        assertEquals("orders", chain.project);
        assertEquals("credential:3", chain.credential);
        assertArrayEquals(body, chain.body);
    }

    @Test
    void rejectsCrossProjectPathEvenWithValidHmac() throws Exception {
        KnowledgeInternalNonceStore nonceStore = mock(KnowledgeInternalNonceStore.class);
        when(nonceStore.tryConsume(any(), any(), any())).thenReturn(true);
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = signed(body, "other", "credential:3");
        MockHttpServletResponse response = new MockHttpServletResponse();

        new KnowledgeInternalAuthFilter(SECRET, "", 300, 104_857_600, 10_485_760, nonceStore,
                new com.fasterxml.jackson.databind.ObjectMapper(), new org.springframework.mock.env.MockEnvironment())
                .doFilter(request, response, new org.springframework.mock.web.MockFilterChain());

        assertEquals(401, response.getStatus());
    }

    @Test
    void projectRouteIsLimitedToTheSixSignedIndexOperations() throws Exception {
        var nonces = mock(KnowledgeInternalNonceStore.class);
        when(nonces.tryConsume(any(), any(), any())).thenReturn(true);
        var filter = new KnowledgeInternalAuthFilter(SECRET, "", 300, 104_857_600, 10_485_760, nonces,
                new com.fasterxml.jackson.databind.ObjectMapper(), new org.springframework.mock.env.MockEnvironment());
        for (String operation : java.util.List.of("declare", "upsert", "batch", "delete", "search", "status",
                "retry", "rebuild", "stats", "search/other")) {
            var request = signed("{}".getBytes(StandardCharsets.UTF_8), "orders", "credential:3",
                    PATH.replace("/batch", "/" + operation));
            var response = new MockHttpServletResponse();
            filter.doFilter(request, response, new CapturingChain());
            assertEquals(java.util.Set.of("retry", "rebuild", "stats", "search/other").contains(operation)
                    ? 401 : 200, response.getStatus());
        }
    }

    @Test
    void allowsExactKnowledgeSearchForVerifiedProject() throws Exception {
        KnowledgeInternalNonceStore nonces = mock(KnowledgeInternalNonceStore.class);
        when(nonces.tryConsume(any(), any(), any())).thenReturn(true);
        var filter = new KnowledgeInternalAuthFilter(SECRET, "", 300, 104_857_600, 10_485_760, nonces,
                new com.fasterxml.jackson.databind.ObjectMapper(), new org.springframework.mock.env.MockEnvironment());
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        var request = signed(body, "orders", "credential:3",
                "/internal/knowledge/project-ingress/projects/orders/knowledge/search");
        var chain = new CapturingChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        assertEquals("orders", chain.project);
    }

    private static MockHttpServletRequest signed(byte[] body, String project, String actor) {
        return signed(body, project, actor, PATH);
    }

    private static MockHttpServletRequest signed(byte[] body, String project, String actor, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/ai" + path);
        request.setContextPath("/ai");
        request.setContentType("application/json");
        request.setContent(body);
        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString();
        String digest = InternalServiceHmac.bodySha256Hex(body);
        String canonical = InternalServiceHmac.canonical(
                "POST", path, InternalServiceAuthHeaders.CALLER_CONTROL,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL,
                project, actor, timestamp, nonce, digest);
        request.addHeader(InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_CONTROL);
        request.addHeader(InternalServiceAuthHeaders.IDENTITY_SOURCE,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL);
        request.addHeader(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, project);
        request.addHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID, actor);
        request.addHeader(InternalServiceAuthHeaders.TIMESTAMP, timestamp);
        request.addHeader(InternalServiceAuthHeaders.NONCE, nonce);
        request.addHeader(InternalServiceAuthHeaders.BODY_SHA256, digest);
        request.addHeader(InternalServiceAuthHeaders.SIGNATURE, InternalServiceHmac.sign(SECRET, canonical));
        return request;
    }

    private static final class CapturingChain implements jakarta.servlet.FilterChain {
        private byte[] body;
        private Object project;
        private Object credential;

        @Override
        public void doFilter(jakarta.servlet.ServletRequest request,
                             jakarta.servlet.ServletResponse response) throws java.io.IOException {
            body = request.getInputStream().readAllBytes();
            project = request.getAttribute(KnowledgeInternalAuthFilter.VERIFIED_PROJECT_ATTRIBUTE);
            credential = request.getAttribute(KnowledgeInternalAuthFilter.VERIFIED_CREDENTIAL_ATTRIBUTE);
        }
    }
}
