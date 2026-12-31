package com.enterprise.ai.reach.sdk.bizindex;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface ReachIndex {
    String name();
    String sourceSystem();
    String textTemplate() default "";
}
