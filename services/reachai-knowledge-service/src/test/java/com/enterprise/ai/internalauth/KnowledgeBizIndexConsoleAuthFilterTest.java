package com.enterprise.ai.internalauth;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KnowledgeBizIndexConsoleAuthFilterTest {

    private static final String SECRET = "knowledge-console-test-secret-with-32-bytes";
    private static final String PATH = "/internal/knowledge/console/biz-index/orders/search";
    private static final String DOCUMENT_IMPORT_PATH =
            "/internal/knowledge/console/document-import/jobs/dij_test/commit";
    private static final String RETRIEVAL_PATH = "/internal/knowledge/retrieval/query";

    @Test
    void acceptsExactBodySignatureAndReplaysBodyToController() throws Exception {
        KnowledgeInternalNonceStore nonceStore = mock(KnowledgeInternalNonceStore.class);
        when(nonceStore.tryConsume(eq(InternalServiceAuthHeaders.CALLER_CONTROL), any(), any(Duration.class)))
                .thenReturn(true);
        KnowledgeInternalAuthFilter filter = filter(nonceStore, 1_048_576);
        byte[] body = "{\"query\":\"order\"}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = signedRequest(body, body);
        MockHttpServletResponse response = new MockHttpServletResponse();
        CapturingChain chain = new CapturingChain();

        filter.doFilter(request, response, chain);

        assertEquals(200, response.getStatus());
        assertArrayEquals(body, chain.body);
        assertEquals("default", chain.tenant);
        assertEquals("42", chain.actor);
        verify(nonceStore).tryConsume(eq(InternalServiceAuthHeaders.CALLER_CONTROL), any(), any(Duration.class));
    }

    @Test
    void rejectsUnsignedAndTamperedRequests() throws Exception {
        KnowledgeInternalNonceStore nonceStore = mock(KnowledgeInternalNonceStore.class);
        when(nonceStore.tryConsume(any(), any(), any())).thenReturn(true);
        KnowledgeInternalAuthFilter filter = filter(nonceStore, 1_048_576);

        MockHttpServletRequest unsigned = request("POST", "{}".getBytes(StandardCharsets.UTF_8));
        MockHttpServletResponse unsignedResponse = new MockHttpServletResponse();
        filter.doFilter(unsigned, unsignedResponse, new MockFilterChain());
        assertEquals(401, unsignedResponse.getStatus());

        byte[] signed = "{\"query\":\"allowed\"}".getBytes(StandardCharsets.UTF_8);
        byte[] tampered = "{\"query\":\"tampered\"}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = signedRequest(tampered, signed);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        assertEquals(401, response.getStatus());
    }

    @Test
    void rejectsReplayWhenSharedNonceStoreDoesNotConsume() throws Exception {
        KnowledgeInternalNonceStore nonceStore = mock(KnowledgeInternalNonceStore.class);
        when(nonceStore.tryConsume(any(), any(), any())).thenReturn(false);
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(nonceStore, 1_048_576).doFilter(
                signedRequest(body, body), response, new MockFilterChain());

        assertEquals(401, response.getStatus());
    }

    @Test
    void rejectsBodyAboveConfiguredLimitBeforeMvc() throws Exception {
        KnowledgeInternalNonceStore nonceStore = mock(KnowledgeInternalNonceStore.class);
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter(nonceStore, 4).doFilter(
                request("POST", "12345".getBytes(StandardCharsets.UTF_8)),
                response,
                new MockFilterChain());

        assertEquals(413, response.getStatus());
        assertNotNull(response.getContentAsString());
    }

    @Test
    void protectsDocumentImportInternalRoutesWithTheSameExactBodySignature() throws Exception {
        KnowledgeInternalNonceStore nonceStore = mock(KnowledgeInternalNonceStore.class);
        when(nonceStore.tryConsume(eq(InternalServiceAuthHeaders.CALLER_CONTROL), any(), any(Duration.class)))
                .thenReturn(true);
        byte[] body = new byte[0];
        MockHttpServletResponse response = new MockHttpServletResponse();
        CapturingChain chain = new CapturingChain();

        filter(nonceStore, 1_048_576).doFilter(
                signedRequest(body, body, DOCUMENT_IMPORT_PATH), response, chain);

        assertEquals(200, response.getStatus());
        assertEquals("42", chain.actor);
    }

    @Test
    void protectsRuntimeRetrievalQueryAndRejectsUnsignedOrControlCaller() throws Exception {
        KnowledgeInternalNonceStore nonceStore = mock(KnowledgeInternalNonceStore.class);
        when(nonceStore.tryConsume(eq(InternalServiceAuthHeaders.CALLER_RUNTIME), any(), any(Duration.class)))
                .thenReturn(true);
        KnowledgeInternalAuthFilter filter = filter(nonceStore, 1_048_576);
        byte[] body = "{\"query\":\"refund\",\"knowledgeBaseCodes\":[\"kb\"]}".getBytes(StandardCharsets.UTF_8);

        MockHttpServletResponse unsignedResponse = new MockHttpServletResponse();
        filter.doFilter(request("POST", body, RETRIEVAL_PATH), unsignedResponse, new MockFilterChain());
        assertEquals(401, unsignedResponse.getStatus());

        MockHttpServletResponse controlCallerResponse = new MockHttpServletResponse();
        filter.doFilter(signedRequest(body, body, RETRIEVAL_PATH), controlCallerResponse, new MockFilterChain());
        assertEquals(401, controlCallerResponse.getStatus());

        MockHttpServletRequest runtimeRequest = request("POST", body, RETRIEVAL_PATH);
        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString();
        String digest = InternalServiceHmac.bodySha256Hex(body);
        String canonical = InternalServiceHmac.canonical(
                "POST",
                RETRIEVAL_PATH,
                InternalServiceAuthHeaders.CALLER_RUNTIME,
                KnowledgeInternalAuthFilter.SOURCE_WORKFLOW_RETRIEVAL,
                "default",
                "runtime-workflow-retrieval",
                timestamp,
                nonce,
                digest);
        runtimeRequest.addHeader(InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_RUNTIME);
        runtimeRequest.addHeader(InternalServiceAuthHeaders.IDENTITY_SOURCE,
                KnowledgeInternalAuthFilter.SOURCE_WORKFLOW_RETRIEVAL);
        runtimeRequest.addHeader(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, "default");
        runtimeRequest.addHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID, "runtime-workflow-retrieval");
        runtimeRequest.addHeader(InternalServiceAuthHeaders.TIMESTAMP, timestamp);
        runtimeRequest.addHeader(InternalServiceAuthHeaders.NONCE, nonce);
        runtimeRequest.addHeader(InternalServiceAuthHeaders.BODY_SHA256, digest);
        runtimeRequest.addHeader(InternalServiceAuthHeaders.SIGNATURE, InternalServiceHmac.sign(SECRET, canonical));

        MockHttpServletResponse runtimeResponse = new MockHttpServletResponse();
        CapturingChain chain = new CapturingChain();
        filter.doFilter(runtimeRequest, runtimeResponse, chain);
        assertEquals(200, runtimeResponse.getStatus());
        assertArrayEquals(body, chain.body);
    }

    @Test
    void blocksMatrixParameterPercentEncodingSlashCollapseDotSegmentAndMalformedUriBypasses() throws Exception {
        KnowledgeInternalNonceStore nonceStore = mock(KnowledgeInternalNonceStore.class);
        when(nonceStore.tryConsume(any(), any(), any())).thenReturn(true);
        KnowledgeInternalAuthFilter filter = filter(nonceStore, 1_048_576);
        byte[] body = "{\"query\":\"refund\"}".getBytes(StandardCharsets.UTF_8);

        for (String bypassUri : List.of(
                "/ai/internal;v=1/knowledge/retrieval/query",
                "/ai/%69nternal/knowledge/retrieval/query",
                "/%61i/%69nternal/knowledge/workflow-write/text",
                "/ai//internal//knowledge/./retrieval/query",
                "/ai/public/../internal/knowledge/retrieval/query",
                "/ai/internal%3Bv=1/knowledge/workflow-files/tmp-1",
                "/ai/%69nternal/knowledge/retrieval/query;bad=%ZZ")) {
            MockHttpServletRequest attempt = new MockHttpServletRequest("POST", bypassUri);
            attempt.setContextPath("/ai");
            attempt.setContent(body);
            attempt.setContentType("application/json");

            assertFalse(filter.shouldNotFilter(attempt), bypassUri);
            MockHttpServletResponse denied = new MockHttpServletResponse();
            CapturingChain chain = new CapturingChain();
            filter.doFilter(attempt, denied, chain);
            assertEquals(401, denied.getStatus(), bypassUri);
            assertEquals(null, chain.body, bypassUri);
        }
    }

    private KnowledgeInternalAuthFilter filter(KnowledgeInternalNonceStore nonceStore,
                                               long maxBodyBytes) {
        return new KnowledgeInternalAuthFilter(
                SECRET, "", 300, maxBodyBytes, 10_485_760, nonceStore,
                new com.fasterxml.jackson.databind.ObjectMapper(), new org.springframework.mock.env.MockEnvironment());
    }

    private MockHttpServletRequest signedRequest(byte[] actualBody, byte[] signedBody) {
        return signedRequest(actualBody, signedBody, PATH);
    }

    private MockHttpServletRequest signedRequest(byte[] actualBody, byte[] signedBody, String path) {
        MockHttpServletRequest request = request("POST", actualBody, path);
        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString();
        String digest = InternalServiceHmac.bodySha256Hex(signedBody);
        String canonical = InternalServiceHmac.canonical(
                "POST",
                path,
                InternalServiceAuthHeaders.CALLER_CONTROL,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                "default",
                "42",
                timestamp,
                nonce,
                digest);
        request.addHeader(InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_CONTROL);
        request.addHeader(InternalServiceAuthHeaders.IDENTITY_SOURCE,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION);
        request.addHeader(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, "default");
        request.addHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID, "42");
        request.addHeader(InternalServiceAuthHeaders.TIMESTAMP, timestamp);
        request.addHeader(InternalServiceAuthHeaders.NONCE, nonce);
        request.addHeader(InternalServiceAuthHeaders.BODY_SHA256, digest);
        request.addHeader(InternalServiceAuthHeaders.SIGNATURE, InternalServiceHmac.sign(SECRET, canonical));
        return request;
    }

    private MockHttpServletRequest request(String method, byte[] body) {
        return request(method, body, PATH);
    }

    private MockHttpServletRequest request(String method, byte[] body, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/ai" + path);
        request.setContextPath("/ai");
        request.setContent(body);
        request.setContentType("application/json");
        return request;
    }

    private static final class CapturingChain extends MockFilterChain {
        private byte[] body;
        private Object tenant;
        private Object actor;

        @Override
        public void doFilter(jakarta.servlet.ServletRequest request,
                             jakarta.servlet.ServletResponse response) throws java.io.IOException {
            body = request.getInputStream().readAllBytes();
            tenant = request.getAttribute(KnowledgeInternalAuthFilter.VERIFIED_TENANT_ATTRIBUTE);
            actor = request.getAttribute(KnowledgeInternalAuthFilter.VERIFIED_ACTOR_ATTRIBUTE);
        }
    }
}
