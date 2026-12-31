package com.enterprise.ai.runtime.client.knowledge;

import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import feign.Request;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import static com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders.*;
import static org.junit.jupiter.api.Assertions.*;

class KnowledgeRequestSignerTest {
    private record Client(String source, String actor, Function<String, RequestInterceptor> interceptor) { }

    @Test
    void eachClientSignsTheSameRequestWithItsOwnIdentity() {
        var clients = List.of(
                new Client("WORKFLOW_DOCUMENT_PARSE", "runtime-document-parse",
                        new RuntimeKnowledgeDocumentParseAuthFeignConfig()::runtimeKnowledgeDocumentParseAuthInterceptor),
                new Client("WORKFLOW_EPHEMERAL_FILE", "runtime-workflow-file",
                        new RuntimeKnowledgeWorkflowFileAuthFeignConfig()::runtimeKnowledgeWorkflowFileAuthInterceptor),
                new Client("WORKFLOW_KNOWLEDGE_RETRIEVAL", "runtime-workflow-retrieval",
                        new RuntimeKnowledgeRetrievalAuthFeignConfig()::runtimeKnowledgeRetrievalAuthInterceptor),
                new Client("WORKFLOW_KNOWLEDGE_WRITE", "runtime-workflow-write",
                        new RuntimeKnowledgeWriteAuthFeignConfig()::runtimeKnowledgeWriteAuthInterceptor));
        String secret = UUID.randomUUID().toString();
        byte[] body = "知识".getBytes(StandardCharsets.UTF_8);
        for (Client client : clients) {
            var request = new RequestTemplate().method(Request.HttpMethod.POST).uri("/ai/internal/knowledge/query?debug=false");
            request.body(body, StandardCharsets.UTF_8);
            client.interceptor().apply(" ").apply(request);
            assertFalse(request.headers().containsKey(SIGNATURE));
            client.interceptor().apply(secret).apply(request);
            assertEquals(CALLER_RUNTIME, header(request, CALLER));
            assertEquals(client.source(), header(request, IDENTITY_SOURCE));
            assertEquals(client.actor(), header(request, IDENTITY_USER_ID));
            assertEquals("default", header(request, IDENTITY_TENANT_ID));
            String digest = InternalServiceHmac.bodySha256Hex(body);
            assertEquals(digest, header(request, BODY_SHA256));
            String canonical = InternalServiceHmac.canonical("POST", "/internal/knowledge/query",
                    CALLER_RUNTIME, client.source(), "default", client.actor(),
                    header(request, TIMESTAMP), header(request, NONCE), digest);
            assertTrue(InternalServiceHmac.verifyConstantTime(secret, canonical, header(request, SIGNATURE)));
        }
    }

    private static String header(RequestTemplate request, String name) {
        var values = request.headers().get(name);
        assertNotNull(values, name);
        assertEquals(1, values.size(), name);
        return values.iterator().next();
    }
}
