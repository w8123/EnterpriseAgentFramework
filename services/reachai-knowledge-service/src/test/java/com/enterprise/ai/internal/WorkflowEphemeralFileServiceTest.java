package com.enterprise.ai.internal;

import com.enterprise.ai.pipeline.document.artifact.DocumentArtifactBackend;
import com.enterprise.ai.pipeline.document.artifact.DocumentArtifactException;
import com.enterprise.ai.pipeline.document.artifact.DocumentArtifactLifecycleStore;
import com.enterprise.ai.pipeline.document.artifact.DocumentArtifactProperties;
import com.enterprise.ai.pipeline.document.artifact.DocumentArtifactReclaimer;
import com.enterprise.ai.pipeline.document.artifact.LocalDocumentArtifactStore;
import com.enterprise.ai.repository.DocumentArtifactLifecycleRepository;
import com.enterprise.ai.repository.DocumentImportJobRepository;
import com.enterprise.ai.repository.FileInfoRepository;
import com.enterprise.ai.support.KnowledgeQueryTestDatabase;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkflowEphemeralFileServiceTest {

    private static final class InMemoryArtifactBackend implements DocumentArtifactBackend {
        private final Map<String, byte[]> store = new ConcurrentHashMap<>();

        @Override
        public String storageId() {
            return "a".repeat(64);
        }

        @Override
        public void put(String objectKey, InputStream content, long contentLength, String contentType) {
            try {
                store.put(objectKey, content.readAllBytes());
            } catch (Exception ex) {
                throw new DocumentArtifactException("put failed", ex);
            }
        }

        @Override
        public InputStream open(String objectKey) {
            byte[] data = store.get(objectKey);
            if (data == null) throw new DocumentArtifactException("not found: " + objectKey);
            return new ByteArrayInputStream(data);
        }

        @Override
        public void delete(String objectKey) {
            store.remove(objectKey);
        }
    }

    @Test
    void uploadsResolvesIsolatesWorkflowsAndEnforcesTtl() {
        InMemoryArtifactBackend backend = new InMemoryArtifactBackend();
        var lifecycle = org.mockito.Mockito.mock(DocumentArtifactLifecycleStore.class);
        ObjectMapper mapper = new ObjectMapper();
        Instant t0 = Instant.parse("2026-12-06T00:00:00Z");
        WorkflowEphemeralFileService service = new WorkflowEphemeralFileService(
                backend, lifecycle, mapper, Clock.fixed(t0, ZoneOffset.UTC));

        byte[] pdfBytes = "%PDF-1.7 sample".getBytes(StandardCharsets.UTF_8);
        var uploaded = service.upload("wf_1", "contract.pdf", "application/pdf", pdfBytes);
        org.mockito.Mockito.verify(lifecycle, org.mockito.Mockito.times(2)).registerEphemeral(
                org.mockito.ArgumentMatchers.eq(backend.storageId()), org.mockito.ArgumentMatchers.anyString());
        org.mockito.Mockito.verify(lifecycle, org.mockito.Mockito.times(2)).acknowledgeEphemeral(
                org.mockito.ArgumentMatchers.eq(backend.storageId()), org.mockito.ArgumentMatchers.anyString());
        assertTrue(uploaded.fileId().startsWith("wff_"));
        assertEquals("reachai-file://" + uploaded.fileId(), uploaded.fileRef());
        assertEquals("contract.pdf", uploaded.fileName());

        var resolved = service.resolve("wf_1", uploaded.fileRef());
        assertEquals("contract.pdf", resolved.fileName());
        assertEquals("application/pdf", resolved.contentType());
        assertTrue(resolved.dataUri().startsWith("data:application/pdf;base64,"));

        // Another workflow cannot read wf_1's file
        assertThrows(IllegalArgumentException.class, () -> service.resolve("wf_other", uploaded.fileId()));

        // After 24h TTL, file is rejected as expired
        WorkflowEphemeralFileService expiredService = new WorkflowEphemeralFileService(
                backend, lifecycle, mapper, Clock.fixed(t0.plusSeconds(25 * 3600), ZoneOffset.UTC));
        IllegalArgumentException expired = assertThrows(
                IllegalArgumentException.class, () -> expiredService.resolve("wf_1", uploaded.fileId()));
        assertTrue(expired.getMessage().contains("已过期"));
    }

    @Test
    void registers24hLifecycleRowsPurgesViaReclaimerAndMarksReclaimedOnExplicitDelete(@TempDir Path tempRoot)
            throws Exception {
        try (var db = new KnowledgeQueryTestDatabase(
                List.of("knowledge_document_artifact_lifecycle", "knowledge_file_info", "knowledge_document_import_job"),
                DocumentArtifactLifecycleRepository.class, FileInfoRepository.class, DocumentImportJobRepository.class)) {
            var txManager = new DataSourceTransactionManager(db.jdbc().getDataSource());
            var lifecycleRepo = db.mapper(DocumentArtifactLifecycleRepository.class);
            var lifecycleStore = new DocumentArtifactLifecycleStore(
                    lifecycleRepo,
                    db.mapper(DocumentImportJobRepository.class),
                    db.mapper(FileInfoRepository.class),
                    txManager);

            var props = new DocumentArtifactProperties();
            props.setLocalRoot(tempRoot.toString());
            try (var springCtx = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
                springCtx.registerBean(DocumentArtifactProperties.class, () -> props);
                springCtx.register(LocalDocumentArtifactStore.class);
                springCtx.refresh();
                var localBackend = springCtx.getBean(LocalDocumentArtifactStore.class);
                var reclaimer = new DocumentArtifactReclaimer(localBackend, lifecycleRepo, lifecycleStore);
                var service = new WorkflowEphemeralFileService(localBackend, lifecycleStore, new ObjectMapper());

                byte[] pdfBytes = "%PDF-1.7 ephemeral".getBytes(StandardCharsets.UTF_8);
                var first = service.upload("wf_ttl", "report.pdf", "application/pdf", pdfBytes);

                assertEquals(2, db.jdbc().queryForObject(
                        "SELECT COUNT(*) FROM knowledge_document_artifact_lifecycle WHERE state='RECLAIMING' AND write_acknowledged=1",
                        Integer.class));
                // Before 24h TTL, reclaimer leaves active temporary files untouched
                reclaimer.reclaimPending();
                assertEquals("report.pdf", service.resolve("wf_ttl", first.fileRef()).fileName());

                // Simulate 24h TTL elapsed in DB
                db.jdbc().update("UPDATE knowledge_document_artifact_lifecycle SET next_cleanup_at = '2000-01-01 00:00:00'");
                reclaimer.reclaimPending();
                assertEquals(2, db.jdbc().queryForObject(
                        "SELECT COUNT(*) FROM knowledge_document_artifact_lifecycle WHERE state='RECLAIMED'",
                        Integer.class));
                assertThrows(IllegalArgumentException.class, () -> service.resolve("wf_ttl", first.fileRef()));

                // Explicit delete immediately transitions lifecycle rows to RECLAIMED
                var second = service.upload("wf_ttl", "temp2.pdf", "application/pdf", pdfBytes);
                service.delete("wf_ttl", second.fileId());
                assertEquals(4, db.jdbc().queryForObject(
                        "SELECT COUNT(*) FROM knowledge_document_artifact_lifecycle WHERE state='RECLAIMED'",
                        Integer.class));
                assertThrows(IllegalArgumentException.class, () -> service.resolve("wf_ttl", second.fileId()));
            }
        }
    }
}
