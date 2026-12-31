package com.enterprise.ai.runtime.client.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RuntimeModelServiceClientContractTest {

    @Test
    void sendsCanonicalChatFieldsAndMeteringContext() throws Exception {
        var json = new ObjectMapper();
        var message = RuntimeModelServiceClient.ModelChatRequest.ChatMessage.builder()
                .reasoningContent("current").toolCalls(json.createArrayNode()).toolCallId("call-a")
                .imageUrls(List.of("image-a")).build();
        var request = RuntimeModelServiceClient.ModelChatRequest.builder()
                .projectCode("demo").callSource("AGENT").messages(List.of(message))
                .toolChoice(json.getNodeFactory().textNode("auto")).build();
        assertEquals(json.readTree("""
                {"projectCode":"demo","callSource":"AGENT","toolChoice":"auto",
                 "messages":[{"reasoningContent":"current","toolCalls":[],"toolCallId":"call-a","imageUrls":["image-a"]}]}
                """), json.valueToTree(request));
    }

    @Test
    void pointsRuntimeChatToModelGateway() throws Exception {
        FeignClient feignClient = RuntimeModelServiceClient.class.getAnnotation(FeignClient.class);
        Method chat = RuntimeModelServiceClient.class
                .getDeclaredMethod("chat", RuntimeModelServiceClient.ModelChatRequest.class);

        assertEquals("reachai-model-service", feignClient.name());
        assertEquals("${services.model-service.url:http://localhost:18601}", feignClient.url());
        assertEquals("/model", feignClient.path());
        assertEquals("/chat", chat.getAnnotation(PostMapping.class).value()[0]);
    }
}
