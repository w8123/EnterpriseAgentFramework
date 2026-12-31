package com.enterprise.ai.internal;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.internalauth.KnowledgeInternalAuthFilter;
import com.enterprise.ai.internalauth.KnowledgeInternalNonceStore;
import com.enterprise.ai.pipeline.document.DocumentFormat;
import com.enterprise.ai.pipeline.document.DocumentParseResult;
import com.enterprise.ai.pipeline.document.DocumentParseRouter;
import com.enterprise.ai.pipeline.document.DocumentProviderType;
import com.enterprise.ai.support.KnowledgeQueryTestDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class KnowledgeWorkflowInternalAuthFilterTest {

    private static final String SECRET = "test-internal-secret-0123456789abcdef0123456789abcdef";

    @Test
    void enforcesFailClosedHmacCallerSourceAndReplayProtectionForDocumentsAndWorkflowFiles() throws Exception {
        try (var db = new KnowledgeQueryTestDatabase(List.of("knowledge_internal_auth_nonce"))) {
            var nonceStore = new KnowledgeInternalNonceStore(db.jdbc());
            var filter = new KnowledgeInternalAuthFilter(SECRET, "", 300L, 104_857_600, 10_485_760, nonceStore,
                new com.fasterxml.jackson.databind.ObjectMapper(), new org.springframework.mock.env.MockEnvironment());

            DocumentParseRouter router = mock(DocumentParseRouter.class);
            when(router.parse(any())).thenReturn(DocumentParseResult.builder()
                    .format(DocumentFormat.PDF)
                    .providerType(DocumentProviderType.DOCLING)
                    .normalizedText("parsed ok")
                    .markdown("parsed ok")
                    .elements(List.of())
                    .build());
            var parseController = new KnowledgeDocumentParseInternalController(router);

            WorkflowEphemeralFileService fileService = mock(WorkflowEphemeralFileService.class);
            when(fileService.upload(any(), any(), any(), any())).thenReturn(
                    new WorkflowEphemeralFileService.UploadedFileView(
                            "wff_" + "a".repeat(32),
                            "reachai-file://wff_" + "a".repeat(32),
                            "doc.pdf",
                            "application/pdf",
                            8L,
                            "2026-12-08T00:00:00Z"));
            when(fileService.resolve("wf_1", "wff_" + "a".repeat(32))).thenReturn(
                    new WorkflowEphemeralFileService.ResolvedFileView(
                            "wff_" + "a".repeat(32),
                            "doc.pdf",
                            "application/pdf",
                            8L,
                            "dGVzdA==",
                            "data:application/pdf;base64,dGVzdA=="));
            var fileController = new KnowledgeWorkflowFileInternalController(fileService);

            MockMvc mvc = MockMvcBuilders.standaloneSetup(parseController, fileController)
                    .setMessageConverters(new MappingJackson2HttpMessageConverter())
                    .addFilters(filter)
                    .build();

            String parsePath = "/internal/knowledge/documents/parse-ephemeral";
            byte[] parseBody = ("{\"fileName\":\"a.pdf\",\"contentType\":\"application/pdf\",\"base64\":\""
                    + Base64.getEncoder().encodeToString("hello".getBytes(StandardCharsets.UTF_8)) + "\"}")
                    .getBytes(StandardCharsets.UTF_8);

            // 1. Unsigned request fails closed with 401
            mvc.perform(post(parsePath).contentType(MediaType.APPLICATION_JSON).content(parseBody))
                    .andExpect(status().isUnauthorized());

            // 2. Wrong caller (CALLER_CONTROL on /documents) fails closed with 401
            mvc.perform(post(parsePath)
                            .headers(signedHeaders("POST", parsePath,
                                    InternalServiceAuthHeaders.CALLER_CONTROL,
                                    KnowledgeInternalAuthFilter.SOURCE_DOCUMENT_PARSE,
                                    "actor-1", UUID.randomUUID().toString(), parseBody))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(parseBody))
                    .andExpect(status().isUnauthorized());

            // 3. Valid Runtime signature succeeds, and replay with same nonce fails closed
            String replayNonce = UUID.randomUUID().toString();
            HttpHeaders validParseHeaders = signedHeaders("POST", parsePath,
                    InternalServiceAuthHeaders.CALLER_RUNTIME,
                    KnowledgeInternalAuthFilter.SOURCE_DOCUMENT_PARSE,
                    "runtime-doc-parse", replayNonce, parseBody);
            mvc.perform(post(parsePath)
                            .headers(validParseHeaders)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(parseBody))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200))
                    .andExpect(jsonPath("$.data.normalizedText").value("parsed ok"));

            mvc.perform(post(parsePath)
                            .headers(validParseHeaders)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(parseBody))
                    .andExpect(status().isUnauthorized());

            // 4. Workflow files: Control POST upload + Runtime GET resolve + Control DELETE
            String uploadPath = "/internal/knowledge/workflow-files/upload";
            byte[] uploadBody = ("{\"workflowId\":\"wf_1\",\"fileName\":\"doc.pdf\","
                    + "\"contentType\":\"application/pdf\",\"base64\":\"dGVzdA==\"}")
                    .getBytes(StandardCharsets.UTF_8);

            mvc.perform(post(uploadPath).contentType(MediaType.APPLICATION_JSON).content(uploadBody))
                    .andExpect(status().isUnauthorized());

            mvc.perform(post(uploadPath)
                            .headers(signedHeaders("POST", uploadPath,
                                    InternalServiceAuthHeaders.CALLER_CONTROL,
                                    KnowledgeInternalAuthFilter.SOURCE_EPHEMERAL_FILE,
                                    "control-workflow-file", UUID.randomUUID().toString(), uploadBody))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(uploadBody))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200));

            String itemPath = "/internal/knowledge/workflow-files/wf_1/wff_" + "a".repeat(32);
            mvc.perform(get(itemPath)).andExpect(status().isUnauthorized());

            mvc.perform(get(itemPath)
                            .headers(signedHeaders("GET", itemPath,
                                    InternalServiceAuthHeaders.CALLER_RUNTIME,
                                    KnowledgeInternalAuthFilter.SOURCE_EPHEMERAL_FILE,
                                    "runtime-workflow-file", UUID.randomUUID().toString(), new byte[0])))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200));

            mvc.perform(delete(itemPath)
                            .headers(signedHeaders("DELETE", itemPath,
                                    InternalServiceAuthHeaders.CALLER_CONTROL,
                                    KnowledgeInternalAuthFilter.SOURCE_EPHEMERAL_FILE,
                                    "control-workflow-file", UUID.randomUUID().toString(), new byte[0])))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(200));
        }
    }

    @Test
    void stripsAiServletContextPrefixWhenVerifyingCanonicalPathAndPreservesBody() throws Exception {
        try (var db = new KnowledgeQueryTestDatabase(List.of("knowledge_internal_auth_nonce"))) {
            var nonceStore = new KnowledgeInternalNonceStore(db.jdbc());
            var filter = new KnowledgeInternalAuthFilter(SECRET, "", 300L, 104_857_600, 10_485_760, nonceStore,
                new com.fasterxml.jackson.databind.ObjectMapper(), new org.springframework.mock.env.MockEnvironment());

            String normalizedPath = "/internal/knowledge/workflow-files/upload";
            byte[] payload = "{\"workflowId\":\"wf_ctx\",\"base64\":\"dGVzdA==\"}".getBytes(StandardCharsets.UTF_8);
            HttpHeaders headers = signedHeaders("POST", normalizedPath,
                    InternalServiceAuthHeaders.CALLER_CONTROL,
                    KnowledgeInternalAuthFilter.SOURCE_EPHEMERAL_FILE,
                    "control-workflow-file", UUID.randomUUID().toString(), payload);

            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/ai" + normalizedPath);
            request.setContextPath("/ai");
            request.setContent(payload);
            headers.forEach((name, values) -> values.forEach(v -> request.addHeader(name, v)));

            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(request, response, chain);

            assertEquals(200, response.getStatus());
            assertNotNull(chain.getRequest());
            assertArrayEquals(payload, chain.getRequest().getInputStream().readAllBytes());
        }
    }

    private static HttpHeaders signedHeaders(String method,
                                             String normalizedPath,
                                             String caller,
                                             String source,
                                             String userId,
                                             String nonce,
                                             byte[] body) {
        String timestamp = String.valueOf(System.currentTimeMillis());
        String bodySha = InternalServiceHmac.bodySha256Hex(body);
        String canonical = InternalServiceHmac.canonical(
                method, normalizedPath, caller, source, "default", userId, timestamp, nonce, bodySha);
        HttpHeaders headers = new HttpHeaders();
        headers.add(InternalServiceAuthHeaders.CALLER, caller);
        headers.add(InternalServiceAuthHeaders.TIMESTAMP, timestamp);
        headers.add(InternalServiceAuthHeaders.NONCE, nonce);
        headers.add(InternalServiceAuthHeaders.IDENTITY_SOURCE, source);
        headers.add(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, "default");
        headers.add(InternalServiceAuthHeaders.IDENTITY_USER_ID, userId);
        headers.add(InternalServiceAuthHeaders.BODY_SHA256, bodySha);
        headers.add(InternalServiceAuthHeaders.SIGNATURE, InternalServiceHmac.sign(SECRET, canonical));
        return headers;
    }
}
