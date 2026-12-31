package com.enterprise.ai.bizindex.service;

import com.enterprise.ai.bizindex.domain.dto.*;
import com.enterprise.ai.bizindex.domain.dto.BizSearchRequest.Condition;
import com.enterprise.ai.bizindex.repository.BizSearchStore;
import com.enterprise.ai.bizindex.service.impl.BizIndexSearchServiceImpl;
import com.enterprise.ai.bizindex.template.BizSchema;
import com.enterprise.ai.client.ModelServiceClient;
import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.vector.VectorSearchResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BizIndexRetrievalTest extends BizIndexFixture {
    @Test
    void broadFilterCannotStartUnboundedRemoteCallsOrRankAPartialPrefix() {
        var store = spy(new BizSearchStore(db.jdbc()));
        doReturn(Collections.nCopies(16385, new BizSearchStore.PageId(1L, "v")))
                .when(store).vectorPage(any(), eq(0L), eq(16385));
        var service = new BizIndexSearchServiceImpl(indexes, new BizIndexAccess(indexes), store, vectors, embeddings, models);
        var req = query("VECTOR", "钢管");
        req.setConditions(List.of(new Condition("price", "GT", 0)));
        assertThrows(IllegalArgumentException.class, () -> service.candidates(PROJECT, CODE, req));
        req.setMode("HYBRID");
        var hits = service.search(TENANT, CODE, req).getResults();
        assertEquals(2, hits.size());
        assertTrue(hits.stream().allMatch(hit -> "KEYWORD".equals(hit.getMatchSource())));
        verify(embeddings, never()).embed(any(), any());
        verify(vectors, never()).search(any(), any(), anyInt(), any(), anyLong());
    }

    @BeforeEach
    void publish() {
        service.create(TENANT, request());
        assertEquals(2, write(row("A", 2, "中文钢管", 9), row("B", 1, "钢管新款", 110)).accepted());
        when(embeddings.embedBatch(anyString(), anyList())).thenAnswer(inv ->
                Collections.nCopies(((List<?>) inv.getArgument(1)).size(), List.of(1f, 0f)));
        worker.tick();
        assertEquals(2, service.stats(TENANT, CODE).getTotalVectorCount());
    }

    @Test
    void exactKeywordRangeAndInConditionsAreTypedAndSdkReturnsOnlyIdentifiers() {
        var req = query("EXACT", "SKU-A");
        var hit = search.search(TENANT, CODE, req).getResults().get(0);
        assertEquals("A", hit.getBizId());
        assertEquals("2", hit.getSourceVersion());
        assertEquals("EXACT", hit.getMatchSource());
        assertEquals(Set.of("bizId", "sourceVersion", "matchSource", "bizType", "score", "matchContent"),
                BizSchema.values(BizSchema.json(hit)).keySet());
        req = query("KEYWORD", "钢管");
        req.setConditions(List.of(new Condition("price", "GT", 20), new Condition("day", "LTE", "2026-05-10"),
                new Condition("listed", "EQ", true), new Condition("sku", "IN", List.of("sku-a", "sku-b"))));
        var response = search.candidates(PROJECT, CODE, req);
        assertEquals(1, response.results().size());
        assertEquals("B", response.results().get(0).bizId());
        var serialized = BizSchema.json(response);
        assertFalse(serialized.contains("钢管"));
        assertFalse(serialized.contains("matchContent"));
        assertEquals(Set.of("bizId", "score", "sourceVersion"),
                BizSchema.values(BizSchema.json(response.results().get(0))).keySet());
        assertEquals(2, service.stats(TENANT, CODE).getSearchCount());
        assertEquals(0, search.search(TENANT, CODE, query("KEYWORD", "%")).getTotal());
        verify(embeddings, never()).embed(any(), any());
    }

    @Test
    void invalidPredicatesAndMixedQueryAreRejectedBeforeEmbedding() {
        for (var condition : List.of(new Condition("title", "EQ", "钢管"), new Condition("price", "GTE", "5"),
                new Condition("day", "LTE", "2025-02-29"), new Condition("sku", "IN", List.of()),
                new Condition("listed", "GT", false), new Condition("price", "x OR 1=1", 1))) {
            var req = query("HYBRID", "test");
            req.setConditions(List.of(condition));
            assertThrows(IllegalArgumentException.class, () -> search.search(TENANT, CODE, req));
        }
        var req = query("HYBRID", "test");
        req.setSimilarBizId("B");
        assertThrows(IllegalArgumentException.class, () -> search.search(TENANT, CODE, req));
        verify(embeddings, never()).embed(any(), any());
    }

    @Test
    void filtersAndTombstonesAreRecheckedEvenWhenVectorBackendSuppliesStaleOrForeignIds() {
        var ids = db.jdbc().queryForList("SELECT vector_id FROM knowledge_business_index_projection ORDER BY record_id", String.class);
        when(embeddings.embed(anyString(), anyString())).thenReturn(List.of(1f, 1f));
        when(vectors.search(eq(active()), anyList(), anyInt(), any(), anyLong())).thenReturn(List.of(
                hit(ids.get(0), .8f), hit(ids.get(1), .95f), hit("stale", 1f)));
        var req = query("VECTOR", "steel");
        req.setConditions(List.of(new Condition("price", "LT", 20)));
        assertEquals("A", search.candidates(PROJECT, CODE, req).results().get(0).bizId());
        verify(vectors).search(eq(active()), anyList(), anyInt(), eq(List.of(ids.get(0))), anyLong());
        var similar = new BizSearchRequest();
        similar.setSimilarBizId("B");
        var results = search.candidates(PROJECT, CODE, similar).results();
        assertEquals(1, results.size());
        assertEquals("A", results.get(0).bizId());
        var hybrid = search.search(TENANT, CODE, query("HYBRID", "钢管"));
        assertEquals(2, hybrid.getTotal());
        assertEquals("HYBRID", hybrid.getResults().get(0).getMatchSource());
        write(row("A", 3, "新内容", 2));
        assertTrue(search.candidates(PROJECT, CODE, req).results().isEmpty());
        assertEquals(1, service.stats(TENANT, CODE).getReadyCount());
    }

    @Test
    void hybridRankingKeepsWholeKeywordAndPrimaryKeyMatchesAboveVectorAndRerank() {
        var config = updateRequest();
        config.setRerankModelInstanceId("rank");
        service.update(TENANT, CODE, config);
        var ids = db.jdbc().queryForList("SELECT vector_id FROM knowledge_business_index_projection ORDER BY record_id", String.class);
        when(embeddings.embed(anyString(), anyString())).thenReturn(List.of(1f, 1f));
        when(vectors.search(eq(active()), anyList(), anyInt(), any(), anyLong())).thenReturn(List.of(
                hit(ids.get(0), .01f), hit(ids.get(1), 1f)));
        when(models.rerank(any())).thenReturn(ApiResult.ok(new ModelServiceClient.RerankResult(
                "rank", "mock", List.of(new ModelServiceClient.RerankItem(0, 1, "other")))));
        for (String key : List.of("SKU-A", "A")) {
            var hits = search.search(TENANT, CODE, query("HYBRID", key)).getResults();
            assertEquals(2, hits.size());
            assertEquals("A", hits.get(0).getBizId());
            assertEquals("EXACT", hits.get(0).getMatchSource());
            assertTrue(hits.get(0).getScore() > hits.get(1).getScore());
        }
    }

    @Test
    void searchReadsOnlyTheActiveGenerationAndNeverExposesStaleIncrementalText() {
        var target = updateRequest();
        target.setTextTemplate("新版：{title}");
        service.update(TENANT, CODE, target);
        worker.tick();
        var req = query("EXACT", "SKU-A");
        assertEquals("订单：中文钢管", search.search(TENANT, CODE, req).getResults().get(0).getMatchContent());
        assertEquals(1, write(row("A", 3, "新版订单", 2)).accepted());
        assertEquals(0, search.search(TENANT, CODE, req).getTotal());
        worker.tick();
        assertEquals("订单：新版订单", search.search(TENANT, CODE, req).getResults().get(0).getMatchContent());
        worker.tick();
        assertEquals("新版：新版订单", search.search(TENANT, CODE, req).getResults().get(0).getMatchContent());
    }

    @Test
    void rerankUsesConfiguredInstanceAndSkipsUntrustedIndices() {
        var config = updateRequest();
        config.setRerankModelInstanceId("rank");
        service.update(TENANT, CODE, config);
        when(models.rerank(any())).thenReturn(ApiResult.ok(new ModelServiceClient.RerankResult(
                "rank", "mock", List.of(new ModelServiceClient.RerankItem(999, 1, "other"),
                new ModelServiceClient.RerankItem(0, .9f, "supplied text")))));
        var response = search.search(TENANT, CODE, query("KEYWORD", "钢管"));
        assertEquals(2, response.getTotal());
        assertFalse(response.getResults().get(0).getMatchContent().contains("supplied"));
        verify(models).rerank(argThat(param -> "rank".equals(param.modelInstanceId())));
    }

    private static VectorSearchResult hit(String id, float score) {
        return VectorSearchResult.builder().id(id).score(score).build();
    }

    private static BizSearchRequest query(String mode, String text) {
        var req = new BizSearchRequest();
        req.setMode(mode);
        req.setQuery(text);
        return req;
    }
}
