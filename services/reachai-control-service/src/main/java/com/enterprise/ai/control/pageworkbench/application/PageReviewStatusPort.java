package com.enterprise.ai.control.pageworkbench.application;

import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.util.List;
import java.util.Map;

/** Current console display only. Execution must recheck approval under lock. */
public interface PageReviewStatusPort {
    enum Status { PENDING, APPROVED, CONTRACT_CHANGED }

    record Verification(String state, java.time.LocalDateTime completedAt) {}
    record ReviewedPage(@JsonUnwrapped PageView page, Map<Long, Status> actionReviewStatuses,
                        Map<Long, Verification> actionVerifications) {
    }

    List<ReviewedPage> withReviewStatuses(String projectCode, List<PageView> pages);
}
