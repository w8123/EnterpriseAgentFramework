package com.enterprise.ai.capability.semantic;

import com.enterprise.ai.capability.registry.MethodSemanticCleanup;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Set;

/** Remove method-owned semantics under the same project lock as source review. */
@Component
@RequiredArgsConstructor
public class SemanticMethodRemoval implements MethodSemanticCleanup {
    private final SemanticStore store;
    private final NamedParameterJdbcTemplate jdbc;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void remove(Long projectId, String qualifiedName) {
        removeAll(projectId, Set.of(qualifiedName));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void removeAll(Long projectId, Set<String> names) {
        if (names.isEmpty()) return;
        String code = jdbc.queryForObject("SELECT project_code FROM capability_scan_project WHERE id=:id",
                Map.of("id", projectId), String.class);
        var project = store.load(code, true);
        if (project.id() != projectId || names.stream().anyMatch(n -> !n.startsWith(code + ":")))
            throw new IllegalStateException("待清理的方法与项目不一致");
        boolean changed = detach(project.disputes(), project.displayItems(), names);
        var list = names.stream().toList();
        for (int i = 0; i < list.size(); i += 200) {
            changed |= jdbc.update("""
                    DELETE FROM capability_semantic_card WHERE project_id=:id AND project_code=:code
                      AND asset_kind='BUSINESS_METHOD' AND qualified_name IN (:names)
                    """, Map.of("id", projectId, "code", code,
                    "names", list.subList(i, Math.min(i + 200, list.size())))) > 0;
        }
        if (changed) store.save(project, project.domains(), project.glossary(), project.objects(),
                project.disputes(), project.displayItems(), null, System.currentTimeMillis());
    }

    // A page metric survives its binding. A dispute confined to deleted methods must not
    // turn into an unscoped dispute or block a newly registered method of the same name.
    static boolean detach(ArrayNode disputes, ArrayNode displays, Set<String> names) {
        boolean changed = false;
        for (int i = disputes.size() - 1; i >= 0; i--) {
            if (!(disputes.get(i).path("qualifiedNames") instanceof ArrayNode scoped)) continue;
            int size = scoped.size();
            for (int j = size - 1; j >= 0; j--)
                if (names.contains(scoped.get(j).asText())) scoped.remove(j);
            if (size == scoped.size()) continue;
            if (scoped.isEmpty()) disputes.remove(i);
            changed = true;
        }
        for (var display : displays) {
            if (!(display.path("bindings") instanceof ArrayNode bindings)) continue;
            int size = bindings.size();
            for (int i = size - 1; i >= 0; i--) {
                var binding = bindings.get(i);
                if ("BUSINESS_METHOD".equals(binding.path("assetKind").asText("BUSINESS_METHOD"))
                        && names.contains(binding.path("qualifiedName").asText())) bindings.remove(i);
            }
            if (size == bindings.size()) continue;
            if ("MAPPED".equals(display.path("status").asText()))
                ((ObjectNode) display).put("status", "UNMAPPED");
            changed = true;
        }
        return changed;
    }
}
