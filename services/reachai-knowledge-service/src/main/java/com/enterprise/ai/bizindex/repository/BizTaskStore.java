package com.enterprise.ai.bizindex.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
@RequiredArgsConstructor
public class BizTaskStore {
    private final JdbcTemplate jdbc;

    public record Task(long id, long indexId, String generation, String vectorId,
                       long revision, String text, int attempts) {}

    public List<Task> due() {
        return jdbc.query("""
                SELECT p.id,p.index_id,p.collection_name,p.vector_id,p.revision,p.search_text,p.attempts
                FROM knowledge_business_index_projection p
                JOIN knowledge_business_index i ON i.id=p.index_id
                     AND (p.collection_name=i.collection_name OR p.collection_name=i.building_collection)
                JOIN knowledge_business_index_record r ON r.id=p.record_id AND r.index_id=i.id
                     AND r.revision=p.revision AND r.tombstone=0
                WHERE p.status IN ('PENDING','PROCESSING') AND p.next_attempt_at<=CURRENT_TIMESTAMP
                ORDER BY p.next_attempt_at,p.id LIMIT 64
                """, (rs, n) -> new Task(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                rs.getLong(5), rs.getString(6), rs.getInt(7)));
    }

    public boolean claim(Task task, String token) {
        return jdbc.update("""
                UPDATE knowledge_business_index_projection
                SET status='PROCESSING',lease_token=?,next_attempt_at=?
                WHERE id=? AND revision=? AND status IN ('PENDING','PROCESSING') AND next_attempt_at<=CURRENT_TIMESTAMP
                """, token, LocalDateTime.now().plusMinutes(2), task.id, task.revision) == 1;
    }

    public boolean finish(Task task, String token, String error) {
        int attempts = task.attempts + (error == null ? 0 : 1);
        String state = error == null ? "READY" : attempts >= 5 ? "FAILED" : "PENDING";
        int updated = jdbc.update("""
                UPDATE knowledge_business_index_projection
                SET status=?,attempts=?,next_attempt_at=?,lease_token=NULL,last_error=?
                WHERE id=? AND revision=? AND vector_id=? AND status='PROCESSING' AND lease_token=?
                """, state, attempts, LocalDateTime.now().plusSeconds(1L << Math.min(10, attempts)), error,
                task.id, task.revision, task.vectorId, token);
        if (updated == 0 && error == null) {
            // A late worker may have written after a newer revision's initial cleanup.
            jdbc.update("""
                    INSERT INTO knowledge_business_index_cleanup(collection_name,vector_id)
                    SELECT ?,? WHERE NOT EXISTS (SELECT 1 FROM knowledge_business_index_projection WHERE vector_id=?)
                    """, task.generation, task.vectorId, task.vectorId);
        }
        return updated == 1;
    }

    public record Garbage(long id, String generation, String vectorId, int attempts) {}

    public List<Garbage> garbage() {
        return jdbc.query("""
                SELECT id,collection_name,vector_id,attempts FROM knowledge_business_index_cleanup
                WHERE next_attempt_at<=CURRENT_TIMESTAMP ORDER BY next_attempt_at,id LIMIT 64
                """, (rs, n) -> new Garbage(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4)));
    }

    public boolean claim(Garbage garbage) {
        return jdbc.update("""
                UPDATE knowledge_business_index_cleanup SET next_attempt_at=?
                WHERE id=? AND next_attempt_at<=CURRENT_TIMESTAMP
                """, LocalDateTime.now().plusMinutes(2), garbage.id) == 1;
    }

    public boolean retired(String generation) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM knowledge_business_index WHERE collection_name=? OR building_collection=?
                """, Long.class, generation, generation) == 0;
    }

    public void collected(Garbage garbage) {
        if (garbage.vectorId == null) {
            jdbc.update("DELETE FROM knowledge_business_index_field WHERE collection_name=?", garbage.generation);
            jdbc.update("DELETE FROM knowledge_business_index_projection WHERE collection_name=?", garbage.generation);
        }
        jdbc.update("DELETE FROM knowledge_business_index_cleanup WHERE id=?", garbage.id);
    }

    public void defer(Garbage garbage) {
        jdbc.update("""
                UPDATE knowledge_business_index_cleanup SET attempts=attempts+1,last_error='CLEANUP_FAILED',
                next_attempt_at=? WHERE id=?
                """, LocalDateTime.now().plusSeconds(1L << Math.min(10, garbage.attempts + 1)), garbage.id);
    }
}
