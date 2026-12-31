package com.enterprise.ai.model.service;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.model.instance.ModelInstanceEntity;
import com.enterprise.ai.model.instance.ModelInstanceRuntime;
import com.enterprise.ai.model.instance.ModelInstanceRuntimeCache;
import com.enterprise.ai.model.instance.ModelInstanceService;
import com.enterprise.ai.model.instance.ModelProtectedOptions;
import com.enterprise.ai.model.instance.ModelType;
import com.enterprise.ai.model.runtime.OpenAiCompatibleRuntimeClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ModelRoutingServiceTest {

    private ModelInstanceService modelInstanceService;
    private OpenAiCompatibleRuntimeClient client;
    private ModelInstanceRuntimeCache runtimeCache;
    private ModelRoutingService routingService;

    @BeforeEach
    void setUp() {
        modelInstanceService = mock(ModelInstanceService.class);
        client = mock(OpenAiCompatibleRuntimeClient.class);
        runtimeCache = new ModelInstanceRuntimeCache(ModelInstanceRuntimeCache.DEFAULT_TTL_MS);
        routingService = new ModelRoutingService(modelInstanceService, runtimeCache, client);
    }

    @Test
    void chatRequiresLlm() {
        stubRuntime("emb-1", ModelType.EMBEDDING);
        BizException ex = assertThrows(BizException.class, () -> routingService.chat(ChatRequest.builder()
                .modelInstanceId("emb-1")
                .messages(List.of())
                .build()));
        assertTrue(ex.getMessage().contains("LLM"));
        verify(client, never()).chat(any(), any());
    }

    @Test
    void embedRequiresEmbedding() {
        stubRuntime("llm-1", ModelType.LLM);
        BizException ex = assertThrows(BizException.class, () -> routingService.embed(EmbeddingRequest.builder()
                .modelInstanceId("llm-1")
                .texts(List.of("hi"))
                .build()));
        assertTrue(ex.getMessage().contains("EMBEDDING"));
        verify(client, never()).embed(any(), any());
    }

    @Test
    void rerankRequiresReranker() {
        stubRuntime("llm-1", ModelType.LLM);
        BizException ex = assertThrows(BizException.class, () -> routingService.rerank(RerankRequest.builder()
                .modelInstanceId("llm-1")
                .query("q")
                .documents(List.of("d"))
                .build()));
        assertTrue(ex.getMessage().contains("RERANKER"));
        verify(client, never()).rerank(any(), any());
    }

    @Test
    void chatDelegatesWhenTypeMatches() {
        ModelInstanceRuntime runtime = stubRuntime("llm-1", ModelType.LLM);
        ChatResponse expected = ChatResponse.builder().content("ok").build();
        when(client.chat(eq(runtime), any())).thenReturn(expected);

        ChatResponse actual = routingService.chat(ChatRequest.builder()
                .modelInstanceId("llm-1")
                .messages(List.of(ChatRequest.ChatMessage.builder().role("user").content("hi").build()))
                .build());

        assertEquals("ok", actual.getContent());
        verify(client).chat(eq(runtime), any());
    }

    @Test
    void reusesCachedRuntimeAfterFirstResolution() {
        ModelInstanceRuntime runtime = stubRuntime("llm-1", ModelType.LLM);
        when(client.chat(eq(runtime), any())).thenReturn(ChatResponse.builder().content("ok").build());
        ChatRequest request = ChatRequest.builder()
                .modelInstanceId("llm-1")
                .messages(List.of(ChatRequest.ChatMessage.builder().role("user").content("hi").build()))
                .build();

        routingService.chat(request);
        routingService.chat(request);

        verify(modelInstanceService).getActiveEntity("llm-1");
        verify(modelInstanceService).toRuntime(any(ModelInstanceEntity.class));
        assertEquals(1L, runtimeCache.hitCount());
    }

    @Test
    void runtimeCacheDefaultTtlIsShortAndHardCappedForMultiInstanceWindow() {
        assertEquals(ModelInstanceRuntimeCache.DEFAULT_TTL_MS, runtimeCache.ttlMs());
        assertEquals(ModelInstanceRuntimeCache.MAX_TTL_MS, ModelInstanceRuntimeCache.clampTtl(120_000L));
        assertTrue(ModelInstanceRuntimeCache.DEFAULT_TTL_MS <= 5_000L);
    }

    @Test
    void chatAutomaticallyFailsOverToFallbackOn429Or503ButFastFailsOn400() {
        ModelInstanceRuntime primary = stubRuntimeWithFallbacks("llm-primary", ModelType.LLM, List.of("llm-backup"));
        ModelInstanceRuntime backup = stubRuntime("llm-backup", ModelType.LLM);

        when(client.chat(eq(primary), any())).thenThrow(new BizException(429, "rate limited"));
        when(client.chat(eq(backup), any())).thenReturn(ChatResponse.builder().content("backup-ok").build());

        ChatResponse ok = routingService.chat(ChatRequest.builder()
                .modelInstanceId("llm-primary")
                .messages(List.of(ChatRequest.ChatMessage.builder().role("user").content("hi").build()))
                .build());
        assertEquals("backup-ok", ok.getContent());

        // 400 bad request must fast-fail without calling backup
        ModelInstanceRuntime badReqPrimary = stubRuntime("llm-bad", ModelType.LLM);
        ModelInstanceRuntime neverCalledBackup = stubRuntime("llm-never", ModelType.LLM);
        when(client.chat(eq(badReqPrimary), any())).thenThrow(new BizException(400, "invalid param"));
        BizException fastFail = assertThrows(BizException.class, () -> routingService.chat(ChatRequest.builder()
                .modelInstanceId("llm-bad")
                .fallbackModelInstanceIds(List.of("llm-never"))
                .messages(List.of(ChatRequest.ChatMessage.builder().role("user").content("hi").build()))
                .build()));
        assertEquals(400, fastFail.getCode());
        verify(client, never()).chat(eq(neverCalledBackup), any());

        // Internal routing metadata fallbackInstanceIds is stripped from merged provider options
        Map<String, Object> merged = ModelProtectedOptions.mergeOptions(primary.getDefaultOptions(), Map.of("temperature", 0.3));
        assertTrue(!merged.containsKey("fallbackInstanceIds"));
        assertEquals(0.3, merged.get("temperature"));
    }

    @Test
    void selectedChatModelCannotFailOverToInstanceOrRequestDefaults() {
        var primary = stubRuntimeWithFallbacks("picked", ModelType.LLM, List.of("backup"));
        var backup = stubRuntime("backup", ModelType.LLM);
        var request = ChatRequest.builder().modelInstanceId("picked").disableFallback(true)
                .fallbackModelInstanceIds(List.of("backup")).messages(List.of()).build();
        when(client.chat(eq(primary), any())).thenThrow(new BizException(429, "busy"));
        when(client.chatStreamEvents(streaming(primary), any())).thenReturn(Flux.error(new BizException(503, "offline")));
        assertEquals(429, assertThrows(BizException.class, () -> routingService.chat(request)).getCode());
        assertEquals(503, assertThrows(BizException.class,
                () -> routingService.chatStreamEvents(request).collectList().block()).getCode());
        verify(client, never()).chat(eq(backup), any());
        verify(client, never()).chatStreamEvents(streaming(backup), any());
    }

    @Test
    void aBackupMustDeclareTheRequiredStreamCapability() {
        var backup = stubRuntime("unverified", ModelType.LLM);
        var required = java.util.Set.of("stream");
        org.junit.jupiter.api.Assertions.assertTrue(com.enterprise.ai.model.instance.ModelFeatures.accepts(backup, required, true));
        backup.setCapabilities(null);
        org.junit.jupiter.api.Assertions.assertFalse(com.enterprise.ai.model.instance.ModelFeatures.accepts(backup, required, true));
        backup.setCapabilities(java.util.Set.of("chat"));
        org.junit.jupiter.api.Assertions.assertFalse(com.enterprise.ai.model.instance.ModelFeatures.accepts(backup, required, true));
    }

    @Test
    void streamFailsOverBeforeFirstEventButDoesNotReplayMidStream() {
        ModelInstanceRuntime primary = stubRuntime("stream-p", ModelType.LLM);
        ModelInstanceRuntime backup = stubRuntime("stream-b", ModelType.LLM);
        when(client.chatStreamEvents(streaming(primary), any())).thenReturn(Flux.error(new BizException(503, "upstream down")));
        when(client.chatStreamEvents(streaming(backup), any())).thenReturn(Flux.just(
                ModelStreamEvent.contentDelta("from-backup"), ModelStreamEvent.completed("stop")));

        List<ModelStreamEvent> recovered = routingService.chatStreamEvents(ChatRequest.builder()
                .modelInstanceId("stream-p")
                .fallbackModelInstanceIds(List.of("stream-b"))
                .messages(List.of(ChatRequest.ChatMessage.builder().role("user").content("hi").build()))
                .build()).collectList().block();
        assertEquals(2, recovered.size());
        assertEquals("from-backup", recovered.get(0).getText());

        // Mid-stream failure after first delta must NOT silently restart backup stream
        ModelInstanceRuntime midFail = stubRuntime("stream-mid", ModelType.LLM);
        when(client.chatStreamEvents(streaming(midFail), any())).thenReturn(
                Flux.concat(Flux.just(ModelStreamEvent.contentDelta("partial")),
                        Flux.error(new BizException(502, "mid-stream reset"))));
        assertThrows(BizException.class, () -> routingService.chatStreamEvents(ChatRequest.builder()
                .modelInstanceId("stream-mid")
                .fallbackModelInstanceIds(List.of("stream-b"))
                .messages(List.of(ChatRequest.ChatMessage.builder().role("user").content("hi").build()))
                .build()).collectList().block());
    }

    private static ModelInstanceRuntime streaming(ModelInstanceRuntime original) {
        return org.mockito.ArgumentMatchers.argThat(actual -> actual != null && actual.getCall() != null
                && original.getId().equals(actual.getId()) && original.getRevision().equals(actual.getRevision()));
    }

    private ModelInstanceRuntime stubRuntimeWithFallbacks(String id, ModelType type, List<String> fallbacks) {
        ModelInstanceEntity entity = new ModelInstanceEntity();
        entity.setId(id);
        entity.setStatus("ACTIVE");
        entity.setModelType(type.name());
        when(modelInstanceService.getActiveEntity(id)).thenReturn(entity);
        ModelInstanceRuntime runtime = ModelInstanceRuntime.builder()
                .id(id)
                .revision("revision-" + id)
                .capabilities(java.util.Set.of("chat", "stream"))
                .modelType(type.name())
                .protocol("OPENAI_COMPATIBLE")
                .connectionConfig(Map.of("baseUrl", "https://api.example.com"))
                .defaultOptions(Map.of("fallbackInstanceIds", fallbacks))
                .build();
        when(modelInstanceService.toRuntime(entity)).thenReturn(runtime);
        return runtime;
    }

    private ModelInstanceRuntime stubRuntime(String id, ModelType type) {
        ModelInstanceEntity entity = new ModelInstanceEntity();
        entity.setId(id);
        entity.setStatus("ACTIVE");
        entity.setModelType(type.name());
        when(modelInstanceService.getActiveEntity(id)).thenReturn(entity);
        ModelInstanceRuntime runtime = ModelInstanceRuntime.builder()
                .id(id)
                .revision("revision-" + id)
                .capabilities(java.util.Set.of("chat", "stream"))
                .modelType(type.name())
                .protocol("OPENAI_COMPATIBLE")
                .connectionConfig(Map.of("baseUrl", "https://api.example.com"))
                .build();
        when(modelInstanceService.toRuntime(entity)).thenReturn(runtime);
        return runtime;
    }
}
