package com.enterprise.ai.retrieval;

import com.enterprise.ai.common.knowledge.WorkflowKnowledgeScope;
import com.enterprise.ai.domain.dto.RetrievalTestRequest;
import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.embedding.EmbeddingService;
import com.enterprise.ai.repository.*;
import com.enterprise.ai.support.KnowledgeQueryTestDatabase;
import com.enterprise.ai.vector.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KnowledgeVerificationTest {
    @Test
    void acceptsRuntimeComparisonOperatorsAndDoesNotGuessUnknownOnes() {
        var fields = java.util.Map.of("fileId", "f");
        for (String op : List.of("equals", "eq", "=")) {
            assertTrue(new KnowledgeMetadataFilter("fileId", op, "f").matches(fields));
        }
        for (String op : List.of("not_equals", "ne", "!=")) {
            assertTrue(new KnowledgeMetadataFilter("fileId", op, "other").matches(fields));
        }
        assertFalse(new KnowledgeMetadataFilter("fileId", "unknown", "f").matches(fields));
    }

    @Test
    void externalQuestionsNeedAnAdditionalBoundGrant() {
        var request = new RetrievalTestRequest();
        request.setKnowledgeBaseCodes(List.of("policy"));
        var base = new KnowledgeBase();
        base.setId(11L);
        base.setCode("policy");
        base.setScope("RESOURCE");
        base.setWorkspaceId("default");
        base.setSourceType("EXTERNAL");
        request.setWorkflowScope(new WorkflowKnowledgeScope(null, 11L, true, false));
        assertThrows(IllegalArgumentException.class, () -> DefaultKnowledgeRetrievalEngine.checkedWorkflowBases(request, List.of(base)));
        request.setWorkflowScope(new WorkflowKnowledgeScope(null, 11L, true, true));
        assertEquals(11L, DefaultKnowledgeRetrievalEngine.checkedWorkflowBases(request, List.of(base)).get("policy"));
        base.setId(12L);
        assertThrows(IllegalArgumentException.class, () -> DefaultKnowledgeRetrievalEngine.checkedWorkflowBases(request, List.of(base)));
    }

    @Test
    void checksExecutionProjectWorkspaceAndExactGeneration() {
        var request = new RetrievalTestRequest();
        request.setKnowledgeBaseCodes(List.of("policy"));
        var base = new KnowledgeBase();
        base.setScope("PROJECT");
        base.setCode("policy");
        base.setId(11L);
        base.setProjectCode("sales");
        base.setWorkspaceId("default");
        request.setWorkflowScope(new WorkflowKnowledgeScope("sales", 11L));
        assertEquals(11L, DefaultKnowledgeRetrievalEngine.checkedWorkflowBases(request, List.of(base)).get("policy"));
        base.setProjectCode("hr");
        assertThrows(IllegalArgumentException.class, () -> DefaultKnowledgeRetrievalEngine.checkedWorkflowBases(request, List.of(base)));
        base.setProjectCode(null);
        base.setScope("WORKSPACE");
        assertDoesNotThrow(() -> DefaultKnowledgeRetrievalEngine.checkedWorkflowBases(request, List.of(base)));
        base.setWorkspaceId("other");
        assertThrows(IllegalArgumentException.class, () -> DefaultKnowledgeRetrievalEngine.checkedWorkflowBases(request, List.of(base)));
        base.setScope("SHARED");
        base.setId(12L);
        assertThrows(IllegalArgumentException.class, () -> DefaultKnowledgeRetrievalEngine.checkedWorkflowBases(request, List.of(base)));
    }

    @Test
    void ranksBeforeLimitExpandsFilteredCandidatesAndBoundsLoggedQuery() throws Exception {
        try (var db = new KnowledgeQueryTestDatabase(List.of("knowledge_base", "knowledge_file_info", "knowledge_chunk", "knowledge_hit_log"),
                KnowledgeBaseRepository.class, FileInfoRepository.class, ChunkRepository.class, KnowledgeHitLogRepository.class)) {
            var jdbc = db.jdbc();
            jdbc.update("INSERT INTO knowledge_base(id,name,code,vector_collection_name,embedding_model_instance_id) VALUES (7,'资料','kb','physical_kb','emb')");
            jdbc.update("INSERT INTO knowledge_file_info(file_id,knowledge_base_id,file_name,status) VALUES ('f',7,'班车.pdf',1),('other',7,'设备.docx',1)");
            for (int i = 1; i <= 35; i++) {
                jdbc.update("INSERT INTO knowledge_chunk(id,file_id,knowledge_base_id,content,vector_id,chunk_index,enabled,collection_name) VALUES (?,?,7,?,?,?,1,'physical_kb')",
                        i, i == 2 ? "other" : "f", i == 35 ? "夜间班车时刻" : "班车" + i, "v" + i, i);
            }
        var chunks = db.mapper(ChunkRepository.class);
        assertTrue(chunks.keywordCandidates(7L, List.of("班车"), "班车", List.of(), null, 3).isEmpty());
        assertTrue(chunks.keywordCandidates(7L, List.of("班车"), "班车", null, List.of(), 3).isEmpty());
        var embedding = mock(EmbeddingService.class);
            var vector = mock(VectorService.class);
            when(embedding.embed(anyString(), anyString())).thenReturn(List.of(.1f));
            var v1 = VectorSearchResult.builder().id("v1").score(.8f).build();
            var v2 = VectorSearchResult.builder().id("v2").score(.7f).build();
            when(vector.search(any())).thenAnswer(call -> List.of(v1, v2).stream()
                    .limit(call.getArgument(0, VectorSearchRequest.class).getTopK()).toList());
            var engine = new DefaultKnowledgeRetrievalEngine(new KnowledgeBaseLookup(db.mapper(KnowledgeBaseRepository.class)),
                    db.mapper(FileInfoRepository.class), db.mapper(ChunkRepository.class), db.mapper(KnowledgeHitLogRepository.class),
                    embedding, null, vector);
            var request = new RetrievalTestRequest();
            request.setKnowledgeBaseCodes(List.of("kb"));
            request.setQuery("夜间班车时刻");
            request.setTopK(1);
            request.setSearchMode("keyword");
            assertEquals(35L, engine.execute(request).getItems().get(0).getChunkDbId());
            request.setSearchMode("vector");
            request.setMetadataFilters(List.of(new KnowledgeMetadataFilter("fileId", "eq", "other")));
            assertEquals(2L, engine.execute(request).getItems().get(0).getChunkDbId());
            request.setMetadataFilters(null);
            jdbc.update("UPDATE knowledge_chunk SET enabled=0 WHERE id=1");
            request.setRecordHit(true);
            request.setQuery("问".repeat(1025));
            assertEquals(2L, engine.execute(request).getItems().get(0).getChunkDbId());
            assertEquals("问".repeat(1023) + "…", jdbc.queryForObject("SELECT query_text FROM knowledge_hit_log", String.class));
            request.setSearchMode("hybrid");
            request.setQuery("班车");
            request.setKeywordWeight(1f);
            request.setVectorWeight(1f);
            assertEquals(.85f, engine.execute(request).getItems().get(0).getScore(), .001f);
            clearInvocations(embedding, vector);
            request.setVectorWeight(0f);
            assertNull(engine.execute(request).getItems().get(0).getVectorScore());
            verifyNoInteractions(embedding, vector);
            request.setKeywordWeight(0f);
            request.setQuery("无匹配内容");
            assertThrows(IllegalArgumentException.class, () -> engine.execute(request));
        jdbc.update("INSERT INTO knowledge_base(id,name,code,vector_collection_name,embedding_model_instance_id)"
                + " VALUES (8,'空资料','empty','physical_empty','emb')");
        request.setKnowledgeBaseCodes(List.of("empty"));
        request.setSearchMode("vector");
        request.setVectorWeight(1f);
        request.setRecordHit(false);
        request.setMetadataFilters(List.of(new KnowledgeMetadataFilter("title", "contains", "班车")));
        clearInvocations(embedding, vector);
        assertTrue(engine.execute(request).getItems().isEmpty());
        verifyNoInteractions(embedding, vector);
        }
    }

    @Test
    void ranksMultiTermKeywordMatchesBeforeCandidateCutAndPushesDownMetadataFilters() throws Exception {
        try (var db = new KnowledgeQueryTestDatabase(List.of("knowledge_base", "knowledge_file_info", "knowledge_chunk", "knowledge_hit_log"),
                KnowledgeBaseRepository.class, FileInfoRepository.class, ChunkRepository.class, KnowledgeHitLogRepository.class)) {
            var jdbc = db.jdbc();
            jdbc.update("INSERT INTO knowledge_base(id,name,code,vector_collection_name,embedding_model_instance_id) VALUES (9,'园区制度','kb_park','physical_park','emb')");
            jdbc.update("INSERT INTO knowledge_file_info(file_id,knowledge_base_id,file_name,file_type,status) VALUES ('f_noise',9,'日常通知.txt','txt',1),('f_target',9,'设备归还规范.docx','docx',1)");
            // 30 early rows match only one bigram ("园区") and would exhaust poolSize=24 under id-only ordering.
            for (int i = 1; i <= 30; i++) {
                jdbc.update("INSERT INTO knowledge_chunk(id,file_id,knowledge_base_id,content,vector_id,chunk_index,enabled,collection_name) VALUES (?,'f_noise',9,?,?,?,1,'physical_park')",
                        i, "园区例行公告编号" + i, "vn" + i, i);
            }
            // Row 41 does not match the exact full phrase "周三园区夜班车时刻", but matches 4 bigrams.
            jdbc.update("INSERT INTO knowledge_chunk(id,file_id,knowledge_base_id,content,vector_id,chunk_index,enabled,collection_name) VALUES (41,'f_noise',9,'园区夜班车发车时刻为21:30','vn41',41,1,'physical_park')");
            // Row 42 carries its key topic in section_path and belongs to f_target.
            jdbc.update("INSERT INTO knowledge_chunk(id,file_id,knowledge_base_id,section_path,element_type,content,vector_id,chunk_index,enabled,collection_name) VALUES (42,'f_target',9,'设备归还 > 离职交接','TABLE','三个工作日内办理完毕','vt42',0,1,'physical_park')");

            var embedding = mock(EmbeddingService.class);
            var vector = mock(VectorService.class);
            when(embedding.embed(anyString(), anyString())).thenReturn(List.of(.1f));
            when(vector.search(any())).thenReturn(List.of(VectorSearchResult.builder().id("vt42").score(.75f).build()));

            var engine = new DefaultKnowledgeRetrievalEngine(new KnowledgeBaseLookup(db.mapper(KnowledgeBaseRepository.class)),
                    db.mapper(FileInfoRepository.class), db.mapper(ChunkRepository.class), db.mapper(KnowledgeHitLogRepository.class),
                    embedding, null, vector);

            var kwReq = new RetrievalTestRequest();
            kwReq.setKnowledgeBaseCodes(List.of("kb_park"));
            kwReq.setQuery("周三园区夜班车时刻");
            kwReq.setTopK(1);
            kwReq.setScoreThreshold(0.4f);
            kwReq.setSearchMode("keyword");
            var kwRes = engine.execute(kwReq);
            assertEquals(1, kwRes.getItems().size());
            assertEquals(41L, kwRes.getItems().get(0).getChunkDbId());

            var filteredKwReq = new RetrievalTestRequest();
            filteredKwReq.setKnowledgeBaseCodes(List.of("kb_park"));
            filteredKwReq.setQuery("离职交接办理");
            filteredKwReq.setTopK(1);
            filteredKwReq.setScoreThreshold(0.4f);
            filteredKwReq.setSearchMode("keyword");
            filteredKwReq.setMetadataFilters(List.of(new KnowledgeMetadataFilter("fileName", "contains", "设备归还")));
            var filteredKwRes = engine.execute(filteredKwReq);
            assertEquals(1, filteredKwRes.getItems().size());
            assertEquals(42L, filteredKwRes.getItems().get(0).getChunkDbId());

            var filteredVecReq = new RetrievalTestRequest();
            filteredVecReq.setKnowledgeBaseCodes(List.of("kb_park"));
            filteredVecReq.setQuery("离职设备怎么处理");
            filteredVecReq.setTopK(1);
            filteredVecReq.setSearchMode("vector");
            filteredVecReq.setMetadataFilters(List.of(
                    new KnowledgeMetadataFilter("fileType", "equals", "docx"),
                    new KnowledgeMetadataFilter("elementType", "equals", "table")));
            var filteredVecRes = engine.execute(filteredVecReq);
            assertEquals(1, filteredVecRes.getItems().size());
            assertEquals(42L, filteredVecRes.getItems().get(0).getChunkDbId());
            var captor = org.mockito.ArgumentCaptor.forClass(VectorSearchRequest.class);
            verify(vector).search(captor.capture());
            assertEquals("id == \"vt42\"", captor.getValue().getFilterExpression());
        }
    }
}
