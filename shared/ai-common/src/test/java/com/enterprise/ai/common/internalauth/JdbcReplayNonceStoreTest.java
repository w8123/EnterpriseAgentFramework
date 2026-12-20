package com.enterprise.ai.common.internalauth;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class JdbcReplayNonceStoreTest {

    private static final String TABLE = "test_internal_auth_nonce";

    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:replay_nonce_" + System.nanoTime() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE test_internal_auth_nonce (
                  nonce VARCHAR(128) NOT NULL PRIMARY KEY,
                  caller VARCHAR(96) NOT NULL,
                  created_at TIMESTAMP NOT NULL
                )
                """);
    }

    @AfterEach
    void tearDown() {
        jdbc.execute("DROP TABLE IF EXISTS test_internal_auth_nonce");
    }

    @Test
    void invalidTableNameIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new JdbcReplayNonceStore(jdbc, null));
        assertThrows(IllegalArgumentException.class, () -> new JdbcReplayNonceStore(jdbc, ""));
        assertThrows(IllegalArgumentException.class, () -> new JdbcReplayNonceStore(jdbc, "123_bad"));
        assertThrows(IllegalArgumentException.class, () -> new JdbcReplayNonceStore(jdbc, "bad; DROP TABLE users"));
        assertThrows(IllegalArgumentException.class, () -> new JdbcReplayNonceStore(jdbc, "UPPER_CASE"));
    }

    @Test
    void concurrentSameNonceSucceedsExactlyOnce() throws Exception {
        JdbcReplayNonceStore store = new JdbcReplayNonceStore(jdbc, TABLE);
        long now = 1_700_000_000_000L;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        AtomicInteger successes = new AtomicInteger();
        List<Callable<Boolean>> tasks = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            tasks.add(() -> store.tryConsume("reachai-control-service", "race-nonce", now, 600, 1000));
        }
        List<Future<Boolean>> futures = pool.invokeAll(tasks);
        for (Future<Boolean> future : futures) {
            if (Boolean.TRUE.equals(future.get())) {
                successes.incrementAndGet();
            }
        }
        pool.shutdownNow();
        assertEquals(1, successes.get());
    }

    @Test
    void capacityOneAllowsFirstAndRejectsNewAndReplay() {
        JdbcReplayNonceStore store = new JdbcReplayNonceStore(jdbc, TABLE);
        long now = 1_700_000_000_000L;
        assertTrue(store.tryConsume("reachai-control-service", "nonce-a", now, 600, 1));
        assertFalse(store.tryConsume("reachai-control-service", "nonce-b", now + 1, 600, 1));
        assertFalse(store.tryConsume("reachai-control-service", "nonce-a", now + 2, 600, 1));
    }

    @Test
    void expiredRowsCanBeReusedAcrossSweepsAndBetweenSweeps() {
        JdbcReplayNonceStore store = new JdbcReplayNonceStore(jdbc, TABLE);
        long now = 1_700_000_000_000L;
        assertTrue(store.tryConsume("reachai-control-service", "old", now, 10, 10));
        assertTrue(store.tryConsume("reachai-control-service", "old", now + 11_000L, 10, 10));

        JdbcReplayNonceStore cappedStore = new JdbcReplayNonceStore(jdbc, TABLE);
        jdbc.execute("DELETE FROM test_internal_auth_nonce");
        assertTrue(cappedStore.tryConsume("control", "live", now + 12_000L, 600, 2));
        jdbc.update("INSERT INTO test_internal_auth_nonce (nonce, caller, created_at) VALUES (?, ?, ?)",
                "expired-between", "control", new Timestamp(now + 12_000L - 601_000L));
        assertTrue(cappedStore.tryConsume("control", "expired-between", now + 12_001L, 600, 2));
        assertFalse(cappedStore.tryConsume("control", "live", now + 12_002L, 600, 2));
        assertFalse(cappedStore.tryConsume("control", "over-cap", now + 12_003L, 600, 2));
    }

    @Test
    void callerTransactionIsRejectedBeforeAnySqlStatement() {
        JdbcTemplate observed = spy(jdbc);
        JdbcReplayNonceStore store = new JdbcReplayNonceStore(observed, TABLE);
        TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        tx.execute(status -> {
            assertFalse(store.tryConsume("control", "caller-tx", 1_700_000_000_000L, 600, 100));
            return null;
        });
        verifyNoInteractions(observed);
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(1) FROM test_internal_auth_nonce", Integer.class));
    }

    @Test
    void deadlock1213IsRetriedUpToThreeAttemptsAndNeverEmitsInsertSelect() {
        JdbcTemplate observed = spy(jdbc);
        AtomicInteger attempts = new AtomicInteger();
        doAnswer(call -> {
            if (attempts.getAndIncrement() == 0) {
                throw new CannotAcquireLockException("deadlock", new SQLException("deadlock", "40001", 1213));
            }
            return call.callRealMethod();
        }).when(observed).update(contains("INSERT INTO " + TABLE),
                eq("retry"), eq("control"), any(Timestamp.class));

        JdbcReplayNonceStore store = new JdbcReplayNonceStore(observed, TABLE);
        long now = 1_700_000_000_000L;
        assertTrue(store.tryConsume("control", "retry", now, 600, 100));
        assertEquals(2, attempts.get());
        assertFalse(store.tryConsume("control", "retry", now + 1, 600, 100));

        verify(observed, never()).update(
                argThat((String sql) -> sql != null && sql.toUpperCase().contains("INSERT") && sql.toUpperCase().contains("SELECT")),
                any(), any(), any(), any(), any());
    }

    @Test
    void permanentDeadlock1213HasBoundedThreeAttempts() {
        JdbcTemplate observed = spy(jdbc);
        AtomicInteger attempts = new AtomicInteger();
        doAnswer(call -> {
            attempts.incrementAndGet();
            throw new CannotAcquireLockException("deadlock", new SQLException("deadlock", "40001", 1213));
        }).when(observed).update(contains("INSERT INTO " + TABLE),
                eq("perm"), eq("control"), any(Timestamp.class));

        JdbcReplayNonceStore store = new JdbcReplayNonceStore(observed, TABLE);
        assertThrows(CannotAcquireLockException.class,
                () -> store.tryConsume("control", "perm", 1_700_000_000_000L, 600, 100));
        assertEquals(3, attempts.get());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(1) FROM test_internal_auth_nonce", Integer.class));
    }

    @Test
    void lockWaitTimeout1205IsNotRetried() {
        JdbcTemplate observed = spy(jdbc);
        AtomicInteger attempts = new AtomicInteger();
        doAnswer(call -> {
            attempts.incrementAndGet();
            throw new CannotAcquireLockException("timeout", new SQLException("timeout", "HY000", 1205));
        }).when(observed).update(contains("INSERT INTO " + TABLE),
                eq("timeout"), eq("control"), any(Timestamp.class));

        JdbcReplayNonceStore store = new JdbcReplayNonceStore(observed, TABLE);
        assertThrows(CannotAcquireLockException.class,
                () -> store.tryConsume("control", "timeout", 1_700_000_000_000L, 600, 100));
        assertEquals(1, attempts.get());
    }

    @Test
    void plainInsertAndUnlimitedCapacityAvoidsCountQueryAndRepeatedSweep() {
        JdbcTemplate observed = spy(jdbc);
        JdbcReplayNonceStore store = new JdbcReplayNonceStore(observed, TABLE);
        long now = 1_700_000_000_000L;
        assertTrue(store.tryConsume("control", "first", now, 600, Integer.MAX_VALUE));
        clearInvocations(observed);

        assertTrue(store.tryConsume("control", "second", now + 1, 600, Integer.MAX_VALUE));
        verify(observed, times(1)).update(contains("INSERT INTO " + TABLE),
                eq("second"), eq("control"), any(Timestamp.class));
        verify(observed, never()).update(startsWith("DELETE"), any(Timestamp.class));
        verify(observed, never()).queryForObject(anyString(), eq(Integer.class), any());
    }

    @Test
    void cleanupFailureResetsNextCleanupViaCasAndPropagatesException() {
        JdbcTemplate observed = spy(jdbc);
        AtomicInteger deleteCalls = new AtomicInteger();
        doAnswer(call -> {
            if (deleteCalls.getAndIncrement() == 0) {
                throw new CannotAcquireLockException("cleanup timeout", new SQLException("timeout", "HY000", 1205));
            }
            return call.callRealMethod();
        }).when(observed).update(eq("DELETE FROM " + TABLE + " WHERE created_at < ?"), any(Timestamp.class));

        JdbcReplayNonceStore store = new JdbcReplayNonceStore(observed, TABLE);
        long now = 1_700_000_000_000L;
        assertThrows(CannotAcquireLockException.class,
                () -> store.tryConsume("control", "after-fail", now, 600, 100));
        // Because CAS reset nextCleanupMillis to MIN_VALUE, the immediately following call runs cleanup again.
        assertTrue(store.tryConsume("control", "after-fail", now + 1, 600, 100));
        assertEquals(2, deleteCalls.get());
    }
}
