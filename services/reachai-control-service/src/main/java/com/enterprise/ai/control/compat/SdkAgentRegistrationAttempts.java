package com.enterprise.ai.control.compat;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/** Project-scoped, sanitized last registration outcome. Never stores or replays a declaration. */
@Repository
@RequiredArgsConstructor
public class SdkAgentRegistrationAttempts {
    private final JdbcTemplate db;

    public record Attempt(long revision, long sequence) {}
    public record Pending(String code, long revision, String modelAlias, String diagnostic, LocalDateTime attemptedAt) {}

    @Transactional
    public Attempt begin(long projectId, String projectCode, String code, long revision, String alias) {
        var now = LocalDateTime.now(ZoneOffset.UTC);
        // The unique row is locked only for this local transaction, never across the Runtime call.
        try {
            db.update("""
                INSERT INTO control_sdk_agent_registration_attempt
                    (project_id, project_code, agent_code, source_revision, attempt_number, model_alias, diagnostic, attempted_at)
                VALUES (?, ?, ?, ?, 0, NULL, 'IN_PROGRESS', ?)
                """, projectId, projectCode, code, revision, now);
        } catch (org.springframework.dao.DuplicateKeyException alreadyRegistered) {
            // The conditional update below locks the existing registration attempt.
        }
        db.update("""
                UPDATE control_sdk_agent_registration_attempt
                   SET attempt_number = attempt_number + 1, attempted_at = ?,
                       diagnostic = CASE WHEN source_revision < ? THEN 'IN_PROGRESS' ELSE diagnostic END,
                       model_alias = ?, source_revision = ?
                 WHERE project_id = ? AND project_code = ? AND agent_code = ? AND source_revision <= ?
                """, now, revision, safeAlias(alias), revision, projectId, projectCode, code, revision);
        return db.queryForObject("""
                SELECT source_revision, attempt_number FROM control_sdk_agent_registration_attempt
                 WHERE project_id = ? AND project_code = ? AND agent_code = ?
                """, (rs, index) -> new Attempt(rs.getLong(1), rs.getLong(2)), projectId, projectCode, code);
    }

    public void finish(long projectId, String code, Attempt attempt, long ownerRevision, String diagnostic) {
        if ("REGISTERED".equals(diagnostic)) {
            // A successful registration for the current revision wins over concurrent same-revision
            // retries (even if a sibling replica incremented attempt_number), while never overwriting
            // a higher source_revision.
            db.update("""
                    UPDATE control_sdk_agent_registration_attempt
                       SET diagnostic = ?, source_revision = GREATEST(source_revision, ?)
                     WHERE project_id = ? AND agent_code = ? AND source_revision = ?
                    """, diagnostic, ownerRevision, projectId, code, attempt.revision());
            return;
        }
        // Failure diagnostics only apply to the latest matching attempt and never downgrade a
        // revision that has already reached REGISTERED.
        db.update("""
                UPDATE control_sdk_agent_registration_attempt
                   SET diagnostic = ?, source_revision = GREATEST(source_revision, ?)
                 WHERE project_id = ? AND agent_code = ? AND source_revision = ? AND attempt_number = ?
                   AND diagnostic <> 'REGISTERED'
                """, diagnostic, ownerRevision, projectId, code, attempt.revision(), attempt.sequence());
    }

    public List<Pending> pending(long projectId, String projectCode) {
        return db.query("""
                SELECT agent_code, source_revision, model_alias, diagnostic, attempted_at
                  FROM control_sdk_agent_registration_attempt
                 WHERE project_id = ? AND project_code = ? AND diagnostic <> 'REGISTERED'
                 ORDER BY attempted_at DESC, agent_code
                """, (rs, index) -> new Pending(rs.getString(1), rs.getLong(2), rs.getString(3),
                        rs.getString(4), rs.getObject(5, LocalDateTime.class)), projectId, projectCode);
    }

    private static String safeAlias(String alias) {
        return alias != null && alias.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}") ? alias : null;
    }
}
