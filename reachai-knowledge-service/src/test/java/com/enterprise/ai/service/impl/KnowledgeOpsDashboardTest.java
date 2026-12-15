package com.enterprise.ai.service.impl;

import com.enterprise.ai.domain.entity.Chunk;
import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.repository.ChunkRepository;
import com.enterprise.ai.repository.FileInfoRepository;
import com.enterprise.ai.repository.KnowledgeBaseLookup;
import com.enterprise.ai.repository.KnowledgeBaseRepository;
import com.enterprise.ai.repository.KnowledgeHitLogRepository;
import com.enterprise.ai.support.KnowledgeQueryTestDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class KnowledgeOpsDashboardTest {

    private KnowledgeQueryTestDatabase db;

    @BeforeEach
    void setup() throws Exception {
        db = new KnowledgeQueryTestDatabase(
                List.of("knowledge_base", "knowledge_chunk"),
                KnowledgeBaseRepository.class,
                FileInfoRepository.class,
                ChunkRepository.class,
                KnowledgeHitLogRepository.class);
        db.jdbc().update("INSERT INTO knowledge_base(id,name,code,vector_collection_name) VALUES (42,'Orders','orders','reachai_kb_orders')");
        db.jdbc().update("INSERT INTO knowledge_chunk(id,file_id,knowledge_base_id,content,chunk_index,vector_id,collection_name,hit_count) VALUES (1,'f1',42,'高频片段',0,'v1','reachai_kb_orders',5)");
        db.jdbc().update("INSERT INTO knowledge_chunk(id,file_id,knowledge_base_id,content,chunk_index,vector_id,collection_name,hit_count) VALUES (2,'f1',42,'零命中片段',1,'v2','reachai_kb_orders',0)");
    }

    @AfterEach
    void close() {
        if (db != null) {
            db.close();
        }
    }

    @Test
    void separatesHotChunksFromZeroHitChunksWithoutIncludingZeroHitsInHotList() {
        var bases = db.mapper(KnowledgeBaseRepository.class);
        var query = new KnowledgeOperationsQuery(
                bases,
                db.mapper(FileInfoRepository.class),
                db.mapper(ChunkRepository.class),
                db.mapper(KnowledgeHitLogRepository.class),
                new KnowledgeBaseLookup(bases));

        var dashboard = query.getOpsDashboard("orders");

        assertEquals(1, dashboard.getHotChunks().size());
        assertEquals("高频片段", dashboard.getHotChunks().get(0).getContent());
        assertEquals(1, dashboard.getZeroHitChunks().size());
        assertEquals("零命中片段", dashboard.getZeroHitChunks().get(0).getContent());
    }
}
