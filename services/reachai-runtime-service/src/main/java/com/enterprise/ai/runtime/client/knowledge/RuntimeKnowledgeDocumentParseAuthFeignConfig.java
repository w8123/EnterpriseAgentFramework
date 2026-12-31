package com.enterprise.ai.runtime.client.knowledge;

import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** Signs Runtime -> Knowledge ephemeral document parsing calls; fails closed on Knowledge when secret is enabled. */
public class RuntimeKnowledgeDocumentParseAuthFeignConfig {

    public static final String SOURCE = "WORKFLOW_DOCUMENT_PARSE";
    public static final String ACTOR_ID = "runtime-document-parse";

    @Bean
    public RequestInterceptor runtimeKnowledgeDocumentParseAuthInterceptor(
            @Value("${reachai.internal.service-secret:${REACHAI_INTERNAL_SERVICE_SECRET:}}") String serviceSecret) {
        return KnowledgeRequestSigner.interceptor(serviceSecret, SOURCE, ACTOR_ID);
    }
}
