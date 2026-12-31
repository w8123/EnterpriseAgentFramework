package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.common.capability.ProjectModuleCatalog.Assignment;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.Assignments;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.Create;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.Entry;
import com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingModulePort;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Directory;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Item;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Project;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class OnboardingModuleAlignment implements ProjectOnboardingModulePort {
    private final BusinessResourceDirectory directory;
    private final ProjectModuleEpoch epochs;

    private record Subject(String kind, String ref) {}

    @Override
    public Alignment align(long projectId, String projectCode, List<Candidate> selected) {
        Project project = directory.project(projectCode, true);
        if (projectId != project.id() || selected.isEmpty()) throw invalid();
        Directory view = directory.get(project);
        var membership = new LinkedHashMap<Subject, List<Candidate>>();
        var targets = new LinkedHashMap<String, String>();
        var pending = new ArrayList<Candidate>();
        var seen = new HashSet<String>();
        // Check all candidates and assets before making the first cross-service write.
        for (Candidate candidate : selected) {
            if (!seen.add(candidate.sourceKey()) || candidate.name().isBlank()) throw invalid();
            var match = resolve(view, candidate);
            if (match == null) {
                if (pending.stream().anyMatch(c -> c.name().equalsIgnoreCase(candidate.name()))) throw duplicate();
                pending.add(candidate);
            } else {
                if (targets.containsValue(match.moduleKey())) throw duplicate();
                targets.put(candidate.sourceKey(), match.moduleKey());
            }
            for (String page : candidate.pageKeys()) {
                membership.computeIfAbsent(new Subject("PAGE", page), k -> new ArrayList<>()).add(candidate);
            }
            for (String method : candidate.methodRefs()) {
                membership.computeIfAbsent(new Subject("BUSINESS_METHOD", method), k -> new ArrayList<>()).add(candidate);
            }
        }
        Map<Subject, Item> resources = subjects(view, membership.keySet());
        // If a later request fails, retry by the same unique name. Never rename an existing module.
        for (Candidate candidate : pending) {
            view = directory.create(project, new Create(candidate.name(), candidate.description()));
            Entry created = resolve(view, candidate);
            if (created == null || targets.containsValue(created.moduleKey())) throw invalid();
            targets.put(candidate.sourceKey(), created.moduleKey());
        }
        List<Assignment> pages = new ArrayList<>(), methods = new ArrayList<>();
        Map<Subject, Assignment> changes = new LinkedHashMap<>();
        for (var row : membership.entrySet()) {
            Assignment assignment = plan(resources.get(row.getKey()), row.getValue(), targets);
            if (assignment != null) {
                changes.put(row.getKey(), assignment);
                ("PAGE".equals(assignment.subjectType()) ? pages : methods).add(assignment);
            }
        }
        assign(project, methods);
        // Check the remote write before sampling local assignments. A concurrent PREPARE either
        // appears in this view or invalidates the epoch before Control can commit.
        long epoch = epochs.snapshot(projectId);
        Directory current = directory.get(project);
        Set<String> active = new HashSet<>();
        for (Entry module : current.modules()) {
            if ("ACTIVE".equals(module.status())) active.add(module.moduleKey());
        }
        if (!active.containsAll(targets.values())) throw invalid();
        var after = subjects(current, membership.keySet());
        for (var row : changes.entrySet()) {
            Item item = after.get(row.getKey());
            Assignment requested = row.getValue();
            if ("PAGE".equals(requested.subjectType())) {
                if (requested.subjectId() != item.subjectId() || requested.expectedRevision() != item.revision()) throw invalid();
            } else if (!requested.primaryModuleKey().equals(item.primaryModuleKey())
                    || !item.referenceModuleKeys().containsAll(requested.referenceModuleKeys())) throw invalid();
        }
        return new Alignment(Map.copyOf(targets), () -> epochs.lock(projectId, epoch),
                () -> {
                    for (int i = 0; i < pages.size(); i += 100) {
                        directory.assignPages(project, pages.subList(i, Math.min(i + 100, pages.size())), active);
                    }
                });
    }

    private static Entry resolve(Directory view, Candidate candidate) {
        // Only server-maintained bindings survive renames. A stale binding must never fall back to a name.
        var matches = view.modules().stream().filter(m -> candidate.formalKey() != null
                ? m.moduleKey().equals(candidate.formalKey()) : !"ARCHIVED".equals(m.status())
                && m.name().equalsIgnoreCase(candidate.name())).toList();
        if (matches.size() > 1) throw duplicate();
        if (matches.isEmpty() && candidate.formalKey() == null) return null;
        if (matches.isEmpty() || !"ACTIVE".equals(matches.get(0).status())) throw invalid();
        return matches.get(0);
    }

    private static Map<Subject, Item> subjects(Directory view, Set<Subject> required) {
        var results = new LinkedHashMap<Subject, Item>();
        for (Item item : view.resources()) {
            var key = new Subject(item.subjectType(), item.qualifiedName());
            if (!required.contains(key)) continue;
            if (results.putIfAbsent(key, item) != null
                    || "BUSINESS_METHOD".equals(key.kind()) && !"ACCEPTED".equals(item.status())) throw invalid();
        }
        if (results.size() != required.size()) throw invalid();
        return results;
    }

    private static Assignment plan(Item asset, List<Candidate> membership, Map<String, String> targets) {
        String owner = asset.primaryModuleKey();
        // An explicit unassignment is a decision too. Preserve it and all existing references.
        if (owner == null && (asset.manual() || asset.revision() > 0)) return null;
        boolean unassigned = owner == null;
        if (unassigned) owner = targets.get(membership.get(0).sourceKey());
        var refs = new LinkedHashSet<>(asset.referenceModuleKeys());
        for (Candidate module : membership) {
            // Do not re-add a reference removed by hand on a later confirmation.
            if (unassigned || module.formalKey() == null) refs.add(targets.get(module.sourceKey()));
        }
        refs.remove(owner);
        if (!unassigned && refs.equals(new HashSet<>(asset.referenceModuleKeys()))) return null;
        if (refs.size() > 32) throw new IllegalStateException("资源引用模块超过 32 个，请先核对模块划分");
        return new Assignment(asset.subjectType(), asset.subjectId(), owner, List.copyOf(refs), asset.revision());
    }

    private void assign(Project project, List<Assignment> items) {
        for (int i = 0; i < items.size(); i += 100) {
            directory.assign(project, new Assignments(items.subList(i, Math.min(i + 100, items.size()))));
        }
    }

    private static IllegalStateException duplicate() {
        return new IllegalStateException("待开放模块与项目目录存在同名冲突，请先核对模块名称");
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("正式模块、页面或已接纳方法发生变化，请刷新业务资源管理并重新核对");
    }
}
