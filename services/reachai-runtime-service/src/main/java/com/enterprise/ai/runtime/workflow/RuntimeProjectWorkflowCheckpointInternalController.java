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

import java.util.Map;
import java.util.Objects;

/**
 * Control-signed internal endpoints for step-level Workflow checkpoint inspection,
 * time-travel state patching/forking, and crash/breakpoint recovery.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/runtime/project-workflows/executions/{executionId}")
public class RuntimeProjectWorkflowCheckpointInternalController {

    private final RuntimeWorkflowCheckpointService checkpointService;

    @GetMapping("/checkpoints")
    public ResponseEntity<?> listCheckpoints(HttpServletRequest request,
                                             @PathVariable String executionId) {
        String verifiedProject = requireVerifiedProject(request, null);
        if (verifiedProject == null) {
            return unauthorized();
        }
        return ResponseEntity.ok(Map.of(
                "projectCode", verifiedProject,
                "executionId", executionId,
                "items", checkpointService.listCheckpoints(verifiedProject, executionId)));
    }

    @GetMapping("/checkpoints/{checkpointId}")
    public ResponseEntity<?> getCheckpoint(HttpServletRequest request,
                                           @PathVariable String executionId,
                                           @PathVariable String checkpointId) {
        String verifiedProject = requireVerifiedProject(request, null);
        if (verifiedProject == null) {
            return unauthorized();
        }
        return ResponseEntity.ok(checkpointService.getCheckpoint(verifiedProject, executionId, checkpointId));
    }

    @PostMapping(value = "/state", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> updateState(HttpServletRequest request,
                                         @PathVariable String executionId,
                                         @RequestBody(required = false) RuntimeWorkflowCheckpointService.UpdateStateRequest body) {
        String verifiedProject = requireVerifiedProject(request, body == null ? null : body.projectCode());
        if (verifiedProject == null) {
            return unauthorized();
        }
        Long projectId = body == null ? null : body.projectId();
        return ResponseEntity.ok(checkpointService.updateState(verifiedProject, projectId, executionId, body));
    }

    @PostMapping(value = "/recover", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> recover(HttpServletRequest request,
                                     @PathVariable String executionId,
                                     @RequestBody(required = false) RuntimeWorkflowCheckpointService.RecoverRequest body) {
        String verifiedProject = requireVerifiedProject(request, body == null ? null : body.projectCode());
        if (verifiedProject == null) {
            return unauthorized();
        }
        Long projectId = body == null ? null : body.projectId();
        return ResponseEntity.ok(checkpointService.recover(verifiedProject, projectId, executionId, body));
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
