package com.enterprise.ai.control.pageworkbench.application;

import com.enterprise.ai.common.capability.ProjectModuleCatalog.Assignment;
import com.enterprise.ai.control.pageworkbench.persistence.PageModuleMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Control owns the page relationship. The caller supplies a validated Capability directory snapshot. */
@Service
@RequiredArgsConstructor
public class PageModuleAssignments {
    private final PageModuleMapper pages;
    private final ObjectMapper json;

    @Transactional
    public boolean inUse(long projectId, String code, String key) {
        return pages.lockLinks(projectId, code).stream().anyMatch(link -> !code.equals(link.projectCode())
                || key.equals(link.primaryKey()) || references(link.refsJson()).contains(key));
    }

    public record Page(long pageId, String pageKey, String title, String status, String routePattern,
                       String componentPath, String legacyModuleKey, String legacyModuleName,
                       String primary, List<String> references, long revision, int actionCount) {}

    public Map<String, String> primary(long projectId, String code) {
        return pages.primary(projectId, code).stream()
                .collect(Collectors.toUnmodifiableMap(PageModuleMapper.Primary::pageKey, PageModuleMapper.Primary::moduleKey));
    }

    public List<Page> list(long projectId, String code) {
        return pages.list(projectId, code).stream().map(p -> new Page(p.pageId(), p.pageKey(), p.title(), p.status(),
                p.routePattern(), p.componentPath(), p.moduleKey(), p.moduleName(), p.formalModuleKey(),
                references(p.moduleRefsJson()), p.moduleRevision(), p.actionCount())).toList();
    }

    @Transactional
    public void assign(long projectId, String code, List<Assignment> items, Set<String> active) {
        Set<Long> seen = new HashSet<>();
        for (Assignment item : items) {
            if (item == null || !"PAGE".equals(item.subjectType()) || item.subjectId() == null
                    || item.subjectId() < 1 || !seen.add(item.subjectId()) || item.expectedRevision() == null
                    || item.expectedRevision() < 0 || item.primaryModuleKey() != null && !active.contains(item.primaryModuleKey())) {
                throw invalid();
            }
            List<String> refs = item.referenceModuleKeys();
            if (refs == null || refs.size() > 32 || new HashSet<>(refs).size() != refs.size()
                    || refs.stream().anyMatch(key -> key == null || !active.contains(key) || key.equals(item.primaryModuleKey()))) {
                throw invalid();
            }
        }
        // Same lock order for overlapping batches. Any stale, foreign or archived page aborts the whole batch.
        for (Assignment item : items.stream().sorted(Comparator.comparing(Assignment::subjectId)).toList()) {
            if (pages.assign(projectId, code, item.subjectId(), item.primaryModuleKey(),
                    encode(item.referenceModuleKeys()), item.expectedRevision()) != 1) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "页面归属或可用状态已变化，请刷新后重新选择");
            }
        }
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "请检查页面、归属版本及当前项目的有效模块，主归属和引用不得重复");
    }

    private String encode(List<String> refs) {
        try {
            return json.writeValueAsString(refs);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法保存页面引用", failure);
        }
    }

    private List<String> references(String raw) {
        if (raw == null) return List.of();
        try {
            return List.copyOf(json.readValue(raw, new TypeReference<List<String>>() {}));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法读取页面引用", failure);
        }
    }
}
