package com.enterprise.ai.model.internal;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.model.service.ModelMeter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import com.enterprise.ai.model.instance.ModelInstanceEntity;
import com.enterprise.ai.model.instance.ModelInstanceRuntime;
import com.enterprise.ai.model.instance.ModelInstanceService;
import com.enterprise.ai.model.runtime.OpenAiCompatibleRuntimeClient;
import com.enterprise.ai.model.service.ChatRequest;
import com.enterprise.ai.model.service.ChatResponse;
import com.enterprise.ai.model.service.EmbeddingResponse;
import com.enterprise.ai.model.service.ModelStreamEvent;
import com.enterprise.ai.model.service.RerankRequest;
import com.enterprise.ai.model.service.RerankResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ProjectModelGenerationControllerTest {
    private final ModelInstanceService instances = mock(ModelInstanceService.class);
    private final OpenAiCompatibleRuntimeClient provider = mock(OpenAiCompatibleRuntimeClient.class);
    private final ProjectModelGenerationController controller = new ProjectModelGenerationController(instances, provider);
    private final ProjectModelGenerationController.Generation input =
            new ProjectModelGenerationController.Generation("orders", "id", "question", "json");

    @Test
    void crossProjectModelNeverReachesProvider() {
        var entity = new ModelInstanceEntity();
        entity.setProjectCode("finance");
        when(instances.getActiveEntity("id")).thenReturn(entity);
        assertEquals(403, assertThrows(BizException.class, () -> controller.generate(input)).getCode());
        verifyNoInteractions(provider);
    }

    @Test
    void authorizedGenerationUsesJsonFormatAndRespectsSmallerTokenCap() {
        var entity = new ModelInstanceEntity();
        entity.setProjectCode("orders");
        when(instances.getActiveEntity("id")).thenReturn(entity);
        var runtime = ModelInstanceRuntime.builder().modelType("LLM").protocol("OPENAI_COMPATIBLE")
                .defaultOptions(Map.of("max_completion_tokens", 128)).build();
        when(instances.toRuntime(entity)).thenReturn(runtime);
        when(provider.chat(eq(runtime), any())).thenReturn(ChatResponse.builder().content("{}").build());
        assertEquals("{}", controller.generate(input).getData().getContent());
        var capture = ArgumentCaptor.forClass(ChatRequest.class);
        verify(provider).chat(eq(runtime), capture.capture());
        assertEquals(Map.of("type", "json_object"), capture.getValue().getOptions().get("response_format"));
        assertEquals(128, capture.getValue().getOptions().get("max_completion_tokens"));
        assertEquals("question", capture.getValue().getMessages().get(1).getContent());
    }

    @Test
    void projectChatAndStreamEnforceProjectScopeSanitizeOptionsAndClampTokens() {
        var entity = new ModelInstanceEntity();
        entity.setProjectCode("orders");
        when(instances.getActiveEntity("chat-1")).thenReturn(entity);
        var runtime = ModelInstanceRuntime.builder().modelType("LLM").protocol("OPENAI_COMPATIBLE")
                .id("chat-1").revision("revision-1").capabilities(java.util.Set.of("chat"))
                .defaultOptions(Map.of("max_tokens", 512)).build();
        when(instances.toRuntime(entity)).thenReturn(runtime);
        when(provider.chat(eq(runtime), any())).thenReturn(ChatResponse.builder()
                .content("hello")
                .finishReason("stop")
                .usage(new ChatResponse.Usage(10, 5, 15, null, null))
                .build());
        var chatInput = new ProjectModelGenerationController.ProjectChat(
                "orders",
                "chat-1",
                List.of(ChatRequest.ChatMessage.builder().role("user").content("hi").build()),
                null,
                null,
                4096,
                Map.of("temperature", 0.2, "unsafe_injected", "blocked"), List.of());
        var res = controller.chat(chatInput);
        assertEquals("hello", res.getData().getContent());
        var capture = ArgumentCaptor.forClass(ChatRequest.class);
        verify(provider).chat(eq(runtime), capture.capture());
        assertEquals(512, capture.getValue().getOptions().get("max_tokens"));
        assertEquals(0.2, capture.getValue().getOptions().get("temperature"));
        assertFalse(capture.getValue().getOptions().containsKey("unsafe_injected"));

        when(provider.chatStreamEvents(argThat(m -> m != null && "chat-1".equals(m.getId()) && m.getCall() != null), any()))
                .thenReturn(Flux.just(ModelStreamEvent.contentDelta("chunk"), ModelStreamEvent.completed("stop")));
        var streamResp = controller.chatStream(chatInput);
        var events = streamResp.getBody().collectList().block();
        assertNotNull(events);
        assertEquals(2, events.size());
        assertEquals("chunk", events.get(0).getText());
    }

    @Test
    void projectStreamUsesAuthorizedBackupOnlyBeforeActualOutput() {
        var main = new ModelInstanceEntity();
        var backup = new ModelInstanceEntity();
        backup.setProjectCode("orders");
        when(instances.getActiveEntity("global")).thenReturn(main);
        when(instances.getActiveEntity("local")).thenReturn(backup);
        var runtime = ModelInstanceRuntime.builder().modelType("LLM").protocol("OPENAI_COMPATIBLE")
                .id("global").revision("global-r1").capabilities(java.util.Set.of("chat", "stream")).build();
        when(instances.toRuntime(main)).thenReturn(runtime);
        when(instances.toRuntime(backup)).thenReturn(runtime.toBuilder().id("local")
                .revision("local-r1").projectCode("orders").build());
        var input = new ProjectModelGenerationController.ProjectChat("orders", "global",
                List.of(ChatRequest.ChatMessage.builder().role("user").content("hi").build()),
                null, null, 128, Map.of(), List.of("local"));
        when(provider.chatStreamEvents(any(), any()))
                .thenReturn(Flux.just(ModelStreamEvent.streamInterrupted()))
                .thenReturn(Flux.just(ModelStreamEvent.contentDelta("backup"), ModelStreamEvent.completed("stop")))
                .thenReturn(Flux.just(ModelStreamEvent.contentDelta("partial"), ModelStreamEvent.streamInterrupted()));
        var recovered = controller.chatStream(input).getBody().collectList().block();
        assertEquals(2, recovered.size());
        assertEquals("backup", recovered.get(0).getText());
        var partial = controller.chatStream(input).getBody().collectList().block();
        assertEquals("partial", partial.get(0).getText());
        assertEquals(ModelStreamEvent.ERROR, partial.get(1).getType());
        var calls = ArgumentCaptor.forClass(ModelInstanceRuntime.class);
        verify(provider, times(3)).chatStreamEvents(calls.capture(), any());
        var models = calls.getAllValues();
        assertEquals(List.of("global", "local", "global"), models.stream().map(ModelInstanceRuntime::getId).toList());
        assertEquals(models.get(0).getCall(), models.get(1).getCall());
    }

    @Test void personalDiscoveryRequiresSignedControlScopeAndNeverResolvesAnyFallback() throws Exception {
        var request = new MockHttpServletRequest("POST", "/internal/model/project-embedding");
        request.addHeader(InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_CONTROL);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var command = mapper.createObjectNode().put("projectCode","AGENT:CaseA")
                .put("callSource","AGENT").put("modelInstanceId","emb");
        command.putArray("texts").add("库存");
        var input = mapper.treeToValue(command, ProjectModelGenerationController.ProjectEmbedding.class);
        assertEquals(403, assertThrows(BizException.class, () -> controller.embed(input)).getCode());
        var entity = new ModelInstanceEntity();
        entity.setId("emb");
        when(instances.getActiveEntity("emb")).thenReturn(entity);
        var runtime = ModelInstanceRuntime.builder().modelType("EMBEDDING").protocol("OPENAI_COMPATIBLE")
                .defaultOptions(Map.of("fallbackInstanceIds",List.of("other"))).build();
        when(instances.toRuntime(entity)).thenReturn(runtime);
        when(provider.embed(eq(runtime),anyList())).thenReturn(EmbeddingResponse.builder().dimension(3).build());
        ModelMeter.Call.attach(request,command);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            assertEquals("AGENT:CaseA",ModelMeter.Call.current().project());
            assertEquals("AGENT",ModelMeter.Call.current().source());
            assertEquals(3,controller.embed(input).getData().getDimension());
            verify(instances,never()).getActiveEntity("other");
            assertThrows(BizException.class, () -> controller.embed(new ProjectModelGenerationController.ProjectEmbedding(
                    "AGENT:CaseA","emb",List.of("库存"), List.of("other"))));
            entity.setProjectCode("erp");
            assertThrows(BizException.class, () -> controller.embed(input));
            verify(provider,times(1)).embed(any(),anyList());
            assertThrows(IllegalArgumentException.class, () -> ModelMeter.Call.attach(request,command.put("callSource","WORKFLOW")));
            command.put("callSource","AGENT").put("requestId","sdk");
            assertThrows(IllegalArgumentException.class, () -> ModelMeter.Call.attach(request,command));
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    @Test
    void projectEmbeddingAndRerankRequireMatchingModelTypesAndProjectScope() {
        var embedEntity = new ModelInstanceEntity();
        embedEntity.setProjectCode("orders");
        when(instances.getActiveEntity("emb-1")).thenReturn(embedEntity);
        var embedRuntime = ModelInstanceRuntime.builder().modelType("EMBEDDING").protocol("OPENAI_COMPATIBLE").build();
        when(instances.toRuntime(embedEntity)).thenReturn(embedRuntime);
        when(provider.embed(eq(embedRuntime), eq(List.of("hello"))))
                .thenReturn(EmbeddingResponse.builder().dimension(3).embeddings(List.of(List.of(0.1f, 0.2f, 0.3f))).build());

        var embRes = controller.embed(new ProjectModelGenerationController.ProjectEmbedding("orders", "emb-1", List.of("hello"), List.of()));
        assertEquals(3, embRes.getData().getDimension());
        assertEquals(400, assertThrows(BizException.class, () ->
                controller.rerank(new ProjectModelGenerationController.ProjectRerank("orders", "emb-1", "q", List.of("d"), 1, List.of()))).getCode());

        var rerankEntity = new ModelInstanceEntity();
        rerankEntity.setProjectCode(null); // global instance
        when(instances.getActiveEntity("rerank-1")).thenReturn(rerankEntity);
        var rerankRuntime = ModelInstanceRuntime.builder().modelType("RERANKER").protocol("OPENAI_COMPATIBLE").build();
        when(instances.toRuntime(rerankEntity)).thenReturn(rerankRuntime);
        when(provider.rerank(eq(rerankRuntime), any(RerankRequest.class)))
                .thenReturn(RerankResponse.builder()
                        .results(List.of(new RerankResponse.RerankResult(0, 0.95f, "doc-a")))
                        .build());

        var rrRes = controller.rerank(new ProjectModelGenerationController.ProjectRerank(
                "orders", "rerank-1", "refund rule", List.of("doc-a", "doc-b"), 1, List.of()));
        assertEquals(1, rrRes.getData().getResults().size());
        assertEquals(0.95f, rrRes.getData().getResults().get(0).getScore());
    }
}
