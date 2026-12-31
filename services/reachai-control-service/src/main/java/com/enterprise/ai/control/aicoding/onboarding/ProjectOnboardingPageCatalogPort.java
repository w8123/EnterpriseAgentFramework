package com.enterprise.ai.control.aicoding.onboarding;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Port allowing the onboarding checkpoint service in {@code aicoding} to synchronize
 * confirmed module pages and Page Bridge submit confirmation policies into the
 * {@code pageworkbench} catalog without crossing module persistence boundaries.
 */
public interface ProjectOnboardingPageCatalogPort {

    record CatalogPageChanged(String projectCode, String pageKey) {}

    record CatalogPageSyncItem(String pageKey, String moduleKey, String moduleName, String title,
                               String routePattern, String componentPath, List<ActionSyncSpec> actions) {}

    Optional<CatalogPageSyncItem> currentCatalogPage(String projectCode, String pageKey);

    void syncSelectedModulePages(long projectId,
                                 String projectCode,
                                 String businessPageUrl,
                                 List<PageSyncSpec> pages,
                                 LocalDateTime now);

    record PageSyncSpec(String moduleKey,
                        String moduleName,
                        String pageKey,
                        String title,
                        String routePattern,
                        String componentPath,
                        List<ActionSyncSpec> actions,
                        boolean onboarded) {
    }

    record ActionSyncSpec(String actionKey,
                          String title,
                          String riskLevel,
                          boolean confirmRequired,
                          String submitPolicy,
                          boolean confirmedPolicy) {
        public ActionSyncSpec(String actionKey, String title, String riskLevel, boolean confirmRequired, String submitPolicy) {
            this(actionKey, title, riskLevel, confirmRequired, submitPolicy, false);
        }
    }
}
