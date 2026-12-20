package com.enterprise.ai.control.client.knowledge;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import feign.Request;
import feign.RequestTemplate;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Collection;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KnowledgeWorkflowFileAuthFeignConfigTest {

    @Test
    void signsWorkflowFileUploadStrippingServletContextPrefix() {
        String secret = "control-knowledge-secret-0123456789abcdef0123456789abcdef";
        var config = new KnowledgeWorkflowFileAuthFeignConfig();
        var interceptor = config.knowledgeWorkflowFileAuthInterceptor(secret);

        byte[] payload = "{\"workflowId\":\"wf_1\",\"base64\":\"dGVzdA==\"}".getBytes(StandardCharsets.UTF_8);
        RequestTemplate template = new RequestTemplate();
        template.method(Request.HttpMethod.POST);
        template.uri("/ai/internal/knowledge/workflow-files/upload");
        template.body(payload, StandardCharsets.UTF_8);

        interceptor.apply(template);

        assertEquals(InternalServiceAuthHeaders.CALLER_CONTROL, firstHeader(template, InternalServiceAuthHeaders.CALLER));
        assertEquals("WORKFLOW_EPHEMERAL_FILE", firstHeader(template, InternalServiceAuthHeaders.IDENTITY_SOURCE));
        assertEquals("default", firstHeader(template, InternalServiceAuthHeaders.IDENTITY_TENANT_ID));
        assertEquals("control-workflow-file", firstHeader(template, InternalServiceAuthHeaders.IDENTITY_USER_ID));

        String timestamp = firstHeader(template, InternalServiceAuthHeaders.TIMESTAMP);
        String nonce = firstHeader(template, InternalServiceAuthHeaders.NONCE);
        String bodySha = firstHeader(template, InternalServiceAuthHeaders.BODY_SHA256);
        String signature = firstHeader(template, InternalServiceAuthHeaders.SIGNATURE);
        assertNotNull(timestamp);
        assertNotNull(nonce);
        assertEquals(InternalServiceHmac.bodySha256Hex(payload), bodySha);

        String expectedCanonical = InternalServiceHmac.canonical(
                "POST",
                "/internal/knowledge/workflow-files/upload",
                InternalServiceAuthHeaders.CALLER_CONTROL,
                "WORKFLOW_EPHEMERAL_FILE",
                "default",
                "control-workflow-file",
                timestamp,
                nonce,
                bodySha);
        assertTrue(InternalServiceHmac.verifyConstantTime(secret, expectedCanonical, signature));
    }

    private static String firstHeader(RequestTemplate template, String name) {
        Collection<String> values = template.headers().get(name);
        return values == null || values.isEmpty() ? null : values.iterator().next();
    }
}
