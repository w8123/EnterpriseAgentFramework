package com.enterprise.ai.runtime.client.knowledge;

import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** Signs Runtime -> Knowledge ephemeral workflow file resolution calls; fails closed on Knowledge when secret is enabled. */
public class RuntimeKnowledgeWorkflowFileAuthFeignConfig {

    public static final String SOURCE = "WORKFLOW_EPHEMERAL_FILE";
    public static final String ACTOR_ID = "runtime-workflow-file";

    @Bean
    public RequestInterceptor runtimeKnowledgeWorkflowFileAuthInterceptor(
            @Value("${reachai.internal.service-secret:${REACHAI_INTERNAL_SERVICE_SECRET:}}") String serviceSecret) {
        return KnowledgeRequestSigner.interceptor(serviceSecret, SOURCE, ACTOR_ID);
    }
}
