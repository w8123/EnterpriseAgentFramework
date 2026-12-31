package com.enterprise.ai.bizindex.service;

import com.enterprise.ai.bizindex.domain.dto.BizSearchRequest;
import com.enterprise.ai.bizindex.template.BizSchema;
import com.enterprise.ai.vector.VectorSearchResult;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Opt in with -Dtest=BizIndexScaleTest -Dreachai.biz-index.scale=true. H2 only; no live model or vector I/O. */
@EnabledIfSystemProperty(named = "reachai.biz-index.scale", matches = "true")
class BizIndexScaleTest extends BizIndexFixture {
    private static final int COUNT = 10_000;
    private final Map<String, Set<String>> stored = new HashMap<>();
    private final AtomicInteger maxBatch = new AtomicInteger();
    private final AtomicInteger maxVectorFilter = new AtomicInteger();
    private long start;

    @Test
    void tenThousandRowsSurvivePagingDualWritesRetirementAndFilteredSearch() {
        start = System.nanoTime();
        simulateRemoteServices();
        service.create(TENANT, request());
        String old = active();
        for (int offset = 0; offset < COUNT; offset += 500) {
            var batch = batch(offset, 500, 1);
            assertEquals(500, write(batch).accepted());
        }
        assertThrows(IllegalArgumentException.class, () -> write(batch(0, 501, 1)));
        assertEquals(COUNT, service.stats(TENANT, CODE).getPendingCount());
        milestone("ingested");
        int initial = 0;
        while (!tasks.due().isEmpty() && initial < 200) {
            worker.tick();
            initial++;
        }
        assertEquals(COUNT, service.stats(TENANT, CODE).getReadyCount());
        assertEquals(COUNT, stored.get(old).size());
        milestone("published ticks=" + initial);

        service.rebuild(TENANT, CODE);
        worker.tick();
        assertEquals(64, service.stats(TENANT, CODE).getRebuildReadyCount());
        var superseded = Set.copyOf(stored.get(indexes.byCode(CODE).getBuildingCollection()));
        assertEquals(500, write(batch(0, 500, 2)).accepted());
        assertEquals(500, write(batch(0, 500, 2)).unchanged());
        assertEquals(500, write(batch(0, 500, 1)).failed());
        for (int i = 0; i < 10; i++) {
            var delete = BizSchema.decode("{\"bizId\":\"P" + i + "\",\"revision\":3}", JsonNode.class);
            assertEquals(1, ingest.write(PROJECT, CODE, List.of(delete), true).accepted());
        }
        assertEquals(10, write(batch(COUNT, 10, 1)).accepted());
        assertEquals(old, active());
        int ticks = 1;
        while ("REBUILDING".equals(indexes.byCode(CODE).getStatus()) && ticks < 300) {
            worker.tick();
            ticks++;
        }
        var stats = service.stats(TENANT, CODE);
        assertEquals("ACTIVE", stats.getStatus());
        assertNotEquals(old, active());
        assertEquals(COUNT, stats.getRecordCount());
        assertEquals(COUNT, stats.getReadyCount());
        assertEquals(10, stats.getDeletedCount());
        assertEquals(0, stats.getFailedCount() + stats.getPendingCount());
        assertEquals(64, maxBatch.get());
        // The first page was subsequently updated. Its vectors must be invisible even before asynchronous purge.
        var physical = stored.get(active());
        assertEquals(COUNT + superseded.size(), physical.size());
        var live = new HashSet<>(db.jdbc().queryForList(
                "SELECT vector_id FROM knowledge_business_index_projection WHERE collection_name=? AND status='READY'",
                String.class, active()));
        assertEquals(COUNT, live.size());
        assertTrue(physical.containsAll(live));
        assertTrue(Collections.disjoint(live, superseded));
        milestone("rebuilt ticks=" + ticks + ", max embedding batch=" + maxBatch.get());

        var exact = new BizSearchRequest();
        exact.setQuery("SKU-P10009");
        exact.setMode("EXACT");
        assertEquals("P10009", search.candidates(PROJECT, CODE, exact).results().get(0).bizId());
        var keyword = new BizSearchRequest();
        keyword.setQuery("物料");
        keyword.setMode("KEYWORD");
        keyword.setTopK(50);
        assertEquals(50, search.candidates(PROJECT, CODE, keyword).results().size());
        keyword.setConditions(List.of(new BizSearchRequest.Condition("price", "GTE", 9998)));
        assertEquals(12, search.candidates(PROJECT, CODE, keyword).results().size());
        var vector = new BizSearchRequest();
        vector.setQuery("物料");
        vector.setMode("VECTOR");
        vector.setTopK(50);
        vector.setConditions(List.of(new BizSearchRequest.Condition("price", "GTE", 0)));
        assertEquals(50, search.candidates(PROJECT, CODE, vector).results().size());
        assertEquals(512, maxVectorFilter.get());
        var status = ingest.status(PROJECT, CODE, List.of("P0", "P10", "P9999", "P10009")).items();
        assertEquals("DELETED", status.get(0).status());
        assertEquals(2L, status.get(1).revision());
        assertEquals("READY", status.get(2).status());
        assertEquals("READY", status.get(3).status());
        milestone("queried max filtered ids=" + maxVectorFilter.get());

        db.jdbc().update("UPDATE knowledge_business_index_cleanup SET next_attempt_at=CURRENT_TIMESTAMP");
        for (int i = 0; i < 30 && !tasks.garbage().isEmpty(); i++) worker.reclaim();
        assertEquals(0, count("cleanup"));
        assertEquals(COUNT, count("projection"));
        assertEquals(COUNT * 5, count("field"));
        assertEquals(Set.of(active()), stored.keySet());
        assertEquals(COUNT, stored.get(active()).size());
        milestone("cleaned active vectors=" + stored.get(active()).size());
    }

    private long count(String table) {
        return db.jdbc().queryForObject("SELECT COUNT(*) FROM knowledge_business_index_" + table, Long.class);
    }

    private void simulateRemoteServices() {
        when(embeddings.embedBatch(anyString(), anyList())).thenAnswer(inv -> {
            int size = ((List<?>) inv.getArgument(1)).size();
            maxBatch.accumulateAndGet(size, Math::max);
            return Collections.nCopies(size, List.of(1f, 0f));
        });
        when(embeddings.embed(anyString(), anyString())).thenReturn(List.of(1f, 0f));
        doAnswer(inv -> {
            List<String> ids = inv.getArgument(1);
            stored.computeIfAbsent(inv.getArgument(0), k -> new HashSet<>()).addAll(ids);
            return null;
        }).when(vectors).upsert(anyString(), anyList(), anyList());
        doAnswer(inv -> {
            var set = stored.get((String) inv.getArgument(0));
            if (set != null) set.remove((String) inv.getArgument(1));
            return null;
        }).when(vectors).delete(anyString(), anyString());
        doAnswer(inv -> { stored.remove((String) inv.getArgument(0)); return null; })
                .when(vectors).dropCollection(anyString());
        var deadlines = new HashSet<Long>();
        when(vectors.search(anyString(), anyList(), anyInt(), anyList(), anyLong())).thenAnswer(inv -> {
            deadlines.add(inv.getArgument(4));
            assertEquals(1, deadlines.size(), "all vector pages must share one deadline");
            List<String> ids = inv.getArgument(3);
            maxVectorFilter.accumulateAndGet(ids.size(), Math::max);
            assertTrue(stored.get((String) inv.getArgument(0)).containsAll(ids));
            return ids.stream().limit((Integer) inv.getArgument(2))
                    .map(id -> VectorSearchResult.builder().id(id).score(.9f).build()).toList();
        });
    }

    private JsonNode[] batch(int offset, int size, int revision) {
        return IntStream.range(offset, offset + size)
                .mapToObj(i -> row("P" + i, revision, "物料 " + i + " v" + revision, i)).toArray(JsonNode[]::new);
    }

    private void milestone(String stage) {
        System.out.printf("Business index 10k: %s, elapsed=%.2fs%n", stage, (System.nanoTime() - start) / 1e9);
    }
}
