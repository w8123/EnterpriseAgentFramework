package com.enterprise.ai.control.aicoding.onboarding;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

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

    default Map<String, CatalogPageState> listCatalogPageStates(long projectId) {
        return Map.of();
    }

    record CatalogPageState(String pageKey,
                            String moduleKey,
                            String moduleName,
                            String sourceType,
                            int activeActionCount) {
    }

    record PageSyncSpec(String moduleKey,
                        String moduleName,
                        String pageKey,
                        String title,
                        String routePattern,
                        String componentPath,
                        List<ActionSyncSpec> actions,
                        boolean onboarded) {
        public PageSyncSpec(String moduleKey,
                            String moduleName,
                            String pageKey,
                            String title,
                            String routePattern,
                            String componentPath,
                            List<ActionSyncSpec> actions) {
            this(moduleKey, moduleName, pageKey, title, routePattern, componentPath, actions, true);
        }
    }

    record ActionSyncSpec(String actionKey,
                          String title,
                          String riskLevel,
                          boolean confirmRequired,
                          String submitPolicy) {
    }
}
