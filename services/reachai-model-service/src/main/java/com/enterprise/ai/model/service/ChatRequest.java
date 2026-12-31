package com.enterprise.ai.model.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
@com.fasterxml.jackson.annotation.JsonIgnoreProperties({"projectCode","callSource"})
public class ChatRequest {

    private String modelInstanceId;
    private List<String> fallbackModelInstanceIds;
    private List<ChatMessage> messages;
    private JsonNode tools;

    private JsonNode toolChoice;

    private Map<String, Object> options;
    /** Pin a signed caller's selected model, including when the instance has a fallback chain. */
    private Boolean disableFallback;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ChatMessage {
        private String role;
        private String content;

        private String reasoningContent;

        private JsonNode toolCalls;

        private String toolCallId;

        private String name;

        private List<String> imageUrls;
    }
}
