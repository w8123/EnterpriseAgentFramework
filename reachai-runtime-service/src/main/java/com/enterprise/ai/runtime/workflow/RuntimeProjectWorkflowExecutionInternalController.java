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
import java.util.Objects;

/**
 * Control-signed internal entry points for project-driven published Workflow execution & signal/resume.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/runtime/project-workflows")
public class RuntimeProjectWorkflowExecutionInternalController {

    private final RuntimeProjectWorkflowExecutionService executionService;

    @PostMapping(value = "/run", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> run(HttpServletRequest request,
                                 @RequestBody(required = false) RuntimeProjectWorkflowExecutionService.RunRequest body) {
        String verifiedProject = requireVerifiedProject(request, body == null ? null : body.projectCode());
        if (verifiedProject == null) {
            return unauthorized();
        }
        return ResponseEntity.ok(executionService.run(body));
    }

    @PostMapping(value = "/stream", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(HttpServletRequest request,
                             @RequestBody(required = false) RuntimeProjectWorkflowExecutionService.RunRequest body) {
        String verifiedProject = requireVerifiedProject(request, body == null ? null : body.projectCode());
        if (verifiedProject == null) {
            throw new RuntimeProjectWorkflowExecutionService.ExecutionException(
                    401, "RUNTIME_INTERNAL_AUTH_REQUIRED", "Internal project authentication required");
        }
        return executionService.stream(body);
    }

    @PostMapping(value = "/start", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> start(HttpServletRequest request,
                                   @RequestBody(required = false) RuntimeProjectWorkflowExecutionService.RunRequest body) {
        String verifiedProject = requireVerifiedProject(request, body == null ? null : body.projectCode());
        if (verifiedProject == null) {
            return unauthorized();
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(executionService.start(body));
    }

    @GetMapping("/executions/{executionId}")
    public ResponseEntity<?> get(HttpServletRequest request,
                                 @PathVariable String executionId) {
        String verifiedProject = requireVerifiedProjectOrPlatformSession(request, null);
        if (verifiedProject == null) {
            return unauthorized();
        }
        return ResponseEntity.ok(executionService.get(verifiedProject, executionId));
    }

    @GetMapping("/executions/{executionId}/trace")
    public ResponseEntity<?> getTrace(HttpServletRequest request,
                                      @PathVariable String executionId) {
        String verifiedProject = requireVerifiedProjectOrPlatformSession(request, null);
        if (verifiedProject == null) {
            return unauthorized();
        }
        return ResponseEntity.ok(executionService.getOtelTrace(verifiedProject, executionId));
    }

    @PostMapping(value = "/executions/query", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> queryByBusinessKey(HttpServletRequest request,
                                                @RequestBody(required = false) Map<String, Object> body) {
        String bodyProject = body != null && body.get("projectCode") != null ? String.valueOf(body.get("projectCode")) : null;
        String verifiedProject = requireVerifiedProjectOrPlatformSession(request, bodyProject);
        if (verifiedProject == null) {
            return unauthorized();
        }
        String businessKey = body != null && body.get("businessKey") != null ? String.valueOf(body.get("businessKey")) : null;
        int limit = body != null && body.get("limit") instanceof Number n ? n.intValue() : 20;
        return ResponseEntity.ok(Map.of(
                "projectCode", verifiedProject,
                "businessKey", businessKey == null ? "" : businessKey.trim(),
                "items", executionService.listByBusinessKey(verifiedProject, businessKey, limit)));
    }

    @PostMapping(value = "/executions/{executionId}/signal", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> signal(HttpServletRequest request,
                                    @PathVariable String executionId,
                                    @RequestBody(required = false) RuntimeProjectWorkflowExecutionService.SignalRequest body) {
        String verifiedProject = requireVerifiedProject(request, body == null ? null : body.projectCode());
        if (verifiedProject == null) {
            return unauthorized();
        }
        Long projectId = body == null ? null : body.projectId();
        return ResponseEntity.ok(executionService.signal(verifiedProject, projectId, executionId, body));
    }

    @PostMapping("/executions/{executionId}/cancel")
    public ResponseEntity<?> cancel(HttpServletRequest request,
                                    @PathVariable String executionId,
                                    @RequestBody(required = false) Map<String, Object> body) {
        String bodyProject = body != null && body.get("projectCode") != null ? String.valueOf(body.get("projectCode")) : null;
        String verifiedProject = requireVerifiedProject(request, bodyProject);
        if (verifiedProject == null) {
            return unauthorized();
        }
        Long projectId = body != null && body.get("projectId") instanceof Number n ? n.longValue() : null;
        return ResponseEntity.ok(executionService.cancel(verifiedProject, projectId, executionId));
    }

    @ExceptionHandler(RuntimeProjectWorkflowExecutionService.ExecutionException.class)
    public ResponseEntity<Map<String, Object>> handleExecutionException(
            RuntimeProjectWorkflowExecutionService.ExecutionException ex) {
        return ResponseEntity.status(ex.status()).body(Map.of(
                "success", false,
                "code", ex.code(),
                "message", ex.getMessage() == null ? ex.code() : ex.getMessage()));
    }

    private static String requireVerifiedProject(HttpServletRequest request, String expectedProjectCode) {
        Object raw = request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR);
        if (!(raw instanceof VerifiedInternalServiceAuth auth)
                || !InternalServiceAuthHeaders.CALLER_CONTROL.equals(auth.caller())
                || !InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL.equals(auth.identitySource())
                || !StringUtils.hasText(auth.identityTenantId())) {
            return null;
        }
        String verifiedProject = auth.identityTenantId().trim();
        if (StringUtils.hasText(expectedProjectCode) && !Objects.equals(verifiedProject, expectedProjectCode.trim())) {
            return null;
        }
        return verifiedProject;
    }

    private static String requireVerifiedProjectOrPlatformSession(HttpServletRequest request, String expectedProjectCode) {
        Object raw = request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR);
        if (!(raw instanceof VerifiedInternalServiceAuth auth)
                || !InternalServiceAuthHeaders.CALLER_CONTROL.equals(auth.caller())
                || (!InternalServiceAuthHeaders.IDENTITY_SOURCE_PROJECT_CREDENTIAL.equals(auth.identitySource())
                        && !InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION.equals(auth.identitySource()))
                || !StringUtils.hasText(auth.identityTenantId())) {
            return null;
        }
        String verifiedProject = auth.identityTenantId().trim();
        if (StringUtils.hasText(expectedProjectCode) && !Objects.equals(verifiedProject, expectedProjectCode.trim())) {
            return null;
        }
        return verifiedProject;
    }

    private static ResponseEntity<Map<String, Object>> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                "success", false,
                "code", "RUNTIME_INTERNAL_AUTH_REQUIRED",
                "message", "Internal project authentication required"));
    }
}
