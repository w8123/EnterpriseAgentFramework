package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

/**
 * Control-signed internal entry points for per-workflow external API execution.
 *
 * <p>Only accepts {@link InternalServiceAuthHeaders#IDENTITY_SOURCE_WORKFLOW_API_KEY}
 * where {@code identityUserId} strictly matches {@code "wf-api:" + workflowId}.</p>
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/runtime/external-workflows")
public class RuntimeExternalWorkflowExecutionInternalController {

    public static final String PRINCIPAL_PREFIX = "wf-api:";

    private final RuntimeProjectWorkflowExecutionService executionService;

    @GetMapping("/{workflowId}/parameters")
    public ResponseEntity<?> parameters(HttpServletRequest request,
                                        @PathVariable String workflowId) {
        String verifiedWorkflowId = requireVerifiedWorkflow(request, workflowId);
        if (verifiedWorkflowId == null) {
            return unauthorized();
        }
        return ResponseEntity.ok(executionService.getExternalParameters(verifiedWorkflowId));
    }

    @PostMapping(value = "/{workflowId}/run", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> run(HttpServletRequest request,
                                 @PathVariable String workflowId,
                                 @RequestBody(required = false) RuntimeProjectWorkflowExecutionService.ExternalRunRequest body) {
        String verifiedWorkflowId = requireVerifiedWorkflow(request, workflowId);
        if (verifiedWorkflowId == null) {
            return unauthorized();
        }
        return ResponseEntity.ok(executionService.runExternal(verifiedWorkflowId, body));
    }

    @PostMapping(value = "/{workflowId}/stream", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(HttpServletRequest request,
                             @PathVariable String workflowId,
                             @RequestBody(required = false) RuntimeProjectWorkflowExecutionService.ExternalRunRequest body) {
        String verifiedWorkflowId = requireVerifiedWorkflow(request, workflowId);
        if (verifiedWorkflowId == null) {
            throw new RuntimeProjectWorkflowExecutionService.ExecutionException(
                    401, "RUNTIME_INTERNAL_AUTH_REQUIRED", "Internal workflow API authentication required");
        }
        return executionService.streamExternal(verifiedWorkflowId, body);
    }

    @PostMapping(value = "/{workflowId}/start", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> start(HttpServletRequest request,
                                   @PathVariable String workflowId,
                                   @RequestBody(required = false) RuntimeProjectWorkflowExecutionService.ExternalRunRequest body) {
        String verifiedWorkflowId = requireVerifiedWorkflow(request, workflowId);
        if (verifiedWorkflowId == null) {
            return unauthorized();
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(executionService.startExternal(verifiedWorkflowId, body));
    }

    @GetMapping("/{workflowId}/executions/{executionId}")
    public ResponseEntity<?> get(HttpServletRequest request,
                                 @PathVariable String workflowId,
                                 @PathVariable String executionId) {
        String verifiedWorkflowId = requireVerifiedWorkflow(request, workflowId);
        if (verifiedWorkflowId == null) {
            return unauthorized();
        }
        return ResponseEntity.ok(executionService.getExternal(verifiedWorkflowId, executionId));
    }

    @GetMapping("/{workflowId}/executions/{executionId}/trace")
    public ResponseEntity<?> trace(HttpServletRequest request,
                                   @PathVariable String workflowId,
                                   @PathVariable String executionId) {
        String verifiedWorkflowId = requireVerifiedWorkflow(request, workflowId);
        if (verifiedWorkflowId == null) {
            return unauthorized();
        }
        return ResponseEntity.ok(executionService.getExternalExecutionTrace(verifiedWorkflowId, executionId));
    }

    @PostMapping("/{workflowId}/executions/{executionId}/cancel")
    public ResponseEntity<?> cancel(HttpServletRequest request,
                                    @PathVariable String workflowId,
                                    @PathVariable String executionId) {
        String verifiedWorkflowId = requireVerifiedWorkflow(request, workflowId);
        if (verifiedWorkflowId == null) {
            return unauthorized();
        }
        return ResponseEntity.ok(executionService.cancelExternal(verifiedWorkflowId, executionId));
    }

    @ExceptionHandler(RuntimeProjectWorkflowExecutionService.ExecutionException.class)
    public ResponseEntity<Map<String, Object>> handleExecutionException(
            RuntimeProjectWorkflowExecutionService.ExecutionException ex) {
        return ResponseEntity.status(ex.status()).body(Map.of(
                "success", false,
                "code", ex.code(),
                "message", ex.getMessage() == null ? ex.code() : ex.getMessage()));
    }

    private static String requireVerifiedWorkflow(HttpServletRequest request, String pathWorkflowId) {
        if (!StringUtils.hasText(pathWorkflowId)) {
            return null;
        }
        String wfId = pathWorkflowId.trim();
        Object raw = request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR);
        if (!(raw instanceof VerifiedInternalServiceAuth auth)
                || !InternalServiceAuthHeaders.CALLER_CONTROL.equals(auth.caller())
                || !InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY.equals(auth.identitySource())
                || !StringUtils.hasText(auth.identityUserId())) {
            return null;
        }
        if (!(PRINCIPAL_PREFIX + wfId).equals(auth.identityUserId().trim())) {
            return null;
        }
        return wfId;
    }

    private static ResponseEntity<Map<String, Object>> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                "success", false,
                "code", "RUNTIME_INTERNAL_AUTH_REQUIRED",
                "message", "Internal workflow API authentication required"));
    }
}
