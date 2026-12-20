package com.enterprise.ai.capability.internalauth;

import com.enterprise.ai.common.internalauth.InternalHttpPathCanonicalizer;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class CapabilityInternalAuthFilter extends OncePerRequestFilter {

    static final String INTERNAL_CAPABILITY_ROOT = "/internal/capability";
    static final String INTERNAL_HEALTH_PATH = "/internal/capability/health";
    static final String ENROLLMENT_PATH = "/internal/capability/registry/enrollments";
    static final String PROJECT_REQUEST_VERIFICATION_PATH =
            "/internal/capability/registry/project-requests/verify";
    static final String PROJECTS_PREFIX = "/internal/capability/projects/";
    static final String PROJECT_LOOKUP_PREFIX = "/internal/capability/projects/by-id/";
    static final String TOOL_EXECUTION_PREFIX = "/internal/capability/tools/";
    static final String TOOL_EXECUTION_SUFFIX = "/execute";
    static final String CAPABILITY_INVOCATION_PATH = "/internal/capability/invocations";
    static final String CAPABILITY_CATALOG_PATH = "/api/tools";
    static final String CAPABILITY_CATALOG_ITEM_PREFIX = "/api/tools/";
    static final String BUSINESS_METHOD_CATALOG_PATH = "/internal/capability/business-methods";
    static final String BUSINESS_METHOD_CATALOG_ITEM_PREFIX = "/internal/capability/business-methods/";
    static final String HTTP_API_CATALOG_PATH = "/internal/capability/http-apis";
    static final String HTTP_API_CATALOG_ITEM_PREFIX = HTTP_API_CATALOG_PATH + "/";
    private static final String REGISTRY_PREFIX = "/api/registry/";

    private final CapabilityInternalAuthVerifier verifier;
    private final CapabilityInternalAuthProperties properties;

    public CapabilityInternalAuthFilter(CapabilityInternalAuthVerifier verifier,
                                        CapabilityInternalAuthProperties properties) {
        this.verifier = verifier;
        this.properties = properties;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = normalizePath(request);
        if (InternalHttpPathCanonicalizer.isMalformedPath(path)) {
            return false;
        }
        if ("GET".equalsIgnoreCase(request.getMethod()) && INTERNAL_HEALTH_PATH.equals(path)) {
            return true;
        }
        if (isInternalCapabilityPath(path)) {
            return false;
        }
        return !isCapabilityCatalogReadPath(path)
                && !isApiMarketPath(path)
                && !isCapabilityReviewManagementPath(path);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String initialPath = normalizePath(request);
        if (InternalHttpPathCanonicalizer.isMalformedPath(initialPath)) {
            unauthorized(response);
            return;
        }
        byte[] body;
        try {
            body = CapabilityCachedBodyHttpServletRequest.readCapped(request, properties.maxBodyBytes());
        } catch (IOException tooLarge) {
            unauthorized(response);
            return;
        }
        CapabilityCachedBodyHttpServletRequest cached = new CapabilityCachedBodyHttpServletRequest(request, body);
        String path = normalizePath(cached);
        CapabilityVerifiedInternalServiceAuth verified;
        if (PROJECT_REQUEST_VERIFICATION_PATH.equals(path)) {
            verified = verifier.verifyProjectRequestVerification(cached.getMethod(), path,
                    cached.getHeader(InternalServiceAuthHeaders.CALLER),
                    cached.getHeader(InternalServiceAuthHeaders.IDENTITY_SOURCE),
                    cached.getHeader(InternalServiceAuthHeaders.IDENTITY_TENANT_ID),
                    cached.getHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID),
                    cached.getHeader(InternalServiceAuthHeaders.TIMESTAMP),
                    cached.getHeader(InternalServiceAuthHeaders.NONCE),
                    cached.getHeader(InternalServiceAuthHeaders.BODY_SHA256),
                    cached.getHeader(InternalServiceAuthHeaders.SIGNATURE), body,
                    System.currentTimeMillis()).orElse(null);
        } else if (CAPABILITY_INVOCATION_PATH.equals(path)
                || isToolExecutionPath(path)
                || isHttpApiExecutionPath(path)
                || isBusinessMethodExecutionPath(path)) {
            verified = verifier.verifyToolExecution(cached.getMethod(), path,
                    cached.getHeader(InternalServiceAuthHeaders.CALLER),
                    cached.getHeader(InternalServiceAuthHeaders.IDENTITY_SOURCE),
                    cached.getHeader(InternalServiceAuthHeaders.IDENTITY_TENANT_ID),
                    cached.getHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID),
                    cached.getHeader(InternalServiceAuthHeaders.TIMESTAMP),
                    cached.getHeader(InternalServiceAuthHeaders.NONCE),
                    cached.getHeader(InternalServiceAuthHeaders.BODY_SHA256),
                    cached.getHeader(InternalServiceAuthHeaders.SIGNATURE), body,
                    System.currentTimeMillis()).orElse(null);
        } else if (isCapabilityProjectLookupPath(path) && InternalServiceAuthHeaders.CALLER_RUNTIME.equals(
                cached.getHeader(InternalServiceAuthHeaders.CALLER))) {
            verified = verifier.verifyRuntimeProjectLookup(cached.getMethod(), path,
                    cached.getHeader(InternalServiceAuthHeaders.CALLER),
                    cached.getHeader(InternalServiceAuthHeaders.IDENTITY_SOURCE),
                    cached.getHeader(InternalServiceAuthHeaders.IDENTITY_TENANT_ID),
                    cached.getHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID),
                    cached.getHeader(InternalServiceAuthHeaders.TIMESTAMP),
                    cached.getHeader(InternalServiceAuthHeaders.NONCE),
                    cached.getHeader(InternalServiceAuthHeaders.BODY_SHA256),
                    cached.getHeader(InternalServiceAuthHeaders.SIGNATURE), body,
                    System.currentTimeMillis()).orElse(null);
        } else if (isCapabilityCatalogReadPath(path) || isCapabilityProjectLookupPath(path)) {
            verified = verifier.verifyCatalogRead(cached.getMethod(), path,
                    cached.getHeader(InternalServiceAuthHeaders.CALLER),
                    cached.getHeader(InternalServiceAuthHeaders.IDENTITY_SOURCE),
                    cached.getHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID),
                    cached.getHeader(InternalServiceAuthHeaders.TIMESTAMP),
                    cached.getHeader(InternalServiceAuthHeaders.NONCE),
                    cached.getHeader(InternalServiceAuthHeaders.BODY_SHA256),
                    cached.getHeader(InternalServiceAuthHeaders.SIGNATURE), body,
                    System.currentTimeMillis()).orElse(null);
        } else {
            verified = verifyControl(cached, path, body);
        }
        if (verified == null) {
            unauthorized(response);
            return;
        }
        cached.setAttribute(CapabilityVerifiedInternalServiceAuth.REQUEST_ATTR, verified);
        filterChain.doFilter(cached, response);
    }

    private CapabilityVerifiedInternalServiceAuth verifyControl(CapabilityCachedBodyHttpServletRequest cached,
                                                                String path,
                                                                byte[] body) {
        return verifier.verify(cached.getMethod(), path,
                cached.getHeader(InternalServiceAuthHeaders.CALLER),
                cached.getHeader(InternalServiceAuthHeaders.IDENTITY_SOURCE),
                cached.getHeader(InternalServiceAuthHeaders.IDENTITY_USER_ID),
                cached.getHeader(InternalServiceAuthHeaders.TIMESTAMP),
                cached.getHeader(InternalServiceAuthHeaders.NONCE),
                cached.getHeader(InternalServiceAuthHeaders.BODY_SHA256),
                cached.getHeader(InternalServiceAuthHeaders.SIGNATURE), body,
                System.currentTimeMillis()).orElse(null);
    }

    static boolean isInternalCapabilityPath(String path) {
        return path != null
                && (INTERNAL_CAPABILITY_ROOT.equals(path) || path.startsWith(INTERNAL_CAPABILITY_ROOT + "/"));
    }

    static boolean isCatalogResourcePath(String path) {
        return path != null && path.startsWith("/internal/capability/business-capabilities/projects/");
    }

    static String normalizePath(HttpServletRequest request) {
        return InternalHttpPathCanonicalizer.canonicalize(request);
    }

    static String canonicalizeMappedPath(String value) {
        return InternalHttpPathCanonicalizer.canonicalizePath(value);
    }

    static boolean isToolExecutionPath(String path) {
        if (path == null || !path.startsWith(TOOL_EXECUTION_PREFIX)
                || !path.endsWith(TOOL_EXECUTION_SUFFIX)) {
            return false;
        }
        String qualifiedName = path.substring(
                TOOL_EXECUTION_PREFIX.length(), path.length() - TOOL_EXECUTION_SUFFIX.length());
        return !qualifiedName.isBlank() && qualifiedName.indexOf('/') < 0;
    }

    static boolean isCapabilityCatalogReadPath(String path) {
        if (CAPABILITY_CATALOG_PATH.equals(path) || BUSINESS_METHOD_CATALOG_PATH.equals(path)
                || HTTP_API_CATALOG_PATH.equals(path)) {
            return true;
        }
        if (path == null) {
            return false;
        }
        if (path.matches("^/internal/capability/http-apis/[^/]+(/identity)?$")) return true;
        String prefix = path.startsWith(CAPABILITY_CATALOG_ITEM_PREFIX)
                ? CAPABILITY_CATALOG_ITEM_PREFIX
                : path.startsWith(BUSINESS_METHOD_CATALOG_ITEM_PREFIX)
                        ? BUSINESS_METHOD_CATALOG_ITEM_PREFIX
                        : null;
        if (prefix == null) {
            return false;
        }
        String name = path.substring(prefix.length());
        if (!name.isBlank() && name.indexOf('/') < 0) {
            return true;
        }
        if (path.startsWith(CAPABILITY_CATALOG_ITEM_PREFIX) && name.matches("[^/]+/identity")) return true;
        return path.startsWith(BUSINESS_METHOD_CATALOG_ITEM_PREFIX)
                && name.matches("[^/]+/invocation-context");
    }

    static boolean isHttpApiAcceptancePath(String path) {
        return path != null && path.matches("^/internal/capability/http-apis/[0-9]+/accept$");
    }

    static boolean isApiMarketPath(String path) {
        return path != null && (path.equals("/internal/capability/api-market") || path.startsWith("/internal/capability/api-market/")
                || path.equals("/api/api-market") || path.startsWith("/api/api-market/"));
    }

    static boolean isHttpApiExecutionPath(String path) {
        return path != null && path.matches("^/internal/capability/http-apis/[0-9]+/execution-context$");
    }

    static boolean isBusinessMethodExecutionPath(String path) {
        return path != null && path.matches("^/internal/capability/business-methods/[A-Za-z0-9._:-]{1,200}/execution-context$");
    }

    /**
     * Read-only project/tool metadata lookups shared by Runtime (service-level) and Control.
     * Secret-bearing onboarding/ai-coding-access/embed endpoints intentionally return false
     * here so Runtime can never read them; Control accesses those via {@link #verifyControl}.
     */
    static boolean isCapabilityProjectLookupPath(String path) {
        if (path == null) {
            return false;
        }
        if (path.startsWith(PROJECT_LOOKUP_PREFIX)) {
            String rest = path.substring(PROJECT_LOOKUP_PREFIX.length());
            if (rest.isBlank()) {
                return false;
            }
            int slash = rest.indexOf('/');
            if (slash < 0) {
                return true;
            }
            String projectId = rest.substring(0, slash);
            String subPath = rest.substring(slash);
            return !projectId.isBlank()
                    && ("/tools".equals(subPath) || "/readiness-facts".equals(subPath));
        }
        if (path.startsWith(PROJECTS_PREFIX)) {
            String projectCode = path.substring(PROJECTS_PREFIX.length());
            return !projectCode.isBlank() && projectCode.indexOf('/') < 0 && !"by-id".equals(projectCode);
        }
        if (path.startsWith(TOOL_EXECUTION_PREFIX)) {
            String qualifiedName = path.substring(TOOL_EXECUTION_PREFIX.length());
            return !qualifiedName.isBlank() && qualifiedName.indexOf('/') < 0;
        }
        return false;
    }

    static boolean isCapabilityReviewManagementPath(String path) {
        if (path == null || !path.startsWith(REGISTRY_PREFIX)) {
            return false;
        }
        return path.matches("^/api/registry/projects/[^/]+/capabilities/diff$")
                || path.matches("^/api/registry/projects/[^/]+/capability-changes$")
                || path.matches("^/api/registry/projects/[^/]+/capability-snapshots$")
                || path.matches("^/api/registry/projects/[^/]+/capability-snapshots/[0-9]+/diff-items$")
                || path.matches("^/api/registry/projects/[^/]+/capability-diff-items/[0-9]+/(review|rollback)$");
    }

    private static void unauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"code\":\"CAPABILITY_INTERNAL_AUTH_REQUIRED\",\"message\":\"internal service authentication failed\"}");
    }
}
