package com.enterprise.ai.control.pageworkbench.application;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingPageCatalogPort;
import com.enterprise.ai.control.pageworkbench.persistence.PageActionEntity;
import com.enterprise.ai.control.pageworkbench.persistence.PageActionMapper;
import com.enterprise.ai.control.pageworkbench.persistence.ProjectPageEntity;
import com.enterprise.ai.control.pageworkbench.persistence.ProjectPageMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Page Workbench adapter persisting pages and Page Bridge actions confirmed during
 * project onboarding without exposing {@code pageworkbench.persistence} outside its module.
 */
@Component
@RequiredArgsConstructor
public class PageWorkbenchOnboardingCatalogAdapter implements ProjectOnboardingPageCatalogPort {

    private final ProjectPageMapper projectPageMapper;
    private final PageActionMapper pageActionMapper;

    @Override
    public void syncSelectedModulePages(long projectId,
                                        String projectCode,
                                        String businessPageUrl,
                                        List<PageSyncSpec> pages,
                                        LocalDateTime now) {
        if (pages == null || pages.isEmpty()) {
            return;
        }
        Map<String, ProjectPageEntity> existingPagesByKey = new LinkedHashMap<>();
        List<ProjectPageEntity> existingPages = projectPageMapper.selectList(
                Wrappers.<ProjectPageEntity>lambdaQuery().eq(ProjectPageEntity::getProjectId, projectId));
        if (existingPages != null) {
            for (ProjectPageEntity ep : existingPages) {
                if (ep != null && StringUtils.hasText(ep.getPageKey())) {
                    existingPagesByKey.put(ep.getPageKey().trim(), ep);
                }
            }
        }

        Map<String, PageActionEntity> existingActionsByKey = new LinkedHashMap<>();
        List<PageActionEntity> existingActions = pageActionMapper.selectList(
                Wrappers.<PageActionEntity>lambdaQuery().eq(PageActionEntity::getProjectId, projectId));
        if (existingActions != null) {
            for (PageActionEntity ea : existingActions) {
                if (ea != null && ea.getPageId() != null && StringUtils.hasText(ea.getActionKey())) {
                    existingActionsByKey.put(ea.getPageId() + "#" + ea.getActionKey().trim(), ea);
                }
            }
        }

        for (PageSyncSpec spec : pages) {
            if (spec == null || !StringUtils.hasText(spec.pageKey()) || !StringUtils.hasText(spec.title())) {
                continue;
            }
            String pageKey = spec.pageKey().trim();
            ProjectPageEntity page = existingPagesByKey.get(pageKey);
            if (page == null) {
                page = new ProjectPageEntity();
                page.setProjectId(projectId);
                page.setProjectCode(projectCode);
                page.setPageKey(pageKey);
                page.setSourceType("AI_ONBOARDING");
                page.setCreatedAt(now);
            }
            page.setModuleKey(spec.moduleKey());
            page.setModuleName(spec.moduleName());
            page.setName(spec.title().trim());
            if (StringUtils.hasText(spec.routePattern())) {
                page.setRoutePattern(spec.routePattern().trim());
            }
            if (StringUtils.hasText(spec.componentPath())) {
                page.setComponentPath(spec.componentPath().trim());
            }
            if (StringUtils.hasText(businessPageUrl)) {
                page.setBusinessPageUrl(businessPageUrl.trim());
            }
            page.setLifecycleStatus("ACTIVE");
            page.setLastDiscoveredAt(now);
            page.setLastVerifiedAt(now);
            page.setUpdatedAt(now);
            if (page.getId() == null) {
                projectPageMapper.insert(page);
                existingPagesByKey.put(pageKey, page);
            } else {
                projectPageMapper.updateById(page);
            }

            if (spec.actions() == null) continue;
            for (ActionSyncSpec actionSpec : spec.actions()) {
                if (actionSpec == null || !StringUtils.hasText(actionSpec.actionKey())) {
                    continue;
                }
                String actionKey = actionSpec.actionKey().trim();
                String actionMapKey = page.getId() + "#" + actionKey;
                PageActionEntity action = existingActionsByKey.get(actionMapKey);
                if (action == null) {
                    action = new PageActionEntity();
                    action.setPageId(page.getId());
                    action.setProjectId(projectId);
                    action.setProjectCode(projectCode);
                    action.setPageKey(pageKey);
                    action.setActionKey(actionKey);
                    action.setActionType("PAGE_ACTION");
                    action.setSourceType("AI_ONBOARDING");
                    action.setInputSchemaJson("{\"type\":\"object\"}");
                    action.setCreatedAt(now);
                }
                action.setTitle(StringUtils.hasText(actionSpec.title()) ? actionSpec.title().trim() : actionKey);
                action.setRiskLevel(StringUtils.hasText(actionSpec.riskLevel()) ? actionSpec.riskLevel().trim() : "READ");
                if (StringUtils.hasText(actionSpec.submitPolicy())) {
                    action.setSubmitPolicy(actionSpec.submitPolicy().trim());
                    action.setConfirmRequired(!"AUTO".equalsIgnoreCase(actionSpec.submitPolicy().trim()));
                } else {
                    action.setConfirmRequired(actionSpec.confirmRequired());
                }
                action.setStatus("ACTIVE");
                action.setLastVerifiedAt(now);
                action.setUpdatedAt(now);
                if (action.getId() == null) {
                    pageActionMapper.insert(action);
                    existingActionsByKey.put(actionMapKey, action);
                } else {
                    pageActionMapper.updateById(action);
                }
            }
        }
    }
}
