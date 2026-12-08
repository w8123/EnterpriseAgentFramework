package com.enterprise.ai.common.internalauth;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntSupplier;
import java.util.regex.Pattern;

/**
 * Shared deadlock-free JDBC anti-replay nonce store across service replicas.
 *
 * <p>Avoids MySQL {@code REPEATABLE READ} gap-lock deadlocks by never issuing
 * {@code INSERT INTO ... SELECT ... FROM (SELECT COUNT(1) ...)}: capacity checks use a
 * standalone non-locking MVCC read, and replay uniqueness relies solely on the primary key
 * {@code INSERT}.
 */
public class JdbcReplayNonceStore {

    private static final Pattern TABLE_NAME_PATTERN = Pattern.compile("^[a-z][a-z0-9_]*$");
    private static final long MAX_CLEANUP_INTERVAL_MILLIS = 60_000L;
    private static final int MAX_DEADLOCK_RETRIES = 2;

    private final JdbcTemplate jdbcTemplate;
    private final String deleteExpiredSql;
    private final String countLiveSql;
    private final String insertSql;
    private final String deleteExpiredNonceSql;
    private final AtomicLong nextCleanupMillis = new AtomicLong(Long.MIN_VALUE);

    public JdbcReplayNonceStore(JdbcTemplate jdbcTemplate, String tableName) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate must not be null");
        if (tableName == null || !TABLE_NAME_PATTERN.matcher(tableName).matches()) {
            throw new IllegalArgumentException("Invalid nonce table name: " + tableName);
        }
        this.deleteExpiredSql = "DELETE FROM " + tableName + " WHERE created_at < ?";
        this.countLiveSql = "SELECT COUNT(1) FROM " + tableName + " WHERE created_at >= ?";
        this.insertSql = "INSERT INTO " + tableName + " (nonce, caller, created_at) VALUES (?, ?, ?)";
        this.deleteExpiredNonceSql = "DELETE FROM " + tableName + " WHERE nonce = ? AND created_at < ?";
    }

    public boolean tryConsume(String caller, String nonce, long nowMillis, long ttlSeconds, int maxEntries) {
        if (ttlSeconds < 1 || maxEntries < 1) {
            return false;
        }
        return tryConsume(caller, nonce, nowMillis, Duration.ofSeconds(ttlSeconds), maxEntries);
    }

    public boolean tryConsume(String caller, String nonce, long nowMillis, Duration ttl, int maxEntries) {
        // Verification precedes business transactions; a rollback must never release a consumed nonce.
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return false;
        }
        if (caller == null || nonce == null || caller.isBlank() || nonce.isBlank()
                || ttl == null || ttl.isNegative() || ttl.isZero() || maxEntries < 1) {
            return false;
        }
        String trimmedCaller = caller.trim();
        String trimmedNonce = nonce.trim();
        Instant nowInstant = Instant.ofEpochMilli(nowMillis);
        Timestamp now = Timestamp.from(nowInstant);
        Timestamp expireBefore = Timestamp.from(nowInstant.minus(ttl));

        cleanup(nowMillis, ttl, expireBefore);

        if (maxEntries < Integer.MAX_VALUE) {
            Integer liveCount = jdbcTemplate.queryForObject(countLiveSql, Integer.class, expireBefore);
            if (liveCount != null && liveCount >= maxEntries) {
                return false;
            }
        }

        try {
            return insert(trimmedCaller, trimmedNonce, now);
        } catch (DuplicateKeyException replay) {
            // An expired nonce may be reused before the periodic sweep, never a live one.
            int deleted = executeWithDeadlockRetry(
                    () -> jdbcTemplate.update(deleteExpiredNonceSql, trimmedNonce, expireBefore));
            if (deleted == 0) {
                return false;
            }
            try {
                return insert(trimmedCaller, trimmedNonce, now);
            } catch (DuplicateKeyException concurrentReplay) {
                return false;
            }
        }
    }

    private boolean insert(String caller, String nonce, Timestamp now) {
        return executeWithDeadlockRetry(() -> jdbcTemplate.update(insertSql, nonce, caller, now)) == 1;
    }

    private void cleanup(long nowMillis, Duration ttl, Timestamp expireBefore) {
        long due = nextCleanupMillis.get();
        long intervalMillis = Math.min(ttl.toMillis(), MAX_CLEANUP_INTERVAL_MILLIS);
        long nextDue = nowMillis + intervalMillis;
        if (nowMillis < due || !nextCleanupMillis.compareAndSet(due, nextDue)) {
            return;
        }
        try {
            executeWithDeadlockRetry(() -> jdbcTemplate.update(deleteExpiredSql, expireBefore));
        } catch (RuntimeException failed) {
            nextCleanupMillis.compareAndSet(nextDue, Long.MIN_VALUE);
            throw failed;
        }
    }

    private int executeWithDeadlockRetry(IntSupplier statement) {
        for (int attempt = 0; ; attempt++) {
            try {
                return statement.getAsInt();
            } catch (PessimisticLockingFailureException contention) {
                // MySQL 1213 rolls back the atomic statement. Retry only outside a caller transaction.
                if (!(contention.getMostSpecificCause() instanceof SQLException sql)
                        || sql.getErrorCode() != 1213
                        || attempt >= MAX_DEADLOCK_RETRIES
                        || TransactionSynchronizationManager.isActualTransactionActive()) {
                    throw contention;
                }
                try {
                    Thread.sleep(5L * (attempt + 1));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw contention;
                }
            }
        }
    }
}
