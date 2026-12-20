package com.enterprise.ai.capability.catalog.httpapi;

import com.enterprise.ai.capability.internalauth.CapabilityInternalAuthProperties;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.util.StringUtils;

import java.util.UUID;

/**
 * Signs Capability → Runtime internal HTTP egress allowlist reads using the shared internal HMAC secret.
 */
public class CapabilityRuntimeInternalAuthFeignConfig {

    @Bean
    RequestInterceptor capabilityRuntimeInternalAuthInterceptor(CapabilityInternalAuthProperties properties) {
        return template -> sign(template, properties);
    }

    static void sign(RequestTemplate template, CapabilityInternalAuthProperties properties) {
        if (template == null || properties == null || !StringUtils.hasText(properties.serviceSecret())) {
            return;
        }
        String path = normalizePath(template.path());
        String method = template.method() == null ? "GET" : template.method().trim().toUpperCase(java.util.Locale.ROOT);
        byte[] body = template.body() == null ? new byte[0] : template.body();
        String timestamp = String.valueOf(System.currentTimeMillis());
        String nonce = UUID.randomUUID().toString();
        String source = InternalServiceAuthHeaders.IDENTITY_SOURCE_RUNTIME_TENANT_TRUSTED;
        String tenantId = "default";
        String userId = "capability-service";
        String bodySha256 = InternalServiceHmac.bodySha256Hex(body);
        String canonical = InternalServiceHmac.canonical(
                method, path, InternalServiceAuthHeaders.CALLER_CAPABILITY,
                source, tenantId, userId, timestamp, nonce, bodySha256);
        String signature = InternalServiceHmac.sign(properties.serviceSecret(), canonical);
        template.removeHeader(InternalServiceAuthHeaders.CALLER);
        template.removeHeader(InternalServiceAuthHeaders.TIMESTAMP);
        template.removeHeader(InternalServiceAuthHeaders.NONCE);
        template.removeHeader(InternalServiceAuthHeaders.IDENTITY_SOURCE);
        template.removeHeader(InternalServiceAuthHeaders.IDENTITY_TENANT_ID);
        template.removeHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID);
        template.removeHeader(InternalServiceAuthHeaders.BODY_SHA256);
        template.removeHeader(InternalServiceAuthHeaders.SIGNATURE);
        template.header(InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_CAPABILITY);
        template.header(InternalServiceAuthHeaders.TIMESTAMP, timestamp);
        template.header(InternalServiceAuthHeaders.NONCE, nonce);
        template.header(InternalServiceAuthHeaders.IDENTITY_SOURCE, source);
        template.header(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, tenantId);
        template.header(InternalServiceAuthHeaders.IDENTITY_USER_ID, userId);
        template.header(InternalServiceAuthHeaders.BODY_SHA256, bodySha256);
        template.header(InternalServiceAuthHeaders.SIGNATURE, signature);
    }

    private static String normalizePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "";
        }
        int query = rawPath.indexOf('?');
        String path = query >= 0 ? rawPath.substring(0, query) : rawPath;
        return path.endsWith("/") && path.length() > 1 ? path.substring(0, path.length() - 1) : path;
    }
}
