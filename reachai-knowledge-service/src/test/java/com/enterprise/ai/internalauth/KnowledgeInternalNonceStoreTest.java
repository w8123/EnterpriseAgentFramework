package com.enterprise.ai.internalauth;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KnowledgeInternalNonceStoreTest {

    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:knowledge_nonce_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE knowledge_internal_auth_nonce (
                  nonce VARCHAR(128) NOT NULL PRIMARY KEY,
                  caller VARCHAR(96) NOT NULL,
                  created_at TIMESTAMP NOT NULL
                )
                """);
    }

    @AfterEach
    void tearDown() {
        jdbc.execute("DROP TABLE IF EXISTS knowledge_internal_auth_nonce");
    }

    @Test
    void concurrentSameNonceSucceedsExactlyOnceAcrossReplicas() throws Exception {
        KnowledgeInternalNonceStore replicaA = new KnowledgeInternalNonceStore(jdbc);
        KnowledgeInternalNonceStore replicaB = new KnowledgeInternalNonceStore(new JdbcTemplate(dataSource));
        Duration ttl = Duration.ofMinutes(10);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        AtomicInteger successes = new AtomicInteger();
        List<Callable<Boolean>> tasks = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            KnowledgeInternalNonceStore target = (i % 2 == 0) ? replicaA : replicaB;
            tasks.add(() -> target.tryConsume("reachai-control-service", "shared-nonce", ttl));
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
    void expiredNonceCanBeReusedAndInvalidInputsOrDbFailureFailClosed() {
        KnowledgeInternalNonceStore store = new KnowledgeInternalNonceStore(jdbc);
        Duration ttl = Duration.ofMinutes(10);

        assertFalse(store.tryConsume(null, "nonce-1", ttl));
        assertFalse(store.tryConsume(" ", "nonce-1", ttl));
        assertFalse(store.tryConsume("control", " ", ttl));
        assertFalse(store.tryConsume("control", "nonce-1", Duration.ZERO));
        assertFalse(store.tryConsume("control", "nonce-1", Duration.ofSeconds(-1)));

        assertTrue(store.tryConsume("control", "nonce-1", ttl));
        assertFalse(store.tryConsume("control", "nonce-1", ttl));

        jdbc.update("UPDATE knowledge_internal_auth_nonce SET created_at = ?",
                Timestamp.from(Instant.now().minusSeconds(601)));
        assertTrue(store.tryConsume("control", "nonce-1", ttl));

        jdbc.execute("DROP TABLE knowledge_internal_auth_nonce");
        assertFalse(store.tryConsume("control", "nonce-2", ttl));
    }
}
