package com.enterprise.ai.runtime.client.knowledge;

import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** Signs Runtime -> Knowledge workflow retrieval calls; fails closed on Knowledge when secret is enabled. */
public class RuntimeKnowledgeRetrievalAuthFeignConfig {

    public static final String SOURCE = "WORKFLOW_KNOWLEDGE_RETRIEVAL";
    public static final String ACTOR_ID = "runtime-workflow-retrieval";

    @Bean
    public RequestInterceptor runtimeKnowledgeRetrievalAuthInterceptor(
            @Value("${reachai.internal.service-secret:${REACHAI_INTERNAL_SERVICE_SECRET:}}") String serviceSecret) {
        return KnowledgeRequestSigner.interceptor(serviceSecret, SOURCE, ACTOR_ID);
    }
}
