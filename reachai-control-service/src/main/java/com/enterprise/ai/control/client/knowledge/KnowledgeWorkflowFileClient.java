package com.enterprise.ai.control.client.knowledge;

import com.enterprise.ai.common.dto.ApiResult;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

/**
 * Control → Knowledge internal client for workflow ephemeral file uploads
 * ({@code POST /api/v1/workflows/{workflowId}/files/upload}).
 */
@FeignClient(
        name = "reachai-knowledge-workflow-files",
        url = "${services.knowledge-service.url:http://localhost:18602}",
        configuration = KnowledgeWorkflowFileAuthFeignConfig.class
)
public interface KnowledgeWorkflowFileClient {

    @PostMapping("/ai/internal/knowledge/workflow-files/upload")
    ApiResult<Map<String, Object>> upload(@RequestBody UploadRequest request);

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record UploadRequest(String workflowId, String fileName, String contentType, String base64) {
    }
}
