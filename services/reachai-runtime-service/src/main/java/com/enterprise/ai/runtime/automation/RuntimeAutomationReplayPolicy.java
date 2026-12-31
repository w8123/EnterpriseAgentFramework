package com.enterprise.ai.runtime.automation;

import java.util.Objects;
import org.springframework.util.StringUtils;

/** Replay decisions are based on the worker's dispatch boundary, never on target-supplied metadata. */
final class RuntimeAutomationReplayPolicy {
    private RuntimeAutomationReplayPolicy() {}

    static String failureStatus(RuntimeAutomationTargetExecutor.ExecutionOutcome outcome, boolean exhausted) {
        if (outcome.interactionRequired()) return "FAILED";
        if (!outcome.beforeDispatch()) return "REVIEW";
        if (exhausted) return "DEAD";
        return outcome.retryable() ? "RETRY" : "FAILED";
    }

    static boolean candidate(RuntimeAutomationEntity automation, RuntimeAutomationOccurrenceEntity row) {
        return ("ACTIVE".equals(automation.getStatus()) || "COMPLETED".equals(automation.getStatus()))
                && ("FAILED".equals(row.getStatus()) || "DEAD".equals(row.getStatus()))
                && Boolean.TRUE.equals(row.getReplaySafe())
                && StringUtils.hasText(row.getInputSnapshotJson());
    }

    static boolean sameAuthorization(RuntimeAutomationVersionEntity current, RuntimeAutomationVersionEntity pinned) {
        if (current == null || pinned == null || !Objects.equals(current.getAutomationId(), pinned.getAutomationId())) {
            return false;
        }
        return RuntimeAutomationRunAs.pinned(current) && RuntimeAutomationRunAs.pinned(pinned)
                && Objects.equals(RuntimeAutomationRunAs.authorizedBy(current), RuntimeAutomationRunAs.authorizedBy(pinned))
                && Objects.equals(current.getPrincipalId(), pinned.getPrincipalId())
                && Objects.equals(current.getRequireEmployee(), pinned.getRequireEmployee())
                && Objects.equals(current.getTargetType(), pinned.getTargetType())
                && Objects.equals(current.getTargetId(), pinned.getTargetId())
                && Objects.equals(current.getTargetVersionId(), pinned.getTargetVersionId());
    }
}
