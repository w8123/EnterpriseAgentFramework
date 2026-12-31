package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.workflow.RuntimeWorkflowImprovementReview;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowStudioService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** The reviewed graph and proposal fingerprint are reconstructed by Control, never posted by a browser. */
@RestController
@RequiredArgsConstructor
public class RuntimeReviewedSopController {
    private final RuntimeWorkflowStudioService studio;
    private final RuntimeWorkflowImprovementReview review;

    public record Save(String projectCode, String workflowId, long workflowVersionId, String agentId,
                       String evidenceId, RuntimeWorkflowStudioService.SaveWorkingCopyCommand draft) {}

    @Transactional
    @PostMapping("/api/flow-evolution/sop/save-reviewed-draft")
    public Map<String,Object> save(@RequestBody Save change) {
        var before = studio.getWorkingCopy(change.workflowId());
        if (before.activeVersion() == null || before.activeVersion().id() != change.workflowVersionId()
                || before.hasUnpublishedChanges() || !before.projectCode().equals(change.projectCode())
                || !before.revision().equals(change.draft().baseRevision())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "来源版本或草稿已变化，请重新核对");
        }
        var saved = studio.saveWorkingCopy(change.workflowId(), change.draft());
        if (!saved.projectCode().equals(change.projectCode()) || !saved.workflowId().equals(change.workflowId())
                || saved.revision().equals(before.revision())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "无法确认改进草稿的修订");
        }
        review.recordSop(saved, change.evidenceId(), change.agentId(), change.workflowVersionId());
        return Map.of("workflowId", saved.workflowId(), "projectCode", saved.projectCode(),
                "revision", saved.revision(), "hasUnpublishedChanges", saved.hasUnpublishedChanges());
    }
}
