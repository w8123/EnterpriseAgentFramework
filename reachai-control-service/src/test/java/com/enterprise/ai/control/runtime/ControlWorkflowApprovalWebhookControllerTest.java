package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ControlWorkflowApprovalWebhookControllerTest {

    @Test
    void signsForwardHopWithWorkflowApiKeyAndStripsInternalHeaders() throws Exception {
        InternalServiceAuthSigner signer = new InternalServiceAuthSigner("test-internal-secret");
        RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
        ObjectMapper objectMapper = new ObjectMapper();
        ControlWorkflowApprovalWebhookController controller =
                new ControlWorkflowApprovalWebhookController(signer, runtime, objectMapper);

        when(runtime.decideWorkflowApprovalByWebhook(eq("int_abc_1"), any(), any()))
                .thenReturn(ResponseEntity.ok(Map.of("status", "APPROVED", "decision", "approved")));

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/webhooks/approvals/int_abc_1");
        req.setContent("{\"decision\":\"approve\"}".getBytes(StandardCharsets.UTF_8));
        req.addHeader("X-ReachAI-Timestamp", "1730000000");
        req.addHeader("X-ReachAI-Signature", "sha256=abc");
        req.addHeader("X-ReachAI-Internal-Caller", "spoofed");
        req.addHeader("Cookie", "sid=secret");

        ResponseEntity<Object> response = controller.receive(req, "int_abc_1");
        assertEquals(200, response.getStatusCode().value());

        @SuppressWarnings("unchecked")
        var headersCaptor = org.mockito.ArgumentCaptor.forClass((Class<Map<String, String>>) (Class<?>) Map.class);
        var bodyCaptor = org.mockito.ArgumentCaptor.forClass(byte[].class);
        verify(runtime).decideWorkflowApprovalByWebhook(eq("int_abc_1"), headersCaptor.capture(), bodyCaptor.capture());

        Map<String, String> signedHeaders = headersCaptor.getValue();
        assertEquals(InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY,
                signedHeaders.get(InternalServiceAuthHeaders.IDENTITY_SOURCE));
        assertEquals("wf-approval:int_abc_1",
                signedHeaders.get(InternalServiceAuthHeaders.IDENTITY_USER_ID));

        String forwardedBody = new String(bodyCaptor.getValue(), StandardCharsets.UTF_8);
        assertTrue(forwardedBody.contains("x-reachai-signature"));
        assertFalse(forwardedBody.contains("spoofed"));
        assertFalse(forwardedBody.contains("sid=secret"));

        // Reject query secret
        MockHttpServletRequest badQuery = new MockHttpServletRequest("POST", "/api/v1/webhooks/approvals/int_abc_1");
        badQuery.setQueryString("secret=leak");
        assertThrows(ResponseStatusException.class, () -> controller.receive(badQuery, "int_abc_1"));
    }
}
