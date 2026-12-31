package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Serialize mutations per exact identity across instances, including the first write with no groups.
 * Only the owner generation is durable. Short-lived receipts carry no request or memory text.
 */
@Service
public class PersonalMemoryWriteGuard {
    private final JdbcTemplate jdbc;

    public PersonalMemoryWriteGuard(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long lock(PersonalMemoryPrincipal owner) {
        String key = ownerKey(owner);
        List<Long> rows = generations(key, true);
        if (rows.isEmpty()) {
            try {
                jdbc.update("INSERT INTO control_memory_write_guard(guard_key,generation,created_at) VALUES (?,0,?)",
                        key, LocalDateTime.now());
                return 0;
            } catch (DuplicateKeyException concurrentFirstUse) {
                rows = generations(key, true);
                if (rows.isEmpty()) throw concurrentFirstUse;
            }
        }
        return rows.get(0);
    }

    public long generation(PersonalMemoryPrincipal owner) {
        List<Long> rows = generations(ownerKey(owner), false);
        return rows.isEmpty() ? 0 : rows.get(0);
    }

    /** The proposal queue is capped at 20 items. Do not discard unrelated requests on single deletion. */
    void cancelPending(PersonalMemoryPrincipal owner, long memoryId) {
        var records = jdbc.query("""
                SELECT proposal_key,payload_json FROM control_memory_proposal
                WHERE tenant_id=? AND owner_domain=? AND owner_id=? AND state='PENDING' FOR UPDATE
                """, (rs, i) -> new Proposal(rs.getString(1), rs.getString(2)),
                owner.tenantId(), owner.ownerDomain(), owner.runtimeUserId());
        if (records.isEmpty()) return;
        ObjectMapper json = new ObjectMapper();
        for (var record : records) {
            try {
                var id = json.readTree(record.payload()).path("memoryId");
                if (id.isNull() || id.isMissingNode() || id.isIntegralNumber() && id.longValue() != memoryId) continue;
            } catch (com.fasterxml.jackson.core.JsonProcessingException | IllegalArgumentException unreadable) {
                // A malformed proposal cannot safely be confirmed or retained.
            }
            jdbc.update("DELETE FROM control_memory_proposal WHERE proposal_key=? AND state='PENDING'", record.key());
        }
    }

    private record Proposal(String key, String payload) {}

    void advance(PersonalMemoryPrincipal owner) {
        jdbc.update("DELETE FROM control_memory_proposal WHERE tenant_id=? AND owner_domain=? AND owner_id=?",
                owner.tenantId(), owner.ownerDomain(), owner.runtimeUserId());
        if (jdbc.update("UPDATE control_memory_write_guard SET generation=generation+1 WHERE guard_key=?",
                ownerKey(owner)) != 1) throw staleRequest();
    }

    private List<Long> generations(String key, boolean lock) {
        return jdbc.query("SELECT generation FROM control_memory_write_guard WHERE guard_key=?" +
                (lock ? " FOR UPDATE" : ""), (rs, n) -> rs.getLong(1), key);
    }

    /** Must be called under the owner lock before attempting content or semantic deduplication. */
    Receipt lookup(String requestKey, long generation) {
        List<Receipt> rows = jdbc.query("""
                SELECT generation, memory_id, request_digest, expires_at
                FROM control_memory_write_guard WHERE guard_key=? FOR UPDATE
                """, (rs, n) -> {
            if (rs.getLong("generation") != generation
                    || !rs.getTimestamp("expires_at").toLocalDateTime().isAfter(LocalDateTime.now())) {
                throw staleRequest();
            }
            return new Receipt(rs.getLong("memory_id"), rs.getString("request_digest"));
        }, requestKey);
        return rows.isEmpty() ? null : rows.get(0);
    }

    void record(String requestKey, long generation, long id, String digest) {
        LocalDateTime now = LocalDateTime.now();
        jdbc.update("""
                INSERT INTO control_memory_write_guard(guard_key,generation,memory_id,request_digest,created_at,expires_at)
                VALUES (?,?,?,?,?,?)
                """, requestKey, generation, id, digest, now, now.plusDays(7));
    }

    void purgeExpired(int limit) {
        LocalDateTime now = LocalDateTime.now();
        List<String> keys = jdbc.query("SELECT guard_key FROM control_memory_write_guard WHERE expires_at<=? " +
                        "ORDER BY expires_at, guard_key LIMIT " + Math.max(1, Math.min(limit, 500)),
                (rs, n) -> rs.getString(1), now);
        for (String key : keys) {
            jdbc.update("DELETE FROM control_memory_write_guard WHERE guard_key=? AND expires_at<=?", key, now);
        }
    }

    static String ownerKey(PersonalMemoryPrincipal owner) {
        return "owner:" + PersonalMemoryService.sha256(frame(owner.tenantId()) + frame(owner.ownerDomain())
                + frame(owner.runtimeUserId()));
    }

    private static String frame(String value) {
        return value.length() + ":" + value;
    }

    static ResponseStatusException staleRequest() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "记忆已变更或原请求已失效，请刷新后重新操作");
    }

    record Receipt(long id, String digest) {}
}
