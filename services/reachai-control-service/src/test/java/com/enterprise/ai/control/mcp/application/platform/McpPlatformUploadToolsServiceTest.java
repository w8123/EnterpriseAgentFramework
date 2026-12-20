package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.mcp.application.port.McpPlatformKnowledgeImportPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformSkillPackagePort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class McpPlatformUploadToolsServiceTest {
    @TempDir Path directory;
    private final McpPlatformKnowledgeImportPort imports = mock(McpPlatformKnowledgeImportPort.class);
    private final McpPlatformSkillPackagePort skills = mock(McpPlatformSkillPackagePort.class);
    private final PlatformAiConnectionService.ConnectionIdentity actor = identity(19L);

    @Test void uploadsBelongToTheirConnectionAndAreUsedOnce() {
        var store = new McpPlatformUploadStore(directory, Clock.systemUTC());
        var tools = new McpPlatformUploadToolsService(store, imports, skills);
        var upload = store.put(actor, "../手册.pdf", new ByteArrayInputStream("pdf".getBytes(StandardCharsets.UTF_8)));
        assertEquals("手册.pdf", upload.fileName());
        assertEquals(404, tools.describe(identity(20L), upload.uploadId()).getStatusCode().value());

        doReturn(ResponseEntity.ok(Map.of("jobId", "dij_1"))).when(imports)
                .submit(eq(actor.session()), eq("手册.pdf"), any(), eq("kb-orders"), eq("fixed_length"), eq(500), eq(50));
        assertEquals(200, tools.submitKnowledgeImport(actor, upload.uploadId(), "kb-orders", null, 500, 50).getStatusCode().value());
        assertEquals(404, tools.submitKnowledgeImport(actor, upload.uploadId(), "kb-orders", null, 500, 50).getStatusCode().value());
        verify(imports, times(1)).submit(any(), any(), any(), any(), any(), anyInt(), anyInt());
    }

    @Test void lostImportIsUnknownAndTheUploadCannotBeReplayed() {
        var store = new McpPlatformUploadStore(directory, Clock.systemUTC());
        var tools = new McpPlatformUploadToolsService(store, imports, skills);
        var upload = store.put(actor, "orders.zip", new ByteArrayInputStream(new byte[] {1, 2, 3}));
        doReturn(ResponseEntity.ok(Map.of("skills", List.of()))).when(skills).discover(any(), any());
        assertEquals(200, tools.discoverSkillPackage(actor, upload.uploadId()).getStatusCode().value());
        doThrow(new IllegalStateException("socket")).when(skills).importPackage(any(), any(), any(), any(), any(), any(), any(), any(), any());
        var lost = tools.importSkillPackage(actor, upload.uploadId(), null, null, null, "PRIVATE", null, null);
        assertEquals(202, lost.getStatusCode().value());
        assertFalse(String.valueOf(lost.getBody()).contains("socket"));
        assertEquals(404, tools.importSkillPackage(actor, upload.uploadId(), null, null, null, "PRIVATE", null, null).getStatusCode().value());
    }

    @Test void expiredOversizedAndExcessUploadsAreRefused() {
        var past = new McpPlatformUploadStore(directory, Clock.fixed(Instant.parse("2026-10-30T00:00:00Z"), ZoneOffset.UTC));
        var upload = past.put(actor, "a.txt", new ByteArrayInputStream(new byte[] {1}));
        var later = new McpPlatformUploadStore(directory, Clock.fixed(Instant.parse("2026-10-30T02:00:00Z"), ZoneOffset.UTC));
        assertThrows(ResponseStatusException.class, () -> later.read(actor, upload.uploadId(), false));
        assertEquals(404, assertThrows(ResponseStatusException.class, () -> past.read(identity(20L), upload.uploadId(), false)).getStatusCode().value());
        for (int i = 0; i < 4; i++) past.put(actor, "b.txt", new ByteArrayInputStream(new byte[] {1}));
        assertEquals(429, assertThrows(ResponseStatusException.class,
                () -> past.put(actor, "c.txt", new ByteArrayInputStream(new byte[] {1}))).getStatusCode().value());
        assertEquals(400, assertThrows(ResponseStatusException.class,
                () -> past.put(identity(21L), "empty.txt", new ByteArrayInputStream(new byte[0]))).getStatusCode().value());
        var tools = new McpPlatformUploadToolsService(past, imports, skills);
        assertEquals(400, tools.submitKnowledgeImport(actor, upload.uploadId(), "kb", "unknown", 500, 50).getStatusCode().value());
    }

    @Test void sharedMapperSharesUploadsAcrossControlInstancesAndConsumesAtomicallyOnce() {
        var rows = new java.util.concurrent.ConcurrentHashMap<String, com.enterprise.ai.control.mcp.infrastructure.persistence.McpPlatformUploadEntity>();
        var sharedMapper = mock(com.enterprise.ai.control.mcp.infrastructure.persistence.McpPlatformUploadMapper.class);
        when(sharedMapper.insert(any())).thenAnswer(inv -> {
            com.enterprise.ai.control.mcp.infrastructure.persistence.McpPlatformUploadEntity entity = inv.getArgument(0);
            rows.put(entity.getUploadId(), entity);
            return 1;
        });
        when(sharedMapper.countActiveByConnection(anyLong(), any())).thenAnswer(inv -> {
            long connId = inv.getArgument(0);
            java.time.LocalDateTime now = inv.getArgument(1);
            return rows.values().stream()
                    .filter(r -> r.getConnectionId() == connId && r.getExpiresAt().isAfter(now))
                    .count();
        });
        when(sharedMapper.selectActiveMetadata(anyString(), anyLong(), any())).thenAnswer(inv -> {
            String id = inv.getArgument(0);
            long connId = inv.getArgument(1);
            java.time.LocalDateTime now = inv.getArgument(2);
            var row = rows.get(id);
            if (row == null || row.getConnectionId() != connId || !row.getExpiresAt().isAfter(now)) return null;
            var meta = new com.enterprise.ai.control.mcp.infrastructure.persistence.McpPlatformUploadEntity();
            meta.setUploadId(row.getUploadId());
            meta.setConnectionId(row.getConnectionId());
            meta.setFileName(row.getFileName());
            meta.setSizeBytes(row.getSizeBytes());
            meta.setSha256(row.getSha256());
            meta.setExpiresAt(row.getExpiresAt());
            return meta;
        });
        when(sharedMapper.selectActiveWithContent(anyString(), anyLong(), any())).thenAnswer(inv -> {
            String id = inv.getArgument(0);
            long connId = inv.getArgument(1);
            java.time.LocalDateTime now = inv.getArgument(2);
            var row = rows.get(id);
            return (row != null && row.getConnectionId() == connId && row.getExpiresAt().isAfter(now)) ? row : null;
        });
        when(sharedMapper.consumeActive(anyString(), anyLong(), any())).thenAnswer(inv -> {
            String id = inv.getArgument(0);
            long connId = inv.getArgument(1);
            java.time.LocalDateTime now = inv.getArgument(2);
            var removed = new java.util.concurrent.atomic.AtomicInteger(0);
            rows.computeIfPresent(id, (k, row) -> {
                if (row.getConnectionId() == connId && row.getExpiresAt().isAfter(now)) {
                    removed.set(1);
                    return null;
                }
                return row;
            });
            return removed.get();
        });

        Clock clock = Clock.fixed(Instant.parse("2026-12-08T04:00:00Z"), ZoneOffset.UTC);
        var replicaA = new McpPlatformUploadStore(directory.resolve("node-a"), clock, sharedMapper);
        var replicaB = new McpPlatformUploadStore(directory.resolve("node-b"), clock, sharedMapper);

        byte[] payload = "跨节点上传包".getBytes(StandardCharsets.UTF_8);
        var uploadedOnA = replicaA.put(actor, "../跨节点.zip", new ByteArrayInputStream(payload));
        assertEquals("跨节点.zip", uploadedOnA.fileName());

        // Replica B describes and non-consumingly reads the upload uploaded on Replica A
        var describedOnB = replicaB.describe(actor, uploadedOnA.uploadId());
        assertEquals(uploadedOnA.sha256(), describedOnB.sha256());
        assertArrayEquals(payload, replicaB.read(actor, uploadedOnA.uploadId(), false));
        // Wrong connection is still isolated (404)
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> replicaB.describe(identity(99L), uploadedOnA.uploadId())).getStatusCode().value());

        // Replica B consumes once -> subsequent reads on both Replica A and Replica B return 404
        assertArrayEquals(payload, replicaB.read(actor, uploadedOnA.uploadId(), true));
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> replicaA.read(actor, uploadedOnA.uploadId(), false)).getStatusCode().value());
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> replicaB.read(actor, uploadedOnA.uploadId(), true)).getStatusCode().value());
    }

    @Test void unmigratedUploadTableFallsBackToLocalDiskWithoutLosingStream() {
        var brokenMapper = mock(com.enterprise.ai.control.mcp.infrastructure.persistence.McpPlatformUploadMapper.class);
        var dbDown = new org.springframework.dao.InvalidDataAccessResourceUsageException("Table control_mcp_platform_upload doesn't exist");
        when(brokenMapper.insert(any())).thenThrow(dbDown);
        when(brokenMapper.selectActiveMetadata(anyString(), anyLong(), any())).thenThrow(dbDown);
        when(brokenMapper.selectActiveWithContent(anyString(), anyLong(), any())).thenThrow(dbDown);

        var store = new McpPlatformUploadStore(directory.resolve("fallback"), Clock.systemUTC(), brokenMapper);
        assertFalse(store.isPersistenceFallbackWarned());
        byte[] content = "降级上传内容".getBytes(StandardCharsets.UTF_8);
        var upload = store.put(actor, "fallback.txt", new ByteArrayInputStream(content));
        assertTrue(store.isPersistenceFallbackWarned());
        assertEquals("fallback.txt", store.describe(actor, upload.uploadId()).fileName());
        assertArrayEquals(content, store.read(actor, upload.uploadId(), true));
        assertEquals(404, assertThrows(ResponseStatusException.class,
                () -> store.read(actor, upload.uploadId(), false)).getStatusCode().value());
    }

    private static PlatformAiConnectionService.ConnectionIdentity identity(long connectionId) {
        return new PlatformAiConnectionService.ConnectionIdentity(connectionId, "CODEX",
                new PlatformAuthenticatedSession(new PlatformPrincipal(42L, "operator", "操作员"), "session", null, List.of(), List.of(), List.of()));
    }
}
