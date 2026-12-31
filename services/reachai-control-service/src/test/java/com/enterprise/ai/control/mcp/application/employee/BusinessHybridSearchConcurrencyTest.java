package com.enterprise.ai.control.mcp.application.employee;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.client.model.ControlModelChatClient;
import com.enterprise.ai.control.client.model.ControlModelChatClient.*;
import com.enterprise.ai.control.mcp.application.employee.BusinessHybridSearch.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BusinessHybridSearchConcurrencyTest {
    private final ControlModelChatClient models = mock(ControlModelChatClient.class);
    private final BusinessHybridSearch search = new BusinessHybridSearch(models, "embed", "rerank");
    private final List<Document> docs = List.of(new Document("stock", "库存", "warehouse"),
            new Document("po", "采购订单", "procurement"));

    @AfterEach void close() { search.close(); }

    private static ApiResult<ProjectEmbeddingResponse> embed(ProjectEmbeddingRequest request) {
        return ApiResult.ok(new ProjectEmbeddingResponse("m", "p", 2,
                Collections.nCopies(request.texts().size(), List.of(1f, 0f))));
    }

    @Test void threeConcurrentThreeTopicSearchesShareSixModelSlotsWithoutDroppingBothModels() throws Exception {
        var clients = Executors.newFixedThreadPool(3);
        var saturated = new CountDownLatch(6);
        var release = new CountDownLatch(1);
        var active = new AtomicInteger();
        var peak = new AtomicInteger();
        when(models.embedForProject(any())).thenAnswer(call -> {
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            try {
                saturated.countDown();
                release.await(5, TimeUnit.SECONDS);
                return embed(call.getArgument(0));
            } finally { active.decrementAndGet(); }
        });
        when(models.rerankForProject(any())).thenAnswer(call -> {
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            try {
                return ApiResult.ok(new ProjectRerankResponse("m", "p", List.of(new RerankItem(0, 1, "stock"))));
            } finally { active.decrementAndGet(); }
        });
        var topics = List.of("库存 订单", "订单 库存", "订单与库存");
        try {
            var first = clients.submit(() -> search.discover("t", "one", topics, docs, 2, null));
            var second = clients.submit(() -> search.discover("t", "two", topics, docs, 2, null));
            assertTrue(saturated.await(2, TimeUnit.SECONDS));
            var third = clients.submit(() -> search.discover("t", "three", topics, docs, 2, null));
            try { third.get(150, TimeUnit.MILLISECONDS); }
            catch (TimeoutException waiting) { /* queued until a slot opens */ }
            release.countDown();
            for (var future : List.of(first, second, third)) {
                var diagnostics = future.get(3, TimeUnit.SECONDS).diagnostics();
                var perTopic = (List<?>) diagnostics.get("topics");
                assertEquals(3, perTopic.size());
                for (var status : perTopic) {
                    var report = (Map<?,?>) status;
                    assertEquals("READY", report.get("embedding"), report::toString);
                    assertEquals("READY", report.get("rerank"), report::toString);
                }
            }
            assertEquals(6, peak.get());
            verify(models, times(9)).embedForProject(any());
            verify(models, times(9)).rerankForProject(any());
        } finally {
            release.countDown();
            clients.shutdownNow();
        }
    }

    @Test void workerHandoffKeepsTwoWavesButRejectsExcessDemand() throws Exception {
        var pool = (ThreadPoolExecutor) ReflectionTestUtils.getField(search, "requests");
        var clients = Executors.newFixedThreadPool(13);
        var handoff = new CountDownLatch(1);
        var running = new CountDownLatch(6);
        var release = new CountDownLatch(1);
        var one = docs.subList(0, 1);
        when(models.embedForProject(any())).thenAnswer(call -> {
            running.countDown();
            release.await(5, TimeUnit.SECONDS);
            return embed(call.getArgument(0));
        });
        try {
            // Simulate six completed workers that have not yet taken their next task.
            for (int i = 0; i < 6; i++) pool.submit(() -> handoff.await(5, TimeUnit.SECONDS));
            var pending = IntStream.range(0, 12).mapToObj(i -> clients.submit(() ->
                    search.discover("t", "p" + i, List.of("库存"), one, 1, null))).toList();
            await().atMost(2, TimeUnit.SECONDS).until(() ->
                    pool.getQueue().size() == 12 || pending.stream().anyMatch(f -> f.isDone()));
            assertEquals(12, pool.getQueue().size());
            handoff.countDown();
            assertTrue(running.await(2, TimeUnit.SECONDS));
            var excess = clients.submit(() -> search.discover("t", "extra", List.of("库存"), one, 1, null));
            assertEquals("UNAVAILABLE", excess.get(2, TimeUnit.SECONDS).diagnostics().get("embedding"));
            release.countDown();
            for (var future : pending) {
                assertEquals("READY", future.get(2, TimeUnit.SECONDS).diagnostics().get("embedding"));
            }
            verify(models, times(12)).embedForProject(any());
        } finally {
            handoff.countDown();
            release.countDown();
            clients.shutdownNow();
        }
    }

    @Test void timedOutWaitersLeaveRoomForTheNextQueryEvenDuringPrewarming() throws Exception {
        var clients = Executors.newFixedThreadPool(6);
        var saturated = new CountDownLatch(6);
        var release = new CountDownLatch(1);
        var sent = new CopyOnWriteArrayList<String>();
        when(models.embedForProject(any())).thenAnswer(call -> {
            ProjectEmbeddingRequest req = call.getArgument(0);
            sent.add(req.texts().get(0));
            saturated.countDown();
            release.await(5, TimeUnit.SECONDS);
            return embed(req);
        });
        var one = docs.subList(0, 1);
        try {
            search.warm("t", "background", one, null);
            for (int i = 0; i < 5; i++)
                clients.submit(() -> search.discover("t", "one", List.of("库存"), one, 1, null));
            assertTrue(saturated.await(2, TimeUnit.SECONDS));
            search.timeoutMs = 50;
            for (int i = 0; i < 8; i++) {
                var result = search.discover("t", "two", List.of("库存 expired" + i), one, 1, null);
                assertEquals(List.of(0), result.hits());
                assertEquals("UNAVAILABLE", result.diagnostics().get("embedding"));
            }
            search.timeoutMs = 3_500;
            var next = clients.submit(() -> search.discover("t", "three", List.of("库存 survivor"), one, 1, null));
            assertThrows(TimeoutException.class, () -> next.get(100, TimeUnit.MILLISECONDS));
            release.countDown();
            assertEquals("READY", next.get(2, TimeUnit.SECONDS).diagnostics().get("embedding"));
            assertEquals(7, sent.size());
            assertFalse(sent.stream().anyMatch(q -> q.contains("expired")));
        } finally {
            release.countDown();
            clients.shutdownNow();
        }
    }
}
