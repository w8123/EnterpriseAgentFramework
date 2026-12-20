package com.enterprise.ai.control.client.model;

import com.enterprise.ai.common.dto.ApiResult;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.List;
import java.util.Map;

/** One-shot and project-scoped model gateway client for Control. */
@FeignClient(name = "reachai-control-model-chat", url = "${services.model-service.url:http://localhost:18601}",
        configuration = ModelInternalAuthFeignConfig.class)
public interface ControlModelChatClient {

    @PostMapping("/model/chat")
    ApiResult<ChatResponse> chat(@RequestBody ChatRequest request);

    @PostMapping("/internal/model/project-generation")
    ApiResult<ChatResponse> generateForProject(@RequestBody ProjectGeneration request);

    @PostMapping("/internal/model/project-chat")
    ApiResult<ProjectChatResponse> chatForProject(@RequestBody ProjectChatRequest request);

    @PostMapping("/internal/model/project-embedding")
    ApiResult<ProjectEmbeddingResponse> embedForProject(@RequestBody ProjectEmbeddingRequest request);

    @PostMapping("/internal/model/project-rerank")
    ApiResult<ProjectRerankResponse> rerankForProject(@RequestBody ProjectRerankRequest request);

    @PostMapping("/internal/model/project-media")
    ApiResult<JsonNode> mediaForProject(@RequestBody Map<String,Object> request);

    record ProjectGeneration(String projectCode, String modelInstanceId, String prompt, String format, String modelAlias) {
        public ProjectGeneration(String projectCode,String modelInstanceId,String prompt,String format) {
            this(projectCode,modelInstanceId,prompt,format,null);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ProjectChatRequest(
            String projectCode,
            String modelInstanceId,
            List<ProjectChatMessage> messages,
            JsonNode tools,
            JsonNode toolChoice,
            Integer maxTokens,
            Map<String, Object> options,
            List<String> fallbackModelInstanceIds, String modelAlias, String requestId) {
        public ProjectChatRequest(
            String projectCode,
            String modelInstanceId,
            List<ProjectChatMessage> messages,
            JsonNode tools,
            JsonNode toolChoice,
            Integer maxTokens,
            Map<String, Object> options,
            List<String> fallbackModelInstanceIds) {
            this(projectCode, modelInstanceId, messages, tools, toolChoice, maxTokens, options, fallbackModelInstanceIds,null,null);
        }
        public ProjectChatRequest(String projectCode,
                                  String modelInstanceId,
                                  List<ProjectChatMessage> messages,
                                  JsonNode tools,
                                  JsonNode toolChoice,
                                  Integer maxTokens,
                                  Map<String, Object> options) {
            this(projectCode, modelInstanceId, messages, tools, toolChoice, maxTokens, options, null);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ProjectChatMessage(
            String role,
            String content,
            String reasoningContent,
            JsonNode toolCalls,
            String toolCallId,
            String name,
            List<String> imageUrls) {
        public static ProjectChatMessage of(String role, String content) {
            return new ProjectChatMessage(role, content, null, null, null, null, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ProjectChatResponse(
            String content,
            String model,
            String provider,
            Usage usage,
            String reasoningContent,
            JsonNode toolCalls,
            String finishReason) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Usage(int promptTokens, int completionTokens, int totalTokens, Integer reasoningTokens) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ProjectEmbeddingRequest(
            String projectCode,
            String modelInstanceId,
            List<String> texts,
            List<String> fallbackModelInstanceIds, String modelAlias, String requestId) {
        public ProjectEmbeddingRequest(
            String projectCode,
            String modelInstanceId,
            List<String> texts,
            List<String> fallbackModelInstanceIds) {
            this(projectCode, modelInstanceId, texts, fallbackModelInstanceIds,null,null);
        }
        public ProjectEmbeddingRequest(String projectCode, String modelInstanceId, List<String> texts) {
            this(projectCode, modelInstanceId, texts, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ProjectEmbeddingResponse(String model, String provider, int dimension, List<List<Float>> embeddings) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ProjectRerankRequest(
            String projectCode,
            String modelInstanceId,
            String query,
            List<String> documents,
            Integer topN,
            List<String> fallbackModelInstanceIds, String modelAlias, String requestId) {
        public ProjectRerankRequest(
            String projectCode,
            String modelInstanceId,
            String query,
            List<String> documents,
            Integer topN,
            List<String> fallbackModelInstanceIds) {
            this(projectCode, modelInstanceId, query, documents, topN, fallbackModelInstanceIds,null,null);
        }
        public ProjectRerankRequest(String projectCode,
                                    String modelInstanceId,
                                    String query,
                                    List<String> documents,
                                    Integer topN) {
            this(projectCode, modelInstanceId, query, documents, topN, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ProjectRerankResponse(String model, String provider, List<RerankItem> results) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record RerankItem(int index, float score, String document) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ChatRequest(String modelInstanceId, List<ChatMessage> messages, Map<String, Object> options) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ChatMessage(String role, String content) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ChatResponse(String content, String model, String provider) {
    }
}
