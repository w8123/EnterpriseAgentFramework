package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkflowExternalApiControllerTest {

    private WorkflowExternalApiAccessService accessService;
    private InternalServiceAuthSigner signer;
    private RuntimeProxyClient runtime;
    private RuntimeAgentStreamProxy streamProxy;
    private PlatformAuthAuditService audit;
    private WorkflowExternalApiController controller;

    @BeforeEach
    void setUp() {
        accessService = mock(WorkflowExternalApiAccessService.class);
        signer = mock(InternalServiceAuthSigner.class);
        runtime = mock(RuntimeProxyClient.class);
        streamProxy = mock(RuntimeAgentStreamProxy.class);
        audit = mock(PlatformAuthAuditService.class);
        controller = new WorkflowExternalApiController(
                accessService, signer, runtime, streamProxy, audit, new ObjectMapper(),
                new WorkflowExternalApiRateLimiter(60, java.time.Clock.systemUTC()));
    }

    @Test
    void acceptsBearerSecretAndSignsRuntimeWithWorkflowApiKeyDomain() throws Exception {
        String secret = "rwk_" + "a".repeat(64);
        when(accessService.authenticate("wf_1", secret)).thenReturn(
                new WorkflowExternalApiAccessService.VerifiedAccess("wf_1", 10L, "erp-demo", "wfk_test", null));
        when(signer.sign(eq("POST"), eq("/internal/runtime/external-workflows/wf_1/run"),
                eq(InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY),
                eq("erp-demo"), eq("wf-api:wf_1"), any())).thenReturn(Map.of("X-Test", "1"));
        when(runtime.runExternalWorkflow(eq("wf_1"), any(), any()))
                .thenReturn(ResponseEntity.ok(Map.of("executionId", "wfe_1", "status", "COMPLETED")));

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/workflows/wf_1/run");
        req.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + secret);
        req.setContent("{\"inputs\":{\"sku\":\"A1\"},\"versionId\":5}".getBytes(StandardCharsets.UTF_8));

        var res = controller.run(req, "wf_1");
        assertEquals(HttpStatus.OK, res.getStatusCode());
        assertEquals(200, res.getBody().getCode());
        verify(runtime).runExternalWorkflow(eq("wf_1"), eq(Map.of("X-Test", "1")), any());
    }

    @Test
    void acceptsCustomHeaderSecretAndEmptyBodyForGlobalWorkflow() throws Exception {
        String secret = "rwk_" + "b".repeat(64);
        when(accessService.authenticate("wf_global", secret)).thenReturn(
                new WorkflowExternalApiAccessService.VerifiedAccess("wf_global", null, null, "wfk_test", null));
        when(signer.sign(eq("POST"), eq("/internal/runtime/external-workflows/wf_global/start"),
                eq(InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY),
                eq("__global__"), eq("wf-api:wf_global"), any())).thenReturn(Map.of("X-Test", "1"));
        when(runtime.startExternalWorkflow(eq("wf_global"), any(), any()))
                .thenReturn(ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("executionId", "wfe_2")));

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/workflows/wf_global/start");
        req.addHeader(WorkflowExternalApiController.SECRET_HEADER, secret);

        var res = controller.start(req, "wf_global");
        assertEquals(HttpStatus.ACCEPTED, res.getStatusCode());
    }

    @Test
    void rejectsQueryParamsMismatchedDualHeadersAndUnknownBodyFields() {
        MockHttpServletRequest queryReq = new MockHttpServletRequest("POST", "/api/v1/workflows/wf_1/run");
        queryReq.setQueryString("secret=abc");
        ResponseStatusException queryEx = assertThrows(ResponseStatusException.class,
                () -> controller.run(queryReq, "wf_1"));
        assertEquals(HttpStatus.BAD_REQUEST, queryEx.getStatusCode());

        MockHttpServletRequest mismatchReq = new MockHttpServletRequest("POST", "/api/v1/workflows/wf_1/run");
        mismatchReq.addHeader(HttpHeaders.AUTHORIZATION, "Bearer rwk_" + "a".repeat(64));
        mismatchReq.addHeader(WorkflowExternalApiController.SECRET_HEADER, "rwk_" + "b".repeat(64));
        ResponseStatusException mismatchEx = assertThrows(ResponseStatusException.class,
                () -> controller.run(mismatchReq, "wf_1"));
        assertEquals(HttpStatus.UNAUTHORIZED, mismatchEx.getStatusCode());

        String secret = "rwk_" + "c".repeat(64);
        when(accessService.authenticate("wf_1", secret)).thenReturn(
                new WorkflowExternalApiAccessService.VerifiedAccess("wf_1", 10L, "erp-demo", "wfk_test", null));
        MockHttpServletRequest badFieldReq = new MockHttpServletRequest("POST", "/api/v1/workflows/wf_1/run");
        badFieldReq.addHeader(WorkflowExternalApiController.SECRET_HEADER, secret);
        badFieldReq.setContent("{\"workflowId\":\"wf_other\"}".getBytes(StandardCharsets.UTF_8));
        ResponseStatusException badFieldEx = assertThrows(ResponseStatusException.class,
                () -> controller.run(badFieldReq, "wf_1"));
        assertEquals(HttpStatus.BAD_REQUEST, badFieldEx.getStatusCode());
    }

    @Test
    void servesParametersAndTraceAndEnforcesPerWorkflowRateLimit() throws Exception {
        String secret = "rwk_" + "d".repeat(64);
        when(accessService.authenticate("wf_1", secret)).thenReturn(
                new WorkflowExternalApiAccessService.VerifiedAccess("wf_1", 10L, "erp-demo", "wfk_test", null));
        when(signer.sign(eq("GET"), eq("/internal/runtime/external-workflows/wf_1/parameters"),
                eq(InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY),
                eq("erp-demo"), eq("wf-api:wf_1"), any())).thenReturn(Map.of("X-Test", "1"));
        when(runtime.getExternalWorkflowParameters(eq("wf_1"), any()))
                .thenReturn(ResponseEntity.ok(Map.of("workflowId", "wf_1", "fields", java.util.List.of())));

        MockHttpServletRequest paramsReq = new MockHttpServletRequest("GET", "/api/v1/workflows/wf_1/parameters");
        paramsReq.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + secret);
        var paramsRes = controller.getParameters(paramsReq, "wf_1");
        assertEquals(HttpStatus.OK, paramsRes.getStatusCode());
        verify(runtime).getExternalWorkflowParameters(eq("wf_1"), eq(Map.of("X-Test", "1")));

        when(signer.sign(eq("GET"), eq("/internal/runtime/external-workflows/wf_1/executions/wfe_1/trace"),
                eq(InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY),
                eq("erp-demo"), eq("wf-api:wf_1"), any())).thenReturn(Map.of("X-Trace", "1"));
        when(runtime.getExternalWorkflowExecutionTrace(eq("wf_1"), eq("wfe_1"), any()))
                .thenReturn(ResponseEntity.ok(Map.of("executionId", "wfe_1", "resourceSpans", java.util.List.of())));

        MockHttpServletRequest traceReq = new MockHttpServletRequest("GET", "/api/v1/workflows/wf_1/executions/wfe_1/trace");
        traceReq.addHeader(WorkflowExternalApiController.SECRET_HEADER, secret);
        var traceRes = controller.getExecutionTrace(traceReq, "wf_1", "wfe_1");
        assertEquals(HttpStatus.OK, traceRes.getStatusCode());
        verify(runtime).getExternalWorkflowExecutionTrace(eq("wf_1"), eq("wfe_1"), eq(Map.of("X-Trace", "1")));

        // Rate limit: 1 call per minute
        WorkflowExternalApiRateLimiter strictLimiter = new WorkflowExternalApiRateLimiter(
                1, java.time.Clock.fixed(java.time.Instant.parse("2026-12-06T00:00:00Z"), java.time.ZoneOffset.UTC));
        WorkflowExternalApiController limitedController = new WorkflowExternalApiController(
                accessService, signer, runtime, streamProxy, audit, new ObjectMapper(), strictLimiter);
        when(signer.sign(eq("POST"), eq("/internal/runtime/external-workflows/wf_1/run"),
                eq(InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY),
                eq("erp-demo"), eq("wf-api:wf_1"), any())).thenReturn(Map.of("X-Run", "1"));
        when(runtime.runExternalWorkflow(eq("wf_1"), any(), any()))
                .thenReturn(ResponseEntity.ok(Map.of("executionId", "wfe_1")));

        MockHttpServletRequest firstRun = new MockHttpServletRequest("POST", "/api/v1/workflows/wf_1/run");
        firstRun.addHeader(WorkflowExternalApiController.SECRET_HEADER, secret);
        assertEquals(HttpStatus.OK, limitedController.run(firstRun, "wf_1").getStatusCode());

        MockHttpServletRequest secondRun = new MockHttpServletRequest("POST", "/api/v1/workflows/wf_1/run");
        secondRun.addHeader(WorkflowExternalApiController.SECRET_HEADER, secret);
        WorkflowExternalApiController.RateLimitExceededException rateEx = assertThrows(
                WorkflowExternalApiController.RateLimitExceededException.class,
                () -> limitedController.run(secondRun, "wf_1"));
        var rateResp = limitedController.handleRateLimitException(rateEx);
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, rateResp.getStatusCode());
        assertEquals("60", rateResp.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
    }

    @Test
    void uploadsMultipartFileToKnowledgeArtifactStoreAndReturnsFileRef() throws Exception {
        String secret = "rwk_" + "e".repeat(64);
        when(accessService.authenticate("wf_1", secret)).thenReturn(
                new WorkflowExternalApiAccessService.VerifiedAccess("wf_1", 10L, "erp-demo", "wfk_test", null));
        var fileClient = mock(com.enterprise.ai.control.client.knowledge.KnowledgeWorkflowFileClient.class);
        when(fileClient.upload(any())).thenReturn(com.enterprise.ai.common.dto.ApiResult.ok(Map.of(
                "fileId", "wff_0123456789abcdef0123456789abcdef",
                "fileRef", "reachai-file://wff_0123456789abcdef0123456789abcdef",
                "fileName", "invoice.pdf",
                "contentType", "application/pdf",
                "sizeBytes", 12)));
        controller.setWorkflowFileClient(fileClient);

        MockHttpServletRequest uploadReq = new MockHttpServletRequest("POST", "/api/v1/workflows/wf_1/files/upload");
        uploadReq.addHeader(WorkflowExternalApiController.SECRET_HEADER, secret);
        var multipart = new org.springframework.mock.web.MockMultipartFile(
                "file", "invoice.pdf", "application/pdf", "%PDF-1.7 txt".getBytes(StandardCharsets.UTF_8));

        var resp = controller.uploadFile(uploadReq, "wf_1", multipart);
        assertEquals(HttpStatus.OK, resp.getStatusCode());
        assertEquals(200, resp.getBody().getCode());
        verify(fileClient).upload(any());
    }

    @Test
    void enforcesPerKeyRateLimitBucketAndQuotaOverride() throws Exception {
        String key1Secret = "rwk_" + "1".repeat(64);
        String key2Secret = "rwk_" + "2".repeat(64);
        when(accessService.authenticate("wf_1", key1Secret)).thenReturn(
                new WorkflowExternalApiAccessService.VerifiedAccess("wf_1", 10L, "erp-demo", "wfk_key1", 1));
        when(accessService.authenticate("wf_1", key2Secret)).thenReturn(
                new WorkflowExternalApiAccessService.VerifiedAccess("wf_1", 10L, "erp-demo", "wfk_key2", 2));
        when(signer.sign(eq("POST"), eq("/internal/runtime/external-workflows/wf_1/run"),
                eq(InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY),
                eq("erp-demo"), eq("wf-api:wf_1"), any())).thenReturn(Map.of("X-Run", "1"));
        when(runtime.runExternalWorkflow(eq("wf_1"), any(), any()))
                .thenReturn(ResponseEntity.ok(Map.of("executionId", "wfe_1")));

        WorkflowExternalApiRateLimiter limiter = new WorkflowExternalApiRateLimiter(
                60, java.time.Clock.fixed(java.time.Instant.parse("2026-12-06T00:00:00Z"), java.time.ZoneOffset.UTC));
        WorkflowExternalApiController limited = new WorkflowExternalApiController(
                accessService, signer, runtime, streamProxy, audit, new ObjectMapper(), limiter);

        MockHttpServletRequest r1 = new MockHttpServletRequest("POST", "/api/v1/workflows/wf_1/run");
        r1.addHeader(WorkflowExternalApiController.SECRET_HEADER, key1Secret);
        assertEquals(HttpStatus.OK, limited.run(r1, "wf_1").getStatusCode());

        // Key 1 hits its custom 1/min cap
        MockHttpServletRequest r2 = new MockHttpServletRequest("POST", "/api/v1/workflows/wf_1/run");
        r2.addHeader(WorkflowExternalApiController.SECRET_HEADER, key1Secret);
        assertThrows(WorkflowExternalApiController.RateLimitExceededException.class, () -> limited.run(r2, "wf_1"));

        // Key 2 has its own bucket and 2/min cap, so both calls succeed
        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest rk2 = new MockHttpServletRequest("POST", "/api/v1/workflows/wf_1/run");
            rk2.addHeader(WorkflowExternalApiController.SECRET_HEADER, key2Secret);
            assertEquals(HttpStatus.OK, limited.run(rk2, "wf_1").getStatusCode());
        }
    }

    @Test
    void blocksIntranetLoopbackAndMetadataCallbackUrlsAtControlBoundary() throws Exception {
        String secret = "rwk_" + "f".repeat(64);
        when(accessService.authenticate("wf_1", secret)).thenReturn(
                new WorkflowExternalApiAccessService.VerifiedAccess("wf_1", 10L, "erp-demo", "wfk_test", null));
        controller.setHostResolver(host -> switch (host) {
            case "intranet.erp.example" -> new java.net.InetAddress[]{
                    java.net.InetAddress.getByAddress(new byte[]{10, 0, 1, 25})
            };
            case "hooks.public.example" -> new java.net.InetAddress[]{
                    java.net.InetAddress.getByAddress(new byte[]{93, (byte) 184, (byte) 216, 34})
            };
            default -> java.net.InetAddress.getAllByName(host);
        });

        for (String blockedUrl : java.util.List.of(
                "http://127.0.0.1:8080/internal-hook",
                "http://localhost:8080/internal-hook",
                "http://10.0.0.8:9000/hook",
                "http://192.168.1.50/hook",
                "http://169.254.169.254/latest/meta-data",
                "https://intranet.erp.example/callback")) {
            MockHttpServletRequest badRun = new MockHttpServletRequest("POST", "/api/v1/workflows/wf_1/run");
            badRun.addHeader(WorkflowExternalApiController.SECRET_HEADER, secret);
            badRun.setContent(("{\"callbackUrl\":\"" + blockedUrl + "\"}").getBytes(StandardCharsets.UTF_8));
            ResponseStatusException exRun = assertThrows(ResponseStatusException.class,
                    () -> controller.run(badRun, "wf_1"), "Must reject " + blockedUrl);
            assertEquals(HttpStatus.BAD_REQUEST, exRun.getStatusCode());

            MockHttpServletRequest badStart = new MockHttpServletRequest("POST", "/api/v1/workflows/wf_1/start");
            badStart.addHeader(WorkflowExternalApiController.SECRET_HEADER, secret);
            badStart.setContent(("{\"callbackUrl\":\"" + blockedUrl + "\"}").getBytes(StandardCharsets.UTF_8));
            ResponseStatusException exStart = assertThrows(ResponseStatusException.class,
                    () -> controller.start(badStart, "wf_1"), "Must reject " + blockedUrl);
            assertEquals(HttpStatus.BAD_REQUEST, exStart.getStatusCode());
        }
        org.mockito.Mockito.verifyNoInteractions(runtime);

        when(signer.sign(eq("POST"), eq("/internal/runtime/external-workflows/wf_1/start"),
                eq(InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY),
                eq("erp-demo"), eq("wf-api:wf_1"), any())).thenReturn(Map.of("X-Start", "1"));
        when(runtime.startExternalWorkflow(eq("wf_1"), any(), any()))
                .thenReturn(ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("executionId", "wfe_ok")));

        MockHttpServletRequest publicStart = new MockHttpServletRequest("POST", "/api/v1/workflows/wf_1/start");
        publicStart.addHeader(WorkflowExternalApiController.SECRET_HEADER, secret);
        publicStart.setContent("{\"callbackUrl\":\"https://hooks.public.example/webhook\"}".getBytes(StandardCharsets.UTF_8));
        assertEquals(HttpStatus.ACCEPTED, controller.start(publicStart, "wf_1").getStatusCode());
    }
}
