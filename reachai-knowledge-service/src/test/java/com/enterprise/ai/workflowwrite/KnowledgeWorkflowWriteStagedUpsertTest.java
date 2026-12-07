package com.enterprise.ai.workflowwrite;

import com.enterprise.ai.embedding.EmbeddingService;
import com.enterprise.ai.pipeline.PipelineException;
import com.enterprise.ai.pipeline.document.artifact.DocumentArtifactStore;
import com.enterprise.ai.pipeline.document.job.DocumentImportJobProperties;
import com.enterprise.ai.pipeline.document.job.DocumentImportPublicationGuard;
import com.enterprise.ai.pipeline.document.job.DocumentIndexExecutionStore;
import com.enterprise.ai.pipeline.document.job.DocumentIndexReclaimer;
import com.enterprise.ai.pipeline.step.MetadataPersistStep;
import com.enterprise.ai.pipeline.step.VectorStoreStep;
import com.enterprise.ai.repository.ChunkRepository;
import com.enterprise.ai.repository.DocumentImportJobRepository;
import com.enterprise.ai.repository.DocumentIndexExecutionRepository;
import com.enterprise.ai.repository.FileInfoRepository;
import com.enterprise.ai.repository.KnowledgeBaseLookup;
import com.enterprise.ai.repository.KnowledgeBaseRepository;
import com.enterprise.ai.repository.UserFilePermissionRepository;
import com.enterprise.ai.retrieval.KnowledgeRetrievalEngine;
import com.enterprise.ai.service.impl.KnowledgeBaseLifecycleService;
import com.enterprise.ai.service.impl.KnowledgeChunkEditingService;
import com.enterprise.ai.service.impl.KnowledgeContentQuery;
import com.enterprise.ai.service.impl.KnowledgeFileDeletionService;
import com.enterprise.ai.service.impl.KnowledgeFileReadAccessService;
import com.enterprise.ai.service.impl.KnowledgeIndexWriteService;
import com.enterprise.ai.service.impl.KnowledgeOperationsQuery;
import com.enterprise.ai.service.impl.KnowledgeServiceImpl;
import com.enterprise.ai.support.KnowledgeQueryTestDatabase;
import com.enterprise.ai.vector.VectorService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class KnowledgeWorkflowWriteStagedUpsertTest {

    private KnowledgeQueryTestDatabase db;
    private EmbeddingService embedding;
    private VectorService vectors;
    private DocumentIndexExecutionStore executionStore;
    private KnowledgeIndexWriteService writeService;
    private KnowledgeWorkflowWriteInternalController controller;
    private final Set<String> remoteVectors = ConcurrentHashMap.newKeySet();
    private final List<List<String>> writtenBatches = new CopyOnWriteArrayList<>();
    private Runnable onVectorUpsert = () -> { };

    @BeforeEach
    void setUp() throws Exception {
        db = new KnowledgeQueryTestDatabase(
                List.of("knowledge_base", "knowledge_file_info", "knowledge_chunk",
                        "knowledge_document_import_job", "knowledge_document_index_execution"),
                KnowledgeBaseRepository.class, FileInfoRepository.class, ChunkRepository.class,
                DocumentImportJobRepository.class, DocumentIndexExecutionRepository.class);
        db.jdbc().update("""
                INSERT INTO knowledge_base(id, name, code, project_code, source_type, status,
                    vector_collection_name, dimension, embedding_model_instance_id)
                VALUES (7, '项目知识库', 'kb-orders', 'erp', 'LOCAL', 1, 'col_orders', 2, 'emb-1')
                """);

        embedding = mock(EmbeddingService.class);
        vectors = mock(VectorService.class);
        when(embedding.embedBatch(anyString(), anyList())).thenAnswer(call ->
                Collections.nCopies(call.<List<String>>getArgument(1).size(), List.of(0.5f, 0.5f)));
        doAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(),
                    "Milvus upsert must execute outside any DB transaction");
            List<String> ids = List.copyOf(call.<List<String>>getArgument(1));
            writtenBatches.add(ids);
            remoteVectors.addAll(ids);
            onVectorUpsert.run();
            return null;
        }).when(vectors).upsert(anyString(), anyList(), anyList(), anyList(), anyList());
        doAnswer(call -> {
            remoteVectors.remove(call.getArgument(1));
            return null;
        }).when(vectors).deleteById(anyString(), anyString());

        var txManager = new DataSourceTransactionManager(db.jdbc().getDataSource());
        var kbRepo = db.mapper(KnowledgeBaseRepository.class);
        var fileRepo = db.mapper(FileInfoRepository.class);
        var chunkRepo = db.mapper(ChunkRepository.class);
        var jobRepo = db.mapper(DocumentImportJobRepository.class);
        var execRepo = db.mapper(DocumentIndexExecutionRepository.class);

        executionStore = new DocumentIndexExecutionStore(
                jobRepo, execRepo, kbRepo, fileRepo, chunkRepo, txManager);
        var deletion = new KnowledgeFileDeletionService(
                kbRepo, fileRepo, chunkRepo, jobRepo, execRepo, executionStore,
                mock(DocumentArtifactStore.class), mock(UserFilePermissionRepository.class), txManager);
        var guard = new DocumentImportPublicationGuard(
                jobRepo, executionStore, deletion, mock(KnowledgeFileReadAccessService.class));
        var metadata = new MetadataPersistStep(kbRepo, fileRepo, chunkRepo, new ObjectMapper(), guard);
        var lookup = new KnowledgeBaseLookup(kbRepo);
        writeService = new KnowledgeIndexWriteService(
                lookup, fileRepo, chunkRepo, embedding,
                new VectorStoreStep(vectors, executionStore), metadata, executionStore, txManager);
        var knowledgeService = new KnowledgeServiceImpl(
                mock(KnowledgeOperationsQuery.class), writeService, lookup,
                mock(KnowledgeRetrievalEngine.class), deletion,
                mock(KnowledgeBaseLifecycleService.class), mock(KnowledgeContentQuery.class),
                mock(KnowledgeChunkEditingService.class));
        controller = new KnowledgeWorkflowWriteInternalController(lookup, knowledgeService);
    }

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
    }

    @Test
    void idempotentReplaySkipsEmbeddingAndVectorWriteWhenContentHashMatches() {
        var req = new KnowledgeWorkflowWriteInternalController.WriteTextRequest(
                "kb-orders", "第一段合同摘要\n\n第二段交付条款", "合同摘要", "erp", "idem-100");
        var first = controller.writeText(req);
        assertEquals(200, first.getCode());
        String fileId = String.valueOf(first.getData().get("fileId"));
        assertTrue(fileId.startsWith("wf-"));
        assertFalse(Boolean.TRUE.equals(first.getData().get("idempotentReplay")));
        assertEquals(1, writtenBatches.size());

        String storedSha = db.jdbc().queryForObject(
                "SELECT source_sha256 FROM knowledge_file_info WHERE file_id = ?", String.class, fileId);
        assertEquals(64, storedSha.length());

        clearInvocations(embedding, vectors);
        var replay = controller.writeText(req);
        assertEquals(200, replay.getCode());
        assertEquals(true, replay.getData().get("idempotentReplay"));
        assertEquals(fileId, replay.getData().get("fileId"));
        assertEquals(1, replay.getData().get("chunkCount"));
        verifyNoInteractions(embedding, vectors);
    }

    @Test
    void midFlightEmbeddingOrVectorFailurePreservesExistingLiveFileChunksAndVectors() {
        var initial = new KnowledgeWorkflowWriteInternalController.WriteTextRequest(
                "kb-orders", "旧版本有效知识正文", "知识标题 v1", "erp", "idem-200");
        var res1 = controller.writeText(initial);
        assertEquals(200, res1.getCode());
        String fileId = String.valueOf(res1.getData().get("fileId"));
        String originalVectorId = db.jdbc().queryForObject(
                "SELECT vector_id FROM knowledge_chunk WHERE file_id = ?", String.class, fileId);
        String originalGeneration = db.jdbc().queryForObject(
                "SELECT record_generation FROM knowledge_file_info WHERE file_id = ?", String.class, fileId);

        // 1. Embedding failure leaves old data 100% intact
        doThrow(new IllegalStateException("embedding service down"))
                .when(embedding).embedBatch(anyString(), anyList());
        var updated = new KnowledgeWorkflowWriteInternalController.WriteTextRequest(
                "kb-orders", "新版本待覆盖正文", "知识标题 v2", "erp", "idem-200");
        assertThrows(IllegalStateException.class, () -> controller.writeText(updated));
        assertEquals("旧版本有效知识正文", db.jdbc().queryForObject(
                "SELECT content FROM knowledge_chunk WHERE file_id = ?", String.class, fileId));
        assertEquals(originalGeneration, db.jdbc().queryForObject(
                "SELECT record_generation FROM knowledge_file_info WHERE file_id = ?", String.class, fileId));
        assertTrue(remoteVectors.contains(originalVectorId));

        // 2. Milvus failure mid-upsert leaves old data live and schedules cleanup of new attempt
        doAnswer(call -> Collections.nCopies(call.<List<String>>getArgument(1).size(), List.of(0.5f, 0.5f)))
                .when(embedding).embedBatch(anyString(), anyList());
        onVectorUpsert = () -> {
            // Even while inside Milvus upsert, old DB rows are still live!
            assertEquals("旧版本有效知识正文", db.jdbc().queryForObject(
                    "SELECT content FROM knowledge_chunk WHERE file_id = ?", String.class, fileId));
            throw new IllegalStateException("milvus timeout");
        };
        assertThrows(IllegalStateException.class, () -> controller.writeText(updated));
        assertEquals("旧版本有效知识正文", db.jdbc().queryForObject(
                "SELECT content FROM knowledge_chunk WHERE file_id = ?", String.class, fileId));
        assertEquals(originalVectorId, db.jdbc().queryForObject(
                "SELECT vector_id FROM knowledge_chunk WHERE file_id = ?", String.class, fileId));

        reclaimer().reclaimPending();
        assertEquals(Set.of(originalVectorId), remoteVectors,
                "Failed replacement vectors must be reclaimed while preserving original live vector");

        // 3. Recovery succeeds: swaps atomically and reclaims old vector
        onVectorUpsert = () -> { };
        var res2 = controller.writeText(updated);
        assertEquals(200, res2.getCode());
        String newVectorId = db.jdbc().queryForObject(
                "SELECT vector_id FROM knowledge_chunk WHERE file_id = ?", String.class, fileId);
        String newGeneration = db.jdbc().queryForObject(
                "SELECT record_generation FROM knowledge_file_info WHERE file_id = ?", String.class, fileId);
        assertNotEquals(originalVectorId, newVectorId);
        assertNotEquals(originalGeneration, newGeneration);
        assertEquals("新版本待覆盖正文", db.jdbc().queryForObject(
                "SELECT content FROM knowledge_chunk WHERE file_id = ?", String.class, fileId));

        reclaimer().reclaimPending();
        assertEquals(Set.of(newVectorId), remoteVectors,
                "Old vector must be reclaimed after atomic replacement commits");
    }

    @Test
    void concurrentGenerationChangeDuringVectorWriteAbortsStaleWriterAndReclaimsOnlyStagedVectors() {
        controller.writeText(new KnowledgeWorkflowWriteInternalController.WriteTextRequest(
                "kb-orders", "v1 内容", "标题", "erp", "idem-race"));
        AtomicBoolean triggered = new AtomicBoolean(false);
        onVectorUpsert = () -> {
            if (!triggered.compareAndSet(false, true)) {
                return;
            }
            // Simulate another replica replacing the file generation while this replica was in Milvus
            var exec = Executors.newSingleThreadExecutor();
            try {
                exec.submit(() -> writeService.upsertWorkflowText(new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                        "kb-orders",
                        db.jdbc().queryForObject("SELECT file_id FROM knowledge_file_info", String.class),
                        "并发赢家标题",
                        "并发赢家正文",
                        "b".repeat(64),
                        List.of("并发赢家正文")))).get(5, TimeUnit.SECONDS);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            } finally {
                exec.shutdownNow();
            }
        };

        String fileId = db.jdbc().queryForObject("SELECT file_id FROM knowledge_file_info", String.class);
        // Bypass in-JVM lock on a second writer instance to simulate cross-JVM concurrency
        var secondWriter = new KnowledgeIndexWriteService(
                new KnowledgeBaseLookup(db.mapper(KnowledgeBaseRepository.class)),
                db.mapper(FileInfoRepository.class),
                db.mapper(ChunkRepository.class),
                embedding,
                new VectorStoreStep(vectors, executionStore),
                new MetadataPersistStep(
                        db.mapper(KnowledgeBaseRepository.class),
                        db.mapper(FileInfoRepository.class),
                        db.mapper(ChunkRepository.class),
                        new ObjectMapper(),
                        new DocumentImportPublicationGuard(
                                db.mapper(DocumentImportJobRepository.class),
                                executionStore,
                                mock(KnowledgeFileDeletionService.class),
                                mock(KnowledgeFileReadAccessService.class))),
                executionStore,
                new DataSourceTransactionManager(db.jdbc().getDataSource()));

        assertThrows(PipelineException.class, () -> secondWriter.upsertWorkflowText(
                new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                        "kb-orders", fileId, "过时写者标题", "过时写者正文", "c".repeat(64), List.of("过时写者正文"))));

        assertEquals("并发赢家正文", db.jdbc().queryForObject(
                "SELECT content FROM knowledge_chunk WHERE file_id = ?", String.class, fileId));
        String winnerVector = db.jdbc().queryForObject(
                "SELECT vector_id FROM knowledge_chunk WHERE file_id = ?", String.class, fileId);
        reclaimer().reclaimPending();
        assertEquals(Set.of(winnerVector), remoteVectors);
    }

    private DocumentIndexReclaimer reclaimer() {
        return new DocumentIndexReclaimer(
                db.mapper(DocumentIndexExecutionRepository.class),
                executionStore,
                vectors,
                new DocumentImportJobProperties());
    }
}
