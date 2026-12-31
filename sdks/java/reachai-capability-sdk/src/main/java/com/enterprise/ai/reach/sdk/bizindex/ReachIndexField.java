package com.enterprise.ai.reach.sdk.bizindex;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ReachIndexField {
    String name() default "";
    String label() default "";
    String type() default "string";
    boolean required() default false;
    boolean semantic() default false;
    boolean keyword() default false;
    boolean filterable() default false;
    double weight() default 1;
}
