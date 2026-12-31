package com.enterprise.ai.retrieval;

import com.enterprise.ai.client.ModelServiceClient;
import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.domain.dto.RetrievalTestRequest;
import com.enterprise.ai.domain.dto.RetrievalTestResponse;
import com.enterprise.ai.domain.entity.Chunk;
import com.enterprise.ai.domain.entity.FileInfo;
import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.embedding.EmbeddingService;
import com.enterprise.ai.internal.KnowledgeRetrievalInternalController;
import com.enterprise.ai.repository.ChunkRepository;
import com.enterprise.ai.repository.FileInfoRepository;
import com.enterprise.ai.repository.KnowledgeBaseLookup;
import com.enterprise.ai.repository.KnowledgeHitLogRepository;
import com.enterprise.ai.vector.VectorSearchResult;
import com.enterprise.ai.vector.VectorService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DefaultKnowledgeRetrievalAdvancedRagTest {

    @Test
    void multiQueryRrfRecallsCrossQueryHitsAndExpandsParentNeighborContextWithOverlapDeduplication() {
        KnowledgeBaseLookup kbLookup = mock(KnowledgeBaseLookup.class);
        FileInfoRepository fileRepo = mock(FileInfoRepository.class);
        ChunkRepository chunkRepo = mock(ChunkRepository.class);
        KnowledgeHitLogRepository hitLogRepo = mock(KnowledgeHitLogRepository.class);
        EmbeddingService embeddingService = mock(EmbeddingService.class);
        ModelServiceClient modelClient = mock(ModelServiceClient.class);
        VectorService vectorService = mock(VectorService.class);

        KnowledgeBase kb = new KnowledgeBase();
        kb.setId(10L);
        kb.setCode("kb_after_sales");
        kb.setScope("SHARED");
        kb.setSearchMode("vector");
        kb.setTopK(5);
        kb.setSimilarityThreshold(0.5f);
        kb.setEmbeddingModelInstanceId("emb_1");
        kb.setVectorCollectionName("col_kb_after_sales");
        when(kbLookup.resolveActive(List.of("kb_after_sales"))).thenReturn(List.of(kb));

        when(embeddingService.embed(eq("emb_1"), eq("冷链破损怎么退"))).thenReturn(List.of(1.0f, 0.0f));
        when(embeddingService.embed(eq("emb_1"), eq("生鲜包装毁损免举证赔付条款"))).thenReturn(List.of(0.0f, 1.0f));

        VectorSearchResult rShared = VectorSearchResult.builder().id("vec_chunk_1").score(0.80f).build();
        VectorSearchResult rPrimaryOnly = VectorSearchResult.builder().id("vec_chunk_9").score(0.81f).build();
        VectorSearchResult rSecondaryHit = VectorSearchResult.builder().id("vec_chunk_1").score(0.80f).build();
        VectorSearchResult rSecondaryNew = VectorSearchResult.builder().id("vec_chunk_5").score(0.76f).build();

        when(vectorService.search(any())).thenAnswer(inv -> {
            com.enterprise.ai.vector.VectorSearchRequest req = inv.getArgument(0);
            if (req.getQueryVector().get(0) > 0.5f) {
                return List.of(rPrimaryOnly, rShared);
            }
            return List.of(rSecondaryHit, rSecondaryNew);
        });

        Chunk c0 = chunk(100L, 10L, "f_policy", 0, "vec_chunk_0", "2.1", "第二章 售后总则。所有生鲜冷链订单适用极速理赔机制，");
        Chunk c1 = chunk(101L, 10L, "f_policy", 1, "vec_chunk_1", "2.1", "生鲜冷链订单适用极速理赔机制，外包装破损签收24小时内免举证全额退款。");
        Chunk c2 = chunk(102L, 10L, "f_policy", 2, "vec_chunk_2", "2.1", "退款原路返回至支付账户，预计1-3个工作日到账。");
        Chunk c5 = chunk(105L, 10L, "f_policy", 5, "vec_chunk_5", "3.1", "第三章 补充赔付券发放标准。");
        Chunk c9 = chunk(109L, 10L, "f_other", 9, "vec_chunk_9", "1.0", "普通百货退换货流程。");

        when(chunkRepo.selectByKnowledgeBaseAndVectorIds(eq(10L), any()))
                .thenReturn(List.of(c1, c5, c9));
        // Neighbor lookup for contextWindowChunks = 1
        when(chunkRepo.selectList(any())).thenReturn(List.of(c0, c1, c2));

        FileInfo fi1 = new FileInfo();
        fi1.setFileId("f_policy");
        fi1.setFileName("冷链售后规范.md");
        fi1.setFileType("md");
        FileInfo fi2 = new FileInfo();
        fi2.setFileId("f_other");
        fi2.setFileName("通用售后.md");
        fi2.setFileType("md");
        when(fileRepo.selectList(any())).thenReturn(List.of(fi1, fi2));

        DefaultKnowledgeRetrievalEngine engine = new DefaultKnowledgeRetrievalEngine(
                kbLookup, fileRepo, chunkRepo, hitLogRepo, embeddingService, modelClient, vectorService);

        RetrievalTestRequest req = new RetrievalTestRequest();
        req.setQuery("冷链破损怎么退");
        req.setQueries(List.of("生鲜包装毁损免举证赔付条款"));
        req.setKnowledgeBaseCodes(List.of("kb_after_sales"));
        req.setSearchMode("vector");
        req.setTopK(5);
        req.setContextWindowChunks(1);
        req.setRecordHit(false);

        RetrievalTestResponse resp = engine.execute(req);
        assertEquals(3, resp.getItems().size());
        // vec_chunk_1 matched BOTH queries so RRF boosts it above vec_chunk_9 (0.81 single-query vs 0.80 dual-query)
        RetrievalTestResponse.RetrievalItem top = resp.getItems().get(0);
        assertEquals("vec_chunk_1", top.getChunkId());
        assertTrue(top.getReason().contains("rrf(queries=2)"));
        assertNotNull(top.getParentContext());
        // Verify neighbor chunks c0 + c1 + c2 merged AND boundary overlap ("生鲜冷链订单适用极速理赔机制，") deduplicated!
        assertTrue(top.getParentContext().contains("第二章 售后总则。"));
        assertTrue(top.getParentContext().contains("预计1-3个工作日到账。"));
        int firstIdx = top.getParentContext().indexOf("生鲜冷链订单适用极速理赔机制");
        int lastIdx = top.getParentContext().lastIndexOf("生鲜冷链订单适用极速理赔机制");
        assertEquals(firstIdx, lastIdx, "Overlapping chunk boundary text should be deduplicated");
        assertEquals(2, resp.getDiagnostics().get("queryVariantCount"));
        assertEquals(1, resp.getDiagnostics().get("contextWindowChunks"));

        // Verify KnowledgeRetrievalInternalController promotes parentContext into RetrievalHit.content when contextWindowChunks > 0
        KnowledgeRetrievalCore core = new KnowledgeRetrievalCore(engine);
        KnowledgeRetrievalInternalController controller = new KnowledgeRetrievalInternalController(core, mock(com.enterprise.ai.repository.KnowledgeBaseRepository.class));
        ApiResult<KnowledgeRetrievalInternalController.RetrievalData> internalRes = controller.retrieve(
                new KnowledgeRetrievalInternalController.RetrievalRequest(
                        "冷链破损怎么退",
                        List.of("kb_after_sales"),
                        null,
                        5,
                        0.5f,
                        "vector",
                        false,
                        "tr_1",
                        null,
                        null,
                        null,
                        null,
                        List.of("生鲜包装毁损免举证赔付条款"),
                        1, null, null, false, false));
        assertEquals(200, internalRes.getCode());
        KnowledgeRetrievalInternalController.RetrievalHit firstHit = internalRes.getData().hits().get(0);
        assertTrue(firstHit.content().contains("第二章 售后总则。"));
        assertEquals(Boolean.TRUE, firstHit.metadata().get("parentContextExpanded"));
    }

    private static Chunk chunk(Long id, Long kbId, String fileId, int idx, String vecId, String section, String text) {
        Chunk c = new Chunk();
        c.setId(id);
        c.setKnowledgeBaseId(kbId);
        c.setFileId(fileId);
        c.setChunkIndex(idx);
        c.setVectorId(vecId);
        c.setSectionPath(section);
        c.setContent(text);
        c.setEnabled(1);
        return c;
    }
}
