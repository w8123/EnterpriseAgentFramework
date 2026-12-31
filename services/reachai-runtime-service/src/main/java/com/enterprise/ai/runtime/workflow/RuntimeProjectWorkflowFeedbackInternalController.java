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


/**
 * Control-signed internal endpoints for Workflow execution feedback and SDK client OTLP span correlation.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/runtime/project-workflows/executions/{executionId}")
public class RuntimeProjectWorkflowFeedbackInternalController extends ProjectWorkflowErrorResponses {

    private final RuntimeExecutionFeedbackService feedbackService;

    @PostMapping(value = "/feedback", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> submitFeedback(
            HttpServletRequest request,
            @PathVariable String executionId,
            @RequestBody(required = false) RuntimeExecutionFeedbackService.SubmitFeedbackRequest body) {
        String verifiedProject = WorkflowProjectIdentity.projectOrPlatform(request, body == null ? null : body.projectCode());
        if (verifiedProject == null) {
            return unauthorized();
        }
        return ResponseEntity.ok(feedbackService.submitFeedback(verifiedProject, executionId, body));
    }

    @GetMapping("/feedback")
    public ResponseEntity<?> listFeedback(HttpServletRequest request,
                                          @PathVariable String executionId) {
        String verifiedProject = WorkflowProjectIdentity.projectOrPlatform(request, null);
        if (verifiedProject == null) {
            return unauthorized();
        }
        return ResponseEntity.ok(feedbackService.listFeedback(verifiedProject, executionId));
    }

    @PostMapping(value = "/spans", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> appendSpans(
            HttpServletRequest request,
            @PathVariable String executionId,
            @RequestBody(required = false) RuntimeExecutionFeedbackService.AppendClientSpansRequest body) {
        String verifiedProject = WorkflowProjectIdentity.projectOrPlatform(request, body == null ? null : body.projectCode());
        if (verifiedProject == null) {
            return unauthorized();
        }
        Long projectId = body == null ? null : body.projectId();
        return ResponseEntity.ok(feedbackService.appendClientSpans(verifiedProject, projectId, executionId, body));
    }
}
