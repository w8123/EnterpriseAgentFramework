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
        return Objects.equals(RuntimeAutomationRunAs.authorizedBy(current), RuntimeAutomationRunAs.authorizedBy(pinned))
                && (!Boolean.TRUE.equals(current.getRequireEmployee()) || Boolean.TRUE.equals(pinned.getRequireEmployee()));
    }
}
