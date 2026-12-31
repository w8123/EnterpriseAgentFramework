package com.enterprise.ai.service.impl;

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
import com.enterprise.ai.retrieval.KnowledgeRetrievalEngine;
import com.enterprise.ai.support.KnowledgeQueryTestDatabase;
import com.enterprise.ai.vector.VectorService;
import com.enterprise.ai.workflowwrite.KnowledgeWorkflowWriteInternalController;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Regression suite for knowledge workflow text writes:
 * <ul>
 *   <li>Same-content {@code source_sha256} idempotent fast-return (zero embedding/vector I/O, unchanged generation);</li>
 *   <li>Mid-flight Embedding / Milvus / publication failure rollback and staged vector reclamation;</li>
 *   <li>Cross-replica {@code record_generation} conflict detection and orphan staged vector cleanup;</li>
 *   <li>Intra-JVM 64-stripe {@code fileId} lock serialization, distinct-stripe concurrency, and unlock-on-throw safety.</li>
 * </ul>
 */
class KnowledgeWriteConcurrencyGenerationRegressionTest {

    private static final int WORKFLOW_LOCK_STRIPES = 64;

    private KnowledgeQueryTestDatabase db;
    private EmbeddingService embedding;
    private VectorService vectors;
    private DocumentIndexExecutionStore executionStore;
    private KnowledgeIndexWriteService writeService;
    private KnowledgeWorkflowWriteInternalController controller;

    private final Set<String> remoteVectors = ConcurrentHashMap.newKeySet();
    private final List<List<String>> writtenVectorBatches = new CopyOnWriteArrayList<>();
    private volatile Consumer<String> onEmbedForFile = fileKey -> { };
    private volatile Consumer<List<String>> onVectorUpsert = batch -> { };
    private final AtomicBoolean failNextMetadataChunkDelete = new AtomicBoolean(false);

    @BeforeEach
    void setUp() throws Exception {
        db = new KnowledgeQueryTestDatabase(
                List.of("knowledge_base", "knowledge_file_info", "knowledge_chunk",
                        "knowledge_document_import_job", "knowledge_document_index_execution"),
                KnowledgeBaseRepository.class,
                FileInfoRepository.class,
                ChunkRepository.class,
                DocumentImportJobRepository.class,
                DocumentIndexExecutionRepository.class);
        db.addInterceptor(new InjectMetadataFailureInterceptor(failNextMetadataChunkDelete));
        db.jdbc().update("""
                INSERT INTO knowledge_base(id, name, code, project_code, source_type, status,
                    vector_collection_name, dimension, embedding_model_instance_id, split_type, chunk_size, chunk_overlap)
                VALUES (7, '项目订单知识库', 'kb-orders', 'erp', 'LOCAL', 1,
                    'col_orders_physical', 2, 'emb-prod-1', 'PARAGRAPH', 800, 50)
                """);

        embedding = mock(EmbeddingService.class);
        vectors = mock(VectorService.class);
        installDefaultEmbeddingAndVectorMocks();

        executionStore = KnowledgeIndexTestSupport.executions(db);
        writeService = newWriteServiceReplica();
        var lookup = new KnowledgeBaseLookup(db.mapper(KnowledgeBaseRepository.class));
        var deletion = new KnowledgeFileDeletionService(
                db.mapper(KnowledgeBaseRepository.class),
                db.mapper(FileInfoRepository.class),
                db.mapper(ChunkRepository.class),
                db.mapper(DocumentImportJobRepository.class),
                db.mapper(DocumentIndexExecutionRepository.class),
                executionStore,
                mock(DocumentArtifactStore.class),
                new DataSourceTransactionManager(db.jdbc().getDataSource()));
        var knowledgeService = new KnowledgeServiceImpl(
                mock(KnowledgeOperationsQuery.class),
                writeService,
                mock(KnowledgeRetrievalEngine.class),
                deletion,
                mock(KnowledgeBaseLifecycleService.class),
                mock(KnowledgeContentQuery.class),
                mock(KnowledgeChunkEditingService.class));
        controller = new KnowledgeWorkflowWriteInternalController(lookup, knowledgeService,
                com.enterprise.ai.workflowwrite.ChunkStrategyTestSupport.factory());
    }

    @AfterEach
    void tearDown() {
        if (db != null) {
            db.close();
        }
    }

    private void installDefaultEmbeddingAndVectorMocks() {
        when(embedding.embedBatch(anyString(), anyList())).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(),
                    "Embedding RPC must never run inside a database transaction");
            List<String> chunks = call.getArgument(1);
            onEmbedForFile.accept(chunks.isEmpty() ? "" : chunks.get(0));
            return Collections.nCopies(chunks.size(), List.of(0.25f, 0.75f));
        });
        doAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(),
                    "Milvus upsert must never hold a database transaction");
            List<String> ids = List.copyOf(call.<List<String>>getArgument(1));
            writtenVectorBatches.add(ids);
            remoteVectors.addAll(ids);
            onVectorUpsert.accept(ids);
            return null;
        }).when(vectors).upsert(anyString(), anyList(), anyList(), anyList(), anyList());
        doAnswer(call -> {
            String vectorId = call.getArgument(1);
            remoteVectors.remove(vectorId);
            return null;
        }).when(vectors).deleteById(anyString(), anyString());
    }

    private KnowledgeIndexWriteService newWriteServiceReplica() {
        var txManager = new DataSourceTransactionManager(db.jdbc().getDataSource());
        var kbRepo = db.mapper(KnowledgeBaseRepository.class);
        var fileRepo = db.mapper(FileInfoRepository.class);
        var chunkRepo = db.mapper(ChunkRepository.class);
        var jobRepo = db.mapper(DocumentImportJobRepository.class);
        var execRepo = db.mapper(DocumentIndexExecutionRepository.class);
        var store = new DocumentIndexExecutionStore(jobRepo, execRepo, kbRepo, fileRepo, chunkRepo, txManager);
        var deletion = new KnowledgeFileDeletionService(
                kbRepo, fileRepo, chunkRepo, jobRepo, execRepo, store,
                mock(DocumentArtifactStore.class), txManager);
        var metadata = new MetadataPersistStep(
                kbRepo, fileRepo, chunkRepo, new ObjectMapper(),
                new DocumentImportPublicationGuard(jobRepo, store, deletion));
        return new KnowledgeIndexWriteService(
                new KnowledgeBaseLookup(kbRepo),
                fileRepo,
                chunkRepo,
                embedding,
                new VectorStoreStep(vectors, store),
                metadata,
                store,
                txManager);
    }

    private DocumentIndexReclaimer reclaimer() {
        return new DocumentIndexReclaimer(
                db.mapper(DocumentIndexExecutionRepository.class),
                executionStore,
                vectors,
                new DocumentImportJobProperties());
    }

    @Test
    void idempotentSourceSha256ReplaySkipsEmbeddingAndVectorWriteAndPreservesRecordGeneration() {
        var firstReq = new KnowledgeWorkflowWriteInternalController.WriteTextRequest(
                "kb-orders",
                "第一段采购审批规范\n\n第二段供应商结算周期条款",
                "采购结算规范",
                "erp",
                "idem-contract-001");
        var firstResp = controller.writeText(firstReq);
        assertEquals(200, firstResp.getCode());
        String fileId = String.valueOf(firstResp.getData().get("fileId"));
        assertTrue(fileId.startsWith("wf-"));
        assertFalse(Boolean.TRUE.equals(firstResp.getData().get("idempotentReplay")));
        assertEquals(1, writtenVectorBatches.size());

        Long originalRowId = db.jdbc().queryForObject(
                "SELECT id FROM knowledge_file_info WHERE file_id = ?", Long.class, fileId);
        String originalGeneration = db.jdbc().queryForObject(
                "SELECT record_generation FROM knowledge_file_info WHERE file_id = ?", String.class, fileId);
        String originalSha256 = db.jdbc().queryForObject(
                "SELECT source_sha256 FROM knowledge_file_info WHERE file_id = ?", String.class, fileId);
        List<String> originalVectorIds = db.jdbc().queryForList(
                "SELECT vector_id FROM knowledge_chunk WHERE file_id = ? ORDER BY chunk_index", String.class, fileId);
        Integer executionCountBefore = db.jdbc().queryForObject(
                "SELECT COUNT(*) FROM knowledge_document_index_execution WHERE file_id = ?", Integer.class, fileId);

        assertNotNull(originalGeneration);
        assertTrue(originalGeneration.matches("[0-9a-f]{32}"));
        assertEquals(sha256("采购结算规范\0第一段采购审批规范\n\n第二段供应商结算周期条款"), originalSha256);
        assertEquals(1, executionCountBefore);

        // Replay with identical normalized content (including surrounding whitespace that trims to same sha256)
        clearInvocations(embedding, vectors);
        var paddedReplayReq = new KnowledgeWorkflowWriteInternalController.WriteTextRequest(
                "kb-orders",
                "  第一段采购审批规范\n\n第二段供应商结算周期条款  \n",
                "  采购结算规范  ",
                "erp",
                "idem-contract-001");
        var replayResp = controller.writeText(paddedReplayReq);
        assertEquals(200, replayResp.getCode());
        assertEquals(Boolean.TRUE, replayResp.getData().get("idempotentReplay"));
        assertEquals(fileId, replayResp.getData().get("fileId"));
        assertEquals(originalVectorIds.size(), replayResp.getData().get("chunkCount"));

        verifyNoInteractions(embedding, vectors);
        assertEquals(originalRowId, db.jdbc().queryForObject(
                "SELECT id FROM knowledge_file_info WHERE file_id = ?", Long.class, fileId));
        assertEquals(originalGeneration, db.jdbc().queryForObject(
                "SELECT record_generation FROM knowledge_file_info WHERE file_id = ?", String.class, fileId));
        assertEquals(originalSha256, db.jdbc().queryForObject(
                "SELECT source_sha256 FROM knowledge_file_info WHERE file_id = ?", String.class, fileId));
        assertEquals(originalVectorIds, db.jdbc().queryForList(
                "SELECT vector_id FROM knowledge_chunk WHERE file_id = ? ORDER BY chunk_index", String.class, fileId));
        assertEquals(executionCountBefore, db.jdbc().queryForObject(
                "SELECT COUNT(*) FROM knowledge_document_index_execution WHERE file_id = ?", Integer.class, fileId));

        // Boundary check: changing title alters source_sha256 (title + '\0' + text), bypassing fast-return and rotating generation
        var renamedReq = new KnowledgeWorkflowWriteInternalController.WriteTextRequest(
                "kb-orders",
                "第一段采购审批规范\n\n第二段供应商结算周期条款",
                "采购结算规范（2026修订版）",
                "erp",
                "idem-contract-001");
        var renamedResp = controller.writeText(renamedReq);
        assertEquals(200, renamedResp.getCode());
        assertFalse(Boolean.TRUE.equals(renamedResp.getData().get("idempotentReplay")));
        String rotatedGeneration = db.jdbc().queryForObject(
                "SELECT record_generation FROM knowledge_file_info WHERE file_id = ?", String.class, fileId);
        assertNotEquals(originalGeneration, rotatedGeneration);
    }

    @Test
    void midFlightEmbeddingVectorOrPublicationFailurePreservesLiveDocumentAndReclaimsStagedVectors() {
        String fileId = "wf-" + "a".repeat(32);
        List<String> v1Chunks = List.of("线上生效切片一：退货条件", "线上生效切片二：退款时效");
        String v1Text = String.join("\n\n", v1Chunks);
        String v1Hash = sha256("售后规则 v1\0" + v1Text);

        var initialOutcome = writeService.upsertWorkflowText(new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                "kb-orders", fileId, "售后规则 v1", v1Text, v1Hash, v1Chunks));
        assertFalse(initialOutcome.idempotentReplay());
        assertEquals(2, initialOutcome.chunkCount());

        Long v1RowId = db.jdbc().queryForObject(
                "SELECT id FROM knowledge_file_info WHERE file_id = ?", Long.class, fileId);
        String v1Generation = db.jdbc().queryForObject(
                "SELECT record_generation FROM knowledge_file_info WHERE file_id = ?", String.class, fileId);
        List<String> v1VectorIds = db.jdbc().queryForList(
                "SELECT vector_id FROM knowledge_chunk WHERE file_id = ? ORDER BY chunk_index", String.class, fileId);
        assertEquals(2, v1VectorIds.size());
        assertEquals(Set.copyOf(v1VectorIds), remoteVectors);

        List<String> v2Chunks = List.of("待更新切片一：新退货条件", "待更新切片二：新退款时效");
        String v2Text = String.join("\n\n", v2Chunks);
        String v2Hash = sha256("售后规则 v2\0" + v2Text);
        var updateCmd = new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                "kb-orders", fileId, "售后规则 v2", v2Text, v2Hash, v2Chunks);

        // 1. Mid-flight Embedding failure: zero vector writes, live file/chunks/generation unchanged
        onEmbedForFile = firstChunk -> {
            throw new IllegalStateException("embedding model gateway 503");
        };
        assertThrows(IllegalStateException.class, () -> writeService.upsertWorkflowText(updateCmd));
        onEmbedForFile = firstChunk -> { };

        assertLiveSnapshotIntact(fileId, v1RowId, v1Generation, "售后规则 v1", v1Hash, v1Chunks, v1VectorIds);
        assertEquals(Set.copyOf(v1VectorIds), remoteVectors);
        assertEquals(1, db.jdbc().queryForObject(
                "SELECT COUNT(*) FROM knowledge_document_index_execution WHERE file_id = ?", Integer.class, fileId));

        // 2. Mid-flight Milvus upsert failure AFTER remote vectors landed (before acknowledge):
        //    live v1 stays visible throughout and staged v2 vectors are reclaimed without touching v1 vectors.
        onVectorUpsert = stagedBatch -> {
            assertEquals(2, stagedBatch.size());
            assertLiveSnapshotIntact(fileId, v1RowId, v1Generation, "售后规则 v1", v1Hash, v1Chunks, v1VectorIds);
            throw new IllegalStateException("milvus grpc stream broken after partial write");
        };
        assertThrows(IllegalStateException.class, () -> writeService.upsertWorkflowText(updateCmd));
        onVectorUpsert = stagedBatch -> { };

        assertLiveSnapshotIntact(fileId, v1RowId, v1Generation, "售后规则 v1", v1Hash, v1Chunks, v1VectorIds);
        assertEquals(4, remoteVectors.size(), "Staged vectors exist remotely prior to async reclamation");
        assertEquals(1, db.jdbc().queryForObject(
                "SELECT COUNT(*) FROM knowledge_document_index_execution WHERE file_id = ? AND state = 'RECLAIMING' AND write_acknowledged = 0",
                Integer.class, fileId));

        reclaimer().reclaimPending();
        assertEquals(Set.copyOf(v1VectorIds), remoteVectors,
                "Reclaimer must delete failed attempt's staged vectors while keeping live v1 vectors untouched");
        assertLiveSnapshotIntact(fileId, v1RowId, v1Generation, "售后规则 v1", v1Hash, v1Chunks, v1VectorIds);

        // 3. Publication DB transaction failure AFTER Milvus write_acknowledged = 1:
        //    metadata tx rolls back completely, abandonStandalone flips execution to RECLAIMING, reclaimer reaches RECLAIMED.
        failNextMetadataChunkDelete.set(true);
        assertThrows(RuntimeException.class, () -> writeService.upsertWorkflowText(updateCmd));
        assertFalse(failNextMetadataChunkDelete.get());

        assertLiveSnapshotIntact(fileId, v1RowId, v1Generation, "售后规则 v1", v1Hash, v1Chunks, v1VectorIds);
        assertEquals(1, db.jdbc().queryForObject(
                "SELECT COUNT(*) FROM knowledge_document_index_execution WHERE file_id = ? AND state = 'RECLAIMING' AND write_acknowledged = 1",
                Integer.class, fileId));

        reclaimer().reclaimPending();
        assertEquals(Set.copyOf(v1VectorIds), remoteVectors);
        assertEquals(1, db.jdbc().queryForObject(
                "SELECT COUNT(*) FROM knowledge_document_index_execution WHERE file_id = ? AND state = 'RECLAIMED'",
                Integer.class, fileId));
        assertLiveSnapshotIntact(fileId, v1RowId, v1Generation, "售后规则 v1", v1Hash, v1Chunks, v1VectorIds);
    }

    @Test
    void crossInstanceGenerationConflictRejectsStaleWriterAndReclaimsOnlyStagedVectors() {
        KnowledgeIndexWriteService replicaA = writeService;
        KnowledgeIndexWriteService replicaB = newWriteServiceReplica();

        // Sub-case A: Existing fileId generation advances on replicaB while replicaA is writing vectors to Milvus
        String existingFileId = "wf-" + "b".repeat(32);
        replicaA.upsertWorkflowText(new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                "kb-orders", existingFileId, "库存策略 v1", "初始库存阈值 100",
                sha256("库存策略 v1\0初始库存阈值 100"), List.of("初始库存阈值 100")));
        String genV1 = db.jdbc().queryForObject(
                "SELECT record_generation FROM knowledge_file_info WHERE file_id = ?", String.class, existingFileId);
        List<String> v1Vectors = db.jdbc().queryForList(
                "SELECT vector_id FROM knowledge_chunk WHERE file_id = ?", String.class, existingFileId);

        AtomicBoolean interceptOnce = new AtomicBoolean(false);
        List<String> staleAttemptVectors = new CopyOnWriteArrayList<>();
        onVectorUpsert = stagedIds -> {
            if (!interceptOnce.compareAndSet(false, true)) {
                return;
            }
            staleAttemptVectors.addAll(stagedIds);
            ExecutorService crossNode = Executors.newSingleThreadExecutor();
            try {
                crossNode.submit(() -> replicaB.upsertWorkflowText(new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                        "kb-orders",
                        existingFileId,
                        "库存策略 v3（并发赢家）",
                        "赢家最新库存阈值 250\n\n安全库存告警线 80",
                        sha256("库存策略 v3（并发赢家）\0赢家最新库存阈值 250\n\n安全库存告警线 80"),
                        List.of("赢家最新库存阈值 250", "安全库存告警线 80")))).get(5, TimeUnit.SECONDS);
            } catch (Exception ex) {
                throw new IllegalStateException("Replica B concurrent commit failed", ex);
            } finally {
                crossNode.shutdownNow();
            }
        };

        PipelineException conflict = assertThrows(PipelineException.class, () -> replicaA.upsertWorkflowText(
                new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                        "kb-orders",
                        existingFileId,
                        "库存策略 v2（过时副本）",
                        "过时库存阈值 150",
                        sha256("库存策略 v2（过时副本）\0过时库存阈值 150"),
                        List.of("过时库存阈值 150"))));
        onVectorUpsert = stagedIds -> { };
        assertEquals("INDEX_EXECUTION", conflict.getStepName());

        String winnerGen = db.jdbc().queryForObject(
                "SELECT record_generation FROM knowledge_file_info WHERE file_id = ?", String.class, existingFileId);
        assertNotEquals(genV1, winnerGen);
        assertEquals("库存策略 v3（并发赢家）", db.jdbc().queryForObject(
                "SELECT file_name FROM knowledge_file_info WHERE file_id = ?", String.class, existingFileId));
        assertEquals(List.of("赢家最新库存阈值 250", "安全库存告警线 80"), db.jdbc().queryForList(
                "SELECT content FROM knowledge_chunk WHERE file_id = ? ORDER BY chunk_index", String.class, existingFileId));

        List<String> winnerVectors = db.jdbc().queryForList(
                "SELECT vector_id FROM knowledge_chunk WHERE file_id = ? ORDER BY chunk_index", String.class, existingFileId);
        assertEquals(2, winnerVectors.size());
        assertFalse(staleAttemptVectors.isEmpty());
        assertTrue(remoteVectors.containsAll(staleAttemptVectors),
                "Stale replica's staged vectors landed in Milvus before publication conflict");

        reclaimer().reclaimPending();
        for (String v1Vec : v1Vectors) {
            assertFalse(remoteVectors.contains(v1Vec), "Original v1 vector retired by winner must be reclaimed");
        }
        for (String staleVec : staleAttemptVectors) {
            assertFalse(remoteVectors.contains(staleVec), "Rejected stale replica's staged vector must be reclaimed");
        }
        assertEquals(Set.copyOf(winnerVectors), remoteVectors);

        // Sub-case B: Brand-new fileId creation race (target_file_row_id was NULL when replicaA registered)
        String freshFileId = "wf-" + "c".repeat(32);
        AtomicBoolean freshIntercept = new AtomicBoolean(false);
        List<String> freshStaleVectors = new CopyOnWriteArrayList<>();
        onVectorUpsert = stagedIds -> {
            if (!freshIntercept.compareAndSet(false, true)) {
                return;
            }
            freshStaleVectors.addAll(stagedIds);
            ExecutorService crossNode = Executors.newSingleThreadExecutor();
            try {
                crossNode.submit(() -> replicaB.upsertWorkflowText(new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                        "kb-orders",
                        freshFileId,
                        "首次创建赢家",
                        "首次创建赢家正文",
                        sha256("首次创建赢家\0首次创建赢家正文"),
                        List.of("首次创建赢家正文")))).get(5, TimeUnit.SECONDS);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            } finally {
                crossNode.shutdownNow();
            }
        };

        assertThrows(PipelineException.class, () -> replicaA.upsertWorkflowText(
                new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                        "kb-orders",
                        freshFileId,
                        "首次创建晚到者",
                        "首次创建晚到者正文",
                        sha256("首次创建晚到者\0首次创建晚到者正文"),
                        List.of("首次创建晚到者正文"))));
        onVectorUpsert = stagedIds -> { };

        assertEquals("首次创建赢家", db.jdbc().queryForObject(
                "SELECT file_name FROM knowledge_file_info WHERE file_id = ?", String.class, freshFileId));
        String freshWinnerVector = db.jdbc().queryForObject(
                "SELECT vector_id FROM knowledge_chunk WHERE file_id = ?", String.class, freshFileId);
        reclaimer().reclaimPending();
        assertFalse(remoteVectors.containsAll(freshStaleVectors));
        assertTrue(remoteVectors.contains(freshWinnerVector));
    }

    @Test
    void sameInstanceStripedLockSerializesSameFileIdAllowsDistinctStripesAndReleasesAfterExceptions() throws Exception {
        // 1. Same fileId concurrent writes on single JVM instance: strictly serialized (maxConcurrency == 1, 0 conflicts)
        String sharedFileId = "wf-striped-target-primary";
        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger inFlightSameFile = new AtomicInteger(0);
        AtomicInteger maxObservedSameFile = new AtomicInteger(0);

        onEmbedForFile = firstChunk -> {
            int active = inFlightSameFile.incrementAndGet();
            maxObservedSameFile.accumulateAndGet(active, Math::max);
            try {
                Thread.sleep(15L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                inFlightSameFile.decrementAndGet();
            }
        };

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<KnowledgeIndexWriteService.WorkflowUpsertOutcome>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                final int version = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    assertTrue(startGate.await(5, TimeUnit.SECONDS));
                    String title = "并发章节 v" + version;
                    String body = "并发写入内容版本 " + version;
                    return writeService.upsertWorkflowText(new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                            "kb-orders", sharedFileId, title, body, sha256(title + "\0" + body), List.of(body)));
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            startGate.countDown();

            for (Future<KnowledgeIndexWriteService.WorkflowUpsertOutcome> future : futures) {
                var outcome = future.get(10, TimeUnit.SECONDS);
                assertEquals(sharedFileId, outcome.fileId());
                assertFalse(outcome.idempotentReplay());
            }
            assertEquals(1, maxObservedSameFile.get(),
                    "Striped ReentrantLock must serialize concurrent intra-JVM writes to the exact same fileId");

            // Burst 2: 6 concurrent threads submitting the exact same new content hash simultaneously;
            // striped lock guarantees thread 1 publishes once and threads 2..6 deterministically fast-return.
            int sameContentThreads = 6;
            CountDownLatch burstReady = new CountDownLatch(sameContentThreads);
            CountDownLatch burstStart = new CountDownLatch(1);
            AtomicInteger burstEmbedCount = new AtomicInteger(0);
            onEmbedForFile = firstChunk -> {
                burstEmbedCount.incrementAndGet();
                int active = inFlightSameFile.incrementAndGet();
                maxObservedSameFile.accumulateAndGet(active, Math::max);
                try {
                    Thread.sleep(10L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    inFlightSameFile.decrementAndGet();
                }
            };
            List<Future<KnowledgeIndexWriteService.WorkflowUpsertOutcome>> burstFutures = new ArrayList<>();
            String burstTitle = "并发同文收敛 v99";
            String burstBody = "六个并发线程同时写入同一新正文";
            String burstHash = sha256(burstTitle + "\0" + burstBody);
            for (int i = 0; i < sameContentThreads; i++) {
                burstFutures.add(pool.submit(() -> {
                    burstReady.countDown();
                    assertTrue(burstStart.await(5, TimeUnit.SECONDS));
                    return writeService.upsertWorkflowText(new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                            "kb-orders", sharedFileId, burstTitle, burstBody, burstHash, List.of(burstBody)));
                }));
            }
            assertTrue(burstReady.await(5, TimeUnit.SECONDS));
            burstStart.countDown();

            int replayHits = 0;
            int freshWrites = 0;
            for (Future<KnowledgeIndexWriteService.WorkflowUpsertOutcome> future : burstFutures) {
                var outcome = future.get(10, TimeUnit.SECONDS);
                if (outcome.idempotentReplay()) {
                    replayHits++;
                } else {
                    freshWrites++;
                }
            }
            assertEquals(1, freshWrites, "Exactly one thread must perform the physical upsert");
            assertEquals(sameContentThreads - 1, replayHits,
                    "All remaining serialized same-content threads must hit idempotent fast-return");
            assertEquals(1, burstEmbedCount.get(), "Embedding must only execute once across concurrent identical writes");
            assertEquals(1, maxObservedSameFile.get());
        } finally {
            onEmbedForFile = firstChunk -> { };
            pool.shutdownNow();
        }

        String liveWinnerVector = db.jdbc().queryForObject(
                "SELECT vector_id FROM knowledge_chunk WHERE file_id = ?", String.class, sharedFileId);
        reclaimer().reclaimPending();
        assertEquals(Set.of(liveWinnerVector), remoteVectors,
                "All intermediate versions must be cleanly retired and reclaimed after serialized writes");

        // 2. Distinct stripes execute concurrently without blocking one another
        String stripeFileA = "wf-stripe-alpha";
        String stripeFileB = findFileIdWithStripe(stripe(stripeFileA), false);
        assertNotEquals(stripe(stripeFileA), stripe(stripeFileB));

        CountDownLatch enteredA = new CountDownLatch(1);
        CountDownLatch enteredB = new CountDownLatch(1);
        onEmbedForFile = firstChunk -> {
            if (firstChunk.startsWith("ALPHA")) {
                enteredA.countDown();
                try {
                    assertTrue(enteredB.await(5, TimeUnit.SECONDS),
                            "Distinct stripe must enter embedBatch concurrently without waiting on stripe A");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            } else if (firstChunk.startsWith("BETA")) {
                enteredB.countDown();
                try {
                    assertTrue(enteredA.await(5, TimeUnit.SECONDS),
                            "Distinct stripe must enter embedBatch concurrently without waiting on stripe B");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }
        };

        ExecutorService pairPool = Executors.newFixedThreadPool(2);
        try {
            Future<?> fa = pairPool.submit(() -> writeService.upsertWorkflowText(
                    new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                            "kb-orders", stripeFileA, "A", "ALPHA 正文", sha256("A\0ALPHA 正文"), List.of("ALPHA 正文"))));
            Future<?> fb = pairPool.submit(() -> writeService.upsertWorkflowText(
                    new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                            "kb-orders", stripeFileB, "B", "BETA 正文", sha256("B\0BETA 正文"), List.of("BETA 正文"))));
            fa.get(10, TimeUnit.SECONDS);
            fb.get(10, TimeUnit.SECONDS);
        } finally {
            onEmbedForFile = firstChunk -> { };
            pairPool.shutdownNow();
        }

        // 3. Exception safety: failures at validation, embedding, or vector store MUST release the stripe lock
        //    so a DIFFERENT thread (even on a hash-colliding fileId sharing the exact same stripe!) never deadlocks.
        String collidingSameStripeFile = findFileIdWithStripe(stripe(sharedFileId), true);
        assertEquals(stripe(sharedFileId), stripe(collidingSameStripeFile));

        // 3a. Validation exception inside locked section (blank chunk)
        assertThrows(IllegalArgumentException.class, () -> writeService.upsertWorkflowText(
                new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                        "kb-orders", sharedFileId, "坏输入", "", sha256("坏输入\0"), List.of("   "))));
        assertAnotherThreadAcquiresStripeWithoutDeadlock(collidingSameStripeFile, "异常恢复 v1");

        // 3b. Embedding runtime exception inside locked section
        onEmbedForFile = firstChunk -> {
            throw new IllegalStateException("embedding crash under lock");
        };
        assertThrows(IllegalStateException.class, () -> writeService.upsertWorkflowText(
                new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                        "kb-orders", sharedFileId, "嵌入崩溃", "崩溃正文", sha256("嵌入崩溃\0崩溃正文"), List.of("崩溃正文"))));
        onEmbedForFile = firstChunk -> { };
        assertAnotherThreadAcquiresStripeWithoutDeadlock(sharedFileId, "异常恢复 v2");

        // 3c. Vector upsert runtime exception inside locked section
        onVectorUpsert = staged -> {
            throw new IllegalStateException("vector crash under lock");
        };
        assertThrows(IllegalStateException.class, () -> writeService.upsertWorkflowText(
                new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                        "kb-orders", collidingSameStripeFile, "向量崩溃", "向量崩溃正文",
                        sha256("向量崩溃\0向量崩溃正文"), List.of("向量崩溃正文"))));
        onVectorUpsert = staged -> { };
        assertAnotherThreadAcquiresStripeWithoutDeadlock(sharedFileId, "异常恢复 v3");
    }

    private void assertAnotherThreadAcquiresStripeWithoutDeadlock(String targetFileId, String markerText) throws Exception {
        ExecutorService verifier = Executors.newSingleThreadExecutor();
        try {
            Callable<KnowledgeIndexWriteService.WorkflowUpsertOutcome> task = () ->
                    writeService.upsertWorkflowText(new KnowledgeIndexWriteService.WorkflowUpsertCommand(
                            "kb-orders",
                            targetFileId,
                            markerText,
                            markerText,
                            sha256(markerText + "\0" + markerText),
                            List.of(markerText)));
            var outcome = verifier.submit(task).get(5, TimeUnit.SECONDS);
            assertEquals(targetFileId, outcome.fileId());
            assertFalse(outcome.idempotentReplay());
        } finally {
            verifier.shutdownNow();
        }
    }

    private void assertLiveSnapshotIntact(String fileId,
                                          Long expectedRowId,
                                          String expectedGeneration,
                                          String expectedTitle,
                                          String expectedSha256,
                                          List<String> expectedChunks,
                                          List<String> expectedVectorIds) {
        assertEquals(expectedRowId, db.jdbc().queryForObject(
                "SELECT id FROM knowledge_file_info WHERE file_id = ?", Long.class, fileId));
        assertEquals(expectedGeneration, db.jdbc().queryForObject(
                "SELECT record_generation FROM knowledge_file_info WHERE file_id = ?", String.class, fileId));
        assertEquals(expectedTitle, db.jdbc().queryForObject(
                "SELECT file_name FROM knowledge_file_info WHERE file_id = ?", String.class, fileId));
        assertEquals(expectedSha256, db.jdbc().queryForObject(
                "SELECT source_sha256 FROM knowledge_file_info WHERE file_id = ?", String.class, fileId));
        assertEquals(1, db.jdbc().queryForObject(
                "SELECT status FROM knowledge_file_info WHERE file_id = ?", Integer.class, fileId));
        assertEquals(expectedChunks, db.jdbc().queryForList(
                "SELECT content FROM knowledge_chunk WHERE file_id = ? ORDER BY chunk_index", String.class, fileId));
        assertEquals(expectedVectorIds, db.jdbc().queryForList(
                "SELECT vector_id FROM knowledge_chunk WHERE file_id = ? ORDER BY chunk_index", String.class, fileId));
    }

    private static int stripe(String fileId) {
        return Math.floorMod(fileId.hashCode(), WORKFLOW_LOCK_STRIPES);
    }

    private static String findFileIdWithStripe(int referenceStripe, boolean mustEqual) {
        for (int i = 0; i < 10_000; i++) {
            String candidate = "wf-candidate-stripe-" + i;
            boolean same = stripe(candidate) == referenceStripe;
            if (same == mustEqual) {
                return candidate;
            }
        }
        throw new IllegalStateException("Unable to find candidate fileId for stripe test");
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Intercepts(@Signature(type = StatementHandler.class, method = "prepare", args = {Connection.class, Integer.class}))
    static final class InjectMetadataFailureInterceptor implements Interceptor {
        private final AtomicBoolean trigger;

        InjectMetadataFailureInterceptor(AtomicBoolean trigger) {
            this.trigger = trigger;
        }

        @Override
        public Object intercept(Invocation invocation) throws Throwable {
            StatementHandler handler = (StatementHandler) invocation.getTarget();
            String sql = handler.getBoundSql().getSql();
            if (sql != null
                    && sql.toLowerCase().contains("delete from knowledge_chunk")
                    && trigger.compareAndSet(true, false)) {
                throw new IllegalStateException("Injected metadata publication failure after vector acknowledgement");
            }
            return invocation.proceed();
        }

        @Override
        public Object plugin(Object target) {
            return Interceptor.super.plugin(target);
        }

        @Override
        public void setProperties(java.util.Properties properties) {
            // no-op
        }
    }
}
