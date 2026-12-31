package com.enterprise.ai.runtime.workflow;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Control-signed internal endpoints for step-level Workflow checkpoint inspection,
 * time-travel state patching/forking, and crash/breakpoint recovery.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/runtime/project-workflows/executions/{executionId}")
public class RuntimeProjectWorkflowCheckpointInternalController extends ProjectWorkflowErrorResponses {

    private final RuntimeWorkflowCheckpointService checkpointService;

    @GetMapping("/checkpoints")
    public ResponseEntity<?> listCheckpoints(HttpServletRequest request,
                                             @PathVariable String executionId) {
        String verifiedProject = WorkflowProjectIdentity.projectOrPlatform(request, null);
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
        String verifiedProject = WorkflowProjectIdentity.projectOrPlatform(request, null);
        if (verifiedProject == null) {
            return unauthorized();
        }
        return ResponseEntity.ok(checkpointService.getCheckpoint(verifiedProject, executionId, checkpointId));
    }

    @PostMapping(value = "/state", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> updateState(HttpServletRequest request,
                                         @PathVariable String executionId,
                                         @RequestBody(required = false) RuntimeWorkflowCheckpointService.UpdateStateRequest body) {
        String verifiedProject = WorkflowProjectIdentity.projectOrPlatform(request, body == null ? null : body.projectCode());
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
        String verifiedProject = WorkflowProjectIdentity.projectOrPlatform(request, body == null ? null : body.projectCode());
        if (verifiedProject == null) {
            return unauthorized();
        }
        Long projectId = body == null ? null : body.projectId();
        return ResponseEntity.ok(checkpointService.recover(verifiedProject, projectId, executionId, body));
    }
}
