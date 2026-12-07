package com.enterprise.ai.internal;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.common.internalauth.InternalServiceSecretRing;
import com.enterprise.ai.internalauth.KnowledgeInternalNonceStore;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/**
 * Fail-closed HMAC + anti-replay gate for Knowledge workflow internal endpoints:
 * <ul>
 *   <li>{@code /internal/knowledge/documents/**} — Runtime {@code DOCUMENT_EXTRACT} ephemeral parse</li>
 *   <li>{@code /internal/knowledge/workflow-files/**} — Control/Runtime workflow ephemeral files</li>
 * </ul>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 22)
public class KnowledgeWorkflowInternalAuthFilter extends OncePerRequestFilter {

    public static final String DOCUMENTS_PREFIX = "/internal/knowledge/documents";
    public static final String WORKFLOW_FILES_PREFIX = "/internal/knowledge/workflow-files";
    public static final String SOURCE_DOCUMENT_PARSE = "WORKFLOW_DOCUMENT_PARSE";
    public static final String SOURCE_EPHEMERAL_FILE = "WORKFLOW_EPHEMERAL_FILE";
    public static final int MAX_BODY = 18 * 1024 * 1024;

    private final List<String> verificationSecrets;
    private final long skewMillis;
    private final KnowledgeInternalNonceStore nonceStore;

    @Autowired
    public KnowledgeWorkflowInternalAuthFilter(
            @Value("${reachai.internal.service-secret:${REACHAI_INTERNAL_SERVICE_SECRET:}}") String secret,
            @Value("${reachai.internal.accepted-service-secrets:${REACHAI_INTERNAL_SERVICE_ACCEPTED_SECRETS:}}")
            String acceptedServiceSecrets,
            @Value("${reachai.internal.auth.skew-seconds:300}") long skewSeconds,
            KnowledgeInternalNonceStore nonceStore) {
        this.verificationSecrets = InternalServiceSecretRing.accepted(secret, acceptedServiceSecrets);
        this.skewMillis = Math.max(1, skewSeconds) * 1000L;
        this.nonceStore = nonceStore;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = normalizedPath(request);
        return !matchesPrefix(path, DOCUMENTS_PREFIX) && !matchesPrefix(path, WORKFLOW_FILES_PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = normalizedPath(request);
        HeaderClaims claims = parseAndValidateHeaders(request, path);
        if (claims == null) {
            rejectUnauthorized(response);
            return;
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        if (body.length > MAX_BODY || !verifySignatureAndNonce(request.getMethod(), path, claims, body)) {
            rejectUnauthorized(response);
            return;
        }
        chain.doFilter(new CachedRequest(request, body), response);
    }

    private HeaderClaims parseAndValidateHeaders(HttpServletRequest request, String path) {
        if (verificationSecrets.isEmpty() || nonceStore == null) {
            return null;
        }
        String caller = request.getHeader(InternalServiceAuthHeaders.CALLER);
        String source = request.getHeader(InternalServiceAuthHeaders.IDENTITY_SOURCE);
        String tenant = request.getHeader(InternalServiceAuthHeaders.IDENTITY_TENANT_ID);
        String userId = request.getHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID);
        String timestamp = request.getHeader(InternalServiceAuthHeaders.TIMESTAMP);
        String nonce = request.getHeader(InternalServiceAuthHeaders.NONCE);
        String digest = request.getHeader(InternalServiceAuthHeaders.BODY_SHA256);
        String signature = request.getHeader(InternalServiceAuthHeaders.SIGNATURE);

        if (!isAuthorizedRouteCaller(path, caller, source)
                || userId == null
                || !StringUtils.hasText(timestamp)
                || !StringUtils.hasText(nonce)
                || !StringUtils.hasText(digest)
                || !StringUtils.hasText(signature)) {
            return null;
        }
        if (tenant != null && (!StringUtils.hasText(tenant) || tenant.length() > 96)) {
            return null;
        }
        if (userId.length() > 256 || nonce.length() > 128
                || timestamp.length() > 20 || digest.length() != 64 || signature.length() != 64) {
            return null;
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp);
        } catch (NumberFormatException ex) {
            return null;
        }
        if (Math.abs(System.currentTimeMillis() - ts) > skewMillis) {
            return null;
        }
        return new HeaderClaims(caller, source, tenant, userId, timestamp, nonce, digest, signature);
    }

    private boolean verifySignatureAndNonce(String method, String path, HeaderClaims claims, byte[] body) {
        String actual = InternalServiceHmac.bodySha256Hex(body);
        if (!InternalServiceHmac.digestEqualsConstantTime(actual, claims.digest())) {
            return false;
        }
        String canonical = claims.tenant() != null
                ? InternalServiceHmac.canonical(
                        method, path, claims.caller(), claims.source(), claims.tenant(),
                        claims.userId(), claims.timestamp(), claims.nonce(), actual)
                : InternalServiceHmac.canonical(
                        method, path, claims.caller(), claims.source(),
                        claims.userId(), claims.timestamp(), claims.nonce(), actual);
        if (!InternalServiceHmac.verifyAnyConstantTime(verificationSecrets, canonical, claims.signature())) {
            return false;
        }
        return nonceStore.tryConsume(claims.caller(), claims.nonce(), Duration.ofMillis(2 * skewMillis));
    }

    private static boolean isAuthorizedRouteCaller(String path, String caller, String source) {
        if (matchesPrefix(path, DOCUMENTS_PREFIX)) {
            return InternalServiceAuthHeaders.CALLER_RUNTIME.equals(caller)
                    && SOURCE_DOCUMENT_PARSE.equals(source);
        }
        if (matchesPrefix(path, WORKFLOW_FILES_PREFIX)) {
            return (InternalServiceAuthHeaders.CALLER_CONTROL.equals(caller)
                    || InternalServiceAuthHeaders.CALLER_RUNTIME.equals(caller))
                    && SOURCE_EPHEMERAL_FILE.equals(source);
        }
        return false;
    }

    private static boolean matchesPrefix(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    static String normalizedPath(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path == null) {
            return "";
        }
        String context = request.getContextPath();
        if (StringUtils.hasText(context) && path.startsWith(context)) {
            path = path.substring(context.length());
        } else if (path.startsWith("/ai/")) {
            path = path.substring(3);
        }
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }

    private static void rejectUnauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"code\":\"KNOWLEDGE_WORKFLOW_INTERNAL_AUTH_REQUIRED\"}");
    }

    private record HeaderClaims(
            String caller,
            String source,
            String tenant,
            String userId,
            String timestamp,
            String nonce,
            String digest,
            String signature) {
    }

    private static final class CachedRequest extends HttpServletRequestWrapper {
        private final byte[] body;

        private CachedRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream source = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override public boolean isFinished() { return source.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) { }
                @Override public int read() { return source.read(); }
                @Override public int read(byte[] b, int off, int len) { return source.read(b, off, len); }
            };
        }
    }
}
