package com.enterprise.ai.runtime.client.capability;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import feign.RequestTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.FeignClient;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeCapabilityInternalAuthFeignConfigTest {

    private static final String SECRET = "runtime-capability-lookup-secret-32b";

    @Test
    void bindsRuntimeCapabilityCatalogFeignClientToSigningConfiguration() {
        FeignClient annotation = RuntimeCapabilityCatalogFeignClient.class.getAnnotation(FeignClient.class);
        assertArrayEquals(
                new Class<?>[] {RuntimeCapabilityInternalAuthFeignConfig.class},
                annotation.configuration());
    }

    @Test
    void signsUnsignedRuntimeGetLookupsWithCanonicalDecodedPathAndLeavesAlreadySignedCallsUntouched() {
        RuntimeCapabilityInternalAuthSigner signer = new RuntimeCapabilityInternalAuthSigner(SECRET);

        RequestTemplate toolLookup = template("GET", "/internal/capability/tools/bzjs20%3Ateam.memory.resolve");
        RequestTemplate projectByCode = template("GET", "/internal/capability/projects/orders");
        RequestTemplate projectTools = template("GET", "/internal/capability/projects/by-id/7/tools");
        RequestTemplate readiness = template("GET", "/internal/capability/projects/by-id/7/readiness-facts");

        for (RequestTemplate tpl : List.of(toolLookup, projectByCode, projectTools, readiness)) {
            RuntimeCapabilityInternalAuthFeignConfig.signIfUnsignedLookup(tpl, signer);
            assertEquals(List.of(InternalServiceAuthHeaders.CALLER_RUNTIME),
                    List.copyOf(tpl.headers().get(InternalServiceAuthHeaders.CALLER)));
            assertEquals(List.of(InternalServiceAuthHeaders.IDENTITY_SOURCE_RUNTIME_UNTRUSTED),
                    List.copyOf(tpl.headers().get(InternalServiceAuthHeaders.IDENTITY_SOURCE)));
            assertTrue(tpl.headers().containsKey(InternalServiceAuthHeaders.SIGNATURE));
        }

        String ts = header(toolLookup, InternalServiceAuthHeaders.TIMESTAMP);
        String nonce = header(toolLookup, InternalServiceAuthHeaders.NONCE);
        String sha = header(toolLookup, InternalServiceAuthHeaders.BODY_SHA256);
        String expectedSig = InternalServiceHmac.sign(SECRET, InternalServiceHmac.canonical(
                "GET", "/internal/capability/tools/bzjs20:team.memory.resolve",
                InternalServiceAuthHeaders.CALLER_RUNTIME,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_RUNTIME_UNTRUSTED,
                "", "", ts, nonce, sha));
        assertEquals(expectedSig, header(toolLookup, InternalServiceAuthHeaders.SIGNATURE));

        // Pre-signed requests keep their original signature untouched
        RequestTemplate preSigned = template("GET", "/internal/capability/projects/by-id/7");
        preSigned.header(InternalServiceAuthHeaders.SIGNATURE, "existing-sig");
        RuntimeCapabilityInternalAuthFeignConfig.signIfUnsignedLookup(preSigned, signer);
        assertEquals(List.of("existing-sig"),
                List.copyOf(preSigned.headers().get(InternalServiceAuthHeaders.SIGNATURE)));

        // Health endpoint is not signed
        RequestTemplate health = template("GET", "/internal/capability/health");
        RuntimeCapabilityInternalAuthFeignConfig.signIfUnsignedLookup(health, signer);
        assertFalse(health.headers().containsKey(InternalServiceAuthHeaders.SIGNATURE));
    }

    private static String header(RequestTemplate template, String name) {
        return template.headers().get(name).iterator().next();
    }

    private static RequestTemplate template(String method, String uri) {
        RequestTemplate tpl = new RequestTemplate();
        tpl.method(method);
        tpl.uri(uri);
        return tpl;
    }
}
