package com.enterprise.ai.model.internal;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.model.instance.ModelInstanceEntity;
import com.enterprise.ai.model.instance.ModelInstanceRuntime;
import com.enterprise.ai.model.instance.ModelInstanceService;
import com.enterprise.ai.model.runtime.OpenAiCompatibleRuntimeClient;
import com.enterprise.ai.model.service.ChatRequest;
import com.enterprise.ai.model.service.ChatResponse;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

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
}
