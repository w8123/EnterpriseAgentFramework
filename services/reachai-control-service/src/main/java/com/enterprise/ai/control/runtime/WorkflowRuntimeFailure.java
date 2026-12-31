package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.dto.ApiResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;

final class WorkflowRuntimeFailure {
    private WorkflowRuntimeFailure() { }

    static ResponseEntity<ApiResult<Object>> response(ObjectMapper json, FeignException ex) {
        int status = ex.status() > 0 ? ex.status() : 502;
        String message = "Workflow execution failed";
        try {
            JsonNode err = json.readTree(ex.contentUTF8());
            if (err != null && err.hasNonNull("message")) {
                message = err.get("message").asText();
            } else if (err != null && err.hasNonNull("code")) {
                message = err.get("code").asText();
            }
        } catch (Exception ignored) {
            // Keep safe message.
        }
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(ApiResult.fail(status, message));
    }
}
