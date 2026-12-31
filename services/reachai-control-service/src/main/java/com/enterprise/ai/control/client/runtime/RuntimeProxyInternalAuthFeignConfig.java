package com.enterprise.ai.control.client.runtime;

import com.enterprise.ai.common.workflow.TraceWorkflowCandidateDrafts;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.control.internalauth.InternalServiceAuthRequestAttributes;
import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Signs Control → Runtime management Feign calls that do not already carry explicit
 * per-call HMAC headers, forwarding the server-attested platform session actor.
 */
public class RuntimeProxyInternalAuthFeignConfig {

    @Bean
    RequestInterceptor runtimeProxyInternalAuthInterceptor(InternalServiceAuthSigner signer) {
        return template -> signIfUnsigned(template, signer);
    }

    static void signIfUnsigned(RequestTemplate template, InternalServiceAuthSigner signer) {
        if (template == null) return;
        if (TraceWorkflowCandidateDrafts.PATH.equals(template.path())) {
            signTraceCandidate(template, signer);
            return;
        }
        if (signer == null || !signer.secretConfigured()) return;
        boolean alreadySigned = template.headers() != null
                && template.headers().keySet().stream()
                .anyMatch(InternalServiceAuthHeaders.SIGNATURE::equalsIgnoreCase);
        if (alreadySigned) {
            return;
        }
        String actorId = currentPlatformSessionActorId();
        if (actorId == null) {
            return;
        }
        String method = template.method() == null ? "GET" : template.method().trim().toUpperCase(java.util.Locale.ROOT);
        String path = normalizePath(template.path());
        byte[] body = template.body() == null ? new byte[0] : template.body();
        signer.sign(method, path, InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, actorId, body)
                .forEach((name, value) -> {
                    template.removeHeader(name);
                    template.header(name, value);
                });
    }

    // This one task-owned command may run without a personal session. Never infer its identity from the request.
    private static void signTraceCandidate(RequestTemplate template, InternalServiceAuthSigner signer) {
        if (!"POST".equals(template.method()) || !template.queries().isEmpty()
                || template.headers().keySet().stream().anyMatch(name ->
                        name.regionMatches(true, 0, "X-ReachAI-Internal-", 0, "X-ReachAI-Internal-".length()))) {
            throw new IllegalArgumentException("Invalid workflow candidate draft request");
        }
        byte[] body = template.body();
        if (body == null || body.length == 0 || signer == null || !signer.secretConfigured()) {
            throw new IllegalStateException("Workflow candidate drafts require a signed request body");
        }
        signer.sign("POST", TraceWorkflowCandidateDrafts.PATH,
                        InternalServiceAuthHeaders.IDENTITY_SOURCE_TRACE_WORKFLOW_CANDIDATE,
                        "default", InternalServiceAuthHeaders.CALLER_CONTROL, body)
                .forEach(template::header);
    }

    private static String normalizePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "";
        }
        int query = rawPath.indexOf('?');
        String path = query >= 0 ? rawPath.substring(0, query) : rawPath;
        return path.endsWith("/") && path.length() > 1 ? path.substring(0, path.length() - 1) : path;
    }

    private static String currentPlatformSessionActorId() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return null;
        }
        HttpServletRequest request = attributes.getRequest();
        Object candidate = request == null
                ? null
                : request.getAttribute(InternalServiceAuthRequestAttributes.PLATFORM_SESSION_ACTOR_ID);
        return candidate instanceof String actorId && !actorId.isBlank() ? actorId : null;
    }
}
