package com.enterprise.ai.pipeline.document.job;

import com.enterprise.ai.pipeline.PipelineContext;
import com.enterprise.ai.repository.ChunkRepository;
import com.enterprise.ai.repository.DocumentImportJobRepository;
import com.enterprise.ai.repository.DocumentIndexExecutionRepository;
import com.enterprise.ai.repository.FileInfoRepository;
import com.enterprise.ai.repository.KnowledgeBaseRepository;
import com.enterprise.ai.support.KnowledgeQueryTestDatabase;
import com.enterprise.ai.vector.VectorService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/**
 * Regression tests for [A3-17]:
 * 1) Fresh unacknowledged failed writes retain delayed resweep within the 15-minute late-write grace window;
 * 2) Once past the 15-minute grace window, completed resweep deterministically advances to RECLAIMED;
 * 3) Accumulating >= 8 unacknowledged records never starves subsequent confirmed vector reclamations.
 */
class DocumentIndexReclaimerGraceWindowTest {

    @Test
    void freshUnacknowledgedRecordDelaysForResweepThenConvergesToReclaimedAfterGraceWindow() throws Exception {
        try (var db = database()) {
            var store = store(db);
            var repo = executions(db);

            var context = standaloneContext("exec-unack-1", "file-1", 2);
            var manifest = DocumentIndexVectorManifest.forExecution(context.getFileId(), context.getIndexExecutionId(), 2);
            assertTrue(store.register(context, manifest));
            // Simulate write failure before acknowledge(): abandon into RECLAIMING with write_acknowledged = false
            store.abandonStandalone(context);

            Set<String> remote = new HashSet<>(manifest.batch(0, 10));
            VectorService vectors = deleting(remote);

            // 1) Immediate sweep within 15-minute grace window -> stays RECLAIMING with cursor reset to 0 and +300s delay
            new DocumentIndexReclaimer(repo, store, vectors, new DocumentImportJobProperties(), Clock.systemDefaultZone())
                    .reclaimPending();

            var afterFirstSweep = repo.selectById("exec-unack-1");
            assertTrue(remote.isEmpty());
            assertEquals("RECLAIMING", afterFirstSweep.getState());
            assertEquals(0, afterFirstSweep.getCleanupCursor());
            assertTrue(store.findReclaimable(8).isEmpty(), "Deferred record must not immediately re-enter due queue");

            // Simulate late network write landing before grace window expires
            remote.addAll(manifest.batch(0, 10));
            makeDue(db, "exec-unack-1");

            // 2) Sweep after 15-minute grace window expires -> deletes late vectors and transitions to terminal RECLAIMED
            Clock afterGrace = Clock.offset(Clock.systemDefaultZone(),
                    DocumentIndexReclaimer.UNACKNOWLEDGED_GRACE_PERIOD.plusMinutes(1));
            new DocumentIndexReclaimer(repo, store, vectors, new DocumentImportJobProperties(), afterGrace)
                    .reclaimPending();

            var finalized = repo.selectById("exec-unack-1");
            assertTrue(remote.isEmpty());
            assertEquals("RECLAIMED", finalized.getState());
            assertEquals(2, finalized.getCleanupCursor());

            // Even if next_cleanup_at is in the past, RECLAIMED is terminal and never re-queued
            makeDue(db, "exec-unack-1");
            assertTrue(store.findReclaimable(8).isEmpty());
        }
    }

    @Test
    void nineUnacknowledgedRecordsDoNotStarveNewConfirmedReclamationsAndAllConvergeAfterGraceWindow() throws Exception {
        try (var db = database()) {
            var store = store(db);
            var repo = executions(db);
            var tx = new TransactionTemplate(new DataSourceTransactionManager(db.jdbc().getDataSource()));
            Set<String> remote = new HashSet<>();

            // Register and abandon 9 unacknowledged standalone writes (> batch limit 8)
            for (int i = 0; i < 9; i++) {
                String execId = String.format("unack-%02d", i);
                var ctx = standaloneContext(execId, "file-" + i, 1);
                var manifest = DocumentIndexVectorManifest.forExecution(ctx.getFileId(), execId, 1);
                assertTrue(store.register(ctx, manifest));
                remote.addAll(manifest.batch(0, 10));
                store.abandonStandalone(ctx);
            }

            // Add a confirmed retired vector queued behind the 9 unacknowledged records
            var confirmedCtx = standaloneContext("confirmed-source", "file-confirmed", 1);
            var confirmedManifest = DocumentIndexVectorManifest.forExecution("file-confirmed", "confirmed-source", 1);
            assertTrue(store.register(confirmedCtx, confirmedManifest));
            store.acknowledge("confirmed-source");
            tx.executeWithoutResult(status -> store.publish(confirmedCtx));
            String confirmedVectorId = confirmedManifest.vectorId(0);
            remote.add(confirmedVectorId);
            tx.executeWithoutResult(status ->
                    store.retireVectorReference(7L, "kb", "file-confirmed", confirmedVectorId));

            String retiredLease = db.jdbc().queryForObject(
                    "SELECT lease_owner FROM knowledge_document_index_execution WHERE operation_type='RETIRED_VECTOR'",
                    String.class);

            VectorService vectors = deleting(remote);
            var reclaimerNow = new DocumentIndexReclaimer(
                    repo, store, vectors, new DocumentImportJobProperties(), Clock.systemDefaultZone());

            // Batch 1 claims first 8 unacknowledged records and defers them by 300s
            reclaimerNow.reclaimPending();
            // Batch 2 immediately reaches the 9th unacknowledged record AND the confirmed retirement without starvation
            reclaimerNow.reclaimPending();

            assertEquals("RECLAIMED", repo.selectById(retiredLease).getState(),
                    "Confirmed retirement must not be starved by >= 8 unacknowledged records");
            assertTrue(remote.isEmpty());

            // Also verify fair ordering by (next_cleanup_at ASC, update_time ASC): older untouched due record comes first
            db.jdbc().update("UPDATE knowledge_document_index_execution SET next_cleanup_at='2000-01-01 00:00:00' WHERE state='RECLAIMING'");
            db.jdbc().update("UPDATE knowledge_document_index_execution SET update_time='2000-01-01 00:00:01' WHERE lease_owner='unack-08'");
            db.jdbc().update("UPDATE knowledge_document_index_execution SET update_time='2025-01-01 00:00:00' WHERE lease_owner<>'unack-08'");
            var orderedDue = store.findReclaimable(8);
            assertEquals("unack-08", orderedDue.get(0).getLeaseOwner(),
                    "Record with older update_time must be prioritized ahead of recently swept records");

            // After 15-minute grace period, all 9 unacknowledged records converge deterministically to RECLAIMED
            Clock afterGrace = Clock.offset(Clock.systemDefaultZone(),
                    DocumentIndexReclaimer.UNACKNOWLEDGED_GRACE_PERIOD.plusMinutes(2));
            var reclaimerAfterGrace = new DocumentIndexReclaimer(
                    repo, store, vectors, new DocumentImportJobProperties(), afterGrace);
            reclaimerAfterGrace.reclaimPending();
            reclaimerAfterGrace.reclaimPending();

            Integer remainingReclaiming = db.jdbc().queryForObject(
                    "SELECT COUNT(*) FROM knowledge_document_index_execution WHERE state='RECLAIMING'",
                    Integer.class);
            assertEquals(0, remainingReclaiming, "All unacknowledged records must converge to RECLAIMED after grace window");
        }
    }

    private static KnowledgeQueryTestDatabase database() throws Exception {
        var db = new KnowledgeQueryTestDatabase(
                List.of("knowledge_document_import_job", "knowledge_document_index_execution",
                        "knowledge_base", "knowledge_file_info", "knowledge_chunk"),
                DocumentImportJobRepository.class,
                DocumentIndexExecutionRepository.class,
                KnowledgeBaseRepository.class,
                FileInfoRepository.class,
                ChunkRepository.class);
        db.jdbc().update("INSERT INTO knowledge_base(id,name,code,vector_collection_name) VALUES (7,'target','kb','kb')");
        return db;
    }

    private static DocumentIndexExecutionRepository executions(KnowledgeQueryTestDatabase db) {
        return db.mapper(DocumentIndexExecutionRepository.class);
    }

    private static DocumentIndexExecutionStore store(KnowledgeQueryTestDatabase db) {
        return new DocumentIndexExecutionStore(
                db.mapper(DocumentImportJobRepository.class),
                db.mapper(DocumentIndexExecutionRepository.class),
                db.mapper(KnowledgeBaseRepository.class),
                db.mapper(FileInfoRepository.class),
                db.mapper(ChunkRepository.class),
                new DataSourceTransactionManager(db.jdbc().getDataSource()));
    }

    private static PipelineContext standaloneContext(String executionId, String fileId, int count) {
        var c = new PipelineContext();
        c.setIndexExecutionId(executionId);
        c.setIndexOperation("WORKFLOW_UPSERT");
        c.setFileId(fileId);
        c.setKnowledgeBaseCode("kb");
        c.setKnowledgeBaseId(7L);
        c.setVectorCollectionName("kb");
        c.setChunks(Collections.nCopies(count, "正文"));
        c.setVectors(Collections.nCopies(count, List.of(1.0f, 0.0f)));
        return c;
    }

    private static void makeDue(KnowledgeQueryTestDatabase db, String leaseOwner) {
        db.jdbc().update("UPDATE knowledge_document_index_execution SET next_cleanup_at='2000-01-01 00:00:00' WHERE lease_owner=?",
                leaseOwner);
    }

    private static VectorService deleting(Set<String> remote) {
        var vectors = mock(VectorService.class);
        doAnswer(call -> {
            remote.remove(call.getArgument(1));
            return null;
        }).when(vectors).deleteById(anyString(), anyString());
        return vectors;
    }
}
