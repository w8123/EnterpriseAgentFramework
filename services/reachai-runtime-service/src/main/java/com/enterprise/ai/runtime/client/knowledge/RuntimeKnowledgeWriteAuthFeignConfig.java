package com.enterprise.ai.runtime.client.knowledge;

import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** Signs Runtime → Knowledge workflow writes; without the shared secret Knowledge rejects them (fail closed). */
public class RuntimeKnowledgeWriteAuthFeignConfig {

    static final String SOURCE = "WORKFLOW_KNOWLEDGE_WRITE";

    @Bean
    RequestInterceptor runtimeKnowledgeWriteAuthInterceptor(
            @Value("${reachai.internal.service-secret:${REACHAI_INTERNAL_SERVICE_SECRET:}}") String serviceSecret) {
        return KnowledgeRequestSigner.interceptor(serviceSecret, SOURCE, "runtime-workflow-write");
    }
}
