package com.enterprise.ai.control.pageworkbench.application;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingPageCatalogPort.CatalogPageChanged;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingPageCatalogPort.CatalogPageSyncItem;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingPageCatalogPort;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingPageCatalogPort.ActionSyncSpec;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ActionInput;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ActionView;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ManualPageCommand;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageReport;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.PageView;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ResourceInput;
import com.enterprise.ai.control.pageworkbench.application.PageWorkbenchContract.ResourceView;
import com.enterprise.ai.control.pageworkbench.domain.PageWorkbenchValues;
import com.enterprise.ai.control.pageworkbench.domain.PageWorkbenchValues.PageLifecycle;
import com.enterprise.ai.control.pageworkbench.domain.PageWorkbenchValues.PageSource;
import com.enterprise.ai.control.pageworkbench.domain.PageWorkbenchValues.ResourceAccess;
import com.enterprise.ai.control.pageworkbench.domain.PageWorkbenchValues.ResourceType;
import com.enterprise.ai.control.pageworkbench.persistence.PageActionEntity;
import com.enterprise.ai.control.pageworkbench.persistence.PageActionMapper;
import com.enterprise.ai.control.pageworkbench.persistence.PageResourceEntity;
import com.enterprise.ai.control.pageworkbench.persistence.PageResourceMapper;
import com.enterprise.ai.control.pageworkbench.persistence.ProjectPageEntity;
import com.enterprise.ai.control.pageworkbench.persistence.ProjectPageMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static com.enterprise.ai.control.pageworkbench.application.PageMetadata.firstText;
import static com.enterprise.ai.control.pageworkbench.application.PageMetadata.readNode;
import static com.enterprise.ai.control.pageworkbench.application.PageMetadata.readStringList;
import static com.enterprise.ai.control.pageworkbench.application.PageMetadata.requireText;
import static com.enterprise.ai.control.pageworkbench.application.PageMetadata.textOrNull;

@Service
@RequiredArgsConstructor
public class PageCatalogApplicationService implements ProjectOnboardingPageCatalogPort {

    private com.enterprise.ai.control.pageworkbench.persistence.PageActionEffectGenerationMapper effectGenerations;
    private org.springframework.context.ApplicationEventPublisher events;
    private InitialPageModulePort initialPageModules;
    private TransactionOperations transactions;

    @org.springframework.beans.factory.annotation.Autowired
    void setTransactions(TransactionOperations transactions) {
        this.transactions = transactions;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setInitialPageModules(InitialPageModulePort initialPageModules) {
        this.initialPageModules = initialPageModules;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setEffectGenerations(com.enterprise.ai.control.pageworkbench.persistence.PageActionEffectGenerationMapper mapper) {
        this.effectGenerations = mapper;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setEventPublisher(org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
    }

    private void catalogChanged(String projectCode, String pageKey) {
        if (events != null) events.publishEvent(new CatalogPageChanged(projectCode, pageKey));
    }

    private void invalidatePageEffectReviews(Long pageId) {
        if (effectGenerations != null && pageId != null) effectGenerations.invalidatePage(pageId);
    }

    private void invalidateActionEffectReview(Long actionId) {
        if (effectGenerations != null && actionId != null) effectGenerations.invalidateAction(actionId);
    }

    private final ProjectPageMapper pageMapper;
    private final PageResourceMapper resourceMapper;
    private final PageActionMapper actionMapper;
    private final ObjectMapper objectMapper;
    private final PageWorkbenchProjectPort capabilityClient;

    public List<PageView> listPages(String projectCode, boolean includeArchived) {
        var query = Wrappers.<ProjectPageEntity>lambdaQuery()
                .eq(StringUtils.hasText(projectCode), ProjectPageEntity::getProjectCode,
                        StringUtils.hasText(projectCode) ? projectCode.trim() : null)
                .eq(!includeArchived, ProjectPageEntity::getLifecycleStatus, PageLifecycle.ACTIVE.name())
                .orderByAsc(ProjectPageEntity::getModuleName)
                .orderByAsc(ProjectPageEntity::getName);
        return hydrate(pageMapper.selectList(query));
    }

    public Optional<PageView> findPage(Long pageId) {
        if (pageId == null) {
            return Optional.empty();
        }
        ProjectPageEntity page = pageMapper.selectById(pageId);
        return page == null ? Optional.empty() : Optional.of(hydrate(List.of(page)).get(0));
    }

    public Optional<PageView> findPage(String projectCode, Long pageId) {
        if (pageId == null) {
            return Optional.empty();
        }
        ProjectPageEntity page = pageMapper.selectOne(Wrappers.<ProjectPageEntity>lambdaQuery()
                .eq(ProjectPageEntity::getId, pageId)
                .eq(ProjectPageEntity::getProjectCode, requireText(projectCode, "projectCode"))
                .last("LIMIT 1"));
        return page == null ? Optional.empty() : Optional.of(hydrate(List.of(page)).get(0));
    }

    public Optional<PageView> findPageByKey(String projectCode, String pageKey) {
        if (!StringUtils.hasText(pageKey)) {
            return Optional.empty();
        }
        ProjectPageEntity page = findEntityByKey(requireText(projectCode, "projectCode"), pageKey.trim());
        return page == null ? Optional.empty() : Optional.of(hydrate(List.of(page)).get(0));
    }

    public Map<Long, String> findSubmitPoliciesByActionId(String projectCode) {
        if (!StringUtils.hasText(projectCode)) {
            return Map.of();
        }
        List<PageActionEntity> rows = actionMapper.selectList(Wrappers.<PageActionEntity>lambdaQuery()
                .eq(PageActionEntity::getProjectCode, projectCode.trim())
                .eq(PageActionEntity::getStatus, "ACTIVE"));
        if (rows == null || rows.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> map = new LinkedHashMap<>();
        for (PageActionEntity row : rows) {
            if (row != null && row.getId() != null && StringUtils.hasText(row.getSubmitPolicy())) {
                map.put(row.getId(), row.getSubmitPolicy().trim());
            }
        }
        return map;
    }

    public PageView createManualPage(String projectCode, ManualPageCommand command) {
        if (command == null || command.projectId() == null) {
            throw new IllegalArgumentException("projectId is required");
        }
        String normalizedProjectCode = requireText(projectCode, "projectCode");
        requireProjectIdentity(command.projectId(), normalizedProjectCode);
        PageReport report = new PageReport(
                command.pageKey(),
                command.moduleKey(),
                command.moduleName(),
                command.name(),
                command.description(),
                command.routePattern(),
                command.businessPageUrl(),
                command.componentPath(),
                command.resources(),
                command.actions());
        if (command.expectedPageId() != null && StringUtils.hasText(command.primaryModuleKey())) {
            throw new IllegalArgumentException("已有页面请通过调整归属修改正式模块");
        }
        var prepared = StringUtils.hasText(command.primaryModuleKey())
                ? initialPageModules.prepare(command.projectId(), normalizedProjectCode, command.primaryModuleKey().trim())
                : null;
        return transactions.execute(status -> {
            if (prepared != null) prepared.lock().run();
            ProjectPageEntity page = upsertPage(command.projectId(), normalizedProjectCode, report,
                    PageSource.MANUAL, LocalDateTime.now(), command, false);
            writePageContent(page, report, PageSource.MANUAL, report.actions() != null && !command.retainUnlistedActions());
            if (prepared != null) prepared.assign().accept(page.getId());
            return savedPage(normalizedProjectCode, page);
        });
    }

    /** A checkpoint describes a subset. Never replay it as a complete SDK or manual snapshot. */
    @Override
    @Transactional
    public void syncSelectedModulePages(long projectId, String projectCode, String businessPageUrl,
                                        List<PageSyncSpec> pages, LocalDateTime now) {
        if (pages == null || pages.isEmpty()) return;
        String code = requireText(projectCode, "projectCode");
        for (PageSyncSpec spec : pages) {
            if (spec == null || !StringUtils.hasText(spec.pageKey()) || !StringUtils.hasText(spec.title())) continue;
            PageSource source = spec.onboarded() ? PageSource.AI_ONBOARDING : PageSource.AI_SCAN;
            var report = new PageReport(spec.pageKey(), spec.moduleKey(), spec.moduleName(), spec.title(),
                    null, spec.routePattern(), businessPageUrl, spec.componentPath(), null, null);
            var page = upsertPage(projectId, code, report, source, now, null, false);
            if (!spec.onboarded() || spec.actions() == null || !active(page)) continue;
            for (ActionSyncSpec specAction : spec.actions()) {
                if (specAction == null || !StringUtils.hasText(specAction.actionKey())) continue;
                var input = new ActionInput(specAction.actionKey(), specAction.title(), null, "PAGE_ACTION",
                        specAction.riskLevel(), specAction.confirmRequired(), null, null, null, null, null, null, null);
                upsertAction(page, input, source, specAction);
            }
        }
    }

    @Transactional
    public int applyPageMap(
            Long projectId,
            String projectCode,
            String scanMode,
            LocalDateTime scannedAt,
            List<PageReport> reports) {
        if (projectId == null) {
            throw new IllegalArgumentException("projectId is required");
        }
        String normalizedProjectCode = requireText(projectCode, "projectCode");
        LocalDateTime discoveryTime = scannedAt == null ? LocalDateTime.now() : scannedAt;
        List<PageReport> normalizedReports = reports == null ? List.of() : reports;
        Set<String> reportKeys = normalizedReports.stream()
                .filter(Objects::nonNull)
                .map(PageReport::pageKey)
                .filter(StringUtils::hasText)
                .map(String::trim)
                .collect(Collectors.toSet());

        for (PageReport report : normalizedReports) {
            ProjectPageEntity page = upsertPage(
                    projectId,
                    normalizedProjectCode,
                    report,
                    PageSource.AI_SCAN,
                    discoveryTime, null, true);
            writePageContent(page, report, PageSource.AI_SCAN, true);
            catalogChanged(normalizedProjectCode, page.getPageKey());
        }

        if ("FULL".equalsIgnoreCase(scanMode)) {
            List<ProjectPageEntity> currentPages = pageMapper.selectList(Wrappers.<ProjectPageEntity>lambdaQuery()
                    .eq(ProjectPageEntity::getProjectCode, normalizedProjectCode)
                    .eq(ProjectPageEntity::getSourceType, PageSource.AI_SCAN.name())
                    .eq(ProjectPageEntity::getProjectId, projectId)
                    .eq(ProjectPageEntity::getLifecycleStatus, PageLifecycle.ACTIVE.name())
                    .last("FOR UPDATE"));
            for (ProjectPageEntity current : currentPages) {
                if (!reportKeys.contains(current.getPageKey())) {
                    invalidatePageEffectReviews(current.getId());
                    current.setLifecycleStatus(PageLifecycle.ARCHIVED.name());
                    current.setUpdatedAt(LocalDateTime.now());
                    pageMapper.updateById(current);
                    catalogChanged(normalizedProjectCode, current.getPageKey());
                }
            }
        }
        return normalizedReports.size();
    }

    public Optional<ActionView> findAction(String projectCode, String pageKey, String actionKey) {
        String project = requireText(projectCode, "projectCode");
        String page = requireText(pageKey, "pageKey");
        String key = requireText(actionKey, "actionKey");
        PageActionEntity action = actionMapper.selectOne(Wrappers.<PageActionEntity>lambdaQuery()
                .eq(PageActionEntity::getProjectCode, project)
                .eq(PageActionEntity::getPageKey, page)
                .eq(PageActionEntity::getActionKey, key)
                .last("LIMIT 1"));
        if (action == null || !project.equals(action.getProjectCode()) || !page.equals(action.getPageKey())
                || !key.equals(action.getActionKey()) || action.getPageId() == null) return Optional.empty();
        ProjectPageEntity owner = pageMapper.selectById(action.getPageId());
        return owner == null || !Objects.equals(owner.getId(), action.getPageId())
                || !project.equals(owner.getProjectCode()) || !page.equals(owner.getPageKey())
                ? Optional.empty() : Optional.of(toActionView(action));
    }

    /** Both views come from locking reads in the caller's transaction, never an older consistent-read snapshot. */
    public Optional<LockedPageAction> findActiveActionAndPageForUpdate(String projectCode, String pageKey, String actionKey) {
        String project = requireText(projectCode, "projectCode");
        String key = requireText(actionKey, "actionKey");
        String pageName = requireText(pageKey, "pageKey");
        ProjectPageEntity page = pageMapper.selectOne(Wrappers.<ProjectPageEntity>lambdaQuery()
                .eq(ProjectPageEntity::getProjectCode, project)
                .eq(ProjectPageEntity::getPageKey, pageName)
                .last("LIMIT 1 FOR UPDATE"));
        if (page == null || !project.equals(page.getProjectCode()) || !pageName.equals(page.getPageKey())
                || !"ACTIVE".equalsIgnoreCase(page.getLifecycleStatus())) return Optional.empty();
        PageActionEntity action = actionMapper.selectOne(Wrappers.<PageActionEntity>lambdaQuery()
                .eq(PageActionEntity::getPageId, page.getId())
                .eq(PageActionEntity::getActionKey, key)
                .last("LIMIT 1 FOR UPDATE"));
        return action == null || !Objects.equals(action.getPageId(), page.getId())
                || !project.equals(action.getProjectCode()) || !pageName.equals(action.getPageKey())
                || !key.equals(action.getActionKey()) || !"ACTIVE".equalsIgnoreCase(action.getStatus())
                ? Optional.empty() : Optional.of(new LockedPageAction(
                        toPageView(page, List.of(), List.of()), toActionView(action)));
    }

    public record LockedPageAction(PageView page, ActionView action) { }

    public Optional<ActionView> findAction(Long actionId) {
        if (actionId == null) {
            return Optional.empty();
        }
        PageActionEntity action = actionMapper.selectById(actionId);
        return action == null ? Optional.empty() : Optional.of(toActionView(action));
    }

    public Optional<PageView> findPageForAction(Long actionId) {
        if (actionId == null) {
            return Optional.empty();
        }
        PageActionEntity action = actionMapper.selectById(actionId);
        return action == null ? Optional.empty() : findPage(action.getPageId());
    }

    public List<ActionView> listActions(
            String projectCode,
            String pageKey,
            String status,
            int limit) {
        return actionMapper.selectList(Wrappers.<PageActionEntity>lambdaQuery()
                        .eq(StringUtils.hasText(projectCode), PageActionEntity::getProjectCode,
                                StringUtils.hasText(projectCode) ? projectCode.trim() : null)
                        .eq(StringUtils.hasText(pageKey), PageActionEntity::getPageKey, pageKey)
                        .eq(StringUtils.hasText(status), PageActionEntity::getStatus, status)
                        .orderByDesc(PageActionEntity::getUpdatedAt)
                        .last("LIMIT " + Math.min(Math.max(limit, 1), 1000)))
                .stream()
                .map(this::toActionView)
                .toList();
    }

    @Transactional
    public PageView upsertPageCatalog(
            Long projectId,
            String projectCode,
            PageReport report,
            PageSource source,
            boolean replaceActions) {
        if (source == PageSource.MANUAL) {
            throw new IllegalArgumentException("manual registration requires an explicit page edit command");
        }
        if (projectId == null) {
            throw new IllegalArgumentException("projectId is required");
        }
        ProjectPageEntity page = upsertPage(
                projectId,
                requireText(projectCode, "projectCode"),
                report,
                source, LocalDateTime.now(), null, false);
        writePageContent(page, report, source, replaceActions);
        return savedPage(projectCode, page);
    }

    private void writePageContent(ProjectPageEntity page, PageReport report, PageSource source, boolean replaceActions) {
        if (!active(page)) return;
        // Resources have no source column. Supplemental actions never replace them.
        if ((report.resources() != null || source == PageSource.AI_SCAN)
                && (source.name().equals(page.getSourceType())
                || source == PageSource.AI_SCAN && !PageSource.MANUAL.name().equals(page.getSourceType()))) {
            replaceResources(page, report.resources());
        }
        if (replaceActions) {
            synchronizeActions(page, report.actions(), source);
        } else if (report.actions() != null) {
            for (ActionInput action : report.actions()) upsertAction(page, action, source, null);
        }
    }

    private PageView savedPage(String projectCode, ProjectPageEntity page) {
        PageView saved = findPage(projectCode, page.getId()).orElseThrow();
        catalogChanged(projectCode, page.getPageKey());
        return saved;
    }

    @Transactional
    public boolean deletePage(String projectCode, Long pageId) {
        ProjectPageEntity page = pageMapper.selectOne(Wrappers.<ProjectPageEntity>lambdaQuery()
                .eq(ProjectPageEntity::getId, pageId)
                .eq(ProjectPageEntity::getProjectCode, requireText(projectCode, "projectCode"))
                .last("LIMIT 1 FOR UPDATE"));
        if (page == null) {
            return false;
        }
        invalidatePageEffectReviews(page.getId());
        resourceMapper.delete(Wrappers.<PageResourceEntity>lambdaQuery()
                .eq(PageResourceEntity::getPageId, pageId));
        actionMapper.delete(Wrappers.<PageActionEntity>lambdaQuery()
                .eq(PageActionEntity::getPageId, pageId));
        boolean deleted = pageMapper.deleteById(pageId) > 0;
        if (deleted) catalogChanged(page.getProjectCode(), page.getPageKey());
        return deleted;
    }

    @Transactional
    public boolean deletePage(Long pageId) {
        ProjectPageEntity page = pageId == null ? null : pageMapper.selectById(pageId);
        return page != null && deletePage(page.getProjectCode(), pageId);
    }

    private ProjectPageEntity upsertPage(
            Long projectId,
            String projectCode,
            PageReport report,
            PageSource source,
            LocalDateTime discoveredAt,
            ManualPageCommand manual,
            boolean freshScan) {
        if (report == null) {
            throw new IllegalArgumentException("page report is required");
        }
        String pageKey = requireText(report.pageKey(), "pageKey");
        ProjectPageEntity page = pageMapper.selectOne(Wrappers.<ProjectPageEntity>lambdaQuery()
                .eq(ProjectPageEntity::getProjectCode, projectCode)
                .eq(ProjectPageEntity::getPageKey, pageKey)
                .last("LIMIT 1 FOR UPDATE"));
        LocalDateTime now = LocalDateTime.now();
        boolean create = page == null;
        var previousContract = create ? null : pageContractFields(page);
        if (manual != null && !Objects.equals(manual.expectedPageId(), create ? null : page.getId())) {
            throw new IllegalArgumentException(manual.expectedPageId() == null
                    ? "页面键已登记，请从现有页面维护手动动作" : "页面标识已变化，请刷新后重新选择");
        }
        if (create) {
            page = new ProjectPageEntity();
            page.setProjectId(projectId);
            page.setProjectCode(projectCode);
            page.setPageKey(pageKey);
            page.setCreatedAt(now);
        } else if (!Objects.equals(page.getProjectId(), projectId)
                || !projectCode.equals(page.getProjectCode()) || !pageKey.equals(page.getPageKey())) {
            throw new IllegalArgumentException("page project ownership mismatch: " + pageKey);
        } else if (!active(page)) {
            if (source == PageSource.MANUAL) throw new IllegalArgumentException("已归档页面不能维护手动操作");
            if (!freshScan || !source.name().equals(page.getSourceType())) return page;
        } else if (source == PageSource.MANUAL && !source.name().equals(page.getSourceType())) {
            return page;
        }
        int incomingPriority = sourcePriority(source);
        int currentPriority = sourcePriority(page.getSourceType());
        boolean completeSnapshot = create || (freshScan && incomingPriority == currentPriority);
        if (completeSnapshot) {
            page.setModuleKey(textOrNull(report.moduleKey()));
            page.setModuleName(textOrNull(report.moduleName()));
            page.setName(firstText(report.name(), pageKey));
            page.setDescription(textOrNull(report.description()));
            page.setRoutePattern(textOrNull(report.routePattern()));
            page.setBusinessPageUrl(normalizeBusinessPageUrl(report.businessPageUrl()));
            page.setComponentPath(textOrNull(report.componentPath()));
            page.setSourceType(source.name());
        } else if (incomingPriority >= currentPriority) {
            if (StringUtils.hasText(report.moduleKey())) {
                page.setModuleKey(report.moduleKey().trim());
            }
            if (StringUtils.hasText(report.moduleName())) {
                page.setModuleName(report.moduleName().trim());
            }
            if (StringUtils.hasText(report.name())) {
                page.setName(report.name().trim());
            }
            if (StringUtils.hasText(report.description())) {
                page.setDescription(report.description().trim());
            }
            if (StringUtils.hasText(report.routePattern())) {
                page.setRoutePattern(report.routePattern().trim());
            }
            if (StringUtils.hasText(report.businessPageUrl())) {
                page.setBusinessPageUrl(normalizeBusinessPageUrl(report.businessPageUrl()));
            }
            if (StringUtils.hasText(report.componentPath())) {
                page.setComponentPath(report.componentPath().trim());
            }
            page.setSourceType(source.name());
        } else {
            page.setModuleKey(firstText(page.getModuleKey(), textOrNull(report.moduleKey())));
            page.setModuleName(firstText(page.getModuleName(), textOrNull(report.moduleName())));
        }
        page.setLifecycleStatus(PageLifecycle.ACTIVE.name());
        if (!create && !Objects.equals(previousContract, pageContractFields(page))) {
            invalidatePageEffectReviews(page.getId());
        }
        if (source == PageSource.AI_SCAN || source == PageSource.AI_ONBOARDING) {
            page.setLastDiscoveredAt(discoveredAt == null ? now : discoveredAt);
        }
        if (source != PageSource.AI_SCAN && incomingPriority >= currentPriority) {
            page.setLastVerifiedAt(now);
        }
        page.setUpdatedAt(now);
        if (create) {
            pageMapper.insert(page);
        } else {
            pageMapper.updateById(page);
        }
        return page;
    }

    private static boolean active(ProjectPageEntity page) {
        return PageLifecycle.ACTIVE.name().equalsIgnoreCase(page.getLifecycleStatus());
    }

    private ProjectPageEntity findEntityByKey(String projectCode, String pageKey) {
        return pageMapper.selectOne(Wrappers.<ProjectPageEntity>lambdaQuery()
                .eq(ProjectPageEntity::getProjectCode, projectCode)
                .eq(ProjectPageEntity::getPageKey, pageKey)
                .last("LIMIT 1"));
    }

    private void requireProjectIdentity(Long projectId, String projectCode) {
        Map<String, Object> project = capabilityClient.getProjectById(projectId);
        Object actualProjectCodeValue = project.get("projectCode");
        String actualProjectCode = actualProjectCodeValue == null
                ? null
                : textOrNull(String.valueOf(actualProjectCodeValue));
        if (!StringUtils.hasText(actualProjectCode)
                || !projectCode.equalsIgnoreCase(actualProjectCode)) {
            throw new IllegalArgumentException(
                    "projectId and projectCode do not refer to the same project");
        }
    }

    private void replaceResources(ProjectPageEntity page, List<ResourceInput> resources) {
        resourceMapper.delete(Wrappers.<PageResourceEntity>lambdaQuery()
                .eq(PageResourceEntity::getPageId, page.getId()));
        LocalDateTime now = LocalDateTime.now();
        for (ResourceInput input : resources == null ? List.<ResourceInput>of() : resources) {
            if (input == null) {
                continue;
            }
            PageResourceEntity entity = new PageResourceEntity();
            entity.setPageId(page.getId());
            entity.setProjectCode(page.getProjectCode());
            entity.setResourceType(requiredResourceType(input.resourceType()).name());
            entity.setResourceKey(requireText(input.resourceKey(), "resourceKey"));
            entity.setDisplayName(textOrNull(input.displayName()));
            entity.setLocation(textOrNull(input.location()));
            entity.setHttpMethod(textOrNull(input.httpMethod()));
            entity.setAccessMode(resourceAccess(input.accessMode()).name());
            entity.setMetadataJson(writeJsonOrNull(input.metadata()));
            entity.setCreatedAt(now);
            entity.setUpdatedAt(now);
            resourceMapper.insert(entity);
        }
    }

    private void synchronizeActions(
            ProjectPageEntity page,
            List<ActionInput> actions,
            PageSource source) {
        List<ActionInput> normalized = actions == null ? List.of() : actions;
        Set<String> reportedKeys = normalized.stream()
                .filter(Objects::nonNull)
                .map(ActionInput::actionKey)
                .filter(StringUtils::hasText)
                .map(String::trim)
                .collect(Collectors.toSet());
        List<PageActionEntity> existingForSource = actionMapper.selectList(
                Wrappers.<PageActionEntity>lambdaQuery()
                        .eq(PageActionEntity::getPageId, page.getId())
                        .eq(PageActionEntity::getSourceType, source.name())
                        .last("FOR UPDATE"));
        for (PageActionEntity existing : existingForSource) {
            if (source.name().equalsIgnoreCase(existing.getSourceType())
                    && !reportedKeys.contains(existing.getActionKey())) {
                if (source == PageSource.SDK) {
                    // Keep the policy floor if a browser removes and later re-reports an action.
                    if (!"INACTIVE".equalsIgnoreCase(existing.getStatus())) invalidateActionEffectReview(existing.getId());
                    existing.setStatus("INACTIVE");
                    existing.setUpdatedAt(LocalDateTime.now());
                    actionMapper.updateById(existing);
                } else {
                    invalidateActionEffectReview(existing.getId());
                    actionMapper.deleteById(existing.getId());
                }
            }
        }
        for (ActionInput input : normalized) {
            if (input == null) {
                continue;
            }
            upsertAction(page, input, source, null);
        }
    }

    private void upsertAction(ProjectPageEntity page, ActionInput input, PageSource source, ActionSyncSpec onboarding) {
        if (input == null) {
            throw new IllegalArgumentException("page action is required");
        }
        String actionKey = requireText(input.actionKey(), "actionKey");
        PageActionEntity existing = actionMapper.selectOne(Wrappers.<PageActionEntity>lambdaQuery()
                .eq(PageActionEntity::getPageId, page.getId())
                .eq(PageActionEntity::getActionKey, actionKey)
                .last("LIMIT 1 FOR UPDATE"));
        if (existing != null) {
            if (!Objects.equals(page.getId(), existing.getPageId()) || !actionKey.equals(existing.getActionKey())) {
                throw new IllegalArgumentException("页面动作标识不匹配，请核对大小写");
            }
            if (source == PageSource.MANUAL && !source.name().equals(existing.getSourceType())) {
                throw new IllegalArgumentException("动作键已由其他来源登记，不能以手动动作覆盖：" + actionKey);
            }
            if (sourcePriority(source) < sourcePriority(existing.getSourceType())) {
                if (onboarding != null && onboarding.confirmedPolicy()) {
                    updateConfirmedPolicy(existing, onboarding.submitPolicy());
                }
                return;
            }
        }
        insertAction(page, input, source, existing, onboarding);
    }

    private int sourcePriority(PageSource source) {
        return switch (source) {
            case AI_SCAN -> 1;
            case AI_ONBOARDING -> 2;
            case SDK -> 3;
            case MANUAL -> 4;
        };
    }

    @Override
    public Optional<CatalogPageSyncItem> currentCatalogPage(String projectCode, String pageKey) {
        return findPageByKey(projectCode, pageKey)
                .filter(page -> projectCode.equals(page.projectCode()) && pageKey.equals(page.pageKey())
                        && PageLifecycle.ACTIVE.name().equals(page.lifecycleStatus()))
                .map(page -> new CatalogPageSyncItem(page.pageKey(), page.moduleKey(), page.moduleName(),
                        page.name(), page.routePattern(), page.componentPath(), page.actions().stream()
                        .filter(action -> "ACTIVE".equalsIgnoreCase(action.status()))
                        .map(action -> new ActionSyncSpec(action.actionKey(), action.title(), action.riskLevel(),
                                action.confirmRequired(), action.submitPolicy()))
                        .toList()));
    }

    private int sourcePriority(String source) {
        if (!StringUtils.hasText(source)) {
            return 0;
        }
        try {
            return sourcePriority(PageSource.valueOf(source.trim().toUpperCase()));
        } catch (IllegalArgumentException ex) {
            return 0;
        }
    }

    /** A human choice can tighten an external action's policy, never replace its declaration. */
    private void updateConfirmedPolicy(PageActionEntity action, String policy) {
        if (!"ACTIVE".equalsIgnoreCase(action.getStatus()) || !StringUtils.hasText(policy)) return;
        if ("AUTO".equalsIgnoreCase(policy) && Boolean.TRUE.equals(action.getConfirmRequired())) {
            throw new IllegalArgumentException("请先在动作来源核对强制确认要求：" + action.getActionKey());
        }
        var previousContract = actionContractFields(action);
        action.setSubmitPolicy(policy);
        action.setConfirmRequired(!"AUTO".equalsIgnoreCase(policy));
        if (!Objects.equals(previousContract, actionContractFields(action))) {
            invalidateActionEffectReview(action.getId());
            action.setUpdatedAt(LocalDateTime.now());
            actionMapper.updateById(action);
        }
    }

    private void insertAction(
            ProjectPageEntity page,
            ActionInput input,
            PageSource source,
            PageActionEntity existing,
            ActionSyncSpec onboarding) {
        LocalDateTime now = LocalDateTime.now();
        boolean create = existing == null;
        PageActionEntity entity = create ? new PageActionEntity() : existing;
        var previousContract = create ? null : actionContractFields(entity);
        boolean automatedUpdate = !create && source != PageSource.MANUAL;
        boolean partial = onboarding != null && !create;
        List<String> priorAllowedAgents = automatedUpdate || input.allowedAgentIds() == null
                ? readStringList(objectMapper, entity.getAllowedAgentIdsJson()) : List.of();
        entity.setPageId(page.getId());
        entity.setProjectId(page.getProjectId());
        entity.setProjectCode(page.getProjectCode());
        entity.setPageKey(page.getPageKey());
        entity.setActionKey(requireText(input.actionKey(), "actionKey"));
        entity.setTitle(firstText(input.title(), entity.getActionKey()));
        if (!partial) {
            entity.setDescription(textOrNull(input.description()));
            entity.setActionType(firstText(input.actionType(), "PAGE_ACTION"));
            if (!automatedUpdate || StringUtils.hasText(input.permissionKey())) {
                entity.setPermissionKey(textOrNull(input.permissionKey()));
            }
            entity.setInputSchemaJson(writeJson(onboarding == null ? input.inputSchema() : Map.of("type", "object")));
            entity.setOutputSchemaJson(writeJson(input.outputSchema()));
            entity.setSampleArgsJson(writeJson(input.sampleArgs()));
            entity.setAllowedAgentIdsJson(writeJson(!priorAllowedAgents.isEmpty() ? priorAllowedAgents
                    : input.allowedAgentIds() == null ? List.of() : input.allowedAgentIds()));
            entity.setImplementationRef(textOrNull(input.implementationRef()));
            if (source != PageSource.MANUAL || create || input.metadata() != null) {
                entity.setMetadataJson(writeJsonOrNull(input.metadata()));
            }
        }
        String reportedRisk = firstText(input.riskLevel(), "READ").toUpperCase(java.util.Locale.ROOT);
        String previousRisk = entity.getRiskLevel();
        if (automatedUpdate && ("IRREVERSIBLE".equalsIgnoreCase(previousRisk)
                || ("WRITE".equalsIgnoreCase(previousRisk) && !"IRREVERSIBLE".equals(reportedRisk)))) {
            reportedRisk = previousRisk;
        }
        entity.setRiskLevel(reportedRisk);
        boolean confirmedPolicy = onboarding != null && onboarding.confirmedPolicy();
        if (onboarding != null && (confirmedPolicy || !StringUtils.hasText(entity.getSubmitPolicy()))
                && StringUtils.hasText(onboarding.submitPolicy())) {
            entity.setSubmitPolicy(onboarding.submitPolicy());
        }
        boolean confirm = Boolean.TRUE.equals(input.confirmRequired())
                || (automatedUpdate && Boolean.TRUE.equals(entity.getConfirmRequired()));
        if (StringUtils.hasText(entity.getSubmitPolicy())) {
            // Preserve a human choice across repeated checkpoint reports. A stronger SDK
            // declaration still takes precedence over a previously automatic action.
            boolean riskIncreased = !create && !"READ".equals(reportedRisk) && !reportedRisk.equalsIgnoreCase(previousRisk);
            if ("AUTO".equalsIgnoreCase(entity.getSubmitPolicy()) && !confirmedPolicy
                    && (riskIncreased || onboarding == null && confirm)) {
                entity.setSubmitPolicy("PAGE_CONFIRM");
            }
            confirm = !"AUTO".equalsIgnoreCase(entity.getSubmitPolicy());
        }
        entity.setConfirmRequired(confirm);
        entity.setSourceType(source.name());
        if (!automatedUpdate) entity.setStatus("ACTIVE");
        if (!create && !Objects.equals(previousContract, actionContractFields(entity))) {
            invalidateActionEffectReview(entity.getId());
        }
        entity.setLastVerifiedAt(now);
        entity.setUpdatedAt(now);
        if (create) {
            entity.setCreatedAt(now);
            actionMapper.insert(entity);
        } else {
            actionMapper.updateById(entity);
        }
    }

    private java.util.List<Object> pageContractFields(ProjectPageEntity page) {
        return java.util.Arrays.asList(page.getId(), page.getProjectId(), page.getProjectCode(), page.getPageKey(),
                page.getName(), page.getDescription(), page.getRoutePattern(), page.getBusinessPageUrl(),
                page.getComponentPath(), page.getSourceType(), page.getLifecycleStatus());
    }

    private java.util.List<Object> actionContractFields(PageActionEntity entity) {
        var action = toActionView(entity);
        return java.util.Arrays.asList(action.id(), action.pageId(), action.projectId(), action.projectCode(),
                action.pageKey(), action.actionKey(), action.title(), action.description(), action.actionType(),
                action.riskLevel(), action.confirmRequired(), action.permissionKey(), action.inputSchema(),
                action.outputSchema(), action.sampleArgs(), action.allowedAgentIds(), action.implementationRef(),
                action.sourceType(), action.status(), action.metadata(), action.submitPolicy());
    }

    private List<PageView> hydrate(List<ProjectPageEntity> pages) {
        if (pages.isEmpty()) {
            return List.of();
        }
        List<Long> pageIds = pages.stream().map(ProjectPageEntity::getId).toList();
        Map<Long, List<PageResourceEntity>> resources = resourceMapper.selectList(
                        Wrappers.<PageResourceEntity>lambdaQuery()
                                .in(PageResourceEntity::getPageId, pageIds)
                                .orderByAsc(PageResourceEntity::getResourceType)
                                .orderByAsc(PageResourceEntity::getId))
                .stream()
                .collect(Collectors.groupingBy(
                        PageResourceEntity::getPageId,
                        LinkedHashMap::new,
                        Collectors.toList()));
        Map<Long, List<PageActionEntity>> actions = actionMapper.selectList(
                        Wrappers.<PageActionEntity>lambdaQuery()
                                .in(PageActionEntity::getPageId, pageIds)
                                .orderByAsc(PageActionEntity::getId))
                .stream()
                .collect(Collectors.groupingBy(
                        PageActionEntity::getPageId,
                        LinkedHashMap::new,
                        Collectors.toList()));
        return pages.stream()
                .map(page -> toPageView(
                        page,
                        resources.getOrDefault(page.getId(), List.of()),
                        actions.getOrDefault(page.getId(), List.of())))
                .toList();
    }

    private PageView toPageView(
            ProjectPageEntity page,
            List<PageResourceEntity> resources,
            List<PageActionEntity> actions) {
        return new PageView(
                page.getId(),
                page.getProjectId(),
                page.getProjectCode(),
                page.getPageKey(),
                page.getModuleKey(),
                page.getModuleName(),
                page.getName(),
                page.getDescription(),
                page.getRoutePattern(),
                page.getBusinessPageUrl(),
                page.getComponentPath(),
                page.getSourceType(),
                page.getLifecycleStatus(),
                page.getLastDiscoveredAt(),
                page.getLastVerifiedAt(),
                resources.stream().map(this::toResourceView).toList(),
                actions.stream().map(this::toActionView).toList());
    }

    private String normalizeBusinessPageUrl(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            URI uri = URI.create(value.trim()).normalize();
            String scheme = uri.getScheme();
            if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || !StringUtils.hasText(uri.getHost())) {
                throw new IllegalArgumentException();
            }
            return uri.toString();
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "businessPageUrl must be an absolute HTTP(S) business page URL");
        }
    }

    private ResourceView toResourceView(PageResourceEntity entity) {
        return new ResourceView(
                entity.getId(),
                entity.getResourceType(),
                entity.getResourceKey(),
                entity.getDisplayName(),
                entity.getLocation(),
                entity.getHttpMethod(),
                entity.getAccessMode(),
                readNode(objectMapper, entity.getMetadataJson()));
    }

    private ActionView toActionView(PageActionEntity entity) {
        return new ActionView(
                entity.getId(),
                entity.getPageId(),
                entity.getProjectId(),
                entity.getProjectCode(),
                entity.getPageKey(),
                entity.getActionKey(),
                entity.getTitle(),
                entity.getDescription(),
                entity.getActionType(),
                entity.getRiskLevel(),
                Boolean.TRUE.equals(entity.getConfirmRequired()),
                entity.getPermissionKey(),
                readNode(objectMapper, entity.getInputSchemaJson()),
                readNode(objectMapper, entity.getOutputSchemaJson()),
                readNode(objectMapper, entity.getSampleArgsJson()),
                readStringList(objectMapper, entity.getAllowedAgentIdsJson()),
                entity.getImplementationRef(),
                entity.getSourceType(),
                entity.getStatus(),
                readNode(objectMapper, entity.getMetadataJson()),
                entity.getLastVerifiedAt(),
                entity.getSubmitPolicy());
    }

    private ResourceType requiredResourceType(String value) {
        return PageWorkbenchValues.requiredEnum(ResourceType.class, value, "resourceType");
    }

    private ResourceAccess resourceAccess(String value) {
        return StringUtils.hasText(value)
                ? PageWorkbenchValues.requiredEnum(ResourceAccess.class, value, "accessMode")
                : ResourceAccess.READ_ONLY;
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value == null ? Map.of() : value);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("page catalog value is not JSON serializable", ex);
        }
    }

    private String writeJsonOrNull(Object value) {
        return value == null ? null : writeJson(value);
    }
}
