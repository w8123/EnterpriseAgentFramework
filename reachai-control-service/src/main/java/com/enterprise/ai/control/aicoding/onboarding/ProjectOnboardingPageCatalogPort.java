package com.enterprise.ai.control.aicoding.onboarding;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Port allowing the onboarding checkpoint service in {@code aicoding} to synchronize
 * confirmed module pages and Page Bridge submit confirmation policies into the
 * {@code pageworkbench} catalog without crossing module persistence boundaries.
 */
public interface ProjectOnboardingPageCatalogPort {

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
                        List<ActionSyncSpec> actions) {
    }

    record ActionSyncSpec(String actionKey,
                          String title,
                          String riskLevel,
                          boolean confirmRequired,
                          String submitPolicy) {
    }
}
