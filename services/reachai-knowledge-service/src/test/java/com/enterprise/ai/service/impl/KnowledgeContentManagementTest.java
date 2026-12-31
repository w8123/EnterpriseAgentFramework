package com.enterprise.ai.service.impl;

import com.enterprise.ai.domain.dto.ChunkUpdateRequest;
import com.enterprise.ai.domain.dto.ChunkVO;
import com.enterprise.ai.repository.*;
import com.enterprise.ai.retrieval.KnowledgeRetrievalEngine;
import com.enterprise.ai.support.KnowledgeQueryTestDatabase;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class KnowledgeContentManagementTest {
    private KnowledgeQueryTestDatabase db;
    private KnowledgeServiceImpl service;
    private TransactionTemplate transaction;
    private KnowledgePublicationMysqlDatabase mysql;

    protected boolean useMysql() { return false; }

    @BeforeEach
    void setup() throws Exception {
        if (useMysql()) {
            mysql = KnowledgePublicationMysqlDatabase.withContentManagement(10);
            try (var connection = mysql.getConnection()) {
                assertEquals(java.sql.Connection.TRANSACTION_REPEATABLE_READ, connection.getTransactionIsolation());
            }
            db = new KnowledgeQueryTestDatabase(mysql,
                    KnowledgeBaseRepository.class, FileInfoRepository.class, ChunkRepository.class);
        } else {
            db = new KnowledgeQueryTestDatabase(List.of("knowledge_base", "knowledge_file_info", "knowledge_chunk"),
                    KnowledgeBaseRepository.class, FileInfoRepository.class, ChunkRepository.class);
        }
        db.jdbc().update("INSERT INTO knowledge_base(id,name,code,vector_collection_name) VALUES (7,'知识库','kb','physical_kb'),(8,'其他库','other','physical_other')");
        db.jdbc().update("INSERT INTO knowledge_file_info(file_id,knowledge_base_id,file_name) VALUES ('file',7,'资料.txt'),('other-file',8,'其他.txt')");
        db.jdbc().update("INSERT INTO knowledge_chunk(id,file_id,knowledge_base_id,content,title,chunk_index,hit_count,enabled,vector_id,collection_name) VALUES "
                + "(11,'file',7,'匹配正文','原标题',1,3,1,'vector-11','physical_kb'),"
                + "(12,'file',7,'其他正文','匹配标题',0,8,0,'vector-12','physical_kb'),"
                + "(13,'file',7,'第三正文','第三标题',2,1,1,'vector-13','physical_kb'),"
                + "(21,'other-file',8,'匹配其他库','其他标题',0,99,1,'vector-21','physical_other')");
        service = KnowledgeManagementTestServices.create(db.mapper(FileInfoRepository.class), db.mapper(ChunkRepository.class), mock(KnowledgeOperationsQuery.class), mock(KnowledgeIndexWriteService.class),
                new KnowledgeBaseLookup(db.mapper(KnowledgeBaseRepository.class)), mock(KnowledgeRetrievalEngine.class),
                mock(KnowledgeFileDeletionService.class), mock(KnowledgeBaseLifecycleService.class));
        transaction = new TransactionTemplate(new DataSourceTransactionManager(db.jdbc().getDataSource()));
    }

    @AfterEach
    void cleanup() {
        try { if (db != null) db.close(); }
        finally { if (mysql != null) mysql.close(); }
    }

    @Test
    void fileQueriesKeepOwnerOrderAndContentLength() {
        assertEquals(List.of("file"), service.getFilesByKbCode("kb").stream().map(file -> file.getFileId()).toList());
        var chunks = service.getChunksByFileId("file");
        assertEquals(List.of(12L, 11L, 13L), chunks.stream().map(ChunkVO::getId).toList());
        assertTrue(chunks.stream().allMatch(chunk -> chunk.getLength() == chunk.getContent().length()));
    }

    @Test
    void fileAvailabilityCountsOnlyTheEnabledParagraphsInTheOwnerLibrary() {
        var original = service.getFilesByKbCode("kb").get(0);
        assertEquals(3, original.getChunkCount());
        assertEquals(2, original.getActiveChunkCount());
        db.jdbc().update("UPDATE knowledge_chunk SET enabled=0 WHERE knowledge_base_id=7");
        assertEquals(0, service.getFilesByKbCode("kb").get(0).getActiveChunkCount());
    }

    @Test
    void chunkSearchKeepsKeywordEnabledRankingAndMinimumLimit() {
        assertEquals(List.of(12L, 11L), ids(service.listChunks("kb", "匹配", null, 20)));
        assertEquals(List.of(11L), ids(service.listChunks("kb", "匹配", 1, 20)));
        assertEquals(List.of(12L), ids(service.listChunks("kb", null, null, 0)));
    }

    @Test
    void titleOnlyAndEmptyPatchKeepVectorAndOtherFields() {
        var before = service.getChunksByFileId("file").stream().filter(chunk -> chunk.getId() == 11L).findFirst().orElseThrow();
        var empty = transaction.execute(status -> service.updateChunk(11L, currentSnapshot()));
        assertEquals(before, empty);
        var patch = currentSnapshot(); patch.setTitle("人工标题");
        var edited = transaction.execute(status -> service.updateChunk(11L, patch));
        assertEquals("人工标题", edited.getTitle());
        assertEquals(before.getContent(), edited.getContent());
        assertEquals(before.getVectorId(), edited.getVectorId());
        assertEquals(before.getHitCount(), edited.getHitCount());
        assertEquals("人工标题", db.jdbc().queryForObject("SELECT title FROM knowledge_chunk WHERE id=11", String.class));
    }

    @Test
    void blankContentRejectsEntirePatch() {
        var patch = currentSnapshot(); patch.setTitle("不应写入"); patch.setContent(" \n ");
        assertThrows(IllegalArgumentException.class, () -> transaction.execute(status -> service.updateChunk(11L, patch)));
        assertEquals("原标题", db.jdbc().queryForObject("SELECT title FROM knowledge_chunk WHERE id=11", String.class));
    }

    @Test
    void outerTransactionFailureRollsBackMetadata() {
        var patch = currentSnapshot(); patch.setTitle("修改标题");
        assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status -> {
            assertEquals("修改标题", service.updateChunk(11L, patch).getTitle());
            throw new IllegalStateException("later owner failure");
        }));
        assertEquals("原标题", db.jdbc().queryForObject("SELECT title FROM knowledge_chunk WHERE id=11", String.class));
    }

    private ChunkUpdateRequest currentSnapshot() {
        var patch = new ChunkUpdateRequest();
        patch.setExpectedVectorId("vector-11");
        patch.setExpectedTitle("原标题");
        patch.setExpectedEnabled(1);
        return patch;
    }

    @Test
    void explicitEmptyVectorAndTitleMatchMissingValuesButAnOmittedFieldIsInvalid() {
        db.jdbc().update("UPDATE knowledge_chunk SET title=NULL, vector_id=NULL WHERE id=11");
        var patch = new ChunkUpdateRequest();
        patch.setEnabled(0);
        assertThrows(IllegalArgumentException.class, () -> transaction.execute(status -> service.updateChunk(11L, patch)));
        patch.setExpectedTitle("");
        patch.setExpectedEnabled(1);
        assertThrows(IllegalArgumentException.class, () -> transaction.execute(status -> service.updateChunk(11L, patch)));
        patch.setExpectedVectorId("");
        assertEquals(0, transaction.execute(status -> service.updateChunk(11L, patch)).getEnabled());
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> transaction.execute(status -> service.updateChunk(11L, patch)));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 2})
    void invalidEnabledValuesCannotChangeState(Integer enabled) {
        var patch = currentSnapshot();
        patch.setEnabled(enabled);
        assertThrows(IllegalArgumentException.class, () -> transaction.execute(status -> service.updateChunk(11L, patch)));
        patch.setEnabled(0);
        patch.setExpectedEnabled(enabled);
        assertThrows(IllegalArgumentException.class, () -> transaction.execute(status -> service.updateChunk(11L, patch)));
    }

    @Test
    void changingEnabledRequiresTheLastObservedTitleAndKeepsTheCurrentVector() {
        var patch = currentSnapshot();
        patch.setEnabled(0);
        patch.setExpectedTitle(null);
        assertThrows(IllegalArgumentException.class, () -> transaction.execute(status -> service.updateChunk(11L, patch)));
        patch.setExpectedTitle("过期标题");
        assertThrows(org.springframework.dao.OptimisticLockingFailureException.class,
                () -> transaction.execute(status -> service.updateChunk(11L, patch)));
        patch.setExpectedTitle("原标题");
        var updated = transaction.execute(status -> service.updateChunk(11L, patch));
        assertEquals(0, updated.getEnabled());
        assertEquals("vector-11", updated.getVectorId());
        assertEquals("匹配正文", updated.getContent());
    }

    private List<Long> ids(List<ChunkVO> chunks) { return chunks.stream().map(ChunkVO::getId).toList(); }
}
