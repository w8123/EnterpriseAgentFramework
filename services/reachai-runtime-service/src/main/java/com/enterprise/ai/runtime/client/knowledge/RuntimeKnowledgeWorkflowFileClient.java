package com.enterprise.ai.runtime.client.knowledge;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Runtime → Knowledge client for resolving workflow-scoped {@code reachai-file://<fileId>}
 * references inside DOCUMENT_EXTRACT, LLM Vision, and HTTP form-data nodes.
 */
@FeignClient(
        name = "reachai-knowledge-workflow-files",
        url = "${services.knowledge-service.url:http://localhost:18602}",
        configuration = RuntimeKnowledgeWorkflowFileAuthFeignConfig.class
)
public interface RuntimeKnowledgeWorkflowFileClient {

    @GetMapping("/ai/internal/knowledge/workflow-files/{workflowId}/{fileId}")
    ResolveResult resolve(@PathVariable("workflowId") String workflowId,
                          @PathVariable("fileId") String fileId);

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    class ResolveResult {
        private int code;
        private String message;
        private ResolvedFileData data;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    class ResolvedFileData {
        private String fileId;
        private String fileName;
        private String contentType;
        private Long sizeBytes;
        private String base64;
        private String dataUri;
    }
}
