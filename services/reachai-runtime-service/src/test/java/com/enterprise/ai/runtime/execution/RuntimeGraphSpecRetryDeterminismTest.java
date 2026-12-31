package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeHit;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeRetrievalData;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeRetrievalResult;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelUsage;
import com.enterprise.ai.runtime.client.model.RuntimeModelStreamHttpClient;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeGraphSpecRetryDeterminismTest {

    private final RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
            new ObjectMapper(),
            mock(RuntimeModelServiceClient.class),
            mock(RuntimeCapabilityCatalogClient.class),
            mock(RuntimeControlCatalogClient.class),
            null,
            null, null);

    @Test
    void knowledgeClientUnavailableIsNotRetried() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {"entryNodeId":"kr","exitNodeIds":["kr"],"nodes":[
                  {"id":"kr","type":"KNOWLEDGE_RETRIEVAL",
                   "retry":{"enabled":true,"maxAttempts":3},
                   "config":{"evidencePolicy":"OPTIONAL","knowledgeBaseCodes":["kb1"],"query":"input"}}
                ]}
                """, Map.of("message", "q"), WorkflowExecutionIdentity.fromAgent("default", 1L, "demo", "u1"));
        assertFalse(result.success());
        assertEquals("RUNTIME_KNOWLEDGE_CLIENT_UNAVAILABLE", result.code());
        assertEquals(1, result.metadata().get("attempt"));
    }

    @Test
    void knowledgeBaseRequiredIsNotRetried() {
        RuntimeGraphSpecExecutor withClient = new RuntimeGraphSpecExecutor(
                new ObjectMapper(),
                mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class),
                mock(RuntimeKnowledgeRetrievalClient.class),
                null, null);
        RuntimeGraphSpecExecutionResult result = withClient.execute("""
                {"entryNodeId":"kr","exitNodeIds":["kr"],"nodes":[
                  {"id":"kr","type":"KNOWLEDGE_RETRIEVAL",
                   "retry":{"enabled":true,"maxAttempts":3},
                   "config":{"evidencePolicy":"OPTIONAL","knowledgeBaseCodes":[],"query":"input"}}
                ]}
                """, Map.of("message", "q"), WorkflowExecutionIdentity.fromAgent("default", 1L, "demo", "u1"));
        assertEquals("RUNTIME_KNOWLEDGE_BASE_REQUIRED", result.code());
    }

    @Test
    void httpClientUnavailableIsNotRetried() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {"entryNodeId":"http","exitNodeIds":["http"],"nodes":[
                  {"id":"http","type":"HTTP_REQUEST",
                   "retry":{"enabled":true,"maxAttempts":3},
                   "config":{"method":"GET","url":"https://example.com"}}
                ]}
                """, Map.of("message", "q"));
        assertEquals("RUNTIME_HTTP_CLIENT_UNAVAILABLE", result.code());
    }

    @Test
    void llmTransientFailureRetriesAndSucceeds() {
        AtomicInteger calls = new AtomicInteger();
        RuntimeModelServiceClient flakyModel = req -> {
            if (calls.incrementAndGet() == 1) {
                throw new RuntimeException(new SocketTimeoutException("read timed out"));
            }
            return new ModelChatResult(200, "ok", new ModelChatData(
                    "recovered answer", "gpt-4o", "openai", new ModelUsage(10, 5, 15), null, null, "stop"));
        };
        RuntimeGraphSpecExecutor withModel = new RuntimeGraphSpecExecutor(
                new ObjectMapper(),
                flakyModel,
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);
        RuntimeGraphSpecExecutionResult result = withModel.execute("""
                {"entryNodeId":"llm1","exitNodeIds":["llm1"],"nodes":[
                  {"id":"llm1","type":"LLM",
                   "retry":{"enabled":true,"maxAttempts":3,"backoffMs":0},
                   "config":{"modelInstanceId":"m1","messages":[{"role":"user","content":"hi"}]}}
                ]}
                """, Map.of("message", "hi"));
        assertTrue(result.success(), result.answer());
        assertEquals("recovered answer", result.answer());
        assertEquals(2, calls.get());
    }

    @Test
    void llmNonTransient401DoesNotRetry() {
        AtomicInteger calls = new AtomicInteger();
        RuntimeModelServiceClient authFailedModel = req -> {
            calls.incrementAndGet();
            throw new IllegalStateException("Model stream failed: HTTP 401 Unauthorized");
        };
        RuntimeGraphSpecExecutor withModel = new RuntimeGraphSpecExecutor(
                new ObjectMapper(),
                authFailedModel,
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);
        RuntimeGraphSpecExecutionResult result = withModel.execute("""
                {"entryNodeId":"llm1","exitNodeIds":["llm1"],"nodes":[
                  {"id":"llm1","type":"LLM",
                   "retry":{"enabled":true,"maxAttempts":3,"backoffMs":0},
                   "config":{"modelInstanceId":"m1","messages":[{"role":"user","content":"hi"}]}}
                ]}
                """, Map.of("message", "hi"));
        assertFalse(result.success());
        assertEquals("RUNTIME_GRAPH_LLM_FAILED", result.code());
        assertEquals(1, calls.get());
    }

    @Test
    void llmStreamingFailureAfterPartialDeltaDoesNotRetry() {
        AtomicInteger calls = new AtomicInteger();
        RuntimeModelStreamHttpClient partialFailStream = new RuntimeModelStreamHttpClient(new ObjectMapper(), "http://localhost:18601") {
            @Override
            public void streamChatEvents(RuntimeModelServiceClient.ModelChatRequest request,
                                         java.util.function.Consumer<ModelStreamEventDto> onEvent,
                                             com.enterprise.ai.runtime.client.model.ModelStreamSubscription subscription) {
                calls.incrementAndGet();
                ModelStreamEventDto delta = new ModelStreamEventDto();
                delta.type = "content.delta";
                delta.text = "partial ";
                onEvent.accept(delta);
                throw new IllegalStateException("Model stream client failed: connection reset", new IOException("connection reset"));
            }
        };
        RuntimeGraphSpecExecutor withStream = new RuntimeGraphSpecExecutor(
                new ObjectMapper(),
                mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);
        withStream.setModelStreamClient(partialFailStream);
        RuntimeGraphSpecExecutionResult result = withStream.execute("""
                {"entryNodeId":"llm1","exitNodeIds":["llm1"],"nodes":[
                  {"id":"llm1","type":"LLM",
                   "retry":{"enabled":true,"maxAttempts":3,"backoffMs":0},
                   "config":{"modelInstanceId":"m1","messages":[{"role":"user","content":"hi"}]}}
                ]}
                """, Map.of("message", "hi"));
        assertFalse(result.success());
        assertEquals("RUNTIME_GRAPH_LLM_FAILED", result.code());
        assertEquals(1, calls.get());
    }

    @Test
    void knowledgeTransientFailureRetriesAndSucceedsWhile400DoesNotRetry() {
        AtomicInteger transientCalls = new AtomicInteger();
        RuntimeKnowledgeRetrievalClient flakyKnowledge = mock(RuntimeKnowledgeRetrievalClient.class);
        when(flakyKnowledge.retrieve(any())).thenAnswer(inv -> {
            if (transientCalls.incrementAndGet() == 1) {
                return new KnowledgeRetrievalResult(503, "Service Unavailable", null);
            }
            KnowledgeHit hit = new KnowledgeHit("h1", "c1", "kb1", "doc", "src", "matched", 0.9f, Map.of());
            return new KnowledgeRetrievalResult(200, "ok", new KnowledgeRetrievalData("q", List.of(hit), 1, "HIT", false, Map.of()));
        });
        RuntimeGraphSpecExecutor withFlaky = new RuntimeGraphSpecExecutor(
                new ObjectMapper(),
                mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class),
                flakyKnowledge,
                null, null);
        RuntimeGraphSpecExecutionResult recovered = withFlaky.execute("""
                {"entryNodeId":"kr","exitNodeIds":["kr"],"nodes":[
                  {"id":"kr","type":"KNOWLEDGE_RETRIEVAL",
                   "retry":{"enabled":true,"maxAttempts":3,"backoffMs":0},
                   "config":{"evidencePolicy":"OPTIONAL","knowledgeBaseCodes":["kb1"],"query":"input"}}
                ]}
                """, Map.of("message", "q"), WorkflowExecutionIdentity.fromAgent("default", 1L, "demo", "u1"));
        assertTrue(recovered.success(), recovered.answer());
        assertEquals(2, transientCalls.get());

        AtomicInteger badReqCalls = new AtomicInteger();
        RuntimeKnowledgeRetrievalClient badReqKnowledge = mock(RuntimeKnowledgeRetrievalClient.class);
        when(badReqKnowledge.retrieve(any())).thenAnswer(inv -> {
            badReqCalls.incrementAndGet();
            return new KnowledgeRetrievalResult(400, "Bad Request", null);
        });
        RuntimeGraphSpecExecutor withBadReq = new RuntimeGraphSpecExecutor(
                new ObjectMapper(),
                mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class),
                badReqKnowledge,
                null, null);
        RuntimeGraphSpecExecutionResult failed = withBadReq.execute("""
                {"entryNodeId":"kr","exitNodeIds":["kr"],"nodes":[
                  {"id":"kr","type":"KNOWLEDGE_RETRIEVAL",
                   "retry":{"enabled":true,"maxAttempts":3,"backoffMs":0},
                   "config":{"evidencePolicy":"OPTIONAL","knowledgeBaseCodes":["kb1"],"query":"input"}}
                ]}
                """, Map.of("message", "q"), WorkflowExecutionIdentity.fromAgent("default", 1L, "demo", "u1"));
        assertFalse(failed.success());
        assertEquals("RUNTIME_KNOWLEDGE_FAILED", failed.code());
        assertEquals(1, badReqCalls.get());
    }
}
