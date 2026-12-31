package com.enterprise.ai.control.businessresources;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * A writer samples before checking ACTIVE at Capability and locks that same epoch until local commit.
 * After PREPARE, archive advances the epoch before reading local references. Older writers have
 * either committed by then or will fail the comparison. Newer snapshots cannot see the reserved key.
 */
@Service
@RequiredArgsConstructor
public class ProjectModuleEpoch {
    private static final String READ = "SELECT archive_epoch FROM control_project_module_epoch WHERE project_id=?";
    private final JdbcTemplate jdbc;

    @Transactional(propagation = Propagation.NEVER)
    public long snapshot(long projectId) {
        var current = jdbc.queryForList(READ, Long.class, projectId);
        if (!current.isEmpty()) return current.get(0);
        try {
            jdbc.update("INSERT INTO control_project_module_epoch(project_id, archive_epoch) VALUES (?,0)", projectId);
            return 0;
        } catch (DuplicateKeyException concurrentInsert) {
            return jdbc.queryForObject(READ, Long.class, projectId);
        }
    }

    @Transactional(propagation = Propagation.NEVER)
    public void advance(long projectId) {
        snapshot(projectId);
        if (jdbc.update("UPDATE control_project_module_epoch SET archive_epoch=archive_epoch+1 WHERE project_id=?",
                projectId) != 1) throw changed();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lock(long projectId, long expected) {
        long current = jdbc.queryForObject(READ + " FOR UPDATE", Long.class, projectId);
        if (current != expected) throw changed();
    }

    private static ResponseStatusException changed() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "模块归档状态已变化，请刷新后重新核对");
    }
}
