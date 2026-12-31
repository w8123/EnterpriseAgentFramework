package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.common.capability.ProjectModuleCatalog;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.Assignment;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.Entry;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.client.capability.ProjectModuleClient;
import com.enterprise.ai.control.pageworkbench.application.InitialPageModulePort;
import com.enterprise.ai.control.pageworkbench.application.PageModuleAssignments;
import com.enterprise.ai.control.runtime.AgentProjectModulePort;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/** One project view. Only the service owning the subject may change its primary and references. */
@Service
@RequiredArgsConstructor
public class BusinessResourceDirectory implements AgentProjectModulePort, InitialPageModulePort {
    private final CapabilityProjectOnboardingClient projects;
    private final ProjectModuleClient modules;
    private final PageModuleAssignments pages;
    private final ModuleSuggestions suggestions;
    private final ProjectModuleEpoch epochs;
    private final TransactionOperations transactions;

    record Project(long id, String code, String name, boolean canManage,
                   String projectKind, String businessPageUrl, boolean openapiDocumentUploaded) {
    }

    public record ReleaseSummary(int revision, boolean enabled, boolean allowProject, boolean pagesEnabled) {}

    public record Directory(long projectId, String projectCode, String projectName, boolean canManage,
                            String projectKind, String businessPageUrl, boolean openapiDocumentUploaded,
                            List<Entry> modules, List<Item> resources,
                            ModuleSuggestions.Preview moduleSuggestions,
                            ReleaseSummary release) {
        public Directory(long projectId, String projectCode, String projectName, boolean canManage,
                         String projectKind, String businessPageUrl, boolean openapiDocumentUploaded,
                         List<Entry> modules, List<Item> resources,
                         ModuleSuggestions.Preview moduleSuggestions) {
            this(projectId, projectCode, projectName, canManage, projectKind, businessPageUrl,
                    openapiDocumentUploaded, modules, resources, moduleSuggestions, null);
        }

        public Directory withGovernance(ReleaseSummary nextRelease, List<Item> nextResources) {
            return new Directory(projectId, projectCode, projectName, canManage, projectKind,
                    businessPageUrl, openapiDocumentUploaded, modules, List.copyOf(nextResources),
                    moduleSuggestions, nextRelease);
        }
    }

    public record Item(String subjectType, long subjectId, String qualifiedName, String title, String status,
                       String primaryModuleKey, List<String> referenceModuleKeys, long revision, boolean manual,
                       String riskLevel, String legacyModuleKey, String legacyModuleName,
                       String routePattern, String componentPath, Integer actionCount,
                       Boolean methodEnabled, String methodDescription, String sourceAvailability,
                       String stage, String stageLabel) {
        public Item(String subjectType, long subjectId, String qualifiedName, String title, String status,
                    String primaryModuleKey, List<String> referenceModuleKeys, long revision, boolean manual,
                    String riskLevel, String legacyModuleKey, String legacyModuleName,
                    String routePattern, String componentPath, Integer actionCount,
                    Boolean methodEnabled, String methodDescription, String sourceAvailability) {
            this(subjectType, subjectId, qualifiedName, title, status, primaryModuleKey, referenceModuleKeys,
                    revision, manual, riskLevel, legacyModuleKey, legacyModuleName, routePattern, componentPath,
                    actionCount, methodEnabled, methodDescription, sourceAvailability, null, null);
        }

        public Item withStage(String nextStage, String nextLabel) {
            return new Item(subjectType, subjectId, qualifiedName, title, status, primaryModuleKey,
                    referenceModuleKeys, revision, manual, riskLevel, legacyModuleKey, legacyModuleName,
                    routePattern, componentPath, actionCount, methodEnabled, methodDescription,
                    sourceAvailability, nextStage, nextLabel);
        }

        static Item capability(ProjectModuleCatalog.Resource c) {
            return new Item(c.subjectType(), c.subjectId(), c.qualifiedName(), c.title(), c.status(), c.primaryModuleKey(),
                    c.referenceModuleKeys(), c.revision(), c.manual(),
                    c.riskLevel(), null, null, null, null, null,
                    c.methodEnabled(), c.methodDescription(), c.sourceAvailability());
        }

        static Item page(PageModuleAssignments.Page p) {
            return new Item("PAGE", p.pageId(), p.pageKey(), p.title(), p.status(), p.primary(), p.references(),
                    p.revision(), p.revision() > 0, null, p.legacyModuleKey(), p.legacyModuleName(),
                    p.routePattern(), p.componentPath(), p.actionCount(), null, null, null);
        }
    }

    Project project(String code, boolean canManage) {
        var info = request(() -> projects.getProjectByCode(code));
        if (info == null || !code.equals(info.get("projectCode")) || !(info.get("projectId") instanceof Number id)
                || id.longValue() <= 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "项目不存在或项目标识不一致");
        }
        String projectKind = info.get("projectKind") instanceof String kind && !kind.isBlank() ? kind.trim() : null;
        String businessPageUrl = info.get("businessPageUrl") instanceof String url && !url.isBlank() ? url.trim() : null;
        boolean openapiUploaded = Boolean.TRUE.equals(info.get("openapiDocumentUploaded"));
        return new Project(id.longValue(), code, Objects.toString(info.get("name"), code), canManage,
                projectKind, businessPageUrl, openapiUploaded);
    }

    Directory get(Project project) {
        return view(project, request(() -> modules.get(project.id())));
    }

    Directory create(Project project, ProjectModuleCatalog.Create command) {
        return view(project, request(() -> modules.create(project.id(), command)));
    }

    Directory update(Project project, String key, ProjectModuleCatalog.Update command) {
        // Archiving requires cross-service reference checks. This route permits metadata edits only.
        if (!"ACTIVE".equals(command.status()) || !key.matches("m_[0-9a-f]{32}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "仅支持编辑有效模块的名称和说明");
        }
        return view(project, request(() -> modules.update(project.id(), key, command)));
    }

    @Override
    public Prepared prepare(long projectId, String projectCode, String moduleKey) {
        var project = project(projectCode, true);
        if (project.id() != projectId) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "页面所属项目已变化，请刷新后重试");
        }
        long epoch = epochs.snapshot(projectId);
        var active = activeModules(projectId, request(() -> modules.get(projectId))).keySet();
        if (!active.contains(moduleKey)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "正式模块已变化，请刷新后重试");
        }
        return new Prepared(() -> epochs.lock(projectId, epoch),
                pageId -> pages.assign(projectId, projectCode,
                        List.of(new Assignment("PAGE", pageId, moduleKey, List.of(), 0L)), active));
    }

    public Directory assign(Project project, ProjectModuleCatalog.Assignments command) {
        List<Assignment> items = command.items();
        Set<String> kinds = new HashSet<>();
        if (items == null || items.isEmpty() || items.size() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "每次请选择 1 到 100 项资源");
        }
        for (var item : items) {
            if (item == null || item.subjectType() == null || !Set.of("PAGE", "BUSINESS_METHOD", "HTTP_API").contains(item.subjectType())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不支持的项目资源类型");
            }
            kinds.add(item.subjectType());
        }
        if (!kinds.contains("PAGE")) {
            return view(project, request(() -> modules.assign(project.id(), command)));
        }
        if (kinds.size() != 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "页面与能力请分批调整");
        }
        long epoch = epochs.snapshot(project.id());
        var active = activeModules(project.id(), request(() -> modules.get(project.id())));
        transactions.executeWithoutResult(status -> {
            epochs.lock(project.id(), epoch);
            assignPages(project, items, active.keySet());
        });
        return get(project);
    }

    void assignPages(Project project, List<Assignment> items, Set<String> active) {
        pages.assign(project.id(), project.code(), items, active);
    }

    private Directory view(Project project, ProjectModuleCatalog catalog) {
        activeModules(project.id(), catalog);
        List<Item> all = new ArrayList<>();
        for (var resource : catalog.resources()) {
            if (!"REMOVED".equals(resource.status())) all.add(Item.capability(resource));
        }
        for (var page : pages.list(project.id(), project.code())) all.add(Item.page(page));
        return new Directory(project.id(), project.code(), project.name(), project.canManage(),
                project.projectKind(), project.businessPageUrl(), project.openapiDocumentUploaded(),
                catalog.modules(), List.copyOf(all), suggestions.preview(project, catalog, all));
    }

    private static Map<String, String> activeModules(long projectId, ProjectModuleCatalog catalog) {
        if (catalog == null || !Objects.equals(projectId, catalog.projectId()) || catalog.resources() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "业务模块目录与当前项目不一致");
        }
        return names(catalog.modules());
    }

    private static Map<String, String> names(List<Entry> modules) {
        if (modules == null) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "未取得业务模块");
        Map<String, String> names = new LinkedHashMap<>();
        for (Entry module : modules) {
            if (!"ACTIVE".equals(module.status())) continue;
            if (!StringUtils.hasText(module.moduleKey()) || !StringUtils.hasText(module.name())
                    || names.putIfAbsent(module.moduleKey(), module.name()) != null) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "业务模块目录标识不完整");
            }
        }
        return names;
    }

    /** Project module membership is a selection input. Neither cross-references nor legacy labels grant access. */
    @Override
    public Map<String, Map<String, String>> groups(Long projectId, String projectCode) {
        if (projectId == null || !StringUtils.hasText(projectCode) || project(projectCode, false).id() != projectId) {
            throw new IllegalStateException("项目身份不一致，无法核对模块范围");
        }
        var catalog = request(() -> modules.scope(projectId));
        if (catalog == null || !projectId.equals(catalog.projectId()) || catalog.resources() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "项目模块范围与当前项目不一致");
        }
        var active = names(catalog.modules());
        Map<String, Map<String, String>> result = new LinkedHashMap<>();
        for (var resource : catalog.resources()) {
            String ref = resource.qualifiedName();
            if (ref == null || !(ref.startsWith(projectCode + ":") || ref.startsWith("http-api:" + projectCode + ":"))) {
                throw new IllegalStateException("业务能力来源与项目不一致");
            }
            addPrimary(result, active, "CAPABILITY:" + ref, resource.primaryModuleKey());
        }
        pages.primary(projectId, projectCode).forEach((key, primary) -> addPrimary(result, active, "PAGE:" + key, primary));
        return Map.copyOf(result);
    }

    private static void addPrimary(Map<String, Map<String, String>> result, Map<String, String> active,
                                   String resource, String primary) {
        if (primary == null) return;
        if (!active.containsKey(primary) || result.putIfAbsent(resource,
                Map.of("project-module:" + primary, active.get(primary))) != null) {
            throw new IllegalStateException("资源的正式模块归属不完整");
        }
    }

    private static <T> T request(Supplier<T> call) {
        try {
            return call.get();
        } catch (FeignException e) {
            throw switch (e.status()) {
                case 400, 422 -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "请核对模块名称、归属、版本及跨模块引用");
                case 403 -> new ResponseStatusException(HttpStatus.FORBIDDEN, "无权操作该项目的业务资源");
                case 404 -> new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到指定项目、业务模块或资源");
                case 409 -> new ResponseStatusException(HttpStatus.CONFLICT, "业务模块或归属已变化，请刷新后重新核对");
                default -> new ResponseStatusException(HttpStatus.BAD_GATEWAY, "业务模块服务暂不可用，请刷新后核对当前状态");
            };
        }
    }
}
