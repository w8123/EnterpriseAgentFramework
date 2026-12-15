package com.enterprise.ai.internalauth;

import com.enterprise.ai.common.internalauth.InternalHttpPathCanonicalizer;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.common.internalauth.InternalServiceSecretRing;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.MultipartConfigElement;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Unified fail-closed HMAC + anti-replay gate for all {@code /internal/knowledge/**} endpoints.
 * Any route under {@code /internal/knowledge} that does not match an explicit caller/source rule is rejected (401).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 18)
public class KnowledgeInternalAuthFilter extends OncePerRequestFilter {

    public static final String INTERNAL_ROOT = "/internal/knowledge";
    public static final String CONSOLE_PREFIX = "/internal/knowledge/console";
    public static final String BIZ_INDEX_CONSOLE_PREFIX = "/internal/knowledge/console/biz-index";
    public static final String DOCUMENT_IMPORT_PREFIX = "/internal/knowledge/console/document-import";
    public static final String CATALOG_PREFIX = "/internal/knowledge/console/catalog";
    public static final String PROJECT_INGRESS_PREFIX = "/internal/knowledge/project-ingress/projects";
    public static final String PERSONAL_MEMORY_PREFIX = "/internal/knowledge/personal-memories";
    public static final String WORKFLOW_WRITE_PREFIX = "/internal/knowledge/workflow-write";
    public static final String DOCUMENTS_PREFIX = "/internal/knowledge/documents";
    public static final String WORKFLOW_FILES_PREFIX = "/internal/knowledge/workflow-files";
    public static final String RETRIEVAL_QUERY_PATH = "/internal/knowledge/retrieval/query";

    public static final String SOURCE_MEMORY_INDEXER = "MEMORY_INDEXER";
    public static final String SOURCE_WORKFLOW_WRITE = "WORKFLOW_KNOWLEDGE_WRITE";
    public static final String SOURCE_WORKFLOW_RETRIEVAL = "WORKFLOW_KNOWLEDGE_RETRIEVAL";
    public static final String SOURCE_DOCUMENT_PARSE = "WORKFLOW_DOCUMENT_PARSE";
    public static final String SOURCE_EPHEMERAL_FILE = "WORKFLOW_EPHEMERAL_FILE";

    public static final String VERIFIED_TENANT_ATTRIBUTE = "reachai.knowledge.console.verified-tenant";
    public static final String VERIFIED_ACTOR_ATTRIBUTE = "reachai.knowledge.console.verified-actor";
    public static final String VERIFIED_PROJECT_ATTRIBUTE = "reachai.knowledge.project-ingress.verified-project";
    public static final String VERIFIED_CREDENTIAL_ATTRIBUTE = "reachai.knowledge.project-ingress.verified-credential";

    public static final long DEFAULT_JSON_MAX_BODY_BYTES = 1_048_576L;
    public static final long WORKFLOW_DOCUMENT_MAX_BODY_BYTES = 18L * 1024L * 1024L;

    private final List<String> verificationSecrets;
    private final long skewMillis;
    private final long consoleMaxBodyBytes;
    private final long projectIngressMaxBodyBytes;
    private final KnowledgeInternalNonceStore nonceStore;
    private final ObjectMapper objectMapper;
    private MultipartConfigElement multipartConfig;

    @Autowired(required = false)
    public void configureMultipart(MultipartConfigElement config) {
        this.multipartConfig = config;
    }

    @Autowired
    public KnowledgeInternalAuthFilter(
            @Value("${reachai.internal.service-secret:${REACHAI_INTERNAL_SERVICE_SECRET:}}") String secret,
            @Value("${reachai.internal.accepted-service-secrets:${REACHAI_INTERNAL_SERVICE_ACCEPTED_SECRETS:}}")
            String acceptedServiceSecrets,
            @Value("${reachai.internal.auth.skew-seconds:300}") long skewSeconds,
            @Value("${reachai.knowledge.console-ingress.max-body-bytes:104857600}") long consoleMaxBodyBytes,
            @Value("${reachai.knowledge.project-ingress.max-body-bytes:10485760}") long projectIngressMaxBodyBytes,
            KnowledgeInternalNonceStore nonceStore,
            ObjectMapper objectMapper,
            @Nullable Environment environment) {
        this.verificationSecrets = InternalServiceSecretRing.accepted(secret, acceptedServiceSecrets);
        if (isProduction(environment)) {
            InternalServiceSecretRing.requireStrong(secret, verificationSecrets);
        }
        this.skewMillis = Math.max(1, skewSeconds) * 1000L;
        this.consoleMaxBodyBytes = Math.max(0, consoleMaxBodyBytes);
        this.projectIngressMaxBodyBytes = Math.max(0, projectIngressMaxBodyBytes);
        this.nonceStore = nonceStore;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
    }

    public KnowledgeInternalAuthFilter(String secret,
                                       String acceptedServiceSecrets,
                                       long skewSeconds,
                                       long maxBodyBytes,
                                       KnowledgeInternalNonceStore nonceStore) {
        this(secret, acceptedServiceSecrets, skewSeconds, maxBodyBytes, maxBodyBytes,
                nonceStore, new ObjectMapper(), null);
    }

    public KnowledgeInternalAuthFilter(String secret,
                                       String acceptedServiceSecrets,
                                       long skewSeconds,
                                       KnowledgeInternalNonceStore nonceStore,
                                       ObjectMapper objectMapper,
                                       @Nullable Environment environment) {
        this(secret, acceptedServiceSecrets, skewSeconds, DEFAULT_JSON_MAX_BODY_BYTES, DEFAULT_JSON_MAX_BODY_BYTES,
                nonceStore, objectMapper, environment);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = normalizedPath(request);
        if (InternalHttpPathCanonicalizer.isMalformedPath(path)) {
            return false;
        }
        return !matchesPrefix(path, INTERNAL_ROOT);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = normalizedPath(request);
        if (InternalHttpPathCanonicalizer.isMalformedPath(path)) {
            reject(response, HttpServletResponse.SC_UNAUTHORIZED,
                    "KNOWLEDGE_INTERNAL_AUTH_REQUIRED",
                    "internal service authentication failed");
            return;
        }
        RouteFamily family = classify(path);
        if (family == null) {
            reject(response, HttpServletResponse.SC_UNAUTHORIZED,
                    "KNOWLEDGE_INTERNAL_AUTH_REQUIRED",
                    "internal service authentication failed");
            return;
        }
        long maxBytes = maxBodyBytesFor(family);
        try (KnowledgeReplayableBodyRequest cached = KnowledgeReplayableBodyRequest.capture(
                request, maxBytes, KnowledgeReplayableBodyRequest.DEFAULT_MEMORY_THRESHOLD_BYTES)) {
            VerifiedOutcome outcome = verify(cached, path, family);
            if (outcome == null) {
                reject(response, HttpServletResponse.SC_UNAUTHORIZED,
                        family.unauthorizedCode,
                        "internal service authentication failed");
                return;
            }
            if (outcome.consoleTenant != null) {
                cached.setAttribute(VERIFIED_TENANT_ATTRIBUTE, outcome.consoleTenant);
                cached.setAttribute(VERIFIED_ACTOR_ATTRIBUTE, outcome.consoleActor);
            }
            if (outcome.projectCode != null) {
                cached.setAttribute(VERIFIED_PROJECT_ATTRIBUTE, outcome.projectCode);
                cached.setAttribute(VERIFIED_CREDENTIAL_ATTRIBUTE, outcome.credentialActor);
            }
            cached.configureMultipart(multipartConfig);
            filterChain.doFilter(cached, response);
        } catch (KnowledgeReplayableBodyRequest.BodyTooLargeException tooLarge) {
            int status = family.return413OnTooLarge
                    ? HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE
                    : HttpServletResponse.SC_UNAUTHORIZED;
            reject(response, status,
                    family.tooLargeCode,
                    "signed request body exceeds the configured limit");
        }
    }

    private VerifiedOutcome verify(KnowledgeReplayableBodyRequest request, String path, RouteFamily family)
            throws IOException {
        if (verificationSecrets.isEmpty() || nonceStore == null) {
            return null;
        }
        String caller = normalized(request.getHeader(InternalServiceAuthHeaders.CALLER));
        String rawSource = request.getHeader(InternalServiceAuthHeaders.IDENTITY_SOURCE);
        String source = normalized(rawSource).toUpperCase(Locale.ROOT);
        String rawTenant = request.getHeader(InternalServiceAuthHeaders.IDENTITY_TENANT_ID);
        String tenant = rawTenant == null ? null : rawTenant.trim();
        String rawActor = request.getHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID);
        String actor = rawActor == null ? null : rawActor.trim();
        String timestamp = normalized(request.getHeader(InternalServiceAuthHeaders.TIMESTAMP));
        String nonce = normalized(request.getHeader(InternalServiceAuthHeaders.NONCE));
        String suppliedDigest = normalized(request.getHeader(InternalServiceAuthHeaders.BODY_SHA256));
        String signature = normalized(request.getHeader(InternalServiceAuthHeaders.SIGNATURE));

        if (!StringUtils.hasText(caller)
                || !StringUtils.hasText(source)
                || !StringUtils.hasText(timestamp)
                || !StringUtils.hasText(nonce)
                || suppliedDigest.length() != 64
                || signature.length() != 64
                || timestamp.length() > 20
                || nonce.length() > 128) {
            return null;
        }

        if (!validateFamilyHeaders(request.getMethod(), path, family, caller, source, tenant, actor)) {
            return null;
        }

        long requestMillis;
        try {
            requestMillis = Long.parseLong(timestamp);
        } catch (NumberFormatException invalid) {
            return null;
        }
        if (Math.abs(System.currentTimeMillis() - requestMillis) > skewMillis) {
            return null;
        }

        String actualDigest = request.bodySha256();
        if (!InternalServiceHmac.digestEqualsConstantTime(actualDigest, suppliedDigest)) {
            return null;
        }

        String canonical = tenant != null
                ? InternalServiceHmac.canonical(
                        request.getMethod(), path, caller, source, tenant, actor, timestamp, nonce, actualDigest)
                : InternalServiceHmac.canonical(
                        request.getMethod(), path, caller, source, actor, timestamp, nonce, actualDigest);
        if (!InternalServiceHmac.verifyAnyConstantTime(verificationSecrets, canonical, signature)) {
            return null;
        }

        if (family == RouteFamily.PERSONAL_MEMORY) {
            byte[] bodyBytes = request.getInputStream().readAllBytes();
            if (!ownerMatchesBody(path, tenant, actor, bodyBytes)) {
                return null;
            }
        }

        if (!nonceStore.tryConsume(caller, nonce, Duration.ofMillis(2 * skewMillis))) {
            return null;
        }

        return switch (family) {
            case CONSOLE -> new VerifiedOutcome(tenant, actor, null, null);
            case PROJECT_INGRESS -> new VerifiedOutcome(null, null, tenant, actor);
            default -> new VerifiedOutcome(null, null, null, null);
        };
    }

    private static boolean validateFamilyHeaders(String method,
                                                 String path,
                                                 RouteFamily family,
                                                 String caller,
                                                 String source,
                                                 @Nullable String tenant,
                                                 @Nullable String actor) {
        return switch (family) {
            case CONSOLE -> InternalServiceAuthHeaders.CALLER_CONTROL.equals(caller)
                    && InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION.equals(source)
                    && StringUtils.hasText(tenant) && tenant.length() <= 96
                    && StringUtils.hasText(actor) && actor.length() <= 128;
            case PROJECT_INGRESS -> InternalServiceAuthHeaders.CALLER_CONTROL.equals(caller)
                    && InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL.equals(source)
                    && tenant != null && tenant.matches("[a-z0-9][a-z0-9_-]{0,95}")
                    && actor != null && actor.matches("credential:[1-9][0-9]{0,18}")
                    && (path.startsWith(PROJECT_INGRESS_PREFIX + "/" + tenant + "/biz-index/")
                        || ("POST".equalsIgnoreCase(method)
                            && (path.equals(PROJECT_INGRESS_PREFIX + "/" + tenant + "/knowledge/search")
                                || path.equals(PROJECT_INGRESS_PREFIX + "/" + tenant + "/knowledge/resolve"))));
            case PERSONAL_MEMORY -> InternalServiceAuthHeaders.CALLER_CONTROL.equals(caller)
                    && SOURCE_MEMORY_INDEXER.equals(source)
                    && StringUtils.hasText(tenant) && tenant.length() <= 96
                    && StringUtils.hasText(actor) && actor.length() <= 256;
            case WORKFLOW_WRITE -> InternalServiceAuthHeaders.CALLER_RUNTIME.equals(caller)
                    && SOURCE_WORKFLOW_WRITE.equals(source)
                    && StringUtils.hasText(tenant) && tenant.length() <= 96
                    && actor != null && actor.length() <= 256;
            case WORKFLOW_DOCUMENTS -> InternalServiceAuthHeaders.CALLER_RUNTIME.equals(caller)
                    && SOURCE_DOCUMENT_PARSE.equals(source)
                    && validOptionalTenant(tenant)
                    && actor != null && actor.length() <= 256;
            case WORKFLOW_FILES -> (InternalServiceAuthHeaders.CALLER_CONTROL.equals(caller)
                        || InternalServiceAuthHeaders.CALLER_RUNTIME.equals(caller))
                    && SOURCE_EPHEMERAL_FILE.equals(source)
                    && validOptionalTenant(tenant)
                    && actor != null && actor.length() <= 256;
            case WORKFLOW_RETRIEVAL -> "POST".equalsIgnoreCase(method)
                    && RETRIEVAL_QUERY_PATH.equals(path)
                    && InternalServiceAuthHeaders.CALLER_RUNTIME.equals(caller)
                    && SOURCE_WORKFLOW_RETRIEVAL.equals(source)
                    && validOptionalTenant(tenant)
                    && actor != null && actor.length() <= 256;
        };
    }

    private static boolean validOptionalTenant(@Nullable String tenant) {
        return tenant == null || (StringUtils.hasText(tenant) && tenant.length() <= 96);
    }

    private boolean ownerMatchesBody(String path, String tenant, String userId, byte[] body) {
        try {
            JsonNode request = objectMapper.readTree(body);
            JsonNode owner = request;
            if (path.endsWith("/events")) {
                JsonNode payloadJson = request == null ? null : request.get("payloadJson");
                if (payloadJson == null || !payloadJson.isTextual()) {
                    return false;
                }
                owner = objectMapper.readTree(payloadJson.asText());
            }
            return owner != null
                    && tenant.equals(owner.path("tenantId").asText())
                    && userId.equals(owner.path("runtimeUserId").asText());
        } catch (Exception invalidBody) {
            return false;
        }
    }

    private static RouteFamily classify(String path) {
        if (matchesPrefix(path, CONSOLE_PREFIX)) {
            return RouteFamily.CONSOLE;
        }
        if (path.startsWith(PROJECT_INGRESS_PREFIX + "/")) {
            return RouteFamily.PROJECT_INGRESS;
        }
        if (path.startsWith(PERSONAL_MEMORY_PREFIX + "/")) {
            return RouteFamily.PERSONAL_MEMORY;
        }
        if (matchesPrefix(path, WORKFLOW_WRITE_PREFIX)) {
            return RouteFamily.WORKFLOW_WRITE;
        }
        if (matchesPrefix(path, DOCUMENTS_PREFIX)) {
            return RouteFamily.WORKFLOW_DOCUMENTS;
        }
        if (matchesPrefix(path, WORKFLOW_FILES_PREFIX)) {
            return RouteFamily.WORKFLOW_FILES;
        }
        if (RETRIEVAL_QUERY_PATH.equals(path)) {
            return RouteFamily.WORKFLOW_RETRIEVAL;
        }
        return null;
    }

    private long maxBodyBytesFor(RouteFamily family) {
        return switch (family) {
            case CONSOLE -> consoleMaxBodyBytes;
            case PROJECT_INGRESS -> projectIngressMaxBodyBytes;
            case WORKFLOW_DOCUMENTS, WORKFLOW_FILES -> WORKFLOW_DOCUMENT_MAX_BODY_BYTES;
            case PERSONAL_MEMORY, WORKFLOW_WRITE, WORKFLOW_RETRIEVAL -> DEFAULT_JSON_MAX_BODY_BYTES;
        };
    }

    public static String normalizedPath(HttpServletRequest request) {
        return InternalHttpPathCanonicalizer.canonicalize(request, "/ai");
    }

    private static String normalized(String value) {
        return value == null ? "" : value.trim();
    }

    private static boolean matchesPrefix(String path, String prefix) {
        return prefix.equals(path) || path.startsWith(prefix + "/");
    }

    private static boolean isProduction(@Nullable Environment environment) {
        return environment != null && Arrays.stream(environment.getActiveProfiles())
                .map(profile -> profile.trim().toLowerCase(Locale.ROOT))
                .anyMatch(profile -> "prod".equals(profile) || "production".equals(profile));
    }

    private static void reject(HttpServletResponse response,
                               int status,
                               String code,
                               String message) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        response.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"" + message + "\"}");
    }

    private enum RouteFamily {
        CONSOLE("KNOWLEDGE_CONSOLE_INTERNAL_AUTH_REQUIRED", "KNOWLEDGE_CONSOLE_REQUEST_TOO_LARGE", true),
        PROJECT_INGRESS("KNOWLEDGE_PROJECT_INGRESS_INTERNAL_AUTH_REQUIRED", "KNOWLEDGE_PROJECT_INGRESS_REQUEST_TOO_LARGE", true),
        PERSONAL_MEMORY("KNOWLEDGE_PERSONAL_MEMORY_INTERNAL_AUTH_REQUIRED", "KNOWLEDGE_PERSONAL_MEMORY_REQUEST_TOO_LARGE", false),
        WORKFLOW_WRITE("KNOWLEDGE_WORKFLOW_WRITE_AUTH_REQUIRED", "KNOWLEDGE_WORKFLOW_WRITE_REQUEST_TOO_LARGE", false),
        WORKFLOW_DOCUMENTS("KNOWLEDGE_WORKFLOW_INTERNAL_AUTH_REQUIRED", "KNOWLEDGE_WORKFLOW_REQUEST_TOO_LARGE", false),
        WORKFLOW_FILES("KNOWLEDGE_WORKFLOW_INTERNAL_AUTH_REQUIRED", "KNOWLEDGE_WORKFLOW_REQUEST_TOO_LARGE", false),
        WORKFLOW_RETRIEVAL("KNOWLEDGE_RETRIEVAL_INTERNAL_AUTH_REQUIRED", "KNOWLEDGE_RETRIEVAL_REQUEST_TOO_LARGE", false);

        private final String unauthorizedCode;
        private final String tooLargeCode;
        private final boolean return413OnTooLarge;

        RouteFamily(String unauthorizedCode, String tooLargeCode, boolean return413OnTooLarge) {
            this.unauthorizedCode = unauthorizedCode;
            this.tooLargeCode = tooLargeCode;
            this.return413OnTooLarge = return413OnTooLarge;
        }
    }

    private record VerifiedOutcome(
            @Nullable String consoleTenant,
            @Nullable String consoleActor,
            @Nullable String projectCode,
            @Nullable String credentialActor) {
    }
}
