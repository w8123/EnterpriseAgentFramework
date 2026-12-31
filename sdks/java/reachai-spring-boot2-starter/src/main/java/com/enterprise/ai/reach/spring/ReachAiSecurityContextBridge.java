package com.enterprise.ai.reach.spring;

public interface ReachAiSecurityContextBridge {

    Object runWith(ReachAiInvocationContext context, Invocation invocation) throws Exception;

    /**
     * Opens a request-scoped security context for zero-intrusion Spring MVC {@code HTTP_API} requests
     * verified by {@link ReachAiMvcInvocationInterceptor}. The returned {@link AutoCloseable} is closed
     * deterministically in {@code afterCompletion}.
     */
    default AutoCloseable open(ReachAiInvocationContext context) throws Exception {
        return null;
    }

    interface Invocation {
        Object proceed() throws Exception;
    }
}
