package com.enterprise.ai.control.identity;

import com.enterprise.ai.database.DatabaseVendor;
import com.enterprise.ai.database.SchemaManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** In-memory integration tests, including the actual review table and the single-use exchange predicate. */
public class PlatformAiReviewSessionPersistenceTest {
    private JdbcTemplate db;
    private PlatformAiReviewSessionService service;
    private final PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);

    public static PlatformAuthenticatedSession actor(long owner) {
        return new PlatformAuthenticatedSession(new PlatformPrincipal(owner, "operator", "Operator"), "pls_" + owner,
                LocalDateTime.now().plusDays(1), List.of(), List.of(), List.of());
    }

    static void createReviewTable(JdbcTemplate db) {
        var ddl = new SchemaManager(DatabaseVendor.MYSQL).mysqlTableDdl("control_platform_ai_review_session");
        db.execute(ddl.substring(0, ddl.indexOf(" ENGINE=")));
    }

    public static PlatformAiReviewSessionService fixture(DataSource source, PlatformAuthAuditService audit) {
        var db = new JdbcTemplate(source);
        createReviewTable(db);
        db.execute("CREATE TABLE control_platform_user (id BIGINT PRIMARY KEY, username VARCHAR(96), display_name VARCHAR(128), status VARCHAR(24))");
        db.execute("CREATE TABLE control_platform_login_session (id BIGINT PRIMARY KEY, session_id VARCHAR(96) UNIQUE,"
                + " user_id BIGINT, expires_at TIMESTAMP, revoked_at TIMESTAMP)");
        db.update("INSERT INTO control_platform_user VALUES (42, 'operator', 'Operator', 'ACTIVE')");
        db.update("INSERT INTO control_platform_login_session VALUES (5, 'pls_42', 42, ?, NULL)", actor(42).expiresAt());
        return new PlatformAiReviewSessionService(db, new PlatformSessionTokenCodec(), audit, () -> true);
    }

    @BeforeEach void setUp() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:review_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        db = new JdbcTemplate(source);
        db.execute("CREATE TABLE control_platform_ai_connection (id BIGINT PRIMARY KEY, user_id BIGINT, status VARCHAR(16),"
                + " revoked_at TIMESTAMP, expires_at TIMESTAMP)");
        for (long id : new long[]{19L, 20L, 21L}) {
            db.update("INSERT INTO control_platform_ai_connection VALUES (?, ?, 'ACTIVE', NULL, ?)",
                    id, id == 21L ? 43L : 42L, LocalDateTime.now().plusDays(1));
        }
        service = fixture(source, audit);
    }

    @Test void onlyHashedCredentialsAreStoredAndRedemptionNeverGrantsConsoleOrMcpPermissions() {
        var owner = actor(42);
        var pairing = service.issue(owner, 19);
        assertTrue(pairing.code().matches("rpc_[a-zA-Z0-9_-]{32}"));
        assertTrue(pairing.ttlSeconds() > 1740 && pairing.ttlSeconds() <= 1800);
        assertEquals(new PlatformSessionTokenCodec().digest(pairing.code()), hash());
        assertFalse(pairing.toString().contains(pairing.code()));
        assertThrows(ResponseStatusException.class, () -> service.exchange(pairing.code(), 20));
        var access = service.exchange(pairing.code(), 19);
        assertEquals(19, access.connectionId());
        assertTrue(access.token().matches("rpr_[a-zA-Z0-9_-]{43}"));
        assertTrue(access.ttlSeconds() > 1740 && access.ttlSeconds() <= 1800);
        assertEquals(new PlatformSessionTokenCodec().digest(access.token()), hash());
        assertFalse(access.toString().contains(access.token()));
        var reviewer = service.authenticate(access.token(), 19);
        assertEquals(42L, reviewer.user().getId());
        assertEquals("review_19", reviewer.sessionId());
        assertFalse(ResourceAccessPolicy.interactive(reviewer));
        assertTrue(reviewer.permissions().isEmpty() && reviewer.permissionGrants().isEmpty());
        assertThrows(ResponseStatusException.class, () -> service.issue(reviewer, 20));
        assertThrows(ResponseStatusException.class, () -> service.revoke(reviewer, 19));
        for (String value : List.of(pairing.code(), "rpi_" + "a".repeat(64), "pat_" + "a".repeat(43), access.token())) {
            assertThrows(ResponseStatusException.class, () -> service.exchange(value, 19));
            assertThrows(ResponseStatusException.class, () -> service.authenticate(value, 20));
        }
        for (var event : mockingDetails(audit).getInvocations()) {
            String args = java.util.Arrays.toString(event.getArguments());
            assertFalse(args.contains(access.token()) || args.contains(pairing.code()) || args.contains(hash()));
        }
    }

    @Test void onlyAnActiveOwnerCanPairOrRevokeAndReplacementInvalidatesOldCredentials() {
        var actor = actor(42);
        var delegated = new PlatformAuthenticatedSession(actor.user(), "pai_19", actor.expiresAt(), null, null, null);
        var disabled = new PlatformAiReviewSessionService(db, new PlatformSessionTokenCodec(), audit, () -> false);
        assertThrows(ResponseStatusException.class, () -> disabled.issue(actor, 19));
        assertThrows(ResponseStatusException.class, () -> service.issue(delegated, 19));
        assertThrows(ResponseStatusException.class, () -> service.issue(actor, 21));
        assertThrows(ResponseStatusException.class, () -> service.issue(actor(43), 21));
        var first = service.issue(actor, 19);
        var second = service.issue(actor, 19);
        assertThrows(ResponseStatusException.class, () -> service.exchange(first.code(), 19));
        var access = service.exchange(second.code(), 19);
        assertThrows(ResponseStatusException.class, () -> disabled.authenticate(access.token(), 19));
        assertThrows(ResponseStatusException.class, () -> service.revoke(actor(43), 19));
        assertThrows(ResponseStatusException.class, () -> service.revoke(delegated, 19));
        assertNotNull(service.authenticate(access.token(), 19));
        var third = service.issue(actor, 19);
        assertThrows(ResponseStatusException.class, () -> service.authenticate(access.token(), 19));
        var paired = service.exchange(third.code(), 19);
        service.revoke(actor, 19);
        assertThrows(ResponseStatusException.class, () -> service.authenticate(paired.token(), 19));
        var last = service.issue(actor, 19);
        service.revoke(actor, 19);
        assertThrows(ResponseStatusException.class, () -> service.exchange(last.code(), 19));
    }

    @Test void returningWithOneMinuteLeftToPairStartsAFreshReviewWindow() {
        var pair = service.issue(actor(42), 19);
        var now = LocalDateTime.now().withNano(0);
        db.update("UPDATE control_platform_ai_review_session SET created_at=?, expires_at=? WHERE connection_id=19",
                now.minusMinutes(29), now.plusMinutes(1));
        var access = service.exchange(pair.code(), 19);
        assertFalse(access.expiresAt().isBefore(now.plusMinutes(30)));
        assertThrows(ResponseStatusException.class, () -> service.exchange(pair.code(), 19));
        assertEquals(access.expiresAt(), service.authenticate(access.token(), 19).expiresAt());
    }

    @Test void expiryAndRevocationAreRecheckedOnBothExchangeAndReview() {
        var owner = actor(42);
        var deadline = LocalDateTime.now().plusSeconds(73).withNano(0);
        db.update("UPDATE control_platform_login_session SET expires_at = ?", deadline);
        var pairing = service.issue(owner, 19);
        assertEquals(deadline, pairing.expiresAt());
        var access = service.exchange(pairing.code(), 19);
        assertEquals(deadline, access.expiresAt());
        var toExchange = service.issue(owner, 20);
        for (var change : List.of(
                "control_platform_login_session SET revoked_at=CURRENT_TIMESTAMP",
                "control_platform_login_session SET expires_at=CURRENT_TIMESTAMP",
                "control_platform_ai_connection SET revoked_at=CURRENT_TIMESTAMP",
                "control_platform_ai_connection SET status='REVOKED'",
                "control_platform_ai_connection SET expires_at=CURRENT_TIMESTAMP",
                "control_platform_user SET status='DISABLED'",
                "control_platform_ai_review_session SET expires_at=CURRENT_TIMESTAMP")) {
            db.update("UPDATE " + change);
            assertThrows(ResponseStatusException.class, () -> service.exchange(toExchange.code(), 20));
            assertThrows(ResponseStatusException.class, () -> service.authenticate(access.token(), 19));
            db.update("UPDATE control_platform_login_session SET revoked_at=NULL, expires_at=?", deadline);
            db.update("UPDATE control_platform_ai_connection SET revoked_at=NULL, expires_at=?, status='ACTIVE'", deadline);
            db.update("UPDATE control_platform_user SET status='ACTIVE'");
        }
    }

    @Test void twoIndependentTransactionsCanOnlyExchangeTheCodeOnce() throws Exception {
        String code = service.issue(actor(42), 19).code();
        var barrier = new CyclicBarrier(2);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource()));
        Callable<Boolean> exchange = () -> {
            barrier.await(5, TimeUnit.SECONDS);
            try { return tx.execute(status -> service.exchange(code, 19)) != null; }
            catch (ResponseStatusException invalid) {
                assertEquals(HttpStatus.UNAUTHORIZED, invalid.getStatusCode());
                return false;
            }
        };
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(exchange);
            var b = pool.submit(exchange);
            assertNotEquals(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
        } finally { pool.shutdownNow(); }
    }

    private String hash() {
        return db.queryForObject("SELECT credential_hash FROM control_platform_ai_review_session WHERE connection_id=19", String.class);
    }
}
