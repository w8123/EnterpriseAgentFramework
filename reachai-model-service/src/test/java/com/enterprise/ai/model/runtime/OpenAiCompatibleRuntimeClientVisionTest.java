package com.enterprise.ai.model.runtime;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.model.instance.ModelInstanceRuntime;
import com.enterprise.ai.model.service.ChatRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenAiCompatibleRuntimeClientVisionTest {

    private final OpenAiCompatibleRuntimeClient client = new OpenAiCompatibleRuntimeClient(new ObjectMapper());

    private ModelInstanceRuntime runtime() {
        return ModelInstanceRuntime.builder()
                .id("vision-qwen")
                .provider("openai")
                .modelName("gpt-4o-mini")
                .build();
    }

    @Test
    void buildsOpenAiMultipartVisionContentWhenImageUrlsProvided() {
        ChatRequest request = ChatRequest.builder()
                .modelInstanceId("vision-qwen")
                .messages(List.of(
                        ChatRequest.ChatMessage.builder().role("system").content("你是票据审核助手").build(),
                        ChatRequest.ChatMessage.builder()
                                .role("user")
                                .content("请识别发票号")
                                .imageUrls(List.of(
                                        "https://cdn.example.com/invoice.png",
                                        "data:image/png;base64,iVBORw0KGgo="))
                                .build()))
                .build();

        ObjectNode body = client.buildChatBody(runtime(), request, false);
        JsonNode messages = body.get("messages");
        assertEquals("你是票据审核助手", messages.get(0).get("content").asText());
        assertTrue(messages.get(0).get("content").isTextual());

        JsonNode userContent = messages.get(1).get("content");
        assertTrue(userContent.isArray());
        assertEquals(3, userContent.size());
        assertEquals("text", userContent.get(0).get("type").asText());
        assertEquals("请识别发票号", userContent.get(0).get("text").asText());
        assertEquals("image_url", userContent.get(1).get("type").asText());
        assertEquals("https://cdn.example.com/invoice.png", userContent.get(1).get("image_url").get("url").asText());
        assertEquals("data:image/png;base64,iVBORw0KGgo=", userContent.get(2).get("image_url").get("url").asText());
    }

    @Test
    void rejectsUnsafeImageSchemesAndExcessiveImageCounts() {
        ChatRequest fileScheme = ChatRequest.builder()
                .modelInstanceId("vision-qwen")
                .messages(List.of(ChatRequest.ChatMessage.builder()
                        .role("user")
                        .content("read")
                        .imageUrls(List.of("file:///etc/passwd"))
                        .build()))
                .build();
        BizException schemeEx = assertThrows(BizException.class,
                () -> client.buildChatBody(runtime(), fileScheme, false));
        assertEquals(400, schemeEx.getCode());

        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < 9; i++) {
            tooMany.add("https://cdn.example.com/img-" + i + ".png");
        }
        ChatRequest countRequest = ChatRequest.builder()
                .modelInstanceId("vision-qwen")
                .messages(List.of(ChatRequest.ChatMessage.builder()
                        .role("user")
                        .content("many")
                        .imageUrls(tooMany)
                        .build()))
                .build();
        BizException countEx = assertThrows(BizException.class,
                () -> client.buildChatBody(runtime(), countRequest, false));
        assertEquals(400, countEx.getCode());
    }
}
