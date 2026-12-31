package com.enterprise.ai.model.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ChatRequestContractTest {
    @Test
    void providerFieldsCannotOverrideTheInternalRequest() throws Exception {
        var json = new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        var request = json.readValue("""
                {
                  "toolChoice":"auto", "tool_choice":"none",
                  "messages":[{
                    "reasoningContent":"current", "reasoning_content":"other",
                    "toolCalls":[{"id":"a"}], "tool_calls":[],
                    "toolCallId":"a", "tool_call_id":"b",
                    "imageUrls":["image-a"], "image_urls":[]
                  }]
                }
                """, ChatRequest.class);
        assertEquals("auto", request.getToolChoice().asText());
        var message = request.getMessages().get(0);
        assertEquals("current", message.getReasoningContent());
        assertEquals("a", message.getToolCalls().get(0).get("id").asText());
        assertEquals("a", message.getToolCallId());
        assertEquals(List.of("image-a"), message.getImageUrls());
    }
}
