package com.enterprise.ai.capability.catalog.enrichment;

import com.enterprise.ai.agent.capability.catalog.scan.ScanModuleEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** Signed Control facade for owner-attached business capability classification resources. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/capability/business-capabilities/projects/{projectId}")
public class CapabilityCatalogEnrichmentController {
    private final CatalogSubjectResolver subjects;
    private final CapabilityCatalogGroupingService grouping;
    private final CatalogClassificationService classification;
    private final CatalogClassificationEditorService editor;

    @GetMapping("/classification/{subjectType}")
    public CatalogClassificationService.ClassificationIndex classification(@PathVariable Long projectId, @PathVariable String subjectType) {
        return classification.index(projectId, subjectType);
    }

    @GetMapping("/groups")
    public List<Group> groups(@PathVariable Long projectId) {
        subjects.requireProject(projectId);
        return grouping.list(projectId).stream().map(this::group).toList();
    }

    @PostMapping("/groups")
    public Group createGroup(@PathVariable Long projectId, @RequestBody CreateGroupRequest body) {
        subjects.requireProject(projectId);
        return group(grouping.create(projectId, body.displayName()));
    }

    @PutMapping("/groups/{groupId}")
    public Group rename(@PathVariable Long projectId, @PathVariable Long groupId, @RequestBody RenameRequest body) {
        subjects.requireProject(projectId);
        return group(grouping.rename(projectId, groupId, body.displayName()));
    }

    @GetMapping("/subjects/{subjectType}/{subjectId}/classification")
    public CatalogClassificationEditorService.Assignment assignment(@PathVariable Long projectId, @PathVariable String subjectType, @PathVariable Long subjectId) {
        return editor.read(projectId, subjectType, subjectId);
    }

    @GetMapping("/classification/{subjectType}/assignments")
    public List<CatalogClassificationEditorService.Assignment> assignments(@PathVariable Long projectId, @PathVariable String subjectType,
            @RequestParam List<Long> subjectIds) {
        return editor.readBatch(projectId, subjectType, subjectIds);
    }

    @PutMapping("/classification/{subjectType}")
    public List<CatalogClassificationEditorService.Assignment> replaceClassification(@PathVariable Long projectId, @PathVariable String subjectType,
            @RequestBody CatalogClassificationEditorService.EditRequest body) {
        return editor.replace(projectId, subjectType, body);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException invalid) {
        return ResponseEntity.badRequest().body(Map.of("code", "CATALOG_SUBJECT_INVALID", "message", invalid.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> conflict(IllegalStateException conflict) {
        return ResponseEntity.status(409).body(Map.of("code", "CATALOG_ENRICHMENT_CHANGED", "message", conflict.getMessage()));
    }

    private Group group(ScanModuleEntity group) {
        return new Group(group.getId(), group.getProjectId(), group.getName(),
                group.getDisplayName(), grouping.parseClasses(group.getSourceClasses()));
    }

    public record CreateGroupRequest(String displayName) { }
    public record RenameRequest(String displayName) { }
    public record Group(Long id, Long projectId, String name, String displayName, List<String> sourceClasses) { }
}
