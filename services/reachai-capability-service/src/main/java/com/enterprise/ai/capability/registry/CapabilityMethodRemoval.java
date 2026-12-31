package com.enterprise.ai.capability.registry;

import com.enterprise.ai.agent.registry.CapabilityDiffItemEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.Set;

/** Called only after the source, project lock, pending decision and accepted owner have been verified. */
@Component
@RequiredArgsConstructor
public class CapabilityMethodRemoval {
    private final JdbcTemplate jdbc;
    private final MethodSemanticCleanup semantics;

    @Transactional(propagation = Propagation.MANDATORY)
    public void remove(Long id, String code, CapabilityDiffItemEntity item, Long assetId) {
        String name = item.getQualifiedName();
        if (id == null || code == null || assetId == null
                || !Objects.equals(id, item.getProjectId()) || !Objects.equals(code, item.getProjectCode())
                || !(code + ":" + item.getName()).equals(name) || !"DELETED".equals(item.getChangeType())
                || !"PENDING".equals(item.getReviewStatus()) || !"SOURCE".equals(item.getIntakeMode())) {
            throw new IllegalArgumentException("只能确认当前项目的来源下线变更");
        }
        // A missing source alone is reversible. Only a confirmed deletion of this exact observation retires the owner.
        if (jdbc.update("""
                DELETE FROM capability_source_state
                WHERE project_id=? AND project_code=? AND qualified_name=? AND snapshot_id=? AND diff_item_id=?
                  AND availability='SOURCE_MISSING' AND source_contract_hash IS NULL
                """, id, code, name, item.getSnapshotId(), item.getId()) != 1) {
            throw new IllegalArgumentException("来源已变化，请重新核对下线");
        }

        if (clearRelations(id, code, name, assetId) == 0) throw new IllegalStateException("下线记录不再存在");
        semantics.remove(id, name);
        new CapabilitySnapshotPruner(jdbc).prune(id, code, Set.of(name));
    }

    private int clearRelations(Long id, String code, String name, Long assetId) {
        // A scan ID or invocation name on an old diff may have been reused. Only delete owned SDK projections.
        var scans = jdbc.query("""
                SELECT id, source_qualified_name, source_location FROM capability_scan_project_tool
                WHERE project_id=? AND asset_type='BUSINESS_METHOD' AND source='scanner'
                  AND (source_qualified_name=? OR source_location=?) FOR UPDATE
                """, (rs, row) -> {
            String ref = rs.getString("source_qualified_name");
            if (!name.equals(ref) || !("sdk:" + name).equals(rs.getString("source_location"))) {
                throw new IllegalStateException("待下线方法的来源投影归属不一致");
            }
            return rs.getLong("id");
        }, id, name, "sdk:" + name);
        for (Long scan : scans) {
            jdbc.update("DELETE FROM capability_scan_project_tool WHERE project_id=? AND id=?", id, scan);
        }
        jdbc.update("""
                DELETE FROM capability_tool_definition
                WHERE project_id=? AND project_code=? AND qualified_name=? AND asset_type='BUSINESS_METHOD'
                  AND source='scanner' AND source_location=?
              AND source_qualified_name=?
                """, id, code, name, "sdk:" + name, name);
        jdbc.update("""
                DELETE FROM capability_module_reference
                WHERE project_id=? AND subject_type='BUSINESS_METHOD' AND subject_id=?
                """, id, assetId);
        jdbc.update("""
                DELETE FROM capability_module_assignment
                WHERE project_id=? AND subject_type='BUSINESS_METHOD' AND subject_id=?
                """, id, assetId);
        jdbc.update("""
                DELETE FROM capability_input_default_policy
                WHERE project_code=? AND source_kind='CAPABILITY' AND source_ref=?
                """, code, name);

        jdbc.update("""
            DELETE FROM capability_apply_record WHERE project_id=? AND project_code=? AND qualified_name=?
            """, id, code, name);
        return jdbc.update("""
            DELETE FROM capability_diff_item WHERE project_id=? AND project_code=? AND qualified_name=?
            """, id, code, name);
    }
}
