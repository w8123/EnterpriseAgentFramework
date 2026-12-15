package com.enterprise.ai.control.client.capability;

import com.enterprise.ai.common.internalauth.InternalHttpPathCanonicalizer;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.internalauth.InternalServiceAuthRequestAttributes;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.net.URI;
import java.util.Locale;

/**
 * Signs Control → Capability {@code /internal/capability/**} Feign calls with the
 * server-attested platform session actor when present, or the Control service actor
 * {@code control-service} for AI Coding, Embed, MCP, and background calls.
 */
public class CapabilityProjectOnboardingFeignConfig {

    static final String INTERNAL_CAPABILITY_PREFIX = "/internal/capability/";
    static final String INTERNAL_CAPABILITY_HEALTH_PATH = "/internal/capability/health";
    static final String CONTROL_SERVICE_ACTOR_ID = "control-service";

    @Bean
    RequestInterceptor capabilityProjectOnboardingInternalAuthInterceptor(InternalServiceAuthSigner signer) {
        return template -> signCapabilityInternalRequest(template, signer);
    }

    static void signProjectByIdRead(RequestTemplate template, InternalServiceAuthSigner signer) {
        signCapabilityInternalRequest(template, signer);
    }

    static void signCapabilityInternalRequest(RequestTemplate template, InternalServiceAuthSigner signer) {
        if (template == null || signer == null || !signer.secretConfigured()) {
            return;
        }
        boolean alreadySigned = template.headers() != null
                && template.headers().keySet().stream()
                .anyMatch(InternalServiceAuthHeaders.SIGNATURE::equalsIgnoreCase);
        if (alreadySigned) {
            return;
        }
        String path = canonicalPath(template);
        if (path == null || InternalHttpPathCanonicalizer.isMalformedPath(path)
                || !path.startsWith(INTERNAL_CAPABILITY_PREFIX)) {
            return;
        }
        String method = template.method() == null
                ? "GET" : template.method().trim().toUpperCase(Locale.ROOT);
        if ("GET".equals(method) && INTERNAL_CAPABILITY_HEALTH_PATH.equals(path)) {
            return;
        }
        String actorId = currentPlatformSessionActorId();
        if (actorId == null) {
            actorId = CONTROL_SERVICE_ACTOR_ID;
        }
        byte[] body = template.body() == null ? new byte[0] : template.body();
        signer.sign(method, path, InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, actorId, body)
                .forEach((name, value) -> {
                    template.removeHeader(name);
                    template.header(name, value);
                });
    }

    private static String canonicalPath(RequestTemplate template) {
        String rawUrl = template.url();
        if (rawUrl == null || rawUrl.isBlank()) {
            rawUrl = template.path();
        }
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

    private static String currentPlatformSessionActorId() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return null;
        }
        HttpServletRequest request = attributes.getRequest();
        Object candidate = request == null
                ? null
                : request.getAttribute(InternalServiceAuthRequestAttributes.PLATFORM_SESSION_ACTOR_ID);
        return candidate instanceof String actorId && !actorId.isBlank() ? actorId.trim() : null;
    }
}
