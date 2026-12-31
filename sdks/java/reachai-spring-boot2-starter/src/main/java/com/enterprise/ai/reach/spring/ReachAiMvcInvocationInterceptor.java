package com.enterprise.ai.reach.spring;

import com.enterprise.ai.reach.sdk.auth.ReachAiInvocationToken;
import org.springframework.ui.ModelMap;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.context.request.WebRequestInterceptor;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Verifies signed {@code X-ReachAI-Invocation-Token} headers on zero-intrusion Spring MVC {@code HTTP_API}
 * requests, populates {@link ReachAiInvocationContextHolder}, and opens any registered
 * {@link ReachAiSecurityContextBridge} scopes for the duration of the controller request.
 *
 * <p>Uses only Spring {@link WebRequestInterceptor} abstractions so the compiled Java 8 bytecode runs on
 * both Spring Boot 2 ({@code javax.servlet}) and Spring Boot 3 ({@code jakarta.servlet}).</p>
 */
public class ReachAiMvcInvocationInterceptor implements WebRequestInterceptor {

    static final String ACTIVE_FLAG = ReachAiMvcInvocationInterceptor.class.getName() + ".ACTIVE";
    static final String SCOPES_ATTR = ReachAiMvcInvocationInterceptor.class.getName() + ".SCOPES";

    private final ReachCapabilityInvocationVerifier verifier;
    private final List<ReachAiSecurityContextBridge> securityContextBridges;

    public ReachAiMvcInvocationInterceptor(ReachCapabilityInvocationVerifier verifier,
                                           List<ReachAiSecurityContextBridge> securityContextBridges) {
        this.verifier = verifier;
        this.securityContextBridges = securityContextBridges == null
                ? Collections.<ReachAiSecurityContextBridge>emptyList()
                : securityContextBridges;
    }

    @Override
    public void preHandle(WebRequest request) throws Exception {
        String token = request.getHeader(ReachAiInvocationToken.HEADER_NAME);
        if (!StringUtils.hasText(token)) {
            return;
        }
        String requestUri = nativeString(request, "getRequestURI");
        String contextPath = nativeString(request, "getContextPath");
        if (isInternalReachAiEndpoint(requestUri, contextPath)) {
            return;
        }
        if (verifier == null) {
            throw new ReachAiInvocationUnauthorizedException("ReachAI invocation verifier is unavailable", null);
        }
        String method = nativeString(request, "getMethod");
        if (!StringUtils.hasText(method) || !StringUtils.hasText(requestUri)) {
            throw new ReachAiInvocationUnauthorizedException("ReachAI invocation route is unavailable", null);
        }
        ReachAiInvocationContext context;
        try {
            context = verifier.verifyHttpApi(method, requestUri, token);
        } catch (IllegalArgumentException invalid) {
            throw new ReachAiInvocationUnauthorizedException(invalid.getMessage(), invalid);
        }
        List<AutoCloseable> opened = new ArrayList<AutoCloseable>();
        ReachAiInvocationContextHolder.set(context);
        request.setAttribute(ACTIVE_FLAG, Boolean.TRUE, RequestAttributes.SCOPE_REQUEST);
        request.setAttribute(SCOPES_ATTR, opened, RequestAttributes.SCOPE_REQUEST);
        try {
            for (int i = 0; i < securityContextBridges.size(); i++) {
                AutoCloseable scope = securityContextBridges.get(i).open(context);
                if (scope != null) {
                    opened.add(scope);
                }
            }
        } catch (Exception failure) {
            cleanup(request);
            throw failure;
        } catch (Error failure) {
            cleanup(request);
            throw failure;
        }
    }

    @Override
    public void postHandle(WebRequest request, ModelMap model) {
        // Scopes remain active until view/response rendering finishes in afterCompletion.
    }

    @Override
    public void afterCompletion(WebRequest request, Exception ex) {
        cleanup(request);
    }

    @SuppressWarnings("unchecked")
    private void cleanup(WebRequest request) {
        Object active = request.getAttribute(ACTIVE_FLAG, RequestAttributes.SCOPE_REQUEST);
        if (!Boolean.TRUE.equals(active)) {
            return;
        }
        request.removeAttribute(ACTIVE_FLAG, RequestAttributes.SCOPE_REQUEST);
        Object rawScopes = request.getAttribute(SCOPES_ATTR, RequestAttributes.SCOPE_REQUEST);
        request.removeAttribute(SCOPES_ATTR, RequestAttributes.SCOPE_REQUEST);
        try {
            if (rawScopes instanceof List) {
                List<AutoCloseable> opened = (List<AutoCloseable>) rawScopes;
                for (int i = opened.size() - 1; i >= 0; i--) {
                    try {
                        opened.get(i).close();
                    } catch (Exception ignored) {
                        // Continue closing outer scopes before clearing the invocation context.
                    }
                }
            }
        } finally {
            ReachAiInvocationContextHolder.clear();
        }
    }

    private static boolean isInternalReachAiEndpoint(String requestUri, String contextPath) {
        if (!StringUtils.hasText(requestUri)) {
            return false;
        }
        String relative = requestUri.trim();
        if (StringUtils.hasText(contextPath) && relative.startsWith(contextPath.trim())) {
            relative = relative.substring(contextPath.trim().length());
        }
        return relative.equals("/reachai") || relative.startsWith("/reachai/");
    }

    private static String nativeString(WebRequest request, String getter) {
        if (!(request instanceof NativeWebRequest)) {
            return null;
        }
        Object target = ((NativeWebRequest) request).getNativeRequest();
        if (target == null) {
            return null;
        }
        try {
            Object value = target.getClass().getMethod(getter).invoke(target);
            return value == null ? null : String.valueOf(value);
        } catch (Exception unavailable) {
            return null;
        }
    }
}
