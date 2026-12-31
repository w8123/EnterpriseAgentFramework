package com.enterprise.ai.control.memory;

import com.enterprise.ai.control.internalauth.InternalServiceAuthSigner;
import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.memory.PersonalMemoryService.QueryCommand;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

import java.net.InetSocketAddress;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PersonalMemoryKnowledgeQueryClientTest {
    private final PersonalMemoryOutboxMapper mapper = mock(PersonalMemoryOutboxMapper.class);
    private final PersonalMemoryPrincipal owner = PersonalMemoryPrincipal.business("default", "42", "test-a");
    private final QueryCommand command = new QueryCommand("查资料", null, 5, 6000, null, null, null, "test-a");
    private final ObjectMapper json = new ObjectMapper();

    private PersonalMemoryEntity row(long id) {
        var row = new PersonalMemoryEntity();
        row.setId(id);
        row.setTenantId(owner.tenantId());
        row.setOwnerDomain(owner.ownerDomain());
        row.setOwnerId(owner.runtimeUserId());
        row.setScopeKey("personal");
        row.setContent("must-not-leave-control");
        row.setRevisionKey(UUID.randomUUID().toString());
        return row;
    }

    private PersonalMemoryKnowledgeQueryClient client(String mode, int sample, int port) {
        return new PersonalMemoryKnowledgeQueryClient(mapper, "test-a", sample, 700,
                new InternalServiceAuthSigner("fixture-secret-for-control-to-knowledge-only"),
                json, "http://127.0.0.1:" + port, mode);
    }

    private void acknowledge(PersonalMemoryEntity row) throws Exception {
        var event = new PersonalMemoryOutboxEntity();
        event.setId(28L);
        event.setAggregateId("9");
        event.setEventType(PersonalMemoryIndexOutboxService.UPSERT);
        event.setPayloadJson(json.writeValueAsString(row));
        event.setPayloadJson(PersonalMemoryOutboxPublisher.publishedReceipt(json, event));
        assertFalse(event.getPayloadJson().contains(row.getContent()));
        assertFalse(event.getPayloadJson().contains("owner"));
        when(mapper.latestReceipts(List.of("9"))).thenReturn(List.of(event));
    }

    @Test
    void activeRequiresExactPublishedRevisionAndOptedInProject() throws Exception {
        var row = row(9);
        var client = client("ACTIVE", 100, 1);
        try {
            var other = new QueryCommand("query", null, 5, 6000, null, null, null, "other");
            assertFalse(client.queryScoped(owner, other, List.of(row), 5).attempted());
            verifyNoInteractions(mapper);
            acknowledge(row);
            row.setRevisionKey(UUID.randomUUID().toString());
            assertEquals("NO_COVERAGE", client.queryScoped(owner, command, List.of(row), 5).outcome());
        } finally {
            client.shutdown();
        }
    }

    @Test
    void shadowNeverWaitsForHttpAndOnlySendsSignedVersionsOfEligibleRows() throws Exception {
        var release = new CountDownLatch(1);
        var seen = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1);
        server.createContext("/ai" + PersonalMemoryKnowledgeQueryClient.QUERY_PATH, exchange -> {
            try (exchange) {
                seen.set(new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                try { release.await(2, TimeUnit.SECONDS); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                byte[] data = "{\"scoped\":true,\"hits\":[{\"memoryId\":9}]}".getBytes();
                exchange.sendResponseHeaders(200, data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
        int port = server.getAddress().getPort();
        var shadow = client("SHADOW", 100, port);
        var skipped = client("SHADOW", 0, port);
        try {
            var item = row(9);
            var foreign = row(10);
            foreign.setOwnerDomain("BUSINESS:other");
            assertFalse(skipped.queryScoped(owner, command, List.of(item), 5).attempted());
            verifyNoInteractions(mapper);
            acknowledge(item);
            var pending = shadow.queryScoped(owner, command, List.of(item, foreign), 15);
            assertFalse(pending.successful());
            assertNotNull(pending.pending());
            assertFalse(pending.pending().isDone());
            release.countDown();
            var done = pending.pending().get(2, TimeUnit.SECONDS);
            assertEquals(List.of(9L), done.ids(), done.outcome());
            assertFalse(done.mode().affectsRanking());
            assertEquals("{\"9\":28}", json.readTree(seen.get()).path("sourceVersions").toString());
            assertFalse(seen.get().contains(item.getContent()));
        assertEquals(15, json.readTree(seen.get()).path("topK").asInt());
        assertFalse(json.readTree(seen.get()).has("maxChars"));
        } finally {
            release.countDown();
            server.stop(0);
            shadow.shutdown();
            skipped.shutdown();
        }
    }

    @Test
    void overloadAndTimeoutFallBackWithoutQueueingMoreWork() throws Exception {
        var blocked = new CountDownLatch(1);
        var entered = new CountDownLatch(2);
        when(mapper.latestReceipts(anyList())).thenAnswer(call -> {
            entered.countDown();
            blocked.await(3, TimeUnit.SECONDS);
            return List.of();
        });
        var client = client("SHADOW", 100, 1);
        try {
            var rows = List.of(row(9));
            var first = client.queryScoped(owner, command, rows, 5);
            client.queryScoped(owner, command, rows, 5);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            assertEquals("BUSY", client.queryScoped(owner, command, rows, 5).outcome());
            assertEquals("TIMEOUT", first.pending().get(2, TimeUnit.SECONDS).outcome());
        } finally {
            blocked.countDown();
            client.shutdown();
        }
    }

    @Test
    void explicitRebuildLocksTheOwnerAndSkipsExpiredAndOtherProjects() throws Exception {
        var memories = mock(PersonalMemoryMapper.class);
        var guard = mock(PersonalMemoryWriteGuard.class);
        var settings = mock(PersonalMemorySettingsService.class);
        var outbox = mock(PersonalMemoryIndexOutboxService.class);
        var task = new PersonalMemoryProjectionRebuild(memories, outbox, settings, guard);
        task.run(new DefaultApplicationArguments());
        verifyNoInteractions(memories, guard, settings, outbox);
        var active = row(1);
        var expired = row(2);
        expired.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        var wrong = row(3);
        wrong.setScopeKey("project:test-b");
        wrong.setProjectCode("test-b");
        var legacy = row(4);
        legacy.setRevisionKey(null);
        when(outbox.acceptsProject("test-a")).thenReturn(true);
        when(settings.get(owner)).thenReturn(PersonalMemorySettingsService.Settings.INHERIT);
        when(memories.selectOwnedForUpdate("default", "42", "BUSINESS:test-a"))
                .thenReturn(List.of(active, expired, wrong, legacy));
        task.run(new DefaultApplicationArguments("--reindex-personal-memory", "--memory-tenant=default",
                "--memory-project=test-a", "--memory-owner=42"));
        var ordered = inOrder(guard, memories, outbox);
        ordered.verify(guard).lock(owner);
        ordered.verify(memories).selectOwnedForUpdate("default", "42", "BUSINESS:test-a");
        ordered.verify(outbox).enqueueUpsert(owner, active);
        verify(outbox, times(1)).enqueueUpsert(any(), any());
    }
}
