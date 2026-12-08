package com.enterprise.ai.control.platform;

import com.enterprise.ai.control.mcp.application.employee.AiToolConnectionService;
import com.enterprise.ai.control.mcp.application.employee.AiToolConnectionService.EmployeeOwner;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

class EmployeePortalSessionServiceTest {

    private static final EmployeeOwner OWNER =
            new EmployeeOwner("t", 7L, "yudao-erp", "yudao-erp", "1", "张三", List.of("erp_user"));

    private Instant now = Instant.parse("2026-10-26T08:00:00Z");
    private final EmployeePortalSessionService service = new EmployeePortalSessionService(new Clock() {
        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    });

    @Test
    void ticketSignsInTheSameEmployeeExactlyOnce() {
        var ticket = service.issueTicket(OWNER);

        var session = service.redeem(ticket.value()).orElseThrow();

        assertEquals(OWNER, service.resolve(session.value()).orElseThrow());
        assertTrue(service.redeem(ticket.value()).isEmpty(), "a ticket cannot be used twice");
        assertTrue(service.resolve(ticket.value()).isEmpty(), "a ticket is not a session");
    }

    @Test
    void expiredTicketAndSessionAreRefused() {
        var late = service.issueTicket(OWNER);
        var onTime = service.issueTicket(OWNER);
        var session = service.redeem(onTime.value()).orElseThrow();

        now = now.plus(EmployeePortalSessionService.TICKET_TTL);
        assertTrue(service.redeem(late.value()).isEmpty());
        assertTrue(service.resolve(session.value()).isPresent());

        now = now.plus(EmployeePortalSessionService.SESSION_TTL);
        assertTrue(service.resolve(session.value()).isEmpty());
    }

    @Test
    void signOutEndsTheSession() {
        var session = service.redeem(service.issueTicket(OWNER).value()).orElseThrow();

        service.end(session.value());

        assertTrue(service.resolve(session.value()).isEmpty());
        assertTrue(service.resolve(null).isEmpty());
        assertTrue(service.redeem(" ").isEmpty());
    }

    @Test
    void logoutWaitsForCommitValidationAndRunsAfterCompletion() throws Exception {
        var ds = new org.springframework.jdbc.datasource.DriverManagerDataSource(
                "jdbc:h2:mem:portal_commit_" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        var tx = new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(ds));
        var session = service.redeem(service.issueTicket(OWNER).value()).orElseThrow();
        var validating = new java.util.concurrent.CountDownLatch(1);
        var allowCommit = new java.util.concurrent.CountDownLatch(1);
        var logoutStarted = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var committing = pool.submit(() -> tx.execute(status -> {
                service.verifyAtCommit(() -> {
                    assertTrue(service.resolve(session.value()).isPresent());
                    validating.countDown();
                    try { assertTrue(allowCommit.await(10, java.util.concurrent.TimeUnit.SECONDS)); }
                    catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
                });
                return true;
            }));
            assertTrue(validating.await(10, java.util.concurrent.TimeUnit.SECONDS));
            var logout = pool.submit(() -> { logoutStarted.countDown(); service.end(session.value()); });
            assertTrue(logoutStarted.await(10, java.util.concurrent.TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class, () -> logout.get(200, java.util.concurrent.TimeUnit.MILLISECONDS));
            allowCommit.countDown();
            assertTrue(committing.get(10, java.util.concurrent.TimeUnit.SECONDS));
            logout.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(service.resolve(session.value()).isEmpty());
        } finally { allowCommit.countDown(); pool.shutdownNow(); }
    }

    @Test
    void portalCannotOutliveTheSourceEmbedToken() {
        var claims = new PlatformEmbedTokenClaims();
        claims.setProjectCode("yudao-erp");
        claims.setExpiresAt(now.plusSeconds(30).getEpochSecond());
        var ticket = service.issueTicket(OWNER, EmployeePortalSessionService.ChatGrant.of(claims));
        var session = service.redeem(ticket.value()).orElseThrow();
        assertEquals(now.plusSeconds(30), session.expiresAt());
        now = now.plusSeconds(30);
        assertTrue(service.resolve(session.value()).isEmpty());
    }

    @Test
    void businessSessionRevocationInvalidatesTicketAndPortalSession() {
        var revocations = mock(PlatformEmbedBusinessSessionRevocation.class);
        var portal = new EmployeePortalSessionService(Clock.fixed(now, ZoneOffset.UTC), revocations);
        var claims = new PlatformEmbedTokenClaims();
        claims.setProjectCode("yudao-erp");
        claims.setBusinessSessionId("a".repeat(32));
        claims.setExpiresAt(now.plusSeconds(300).getEpochSecond());
        var grant = EmployeePortalSessionService.ChatGrant.of(claims);
        var session = portal.redeem(portal.issueTicket(OWNER, grant).value()).orElseThrow();
        var ticket = portal.issueTicket(OWNER, grant);
        doThrow(new PlatformEmbedTokenException("revoked")).when(revocations).requireActive(anyString(), anyString());
        assertTrue(portal.resolve(session.value()).isEmpty());
        assertTrue(portal.redeem(ticket.value()).isEmpty());
    }

    @Test
    void sessionByDigestResolvesLiveSessionsAndStaysConsistentAcrossLifecycle() {
        var ticket = service.issueTicket(OWNER);
        String ticketDigest = AiToolConnectionService.sha256Hex(ticket.value());
        assertTrue(service.sessionByDigest(ticketDigest).isEmpty(), "tickets are never indexed as sessions");
        assertEquals(0, service.sessionDigestIndexSize());

        var session = service.redeem(ticket.value()).orElseThrow();
        String digest = AiToolConnectionService.sha256Hex(session.value());
        assertEquals(session, service.sessionByDigest(digest).orElseThrow());
        assertEquals(1, service.sessionDigestIndexSize());

        assertTrue(service.sessionByDigest(null).isEmpty());
        assertTrue(service.sessionByDigest("not-a-sha256-digest").isEmpty());
        assertTrue(service.sessionByDigest("A".repeat(64)).isEmpty());
        assertTrue(service.sessionByDigest("0".repeat(64)).isEmpty());

        service.end(session.value());
        assertTrue(service.sessionByDigest(digest).isEmpty());
        assertEquals(0, service.sessionDigestIndexSize());
    }

    @Test
    void sessionByDigestCleansUpExpiredAndRevokedSessionsFromDigestIndex() {
        var revocations = mock(PlatformEmbedBusinessSessionRevocation.class);
        AtomicReference<Instant> clockNow = new AtomicReference<>(now);
        var portal = new EmployeePortalSessionService(new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return clockNow.get(); }
        }, revocations);

        var claims = new PlatformEmbedTokenClaims();
        claims.setProjectCode("yudao-erp");
        claims.setBusinessSessionId("b".repeat(32));
        claims.setExpiresAt(now.plusSeconds(600).getEpochSecond());
        var grant = EmployeePortalSessionService.ChatGrant.of(claims);

        var revokedSession = portal.redeem(portal.issueTicket(OWNER, grant).value()).orElseThrow();
        var expiringSession = portal.redeem(portal.issueTicket(OWNER).value()).orElseThrow();
        String revokedDigest = AiToolConnectionService.sha256Hex(revokedSession.value());
        String expiringDigest = AiToolConnectionService.sha256Hex(expiringSession.value());
        assertEquals(2, portal.sessionDigestIndexSize());

        doThrow(new PlatformEmbedTokenException("revoked")).when(revocations).requireActive(anyString(), anyString());
        assertTrue(portal.sessionByDigest(revokedDigest).isEmpty());
        assertEquals(1, portal.sessionDigestIndexSize());

        clockNow.set(now.plus(EmployeePortalSessionService.SESSION_TTL));
        assertTrue(portal.sessionByDigest(expiringDigest).isEmpty());
        assertEquals(0, portal.sessionDigestIndexSize());
    }

    @Test
    void capacityEvictionAndLargeScaleSessionByDigestStayConsistentAndFast() {
        String firstDigest = null;
        for (int i = 0; i < 10_000; i++) {
            var s = service.redeem(service.issueTicket(OWNER).value()).orElseThrow();
            if (i == 0) {
                firstDigest = AiToolConnectionService.sha256Hex(s.value());
            }
        }
        assertEquals(10_000, service.sessionCount());
        assertEquals(10_000, service.sessionDigestIndexSize());

        var extraTicket = service.issueTicket(OWNER);
        assertThrows(IllegalStateException.class, () -> service.redeem(extraTicket.value()));

        // Advance past SESSION_TTL so all 10,000 existing sessions expire and get evicted on next redeem
        now = now.plus(EmployeePortalSessionService.SESSION_TTL);
        var fresh = service.redeem(service.issueTicket(OWNER).value()).orElseThrow();
        String freshDigest = AiToolConnectionService.sha256Hex(fresh.value());

        assertTrue(service.sessionByDigest(firstDigest).isEmpty());
        assertEquals(fresh, service.sessionByDigest(freshDigest).orElseThrow());
        assertEquals(1, service.sessionCount());
        assertEquals(1, service.sessionDigestIndexSize());
    }
}
