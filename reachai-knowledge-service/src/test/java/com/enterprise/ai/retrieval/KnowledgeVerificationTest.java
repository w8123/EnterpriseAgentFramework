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
        }
    }
}
