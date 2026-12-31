package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.common.capability.ProjectModuleCatalog.Assignments;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.Assignment;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.Create;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.Entry;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Directory;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Project;
import com.enterprise.ai.control.businessresources.ModuleSuggestions.Subject;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** Validate the entire selection before the first write. Each owner commits its own revision-checked batch. */
@Service
@RequiredArgsConstructor
public class ModuleSuggestionConfirmation {
    private final BusinessResourceDirectory directory;

    public record Request(String token, List<Target> groups) {}
    public record Target(String name, String moduleKey, List<Subject> items) {}
    private record Destination(String name, String key) {}

    Directory confirm(Project project, Request request) {
        if (!project.canManage()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "缺少当前项目的维护权限");
        Directory before = directory.get(project);
        var preview = before.moduleSuggestions();
        if (preview == null || request == null || !preview.token().equals(request.token())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "归类建议已变化或不可用，请刷新后重新核对");
        }
        var permitted = new HashSet<Subject>();
        for (var group : preview.groups()) {
            for (var item : group.items()) permitted.add(new Subject(item.subjectType(), item.subjectId()));
        }
        var groups = request.groups();
        if (groups == null || groups.isEmpty() || groups.size() > 5000) throw invalid();
        var selected = new LinkedHashMap<Subject, Destination>();
        var destinations = new LinkedHashMap<String, Destination>();
        for (var group : groups) {
            if (group == null || group.name() == null || group.items() == null || group.items().isEmpty()) throw invalid();
            String name = group.name().strip();
            if (name.isEmpty() || name.length() > 256 || name.codePoints().anyMatch(Character::isISOControl)) throw invalid();
            Destination target;
            if (group.moduleKey() == null) {
                if (before.modules().stream().anyMatch(m -> !"ARCHIVED".equals(m.status()) && name.equalsIgnoreCase(m.name()))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "项目中已有同名模块，请选择已有模块");
                }
                target = destinations.computeIfAbsent(name.toLowerCase(Locale.ROOT), k -> new Destination(name, null));
            } else {
                if (before.modules().stream().noneMatch(m -> "ACTIVE".equals(m.status())
                        && group.moduleKey().equals(m.moduleKey()) && name.equals(m.name()))) throw invalid();
                target = new Destination(name, group.moduleKey());
            }
            for (var item : group.items()) {
                if (item == null || !permitted.remove(item) || selected.size() >= 5000) throw invalid();
                selected.put(item, target);
            }
        }
        Map<Destination, String> keys = new HashMap<>();
        List<Assignment> pages = new ArrayList<>(), assets = new ArrayList<>();
        try {
            for (var target : destinations.values()) {
                var result = directory.create(project, new Create(target.name(), ""));
                List<Entry> created = result.modules().stream().filter(m -> "ACTIVE".equals(m.status())
                        && target.name().equals(m.name())).toList();
                if (created.size() != 1) throw new IllegalStateException("无法核对创建结果");
                keys.put(target, created.get(0).moduleKey());
            }
            selected.forEach((subject, target) -> {
                String key = target.key() == null ? keys.get(target) : target.key();
                // Only untouched revision-zero rows without cross-references enter the proposal.
                ("PAGE".equals(subject.subjectType()) ? pages : assets).add(
                        new Assignment(subject.subjectType(), subject.subjectId(), key, List.of(), 0L));
            });
            write(project, assets);
            write(project, pages);
            Directory current = directory.get(project);
            Map<Subject, String> actual = new HashMap<>();
            for (var row : current.resources()) actual.put(Subject.of(row), row.primaryModuleKey());
            for (var item : selected.entrySet()) {
                var target = item.getValue();
                String key = target.key() == null ? keys.get(target) : target.key();
                if (key == null || !key.equals(actual.get(item.getKey()))) throw new IllegalStateException("归属回读不一致");
            }
            return current;
        } catch (RuntimeException error) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "归类未能全部确认，部分结果可能已保存。请刷新核对剩余资源，勿直接重试。", error);
        }
    }

    private void write(Project project, List<Assignment> items) {
        for (int start = 0; start < items.size(); start += 100) {
            directory.assign(project, new Assignments(items.subList(start, Math.min(start + 100, items.size()))));
        }
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "请核对目标模块并选择 1 到 5000 项不重复的建议资源");
    }
}
