package com.enterprise.ai.capability.module;

import com.enterprise.ai.common.capability.ProjectModuleCatalog;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.enterprise.ai.capability.module.ProjectModuleStore.*;

/** The directory owns organization only. It never changes grants or executable contracts. */
@Service
@RequiredArgsConstructor
public class ProjectModuleService {
    private static final Ownership UNASSIGNED = new Ownership(null, false, 0, List.of());
    private final ProjectModuleStore store;
    private final ObjectMapper json;

    @Transactional(readOnly = true)
    public ProjectModuleCatalog get(Long projectId) {
        var project = store.requireProject(projectId, false);
        return catalog(project, store.assets(projectId));
    }

    @Transactional(readOnly = true)
    public Scope scope(Long projectId) {
        store.requireProject(projectId, false);
        return new Scope(projectId, List.copyOf(store.modules(projectId)), List.copyOf(store.members(projectId)));
    }

    @Transactional
    public ProjectModuleCatalog create(Long projectId, Create request, Long actor) {
        require(request != null, "请填写模块信息");
        var project = store.requireProject(projectId, true);
        String name = name(request.name());
        requireUniqueName(store.modules(projectId), name, null);
        store.insertModules(projectId, List.of(new Entry(newKey(), name, description(request.description()),
                "ACTIVE", 1)), actor);
        return catalog(project, store.assets(projectId));
    }

    @Transactional
    public ProjectModuleCatalog update(Long projectId, String moduleKey, Update request, Long actor) {
        require(request != null && request.expectedRevision() != null, "请提供模块修订号");
        var project = store.requireProject(projectId, true);
        var modules = store.modules(projectId);
        var current = modules.stream().filter(m -> m.moduleKey().equals(moduleKey)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("模块不存在或不属于当前项目"));
        checkRevision(current.revision(), request.expectedRevision());
        require("ACTIVE".equals(current.status()), "已归档的模块无法修改");
        String status = request.status() == null ? current.status() : request.status();
        require("ACTIVE".equals(status) || "ARCHIVED".equals(status), "模块状态无效");
        if ("ARCHIVED".equals(status)) {
            if (store.inUse(projectId, moduleKey)) {
                throw new IllegalStateException("模块仍有主归属或跨模块引用，请先调整资源归属");
            }
            throw new IllegalStateException("请先通过归档流程核对页面与智能体引用");
        }
        String name = name(request.name());
        if (!current.name().equals(name)) requireUniqueName(modules, name, moduleKey);
        var edited = new Entry(moduleKey, name, description(request.description()), status, current.revision());
        if (!edited.equals(current)) store.update(projectId, edited, actor);
        return catalog(project, store.assets(projectId));
    }

    @Transactional
    public Entry archive(Long projectId, String key, Archive request, Long actor) {
        require(request != null && request.phase() != null, "缺少归档阶段");
        store.requireProject(projectId, true);
        var current = store.modules(projectId).stream().filter(m -> m.moduleKey().equals(key)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("模块不属于当前项目"));
        checkRevision(current.revision(), request.expectedRevision());
        boolean pending = "ARCHIVING".equals(current.status());
        // A fresh PREPARE can recover an interrupted check and fences its older revision.
        String next = switch (request.phase()) {
            case "PREPARE" -> {
                require(pending || "ACTIVE".equals(current.status()), "该模块已归档");
                yield "ARCHIVING";
            }
            case "COMMIT", "CANCEL" -> {
                require(pending, "该模块未进入归档检查");
                yield "COMMIT".equals(request.phase()) ? "ARCHIVED" : "ACTIVE";
            }
            default -> throw new IllegalArgumentException("归档阶段无效");
        };
        if (!"ACTIVE".equals(next) && store.inUse(projectId, key)) {
            throw new IllegalStateException("模块仍有主归属或跨模块引用，请先调整资源归属");
        }
        var row = new Entry(key, current.name(), current.description(), next, current.revision());
        store.update(projectId, row, actor);
        return new Entry(key, row.name(), row.description(), next, row.revision() + 1);
    }

    @Transactional(readOnly = true)
    public ActiveKeys activeKeys(Long projectId) {
        store.requireProject(projectId, false);
        return new ActiveKeys(projectId, store.modules(projectId).stream()
                .filter(entry -> "ACTIVE".equals(entry.status())).map(Entry::moduleKey).toList());
    }

    @Transactional
    public ProjectModuleCatalog assign(Long projectId, Assignments request, Long actor) {
        require(request != null && request.items() != null && !request.items().isEmpty()
                && request.items().size() <= 100, "一次请选择 1 至 100 个能力");
        var project = store.requireProject(projectId, true);
        Set<String> active = store.modules(projectId).stream().filter(m -> "ACTIVE".equals(m.status()))
                .map(Entry::moduleKey).collect(Collectors.toSet());
        var owners = store.ownerships(projectId);
        var assets = store.assets(projectId);
        var subjects = assets.stream().map(Asset::subject).collect(Collectors.toSet());
        var seen = new HashSet<Subject>();
        var changed = new LinkedHashMap<Subject, Ownership>();
        for (Assignment item : request.items()) {
            require(item != null && item.subjectId() != null && item.subjectId() > 0, "资源身份无效");
            var subject = new Subject(item.subjectType(), item.subjectId());
            require(subjects.contains(subject) && seen.add(subject), "资源重复、不存在或不属于当前项目与类型");
            var current = owners.getOrDefault(subject, UNASSIGNED);
            checkRevision(current.revision(), item.expectedRevision());
            String primary = item.primaryModuleKey();
            List<String> references = item.referenceModuleKeys();
            require(primary == null || active.contains(primary), "主模块不存在、已归档或不属于当前项目");
            require(references != null && references.size() <= 32 && active.containsAll(references)
                    && new HashSet<>(references).size() == references.size(), "引用模块无效、重复或超过 32 个");
            require(primary == null || !references.contains(primary), "主模块不能同时作为引用模块");
            var next = new Ownership(primary, true, current.revision(), references.stream().sorted().toList());
            if (!current.equals(next)) changed.put(subject, next);
        }
        changed.forEach((subject, next) -> store.replace(projectId, subject, next, actor));
        return catalog(project, assets);
    }

    // An organization edit never mutates assets. Reuse the locked snapshot and verify each contract only once.
    private ProjectModuleCatalog catalog(Project project, List<Asset> assets) {
        long projectId = project.id();
        var modules = store.modules(projectId);
        var owners = store.ownerships(projectId);
        var resources = new ArrayList<Resource>(assets.size());
        for (Asset asset : assets) {
            Subject subject = asset.subject();
            var owner = owners.getOrDefault(subject, UNASSIGNED);
            resources.add(new Resource(subject.type(), subject.id(), asset.qualifiedName(), asset.title(), asset.status(),
                    owner.primary(), List.copyOf(owner.references()), owner.revision(), owner.manual(), asset.risk(),
                    asset.methodEnabled(), asset.methodDescription(), asset.sourceAvailability()));
        }
        return new ProjectModuleCatalog(projectId, List.copyOf(modules), List.copyOf(resources),
                hints(project, assets));
    }

    private List<Hint> hints(Project project, List<Asset> assets) {
        if (project.code() == null || project.code().isBlank()
                || assets.isEmpty()) return List.of();
        var cards = store.cardDomains(project);
        if (cards.isEmpty()) return List.of();
        return ModuleDomainHints.match(project, assets, cards, store.projectDomains(project), json);
    }

    private static String newKey() {
        return "m_" + UUID.randomUUID().toString().replace("-", "");
    }

    private static String name(String input) {
        require(input != null && !input.isBlank() && input.strip().length() <= 256
                && input.codePoints().noneMatch(Character::isISOControl), "模块名称须为 1 至 256 个有效字符");
        return input.strip();
    }

    private static String description(String input) {
        String value = input == null ? "" : input.strip();
        require(value.length() <= 1000 && value.indexOf(0) == -1, "模块说明最多 1000 字");
        return value;
    }

    private static void requireUniqueName(List<Entry> modules, String name, String except) {
        require(modules.stream().noneMatch(m -> !m.moduleKey().equals(except) && !"ARCHIVED".equals(m.status())
                && m.name().equalsIgnoreCase(name)), "项目中已有同名模块，请使用其他名称");
    }

    private static void checkRevision(long revision, Long expected) {
        require(expected != null && expected >= 0, "请提供有效修订号");
        if (expected != revision) throw new IllegalStateException("模块或资源归属已变化，请刷新后核对");
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}
