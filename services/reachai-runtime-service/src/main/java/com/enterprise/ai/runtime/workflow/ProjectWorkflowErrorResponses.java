package com.enterprise.ai.runtime.workflow;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;

import java.util.Map;

/** Only the failure responses are shared. Each route selects its own required credential. */
abstract class ProjectWorkflowErrorResponses {

    @ExceptionHandler(RuntimeProjectWorkflowExecutionService.ExecutionException.class)
    public ResponseEntity<Map<String, Object>> handleExecutionException(
            RuntimeProjectWorkflowExecutionService.ExecutionException ex) {
        return ResponseEntity.status(ex.status()).body(Map.of(
                "success", false,
                "code", ex.code(),
                "message", ex.getMessage() == null ? ex.code() : ex.getMessage()));
    }

    static ResponseEntity<Map<String, Object>> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                "success", false,
                "code", "RUNTIME_INTERNAL_AUTH_REQUIRED",
                "message", "Internal project authentication required"));
    }
}
