package com.enterprise.ai.runtime.client.capability;

import com.enterprise.ai.common.internalauth.InternalHttpPathCanonicalizer;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;

import java.net.URI;

/**
 * Ensures Runtime → Capability read-only Feign catalog/project/tool lookups carry
 * internal service HMAC headers when not already explicitly signed per call.
 */
public class RuntimeCapabilityInternalAuthFeignConfig {

    @Bean
    RequestInterceptor runtimeCapabilityInternalAuthInterceptor(
            ObjectProvider<RuntimeCapabilityInternalAuthSigner> signerProvider) {
        return template -> signIfUnsignedLookup(template, signerProvider.getIfAvailable());
    }

    static void signIfUnsignedLookup(RequestTemplate template, RuntimeCapabilityInternalAuthSigner signer) {
        if (template == null || signer == null || !signer.secretConfigured()) {
            return;
        }
        if (!"GET".equalsIgnoreCase(template.method())) {
            return;
        }
        boolean alreadySigned = template.headers() != null
                && template.headers().keySet().stream()
                .anyMatch(InternalServiceAuthHeaders.SIGNATURE::equalsIgnoreCase);
        if (alreadySigned) {
            return;
        }
        String path = canonicalPath(template.url());
        if (path == null || InternalHttpPathCanonicalizer.isMalformedPath(path)
                || !path.startsWith("/internal/capability/")
                || "/internal/capability/health".equals(path)) {
            return;
        }
        signer.signServiceGet(path).forEach((name, value) -> {
            template.removeHeader(name);
            template.header(name, value);
        });
    }

    static String canonicalPath(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return null;
        }
        String path = rawUrl.startsWith("http://") || rawUrl.startsWith("https://")
                ? URI.create(rawUrl).getRawPath()
                : rawUrl;
        int query = path.indexOf('?');
        String withoutQuery = query >= 0 ? path.substring(0, query) : path;
        return InternalHttpPathCanonicalizer.canonicalizePath(withoutQuery);
    }
}
