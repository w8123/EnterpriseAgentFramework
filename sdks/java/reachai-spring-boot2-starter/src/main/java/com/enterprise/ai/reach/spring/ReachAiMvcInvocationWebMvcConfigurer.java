package com.enterprise.ai.reach.spring;

import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Registers {@link ReachAiMvcInvocationInterceptor} ahead of business interceptors and argument resolution. */
public class ReachAiMvcInvocationWebMvcConfigurer implements WebMvcConfigurer {

    private final ReachAiMvcInvocationInterceptor interceptor;

    public ReachAiMvcInvocationWebMvcConfigurer(ReachAiMvcInvocationInterceptor interceptor) {
        this.interceptor = interceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addWebRequestInterceptor(interceptor).order(Ordered.HIGHEST_PRECEDENCE + 50);
    }
}
