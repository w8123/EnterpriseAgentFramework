package com.enterprise.ai.retrieval;

import com.enterprise.ai.client.ModelServiceClient;
import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.domain.entity.Chunk;
import com.enterprise.ai.domain.entity.FileInfo;
import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.embedding.EmbeddingService;
import com.enterprise.ai.repository.ChunkRepository;
import com.enterprise.ai.repository.FileInfoRepository;
import com.enterprise.ai.repository.KnowledgeBaseLookup;
import com.enterprise.ai.repository.KnowledgeBaseRepository;
import com.enterprise.ai.repository.KnowledgeHitLogRepository;
import com.enterprise.ai.vector.VectorSearchRequest;
import com.enterprise.ai.vector.VectorSearchResult;
import com.enterprise.ai.vector.VectorService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Real Core behavior tests through KnowledgeRetrievalCore + DefaultKnowledgeRetrievalEngine.
 */
class KnowledgeRetrievalCoreBehaviorTest {

    private KnowledgeBaseRepository knowledgeBaseRepository;
    private ChunkRepository chunkRepository;
    private FileInfoRepository fileInfoRepository;
    private EmbeddingService embeddingService;
    private VectorService vectorService;
    private ModelServiceClient modelServiceClient;
    private KnowledgeHitLogRepository hitLogRepository;
    private KnowledgeRetrievalCore core;

    @BeforeEach
    void setUp() {
        knowledgeBaseRepository = mock(KnowledgeBaseRepository.class);
        chunkRepository = mock(ChunkRepository.class);
        fileInfoRepository = mock(FileInfoRepository.class);
        embeddingService = mock(EmbeddingService.class);
        vectorService = mock(VectorService.class);
        modelServiceClient = mock(ModelServiceClient.class);
        hitLogRepository = mock(KnowledgeHitLogRepository.class);
        DefaultKnowledgeRetrievalEngine engine = new DefaultKnowledgeRetrievalEngine(
                new KnowledgeBaseLookup(knowledgeBaseRepository),
                fileInfoRepository,
                chunkRepository,
                hitLogRepository,
                embeddingService,
                modelServiceClient,
                vectorService);
        org.springframework.test.util.ReflectionTestUtils.setField(engine, "vectorRetryDelayMs", 0L);
        core = new KnowledgeRetrievalCore(engine);
    }

    @Test
    void orphanVectorCannotReturnUnpublishedContentOrBorrowAnotherChunk() {
        KnowledgeBase kb = kb("kb_orphan");
        when(knowledgeBaseRepository.selectList(any())).thenReturn(List.of(kb));
        when(embeddingService.embed(anyString(), anyString())).thenReturn(List.of(0.1f));
        when(vectorService.search(any())).thenReturn(List.of(result("orphan", 0.9f, "f1", "unpublished")));
        when(chunkRepository.selectByKnowledgeBaseAndVectorIds(eq(kb.getId()), anyCollection())).thenReturn(List.of());
        var request = KnowledgeRetrievalCoreRequest.builder().query("text").userId("u1")
                .knowledgeBaseCodes(List.of("kb_orphan")).searchMode("vector").topK(5)
                .scoreThreshold(0.1f).rerankEnabled(false).recordHit(false).build();
        assertTrue(core.retrieve(request).getItems().isEmpty());

        when(chunkRepository.selectByKnowledgeBaseAndVectorIds(eq(kb.getId()), anyCollection())).thenReturn(
                List.of(chunk(10L, kb.getId(), "f1", "unpublished", "different-vector")));
        assertTrue(core.retrieve(request).getItems().isEmpty());
    }

    @Test
    void vectorModeRespectsThresholdAndTopKWithSingleBatchChunkLookup() {
        KnowledgeBase kb = kb("kb_vec");
        when(knowledgeBaseRepository.selectList(any())).thenReturn(List.of(kb));
        when(embeddingService.embed(anyString(), anyString())).thenReturn(List.of(0.1f, 0.2f));
        when(vectorService.search(any(VectorSearchRequest.class))).thenReturn(List.of(
                result("v1", 0.9f, "f1", "high"),
                result("v2", 0.4f, "f1", "low"),
                result("v3", 0.8f, "f1", "mid")));
        when(chunkRepository.selectByKnowledgeBaseAndVectorIds(eq(kb.getId()), anyCollection())).thenReturn(List.of(
                chunk(1L, kb.getId(), "f1", "high", "v1"),
                chunk(3L, kb.getId(), "f1", "mid", "v3")));
        when(fileInfoRepository.selectList(any())).thenReturn(List.of(file("f1", "a.md")));

        KnowledgeRetrievalCoreResponse response = core.retrieve(KnowledgeRetrievalCoreRequest.builder()
                .query("refund")
                .knowledgeBaseCodes(List.of("kb_vec"))
                .searchMode("vector")
                .topK(1)
                .scoreThreshold(0.5f)
                .rerankEnabled(false)
                .recordHit(false)
                .userId("u1")
                .build());

        assertEquals(1, response.getItems().size());
        assertEquals("high", response.getItems().get(0).getContent());
        verify(chunkRepository, times(1)).selectByKnowledgeBaseAndVectorIds(eq(kb.getId()), anyCollection());
    }

    @Test
    void pinnedKnowledgeBaseScopePreventsBusinessCodeReuseTakeover() {
        KnowledgeBase oldKb = kb("kb_kw");
        KnowledgeBase differentIdKb = kb("kb_kw");
        differentIdKb.setId(oldKb.getId() + 999L);
        when(knowledgeBaseRepository.selectList(any())).thenReturn(List.of(differentIdKb));

        KnowledgeRetrievalCoreResponse response = core.retrievePinnedBases(KnowledgeRetrievalCoreRequest.builder()
                .query("refund")
                .knowledgeBaseCodes(List.of("kb_kw"))
                .searchMode("keyword")
                .topK(5)
                .scoreThreshold(0.1f)
                .rerankEnabled(false)
                .recordHit(false)
                .build(), Set.of(oldKb.getId()));

        assertTrue(response.getItems().isEmpty());
        verify(chunkRepository, never()).keywordCandidates(any(), any(), anyString(), any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void hybridDedupsSameChunkAndDoesNotFabricateFakeRerankScoreWhenModelUnavailable() {
        KnowledgeBase kb = kb("kb_hy");
        kb.setRerankEnabled(true);
        kb.setRerankModelInstanceId(null);
        when(knowledgeBaseRepository.selectList(any())).thenReturn(List.of(kb));
        when(embeddingService.embed(anyString(), anyString())).thenReturn(List.of(0.1f));
        when(vectorService.search(any())).thenReturn(List.of(result("reembedded_chunk_77", 0.7f, "f1", "same content")));
        Chunk chunk = chunk(21L, kb.getId(), "f1", "same content", "reembedded_chunk_77");
        chunk.setChunkIndex(null);
        when(chunkRepository.selectByKnowledgeBaseAndVectorIds(eq(kb.getId()), anyCollection())).thenReturn(List.of(chunk));
        when(chunkRepository.keywordCandidates(any(), any(), anyString(), any(), any(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of(chunk));
        when(fileInfoRepository.selectList(any())).thenReturn(List.of(file("f1", "a.md")));

        KnowledgeRetrievalCoreResponse response = core.retrieve(KnowledgeRetrievalCoreRequest.builder()
                .query("same")
                .knowledgeBaseCodes(List.of("kb_hy"))
                .searchMode("hybrid")
                .topK(5)
                .scoreThreshold(0.1f)
                .recordHit(false)
                .userId("u1")
                .build());

        assertEquals(1, response.getItems().size());
        assertEquals("same content", response.getItems().get(0).getContent());
        assertNull(response.getItems().get(0).getChunkIndex());
        assertNull(response.getItems().get(0).getRerankScore());
        assertEquals(0, response.getDiagnostics().get("rerankedCandidateCount"));
        assertEquals(1, response.getDiagnostics().get("vectorAcceptedCandidateCount"));
        assertEquals(1, response.getDiagnostics().get("keywordAcceptedCandidateCount"));
        assertEquals(2, response.getDiagnostics().get("preMergeCandidateCount"));
        assertEquals(1, response.getDiagnostics().get("mergedCandidateCount"));
        assertEquals(1, response.getDiagnostics().get("returnedCandidateCount"));
    }

    @Test
    void chineseQueryTokenizesIntoBigramsSoKeywordRecallCanMatch() {
        assertEquals(List.of("退货", "货运", "运费", "费谁", "谁出"),
                DefaultKnowledgeRetrievalEngine.tokenize("退货运费谁出？"));
        assertEquals(List.of("erp", "退货", "货单", "v2"),
                DefaultKnowledgeRetrievalEngine.tokenize("ERP 退货单 v2"));
    }

    @Test
    void hybridVectorOnlyHitAboveThresholdIsNotDroppedByBlendedScore() {
        KnowledgeBase kb = kb("kb_cn");
        when(knowledgeBaseRepository.selectList(any())).thenReturn(List.of(kb));
        when(embeddingService.embed(anyString(), anyString())).thenReturn(List.of(0.1f));
        when(vectorService.search(any())).thenReturn(List.of(result("v1", 0.52f, "f1", "质量问题由卖方承担")));
        Chunk chunk = chunk(31L, kb.getId(), "f1", "质量问题由卖方承担", "v1");
        when(chunkRepository.selectByKnowledgeBaseAndVectorIds(eq(kb.getId()), anyCollection())).thenReturn(List.of(chunk));
        when(chunkRepository.keywordCandidates(any(), any(), anyString(), any(), any(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of());
        when(fileInfoRepository.selectList(any())).thenReturn(List.of(file("f1", "policy.md")));

        KnowledgeRetrievalCoreResponse response = core.retrieve(KnowledgeRetrievalCoreRequest.builder()
                .query("退货运费谁出")
                .knowledgeBaseCodes(List.of("kb_cn"))
                .searchMode("hybrid")
                .topK(5)
                .scoreThreshold(0.5f)
                .rerankEnabled(false)
                .recordHit(false)
                .userId("u1")
                .build());

        assertEquals(1, response.getItems().size());
        assertEquals("质量问题由卖方承担", response.getItems().get(0).getContent());
    }

    @Test
    void multiKnowledgeBaseFailureDoesNotReturnPartialResults() {
        KnowledgeBase ok = kb("kb_ok");
        KnowledgeBase bad = kb("kb_bad");
        when(knowledgeBaseRepository.selectList(any())).thenReturn(List.of(ok, bad));
        AtomicInteger embeds = new AtomicInteger();
        when(embeddingService.embed(anyString(), anyString())).thenAnswer(inv -> {
            embeds.incrementAndGet();
            return List.of(0.2f);
        });
        when(vectorService.search(any(VectorSearchRequest.class))).thenAnswer(inv -> {
            VectorSearchRequest req = inv.getArgument(0);
            if ("physical_kb_bad".equals(req.getCollectionName())) {
                throw new RuntimeException("vector down");
            }
            return List.of(result("v-ok", 0.95f, "f1", "ok-hit"));
        });
        stubChunkLookup(ok.getId(), "v-ok", "f1", "ok-hit", 31L);
        when(chunkRepository.keywordCandidates(any(), any(), anyString(), any(), any(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of());
        when(fileInfoRepository.selectList(any())).thenReturn(List.of(file("f1", "a.md")));

        assertThrows(com.enterprise.ai.common.exception.BizException.class, () -> core.retrieve(KnowledgeRetrievalCoreRequest.builder()
                .query("q")
                .knowledgeBaseCodes(List.of("kb_ok", "kb_bad"))
                .searchMode("vector")
                .topK(5)
                .scoreThreshold(0.1f)
                .rerankEnabled(false)
                .recordHit(false)
                .userId("u1")
                .build()));
        verify(vectorService, times(3)).search(any(VectorSearchRequest.class));
    }

    @Test
    void firstVectorRecallFailureAfterRestartIsRetriedOnce() {
        KnowledgeBase kb = kb("kb_cold");
        when(knowledgeBaseRepository.selectList(any())).thenReturn(List.of(kb));
        when(chunkRepository.incrementHitCount(any())).thenReturn(1);
        when(embeddingService.embed(anyString(), anyString())).thenReturn(List.of(0.1f));
        when(vectorService.search(any(VectorSearchRequest.class)))
                .thenThrow(new IllegalStateException("Milvus search failed (status=101)"))
                .thenReturn(List.of(result("v1", 0.9f, "f1", "退货 7 天内可申请")));
        stubChunkLookup(kb.getId(), "v1", "f1", "退货 7 天内可申请", 41L);
        when(fileInfoRepository.selectList(any())).thenReturn(List.of(file("f1", "a.md")));

        KnowledgeRetrievalCoreResponse response = core.retrieve(KnowledgeRetrievalCoreRequest.builder()
                .query("退货").knowledgeBaseCodes(List.of("kb_cold")).searchMode("vector")
                .topK(5).scoreThreshold(0.5f).rerankEnabled(false).recordHit(true).userId("u1").build());

        assertEquals(1, response.getItems().size());
        assertEquals("退货 7 天内可申请", response.getItems().get(0).getContent());
        verify(vectorService, times(2)).search(any(VectorSearchRequest.class));
        verify(hitLogRepository, times(1)).insert(any(com.enterprise.ai.domain.entity.KnowledgeHitLog.class));
    }

    @Test
    void failedRetrievalIsNotRecordedAsAMiss() {
        KnowledgeBase kb = kb("kb_down");
        when(knowledgeBaseRepository.selectList(any())).thenReturn(List.of(kb));
        when(embeddingService.embed(anyString(), anyString())).thenThrow(new RuntimeException("model service not ready"));

        assertThrows(com.enterprise.ai.common.exception.BizException.class, () -> core.retrieve(
                KnowledgeRetrievalCoreRequest.builder()
                        .query("退货").knowledgeBaseCodes(List.of("kb_down")).searchMode("vector")
                        .topK(5).scoreThreshold(0.5f).rerankEnabled(false).recordHit(true).userId("u1").build()));

        verify(embeddingService, times(2)).embed(anyString(), anyString());
        verify(hitLogRepository, never()).insert(any(com.enterprise.ai.domain.entity.KnowledgeHitLog.class));
    }

    @Test
    void rerankFlagFalseSkipsModelRerankPath() {
        KnowledgeBase kb = kb("kb_rr");
        kb.setRerankEnabled(true);
        kb.setRerankModelInstanceId("rerank-1");
        when(knowledgeBaseRepository.selectList(any())).thenReturn(List.of(kb));
        when(embeddingService.embed(anyString(), anyString())).thenReturn(List.of(0.1f));
        when(vectorService.search(any())).thenReturn(List.of(result("v1", 0.9f, "f1", "content")));
        stubChunkLookup(kb.getId(), "v1", "f1", "content", 41L);
        when(fileInfoRepository.selectList(any())).thenReturn(List.of(file("f1", "a.md")));

        KnowledgeRetrievalCoreResponse response = core.retrieve(KnowledgeRetrievalCoreRequest.builder()
                .query("q")
                .knowledgeBaseCodes(List.of("kb_rr"))
                .searchMode("vector")
                .topK(3)
                .scoreThreshold(0.1f)
                .rerankEnabled(false)
                .recordHit(false)
                .userId("u1")
                .build());

        assertEquals(1, response.getItems().size());
        assertNull(response.getItems().get(0).getRerankScore());
        verify(modelServiceClient, never()).rerank(any(ModelServiceClient.RerankParam.class));
    }

    @Test
    void rerankFlagTrueCallsModelOnceAndChangesOrder() {
        KnowledgeBase kb = kb("kb_rr_on");
        kb.setRerankEnabled(true);
        kb.setRerankModelInstanceId("rerank-1");
        when(knowledgeBaseRepository.selectList(any())).thenReturn(List.of(kb));
        when(embeddingService.embed(anyString(), anyString())).thenReturn(List.of(0.1f));
        when(vectorService.search(any())).thenReturn(List.of(
                result("v1", 0.95f, "f1", "first"),
                result("v2", 0.90f, "f1", "second")));
        Chunk c1 = chunk(51L, kb.getId(), "f1", "first", "v1");
        Chunk c2 = chunk(52L, kb.getId(), "f1", "second", "v2");
        when(chunkRepository.selectByKnowledgeBaseAndVectorIds(eq(kb.getId()), anyCollection()))
                .thenReturn(List.of(c1, c2));
        when(fileInfoRepository.selectList(any())).thenReturn(List.of(file("f1", "a.md")));
        when(modelServiceClient.rerank(any())).thenReturn(ApiResult.ok(new ModelServiceClient.RerankResult(
                "rerank-1",
                "mock",
                List.of(
                        new ModelServiceClient.RerankItem(1, 0.99f, "second"),
                        new ModelServiceClient.RerankItem(0, 0.10f, "first")))));

        KnowledgeRetrievalCoreResponse response = core.retrieve(KnowledgeRetrievalCoreRequest.builder()
                .query("q")
                .knowledgeBaseCodes(List.of("kb_rr_on"))
                .searchMode("vector")
                .topK(2)
                .scoreThreshold(0.01f)
                .rerankEnabled(true)
                .recordHit(false)
                .userId("u1")
                .build());

        verify(modelServiceClient, times(1)).rerank(any(ModelServiceClient.RerankParam.class));
        assertEquals(2, response.getItems().size());
        assertEquals("second", response.getItems().get(0).getContent());
        assertEquals("first", response.getItems().get(1).getContent());
        assertEquals(0.99f, response.getItems().get(0).getRerankScore());
        assertEquals(0.10f, response.getItems().get(1).getRerankScore());
    }

    @Test
    void rerankDominatesWideCoarseScoreGapAndCalibratesPositionalImaHitsInMixedSearch() {
        KnowledgeBase localKb = kb("kb_local");
        localKb.setRerankEnabled(true);
        localKb.setRerankModelInstanceId("rerank-1");

        KnowledgeBase imaKb = new KnowledgeBase();
        imaKb.setId(902L);
        imaKb.setCode("kb_ima");
        imaKb.setStatus(1);
        imaKb.setSourceType("EXTERNAL");
        imaKb.setExternalProvider("IMA");

        DefaultKnowledgeRetrievalEngine engine = new DefaultKnowledgeRetrievalEngine(
                new KnowledgeBaseLookup(knowledgeBaseRepository),
                fileInfoRepository,
                chunkRepository,
                hitLogRepository,
                embeddingService,
                modelServiceClient,
                vectorService);
        org.springframework.test.util.ReflectionTestUtils.setField(engine, "vectorRetryDelayMs", 0L);
        com.enterprise.ai.external.ExternalKnowledgeService extService = mock(com.enterprise.ai.external.ExternalKnowledgeService.class);
        engine.setExternalKnowledgeService(extService);
        KnowledgeRetrievalCore mixedCore = new KnowledgeRetrievalCore(engine);

        when(knowledgeBaseRepository.selectList(any())).thenReturn(List.of(localKb, imaKb));
        when(embeddingService.embed(anyString(), anyString())).thenReturn(List.of(0.1f));
        // Coarse cosine favors distractor (0.86) over exact answer (0.58)
        when(vectorService.search(any())).thenReturn(List.of(
                result("v_distractor", 0.86f, "f1", "班车空调报修电话"),
                result("v_exact", 0.58f, "f1", "周三夜班车 21:30 从北门发车")));
        Chunk distractor = chunk(71L, localKb.getId(), "f1", "班车空调报修电话", "v_distractor");
        Chunk exact = chunk(72L, localKb.getId(), "f1", "周三夜班车 21:30 从北门发车", "v_exact");
        when(chunkRepository.selectByKnowledgeBaseAndVectorIds(eq(localKb.getId()), anyCollection()))
                .thenReturn(List.of(distractor, exact));
        when(fileInfoRepository.selectList(any())).thenReturn(List.of(file("f1", "班车通知.pdf")));
        when(modelServiceClient.rerank(any())).thenReturn(ApiResult.ok(new ModelServiceClient.RerankResult(
                "rerank-1",
                "mock",
                List.of(
                        new ModelServiceClient.RerankItem(1, 0.94f, exact.getContent()),
                        new ModelServiceClient.RerankItem(0, 0.15f, distractor.getContent())))));
        // IMA returns a rank-0 positional 0.95 score on an unrelated document
        when(extService.search(eq(imaKb), anyString(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyFloat()))
                .thenReturn(List.of(new com.enterprise.ai.external.ExternalKnowledgeHit(
                        "m1", "m1", "行政通讯录", "前台总机转接说明", 0.95f)));

        KnowledgeRetrievalCoreResponse response = mixedCore.retrieve(KnowledgeRetrievalCoreRequest.builder()
                .query("周三夜班车几点发车")
                .knowledgeBaseCodes(List.of("kb_local", "kb_ima"))
                .searchMode("vector")
                .topK(3)
                .scoreThreshold(0.5f)
                .rerankEnabled(true)
                .recordHit(false)
                .userId("u1")
                .build());

        assertEquals(3, response.getItems().size());
        assertEquals("周三夜班车 21:30 从北门发车", response.getItems().get(0).getContent());
    }

    @Test
    void vectorRequestUsesBoundedCandidatePoolAndPostFiltersByThreshold() {
        KnowledgeBase kb = kb("kb_filter");
        when(knowledgeBaseRepository.selectList(any())).thenReturn(List.of(kb));
        when(embeddingService.embed(anyString(), anyString())).thenReturn(List.of(0.1f));
        when(vectorService.search(any(VectorSearchRequest.class))).thenReturn(List.of(
                result("v-below", 0.32f, "f1", "below-threshold"),
                result("v1", 0.33f, "f1", "threshold-hit"),
                result("v-above", 0.90f, "f1", "above")));
        Chunk hit = chunk(61L, kb.getId(), "f1", "threshold-hit", "v1");
        Chunk above = chunk(62L, kb.getId(), "f1", "above", "v-above");
        when(chunkRepository.selectByKnowledgeBaseAndVectorIds(eq(kb.getId()), anyCollection()))
                .thenReturn(List.of(hit, above));
        when(fileInfoRepository.selectList(any())).thenReturn(List.of());

        KnowledgeRetrievalCoreResponse response = core.retrieve(KnowledgeRetrievalCoreRequest.builder()
                .query("refund")
                .knowledgeBaseCodes(List.of("kb_filter"))
                .searchMode("vector")
                .topK(7)
                .scoreThreshold(0.33f)
                .rerankEnabled(false)
                .recordHit(false)
                .userId("u1")
                .build());

        ArgumentCaptor<VectorSearchRequest> captor = ArgumentCaptor.forClass(VectorSearchRequest.class);
        verify(vectorService).search(captor.capture());
        VectorSearchRequest req = captor.getValue();
        assertEquals(28, req.getTopK());
        assertNull(req.getFilterExpression());
        assertEquals(2, response.getItems().size());
        assertTrue(response.getItems().stream().noneMatch(item -> "below-threshold".equals(item.getContent())));
        assertEquals(0.33f, response.getItems().stream()
                .filter(item -> "threshold-hit".equals(item.getContent()))
                .findFirst()
                .orElseThrow()
                .getScore());
    }

    private void stubChunkLookup(Long kbId, String vectorId, String fileId, String content, Long dbId) {
        Chunk chunk = chunk(dbId, kbId, fileId, content, vectorId);
        when(chunkRepository.selectByKnowledgeBaseAndVectorIds(eq(kbId), anyCollection())).thenReturn(List.of(chunk));
    }

    private static KnowledgeBase kb(String code) {
        KnowledgeBase kb = new KnowledgeBase();
        kb.setId((long) Math.abs(code.hashCode() % 10_000) + 1L);
        kb.setCode(code);
        kb.setVectorCollectionName("physical_" + code);
        kb.setStatus(1);
        kb.setEmbeddingModelInstanceId("emb-" + code);
        kb.setVectorWeight(0.7f);
        kb.setKeywordWeight(0.3f);
        kb.setRerankEnabled(false);
        kb.setSearchMode("hybrid");
        return kb;
    }

    private static Chunk chunk(Long id, Long kbId, String fileId, String content, String vectorId) {
        Chunk chunk = new Chunk();
        chunk.setId(id);
        chunk.setKnowledgeBaseId(kbId);
        chunk.setFileId(fileId);
        chunk.setContent(content);
        chunk.setVectorId(vectorId);
        chunk.setEnabled(1);
        chunk.setHitCount(0);
        chunk.setChunkIndex(0);
        return chunk;
    }

    private static FileInfo file(String id, String name) {
        FileInfo file = new FileInfo();
        file.setFileId(id);
        file.setFileName(name);
        return file;
    }

    private static VectorSearchResult result(String id, float score, String fileId, String content) {
        return VectorSearchResult.builder()
                .id(id)
                .score(score)
                .fields(Map.of("file_id", fileId, "content", content))
                .build();
    }
}
