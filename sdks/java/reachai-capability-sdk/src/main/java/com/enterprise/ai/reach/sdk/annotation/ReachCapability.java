package com.enterprise.ai.reach.sdk.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ReachCapability {

    String name() default "";

    String title() default "";

    String description() default "";

    /** Stable business rule revision. Change it when an incompatible implementation is deployed. */
    String implementationRevision() default "";

    String domain() default "";

    String module() default "";

    String[] tags() default {};

    ReachSideEffectLevel sideEffect() default ReachSideEffectLevel.WRITE;

    String[] requiredRoles() default {};

    /** Requires an authenticated business user even when no specific role is declared. */
    boolean businessIdentityRequired() default false;

    int timeoutMs() default 0;

    int retryLimit() default -1;
}
