package com.enterprise.ai.control.client.capability;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.control.internalauth.InternalServiceAuthRequestAttributes;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import feign.RequestTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CapabilityProjectOnboardingFeignConfigTest {

    private static final String SECRET = "test-internal-service-secret-32b";

    @AfterEach
    void clearRequestContext() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void bindsTheProjectOnboardingClientToItsDedicatedSigningConfiguration() {
        FeignClient annotation = CapabilityProjectOnboardingClient.class.getAnnotation(FeignClient.class);

        assertArrayEquals(new Class<?>[] {CapabilityProjectOnboardingFeignConfig.class}, annotation.configuration());
    }

    @Test
    void signsInternalCapabilityRequestsWithServerAttestedPlatformIdentityWhenPresent() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(InternalServiceAuthRequestAttributes.PLATFORM_SESSION_ACTOR_ID, "7");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        RequestTemplate template = requestTemplate("GET", "/internal/capability/projects/by-id/7/onboarding");

        CapabilityProjectOnboardingFeignConfig.signCapabilityInternalRequest(
                template, new InternalServiceAuthSigner(SECRET));

        assertEquals(List.of(InternalServiceAuthHeaders.CALLER_CONTROL),
                List.copyOf(template.headers().get(InternalServiceAuthHeaders.CALLER)));
        assertEquals(List.of("7"),
                List.copyOf(template.headers().get(InternalServiceAuthHeaders.IDENTITY_USER_ID)));
        assertTrue(template.headers().containsKey(InternalServiceAuthHeaders.SIGNATURE));
    }

    @Test
    void signsBackgroundAiCodingAndEmbedInternalRequestsWithControlServiceActorAndCanonicalPath() {
        InternalServiceAuthSigner signer = new InternalServiceAuthSigner(SECRET);
        CapabilityInternalAuthFeignInterceptor globalInterceptor = new CapabilityInternalAuthFeignInterceptor(signer);

        RequestTemplate onboarding = requestTemplate("GET", "/internal/capability/projects/by-id/7/onboarding");
        RequestTemplate toolLookup = requestTemplate("GET", "/internal/capability/tools/bzjs20%3Ateam.memory.resolve");
        RequestTemplate embedUpdate = requestTemplate("PUT", "/internal/capability/embed/credentials/9/policy");
        byte[] putBody = "{\"status\":\"ACTIVE\"}".getBytes(StandardCharsets.UTF_8);
        embedUpdate.body(putBody, StandardCharsets.UTF_8);

        globalInterceptor.apply(onboarding);
        globalInterceptor.apply(toolLookup);
        globalInterceptor.apply(embedUpdate);

        for (RequestTemplate signed : List.of(onboarding, toolLookup, embedUpdate)) {
            assertEquals(List.of("control-service"),
                    List.copyOf(signed.headers().get(InternalServiceAuthHeaders.IDENTITY_USER_ID)));
            assertTrue(signed.headers().containsKey(InternalServiceAuthHeaders.SIGNATURE));
        }

        // Verify canonical decoded path is signed for percent-encoded qualifiedName
        String ts = templateHeader(toolLookup, InternalServiceAuthHeaders.TIMESTAMP);
        String nonce = templateHeader(toolLookup, InternalServiceAuthHeaders.NONCE);
        String sha = templateHeader(toolLookup, InternalServiceAuthHeaders.BODY_SHA256);
        String expectedSig = InternalServiceHmac.sign(SECRET, InternalServiceHmac.canonical(
                "GET", "/internal/capability/tools/bzjs20:team.memory.resolve",
                InternalServiceAuthHeaders.CALLER_CONTROL,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                "control-service", ts, nonce, sha));
        assertEquals(expectedSig, templateHeader(toolLookup, InternalServiceAuthHeaders.SIGNATURE));

        // Public SDK registry routes and liveness health check stay untouched
        RequestTemplate publicRegistry = requestTemplate("POST", "/api/registry/projects/register");
        RequestTemplate health = requestTemplate("GET", "/internal/capability/health");
        globalInterceptor.apply(publicRegistry);
        globalInterceptor.apply(health);
        assertFalse(publicRegistry.headers().containsKey(InternalServiceAuthHeaders.SIGNATURE));
        assertFalse(health.headers().containsKey(InternalServiceAuthHeaders.SIGNATURE));
    }

    private static String templateHeader(RequestTemplate template, String name) {
        return template.headers().get(name).iterator().next();
    }

    private static RequestTemplate requestTemplate(String method, String path) {
        RequestTemplate template = new RequestTemplate();
        template.method(method);
        template.uri(path);
        return template;
    }
}
