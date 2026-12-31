package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.supervisor.SopExperienceStore;
import com.enterprise.ai.runtime.trace.SopEvidence;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class RuntimeSopExperience implements SopExperienceStore {
    private final JdbcTemplate db;
    private final RuntimeFlowEvolutionService evolution;

    public record Proposal(String projectCode, String agentId, String workflowId, long workflowVersionId,
                           String toolName, String nodeId, String action, int days, String actor) {}
    public record Review(String projectCode, String id, long version, String decision, String actor) {}
    public record Entry(String id, String projectCode, String agentId, String workflowId, long workflowVersionId,
                        String toolName, String nodeId, String action, String advice, String status, long version,
                        int count, int days, String traceId, LocalDateTime createdAt, LocalDateTime reviewedAt,
                        long usedCount, long matchedCount) {}

    // The prompt and the review page use the same curated vocabulary. No prompt, rows or argument values are stored.
    private static String advice(String action) {
        return switch (action) {
            case "SKIP" -> "先核对本次目标是否需要该可选步骤。仅在没有后续依赖且用户不需要时考虑跳过。";
            case "ADJUST" -> "核对本次要求与默认查询范围和数量。只在用户明确要求时调整开放的参数。";
            case "READ" -> "检查现有证据是否足够。只有缺少本次任务必要信息时才考虑补充授权的只读查询。";
            case "ADVANCE" -> "核对这个步骤能否提前提供当前缺少的依据。满足依赖且在可提前列表中时才考虑提前执行。";
            case "RETRY" -> "核对上次结果是否完整。只对可重试的只读步骤考虑重试，避免重复获取相同结果。";
            default -> throw new IllegalArgumentException("这类异常需先在 Studio 排查，不能作为执行经验启用");
        };
    }

    private static LocalDateTime time(Timestamp t) { return t == null ? null : t.toLocalDateTime(); }
    private static final RowMapper<Entry> ENTRY = (rs, row) -> {
        var action = rs.getString("decision_kind");
        var revoked = rs.getTimestamp("revoked_at");
        return new Entry(rs.getString("id"), rs.getString("project_code"), rs.getString("agent_id"),
                rs.getString("workflow_id"), rs.getLong("workflow_version_id"), rs.getString("tool_name"),
                rs.getString("node_id"), action, advice(action), rs.getString("review_status"), rs.getLong("revision"),
                rs.getInt("evidence_count"), rs.getInt("evidence_days"), rs.getString("trace_id"),
                time(rs.getTimestamp("created_at")), time(revoked == null ? rs.getTimestamp("approved_at") : revoked),
                rs.getLong("used_count"), rs.getLong("matched_count"));
    };

    public List<Entry> list(List<String> projects) {
        if (projects != null && projects.isEmpty()) return List.of();
        String where = projects == null ? "" : " WHERE project_code IN (" +
                String.join(",", Collections.nCopies(projects.size(), "?")) + ")";
        // Keep revoked history in the database. Only the latest candidate for a given observation is actionable.
        var latest = new LinkedHashMap<List<?>, Entry>();
        db.query("SELECT * FROM runtime_sop_experience" + where
                + " ORDER BY CASE WHEN live_slot='LIVE' THEN 0 ELSE 1 END, created_at DESC, id DESC",
                ENTRY, projects == null ? new Object[0] : projects.toArray()).forEach(item -> {
            if (projects == null || projects.contains(item.projectCode())) {
                latest.putIfAbsent(List.of(item.projectCode(), item.agentId(), item.workflowId(),
                        item.workflowVersionId(), item.toolName(), item.nodeId(), item.action()), item);
            }
        });
        return List.copyOf(latest.values());
    }

    public Entry propose(Proposal p) {
        verify(p.projectCode(), p.actor());
        if (p.days() < 1 || p.days() > 90 || !SopEvidence.identifier(p.action())) {
            throw new IllegalArgumentException("执行经验缺少有效时间范围或动作");
        }
        advice(p.action());
        var evidence = evolution.overviewForProjects(List.of(p.projectCode()), p.days(), true).sopSuggestions().stream()
                .filter(s -> s.projectCode().equals(p.projectCode()) && s.agentId().equals(p.agentId())
                        && s.workflowId().equals(p.workflowId()) && s.workflowVersionId() == p.workflowVersionId()
                        && s.toolName().equals(p.toolName()) && s.nodeId().equals(p.nodeId())
                        && s.action().equals(p.action()) && s.count() > 0)
                .findFirst().orElseThrow(() -> new IllegalArgumentException("所选时间范围内找不到该建议，请刷新核对"));
        String id = UUID.randomUUID().toString().replace("-", "");
        try {
            db.update("""
                    INSERT INTO runtime_sop_experience
                    (id,project_code,agent_id,workflow_id,workflow_version_id,tool_name,node_id,decision_kind,
                     evidence_days,evidence_count,trace_id,review_status,live_slot,revision,created_by)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,'PENDING','LIVE',1,?)
                    """, id, p.projectCode(), p.agentId(), p.workflowId(), p.workflowVersionId(), p.toolName(),
                    p.nodeId(), p.action(), p.days(), evidence.count(), evidence.traceId(), p.actor());
        } catch (DuplicateKeyException duplicate) {
            throw new Conflict();
        }
        return get(p.projectCode(), id);
    }

    private static void verify(String project, String actor) {
        if (project == null || !project.matches("[a-zA-Z0-9_.-]{1,96}") || actor == null || actor.isBlank()) {
            throw new IllegalArgumentException("缺少有效项目或操作者");
        }
    }

    private Entry get(String project, String id) {
        return db.query("SELECT * FROM runtime_sop_experience WHERE project_code=? AND id=?", ENTRY, project, id)
                .stream().filter(e -> project.equals(e.projectCode()) && e.id().equals(id))
                .findFirst().orElseThrow(Conflict::new);
    }

    @Transactional
    public Entry review(Review r) {
        verify(r.projectCode(), r.actor());
        if (r.id() == null || !r.id().matches("[a-f0-9]{32}") || r.version() < 1
                || !("APPROVE".equals(r.decision()) || "REVOKE".equals(r.decision()))) {
            throw new IllegalArgumentException("请明确选择启用或撤销，并携带当前版本");
        }
        var current = get(r.projectCode(), r.id());
        if (current.version() != r.version()) throw new Conflict();
        int updated = db.update("APPROVE".equals(r.decision()) ? """
                UPDATE runtime_sop_experience SET review_status='ACTIVE',approved_by=?,approved_at=CURRENT_TIMESTAMP,
                revision=revision+1 WHERE project_code=? AND id=? AND revision=? AND review_status='PENDING'
                """ : """
                UPDATE runtime_sop_experience SET review_status='REVOKED',revoked_by=?,revoked_at=CURRENT_TIMESTAMP,
                live_slot=id,revision=revision+1 WHERE project_code=? AND id=? AND revision=? AND review_status IN ('PENDING','ACTIVE')
                """, r.actor(), r.projectCode(), r.id(), r.version());
        if (updated != 1) throw new Conflict();
        return get(r.projectCode(), r.id());
    }

    @Override
    public List<Hint> active(String project, String agent, String workflow, long version, String tool) {
        return db.query("""
                SELECT * FROM runtime_sop_experience
                WHERE project_code=? AND agent_id=? AND workflow_id=? AND workflow_version_id=? AND tool_name=?
                AND review_status='ACTIVE' AND live_slot='LIVE' ORDER BY evidence_count DESC, id
                """, ENTRY, project, agent, workflow, version, tool).stream()
                .filter(e -> e.projectCode().equals(project) && e.agentId().equals(agent)
                        && e.workflowId().equals(workflow) && e.toolName().equals(tool))
                .map(e -> new Hint(e.id(), e.nodeId(), e.action(), e.advice(), e.count(), e.days())).toList();
    }

    @Override
    public void count(Hint hint, boolean matched) {
        db.update("""
                UPDATE runtime_sop_experience SET used_count=used_count+1, matched_count=matched_count+?
                WHERE id=? AND review_status='ACTIVE'
                """, matched ? 1 : 0, hint.id());
    }

    public static class Conflict extends RuntimeException {
        Conflict() { super("该执行经验已存在或状态已变化，请刷新后核对"); }
    }
}
