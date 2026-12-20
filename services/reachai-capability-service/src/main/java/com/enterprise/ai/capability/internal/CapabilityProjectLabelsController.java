package com.enterprise.ai.capability.internal;

import com.enterprise.ai.capability.catalog.enrichment.CatalogClassificationService;
import com.enterprise.ai.capability.catalog.enrichment.CatalogSubject;
import com.enterprise.ai.capability.catalog.enrichment.CatalogSubjectResolver;
import com.enterprise.ai.common.agent.ProjectCapabilityLabels;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@RestController
@RequiredArgsConstructor
public class CapabilityProjectLabelsController {
    private final CatalogSubjectResolver subjects;
    private final CatalogClassificationService classification;

    @GetMapping("/internal/capability/projects/by-id/{projectId}/capability-labels")
    @Transactional(readOnly = true)
    public ProjectCapabilityLabels labels(@PathVariable("projectId") Long projectId) {
        var result = new ArrayList<ProjectCapabilityLabels.Entry>();
        for (String kind : List.of(CatalogSubject.BUSINESS_METHOD, CatalogSubject.HTTP_API)) {
            var rows = subjects.operations(projectId, false, kind).stream()
                    .filter(s -> kind.equals(s.subjectType()) && Objects.equals(projectId, s.projectId())).toList();
            var labels = classification.labels(projectId, kind, rows.stream().map(CatalogSubject::subjectId).toList());
            for (var row : rows) {
                var groups = labels.getOrDefault(row.subjectId(), List.of()).stream()
                        .map(label -> new ProjectCapabilityLabels.Group(label.id(), label.displayName())).toList();
                result.add(new ProjectCapabilityLabels.Entry(row.subjectKey(), row.title(), groups));
            }
        }
        return new ProjectCapabilityLabels(projectId, List.copyOf(result));
    }
}
