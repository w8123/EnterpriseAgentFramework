package com.enterprise.ai.control.aicoding.retrofit;

import java.util.List;

/**
 * Port for reading live page and page-action catalog, effect-review, and verification facts
 * within Control without introducing a reverse dependency from {@code aicoding} to {@code pageworkbench}.
 */
public interface ProjectRetrofitPageTruthPort {

    record ActionTruth(
            String actionKey,
            String title,
            String status,
            String reviewStatus,
            String verificationState) {
    }

    record PageTruth(
            Long pageId,
            String pageKey,
            String title,
            String routePattern,
            String sourceType,
            List<ActionTruth> actions) {
    }

    List<PageTruth> listActivePages(String projectCode);
}
