package com.enterprise.ai.reach.spring;

/**
 * Functional {@link ReachAiSecurityContextBridge} supporting both explicit {@code @ReachCapability}
 * endpoints and zero-intrusion Spring MVC {@code HTTP_API} controller requests through a single
 * {@link AutoCloseable} thread-local scope.
 */
@FunctionalInterface
public interface ReachAiScopedSecurityContextBridge extends ReachAiSecurityContextBridge {

    @Override
    AutoCloseable open(ReachAiInvocationContext context) throws Exception;

    @Override
    default Object runWith(ReachAiInvocationContext context, Invocation invocation) throws Exception {
        AutoCloseable scope = open(context);
        try {
            return invocation.proceed();
        } finally {
            if (scope != null) {
                scope.close();
            }
        }
    }
}
