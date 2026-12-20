package com.enterprise.ai.internal;

import com.enterprise.ai.pipeline.document.artifact.DocumentArtifactBackend;
import com.enterprise.ai.pipeline.document.artifact.DocumentArtifactException;
import com.enterprise.ai.pipeline.document.artifact.DocumentArtifactLifecycleStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Stores and resolves workflow-scoped ephemeral files via Knowledge's {@link DocumentArtifactBackend}
 * (supporting both local filesystem and S3/MinIO object storage) with a 24-hour TTL.
 */
@Service
public class WorkflowEphemeralFileService {

    public static final int MAX_FILE_BYTES = 12 * 1024 * 1024;
    public static final String FILE_REF_PREFIX = "reachai-file://";
    static final Duration DEFAULT_TTL = Duration.ofHours(24);
    private static final String WORKFLOW_ID_PATTERN = "[A-Za-z0-9._:-]{1,96}";
    private static final String FILE_ID_PATTERN = "wff_[a-f0-9]{32}";

    private final DocumentArtifactBackend artifactBackend;
    private final DocumentArtifactLifecycleStore lifecycleStore;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final SecureRandom secureRandom = new SecureRandom();

    @org.springframework.beans.factory.annotation.Autowired
    public WorkflowEphemeralFileService(DocumentArtifactBackend artifactBackend,
                                        DocumentArtifactLifecycleStore lifecycleStore,
                                        ObjectMapper objectMapper) {
        this(artifactBackend, lifecycleStore, objectMapper, Clock.systemUTC());
    }

    public WorkflowEphemeralFileService(DocumentArtifactBackend artifactBackend, ObjectMapper objectMapper) {
        this(artifactBackend, null, objectMapper, Clock.systemUTC());
    }

    WorkflowEphemeralFileService(DocumentArtifactBackend artifactBackend, ObjectMapper objectMapper, Clock clock) {
        this(artifactBackend, null, objectMapper, clock);
    }

    WorkflowEphemeralFileService(DocumentArtifactBackend artifactBackend,
                                 DocumentArtifactLifecycleStore lifecycleStore,
                                 ObjectMapper objectMapper,
                                 Clock clock) {
        this.artifactBackend = artifactBackend;
        this.lifecycleStore = lifecycleStore;
        this.objectMapper = objectMapper;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public UploadedFileView upload(String workflowId, String fileName, String contentType, byte[] bytes) {
        String wfId = requireWorkflowId(workflowId);
        if (bytes == null || bytes.length == 0) {
            throw new IllegalArgumentException("上传文件内容不能为空");
        }
        if (bytes.length > MAX_FILE_BYTES) {
            throw new IllegalArgumentException("上传文件超过 12MB 上限");
        }
        String safeMime = sanitizeContentType(contentType);
        String safeFileName = sanitizeFileName(fileName, safeMime);
        String fileId = newFileId();
        Instant now = clock.instant();
        Instant expiresAt = now.plus(DEFAULT_TTL);

        String blobKey = blobKey(wfId, fileId);
        String metaKey = metaKey(wfId, fileId);
        String storageId = artifactBackend.storageId();

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("fileId", fileId);
        meta.put("workflowId", wfId);
        meta.put("fileName", safeFileName);
        meta.put("contentType", safeMime);
        meta.put("sizeBytes", bytes.length);
        meta.put("createdAt", now.toString());
        meta.put("expiresAt", expiresAt.toString());

        if (lifecycleStore != null) {
            lifecycleStore.registerEphemeral(storageId, blobKey);
            lifecycleStore.registerEphemeral(storageId, metaKey);
        }

        try {
            byte[] metaBytes = objectMapper.writeValueAsBytes(meta);
            artifactBackend.put(blobKey, new ByteArrayInputStream(bytes), bytes.length, safeMime);
            artifactBackend.put(metaKey, new ByteArrayInputStream(metaBytes), metaBytes.length, "application/json");
            if (lifecycleStore != null) {
                lifecycleStore.acknowledgeEphemeral(storageId, blobKey);
                lifecycleStore.acknowledgeEphemeral(storageId, metaKey);
            }
        } catch (Exception ex) {
            try {
                artifactBackend.delete(blobKey);
                artifactBackend.delete(metaKey);
            } catch (Exception ignored) {
                // Best effort cleanup; durable lifecycle sweep will reclaim any remaining object.
            }
            if (lifecycleStore != null) {
                try {
                    lifecycleStore.scheduleImmediateCleanup(storageId, blobKey);
                    lifecycleStore.scheduleImmediateCleanup(storageId, metaKey);
                } catch (RuntimeException cleanupEx) {
                    ex.addSuppressed(cleanupEx);
                }
            }
            throw new IllegalStateException("写入临时文件存储失败：" + ex.getMessage(), ex);
        }

        return new UploadedFileView(
                fileId,
                FILE_REF_PREFIX + fileId,
                safeFileName,
                safeMime,
                bytes.length,
                expiresAt.toString());
    }

    @SuppressWarnings("unchecked")
    public ResolvedFileView resolve(String workflowId, String fileId) {
        String wfId = requireWorkflowId(workflowId);
        String id = requireFileId(fileId);
        String metaKey = metaKey(wfId, id);
        String blobKey = blobKey(wfId, id);

        Map<String, Object> meta;
        try (InputStream in = artifactBackend.open(metaKey)) {
            meta = objectMapper.readValue(in, Map.class);
        } catch (DocumentArtifactException ex) {
            throw new IllegalArgumentException("未找到临时文件或无权访问：" + id);
        } catch (Exception ex) {
            throw new IllegalArgumentException("读取临时文件元数据失败：" + id);
        }

        String ownerWorkflow = meta == null ? null : String.valueOf(meta.get("workflowId"));
        if (!wfId.equals(ownerWorkflow)) {
            throw new IllegalArgumentException("临时文件不属于当前工作流：" + id);
        }
        String expiresAtRaw = meta.get("expiresAt") == null ? null : String.valueOf(meta.get("expiresAt"));
        if (StringUtils.hasText(expiresAtRaw)) {
            Instant expiresAt = Instant.parse(expiresAtRaw);
            if (clock.instant().isAfter(expiresAt)) {
                deleteQuietly(blobKey);
                deleteQuietly(metaKey);
                throw new IllegalArgumentException("临时文件已过期，请重新上传：" + id);
            }
        }

        byte[] content;
        try (InputStream in = artifactBackend.open(blobKey)) {
            content = in.readNBytes(MAX_FILE_BYTES + 1);
        } catch (Exception ex) {
            throw new IllegalArgumentException("读取临时文件内容失败：" + id);
        }
        if (content.length > MAX_FILE_BYTES) {
            throw new IllegalArgumentException("临时文件超出大小上限：" + id);
        }

        String contentType = sanitizeContentType(meta.get("contentType") == null ? null : String.valueOf(meta.get("contentType")));
        String fileName = sanitizeFileName(meta.get("fileName") == null ? null : String.valueOf(meta.get("fileName")), contentType);
        String base64 = Base64.getEncoder().encodeToString(content);
        String dataUri = "data:" + contentType + ";base64," + base64;
        return new ResolvedFileView(id, fileName, contentType, content.length, base64, dataUri);
    }

    public void delete(String workflowId, String fileId) {
        String wfId = requireWorkflowId(workflowId);
        String id = requireFileId(fileId);
        deleteQuietly(blobKey(wfId, id));
        deleteQuietly(metaKey(wfId, id));
    }

    private void deleteQuietly(String key) {
        boolean deleted = false;
        try {
            artifactBackend.delete(key);
            deleted = true;
        } catch (Exception ignored) {
            // Best-effort delete; schedule immediate reclaimer retry if lifecycle is active.
        }
        if (lifecycleStore != null) {
            try {
                String storageId = artifactBackend.storageId();
                if (deleted) {
                    lifecycleStore.markReclaimed(storageId, key);
                } else {
                    lifecycleStore.scheduleImmediateCleanup(storageId, key);
                }
            } catch (RuntimeException ignored) {
                // Lifecycle row remains scheduled for TTL cleanup.
            }
        }
    }

    private String newFileId() {
        byte[] bytes = new byte[16];
        secureRandom.nextBytes(bytes);
        return "wff_" + HexFormat.of().formatHex(bytes);
    }

    private static String blobKey(String workflowId, String fileId) {
        return "workflow-files/" + sha256(workflowId) + "/" + fileId + "/blob";
    }

    private static String metaKey(String workflowId, String fileId) {
        return "workflow-files/" + sha256(workflowId) + "/" + fileId + "/meta.json";
    }

    private static String requireWorkflowId(String workflowId) {
        if (!StringUtils.hasText(workflowId) || !workflowId.trim().matches(WORKFLOW_ID_PATTERN)) {
            throw new IllegalArgumentException("无效的 workflowId");
        }
        return workflowId.trim();
    }

    private static String requireFileId(String fileId) {
        if (!StringUtils.hasText(fileId)) {
            throw new IllegalArgumentException("fileId 不能为空");
        }
        String trimmed = fileId.trim();
        if (trimmed.startsWith(FILE_REF_PREFIX)) {
            trimmed = trimmed.substring(FILE_REF_PREFIX.length());
        }
        if (!trimmed.matches(FILE_ID_PATTERN)) {
            throw new IllegalArgumentException("无效的 fileId 格式");
        }
        return trimmed;
    }

    private static String sanitizeContentType(String raw) {
        if (!StringUtils.hasText(raw)) return "application/octet-stream";
        String cleaned = raw.trim().toLowerCase(Locale.ROOT);
        int semi = cleaned.indexOf(';');
        if (semi >= 0) cleaned = cleaned.substring(0, semi).trim();
        if (!cleaned.matches("[a-z0-9.+-]+/[a-z0-9.+-]+")) {
            return "application/octet-stream";
        }
        return cleaned;
    }

    private static String sanitizeFileName(String raw, String contentType) {
        if (StringUtils.hasText(raw)) {
            String trimmed = raw.trim();
            int slash = Math.max(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'));
            String base = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
            base = base.replaceAll("[\\r\\n\\t\"\\\\]", "_");
            if (base.length() > 160) base = base.substring(base.length() - 160);
            if (StringUtils.hasText(base) && !base.equals(".") && !base.equals("..")) {
                return base;
            }
        }
        return KnowledgeDocumentParseInternalController.resolveFileName(null, contentType);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    public record UploadedFileView(
            String fileId,
            String fileRef,
            String fileName,
            String contentType,
            long sizeBytes,
            String expiresAt) {
    }

    public record ResolvedFileView(
            String fileId,
            String fileName,
            String contentType,
            long sizeBytes,
            String base64,
            String dataUri) {
    }
}
