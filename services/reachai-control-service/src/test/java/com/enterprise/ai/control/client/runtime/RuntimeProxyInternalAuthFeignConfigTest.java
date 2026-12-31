package com.enterprise.ai.control.client.runtime;

import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.internalauth.InternalServiceAuthRequestAttributes;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.Feign;
import feign.Request;
import feign.Response;
import feign.RequestTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.http.ResponseEntity;

import static com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders.*;
import static org.junit.jupiter.api.Assertions.*;

class RuntimeProxyInternalAuthFeignConfigTest {
    private static final String DRAFT = "/internal/runtime/runops/workflow-candidates/drafts";
    private static final String SECRET = "test-control-candidate-signing-only";
    private static final byte[] BODY = "{ \"name\" : \"候选草稿\", \"taskId\" : \"t-3\" }\n".getBytes(StandardCharsets.UTF_8);
    private final InternalServiceAuthSigner signer = new InternalServiceAuthSigner(SECRET);

    private static RequestTemplate request(String path) {
        return new RequestTemplate().method(Request.HttpMethod.POST).uri(path).body(BODY, StandardCharsets.UTF_8);
    }

    private static String header(RequestTemplate template, String name) {
        var values = template.headers().get(name);
        assertNotNull(values, name);
        assertEquals(1, values.size(), name);
        return values.iterator().next();
    }

    @Test
    void signsTheEncodedDraftBytesWithTheControlServiceIdentityWithoutAUser() {
        var template = request(DRAFT);
        new RuntimeProxyInternalAuthFeignConfig().runtimeProxyInternalAuthInterceptor(signer).apply(template);
        assertArrayEquals(BODY, template.body());
        assertEquals(CALLER_CONTROL, header(template, CALLER));
        assertEquals(IDENTITY_SOURCE_TRACE_WORKFLOW_CANDIDATE, header(template, IDENTITY_SOURCE));
        assertEquals("default", header(template, IDENTITY_TENANT_ID));
        assertEquals(CALLER_CONTROL, header(template, IDENTITY_USER_ID));
        String digest = InternalServiceHmac.bodySha256Hex(BODY);
        assertEquals(digest, header(template, BODY_SHA256));
        String canonical = InternalServiceHmac.canonical("POST", DRAFT, CALLER_CONTROL,
                IDENTITY_SOURCE_TRACE_WORKFLOW_CANDIDATE, "default", CALLER_CONTROL,
                header(template, TIMESTAMP), header(template, NONCE), digest);
        assertEquals(InternalServiceHmac.sign(SECRET, canonical), header(template, SIGNATURE));
    }

    @Test
    void actualFeignMappingSignsTheBytesDeliveredToTheTransport() throws Exception {
        var json = new ObjectMapper();
        var captured = new AtomicReference<Request>();
        var client = Feign.builder().contract(new SpringMvcContract())
                .encoder((value, type, template) -> template.body(json.valueToTree(value).toString().getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8))
                .requestInterceptor(new RuntimeProxyInternalAuthFeignConfig().runtimeProxyInternalAuthInterceptor(signer))
                .client((request, options) -> {
                    captured.set(request);
                    return Response.builder().request(request).status(200).reason("OK").headers(Map.of())
                            .body("{}", StandardCharsets.UTF_8).build();
                })
                .decoder((response, type) -> ResponseEntity.ok(Map.of()))
                .target(RuntimeProxyClient.class, "http://runtime.invalid");
        var payload = Map.<String, Object>of("taskId", "t-3", "projectCode", "orders", "name", "候选");
        client.createTraceWorkflowCandidateDraft(payload);
        var sent = captured.get();
        assertEquals("http://runtime.invalid" + DRAFT, sent.url());
        assertEquals(Request.HttpMethod.POST, sent.httpMethod());
        assertEquals(json.valueToTree(payload), json.readTree(sent.body()));
        assertEquals(InternalServiceHmac.bodySha256Hex(sent.body()), sent.headers().get(BODY_SHA256).iterator().next());
        assertEquals(IDENTITY_SOURCE_TRACE_WORKFLOW_CANDIDATE, sent.headers().get(IDENTITY_SOURCE).iterator().next());
        assertEquals(CALLER_CONTROL, sent.headers().get(IDENTITY_USER_ID).iterator().next());
    }

    @Test
    void rejectsCallerSuppliedIdentityUnsignedBodyAndOtherOperations() {
        for (String name : new String[]{SIGNATURE, IDENTITY_SOURCE, IDENTITY_USER_ID, IDENTITY_TENANT_ID, CALLER}) {
            var fake = request(DRAFT).header(name.toLowerCase(java.util.Locale.ROOT), "forged");
            assertThrows(IllegalArgumentException.class,
                    () -> RuntimeProxyInternalAuthFeignConfig.signIfUnsigned(fake, signer));
        }
        assertThrows(IllegalArgumentException.class, () -> RuntimeProxyInternalAuthFeignConfig.signIfUnsigned(
                request(DRAFT).method(Request.HttpMethod.GET), signer));
        assertThrows(IllegalArgumentException.class, () -> RuntimeProxyInternalAuthFeignConfig.signIfUnsigned(
                request(DRAFT).query("tenant", "other"), signer));
        assertThrows(IllegalStateException.class, () -> RuntimeProxyInternalAuthFeignConfig.signIfUnsigned(
                request(DRAFT), new InternalServiceAuthSigner("")));
        assertThrows(IllegalStateException.class, () -> RuntimeProxyInternalAuthFeignConfig.signIfUnsigned(
                new RequestTemplate().method(Request.HttpMethod.POST).uri(DRAFT), signer));
    }

    @Test
    void unrelatedCallsNeverInheritTheServiceIdentity() {
        var other = request(DRAFT + "/another");
        RuntimeProxyInternalAuthFeignConfig.signIfUnsigned(other, signer);
        assertFalse(other.headers().containsKey(SIGNATURE));
        var original = RequestContextHolder.getRequestAttributes();
        try {
            var request = new MockHttpServletRequest();
            request.setAttribute(InternalServiceAuthRequestAttributes.PLATFORM_SESSION_ACTOR_ID, "43");
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
            RuntimeProxyInternalAuthFeignConfig.signIfUnsigned(other, signer);
            assertEquals(IDENTITY_SOURCE_PLATFORM_SESSION, header(other, IDENTITY_SOURCE));
            assertEquals("43", header(other, IDENTITY_USER_ID));
            var draft = request(DRAFT);
            RuntimeProxyInternalAuthFeignConfig.signIfUnsigned(draft, signer);
            assertEquals(CALLER_CONTROL, header(draft, IDENTITY_USER_ID));
        } finally {
            RequestContextHolder.setRequestAttributes(original);
        }
    }
}
