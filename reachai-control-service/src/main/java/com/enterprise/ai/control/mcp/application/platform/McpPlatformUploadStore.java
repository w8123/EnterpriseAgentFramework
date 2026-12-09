package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.mcp.infrastructure.persistence.McpPlatformUploadEntity;
import com.enterprise.ai.control.mcp.infrastructure.persistence.McpPlatformUploadMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Files a platform AI connection sends out of band, because the MCP body cap keeps them out of tool arguments. An
 * upload belongs to the connection that sent it, expires after an hour and is consumed by the one tool call that uses
 * it; tools that only inspect it leave it in place.
 *
 * <p>When {@link McpPlatformUploadMapper} is available, uploads are stored in Control-owned
 * {@code control_mcp_platform_upload} so multi-instance Control clusters share uploads across
 * replicas and enforce atomic single-use consumption. When no mapper is wired or the table has
 * not yet been migrated, the store logs a single warning and falls back cleanly to local disk.
 */
@Service
public class McpPlatformUploadStore {

    private static final Logger log = LoggerFactory.getLogger(McpPlatformUploadStore.class);

    public static final long MAX_BYTES = 20L * 1024 * 1024;
    private static final int MAX_PENDING_PER_CONNECTION = 5;
    private static final long TTL_SECONDS = 3600;
    private static final int CLEANUP_BATCH_LIMIT = 64;

    private final Map<String, Upload> uploads = new ConcurrentHashMap<>();
    private final AtomicBoolean persistenceFallbackWarned = new AtomicBoolean(false);
    private final Path directory;
    private final Clock clock;
    private volatile McpPlatformUploadMapper uploadMapper;

    public McpPlatformUploadStore() {
        this(Path.of(System.getProperty("java.io.tmpdir"), "reachai-platform-ai-uploads"), Clock.systemUTC(), null);
    }

    McpPlatformUploadStore(Path directory, Clock clock) {
        this(directory, clock, null);
    }

    McpPlatformUploadStore(Path directory, Clock clock, McpPlatformUploadMapper uploadMapper) {
        this.directory = directory;
        this.clock = clock;
        this.uploadMapper = uploadMapper;
    }

    @Autowired(required = false)
    void setUploadMapper(McpPlatformUploadMapper uploadMapper) {
        this.uploadMapper = uploadMapper;
    }

    public record Upload(String uploadId, long connectionId, String fileName, long size, String sha256, Instant expiresAt, Path path) {
        public Map<String, Object> view() {
            return Map.of("uploadId", uploadId, "fileName", fileName, "size", size, "sha256", sha256, "expiresAt", expiresAt.toString());
        }
    }

    public Upload put(ConnectionIdentity owner, String fileName, InputStream content) {
        String name = safeName(fileName);
        Instant now = nowMicros();
        McpPlatformUploadMapper mapper = this.uploadMapper;
        if (mapper != null) {
            boolean dbAvailable = false;
            LocalDateTime nowUtc = toUtc(now);
            try {
                mapper.deleteExpiredBefore(nowUtc, CLEANUP_BATCH_LIMIT);
                if (mapper.countActiveByConnection(owner.connectionId(), nowUtc) >= MAX_PENDING_PER_CONNECTION) {
                    throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "too many pending uploads");
                }
                dbAvailable = true;
            } catch (DataAccessException ex) {
                warnPersistenceFallbackOnce(ex);
            }
            if (dbAvailable) {
                return putDatabaseWithFallback(mapper, owner, name, content, now);
            }
        }
        return putLocal(owner, name, content, now);
    }

    /** The upload's bytes, only for the connection that sent it; with consume the upload is removed first, so it runs once. */
    public byte[] read(ConnectionIdentity owner, String uploadId, boolean consume) {
        if (uploadId == null || uploadId.isBlank()) {
            throw notFound();
        }
        McpPlatformUploadMapper mapper = this.uploadMapper;
        if (mapper != null) {
            LocalDateTime nowUtc = toUtc(nowMicros());
            try {
                McpPlatformUploadEntity row = mapper.selectActiveWithContent(uploadId, owner.connectionId(), nowUtc);
                if (row != null) {
                    if (consume && mapper.consumeActive(uploadId, owner.connectionId(), nowUtc) != 1) {
                        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "upload already used");
                    }
                    return row.getContentBytes() == null ? new byte[0] : row.getContentBytes();
                }
            } catch (DataAccessException ex) {
                warnPersistenceFallbackOnce(ex);
            }
        }
        return readLocal(owner, uploadId, consume);
    }

    public Upload describe(ConnectionIdentity owner, String uploadId) {
        if (uploadId == null || uploadId.isBlank()) {
            throw notFound();
        }
        McpPlatformUploadMapper mapper = this.uploadMapper;
        if (mapper != null) {
            try {
                McpPlatformUploadEntity row = mapper.selectActiveMetadata(
                        uploadId, owner.connectionId(), toUtc(nowMicros()));
                if (row != null) {
                    return toUpload(row);
                }
            } catch (DataAccessException ex) {
                warnPersistenceFallbackOnce(ex);
            }
        }
        return describeLocal(owner, uploadId);
    }

    boolean isPersistenceFallbackWarned() {
        return persistenceFallbackWarned.get();
    }

    private Upload putDatabaseWithFallback(McpPlatformUploadMapper mapper,
                                           ConnectionIdentity owner,
                                           String name,
                                           InputStream content,
                                           Instant now) {
        String id = newUploadId();
        byte[] payloadBytes;
        String sha256;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            ByteArrayOutputStream bufferOut = new ByteArrayOutputStream(64 * 1024);
            long size = 0;
            byte[] chunk = new byte[64 * 1024];
            int read;
            while ((read = content.read(chunk)) != -1) {
                size += read;
                if (size > MAX_BYTES) {
                    throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "upload exceeds 20MB");
                }
                digest.update(chunk, 0, read);
                bufferOut.write(chunk, 0, read);
            }
            if (size == 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "upload is empty");
            }
            payloadBytes = bufferOut.toByteArray();
            sha256 = HexFormat.of().formatHex(digest.digest());
        } catch (ResponseStatusException refused) {
            throw refused;
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "upload could not be stored");
        }

        Instant expiresAt = now.plusSeconds(TTL_SECONDS);
        McpPlatformUploadEntity entity = new McpPlatformUploadEntity();
        entity.setUploadId(id);
        entity.setConnectionId(owner.connectionId());
        entity.setUserId(ownerUserId(owner));
        entity.setFileName(name);
        entity.setSizeBytes((long) payloadBytes.length);
        entity.setSha256(sha256);
        entity.setContentBytes(payloadBytes);
        entity.setCreatedAt(toUtc(now));
        entity.setExpiresAt(toUtc(expiresAt));
        try {
            mapper.insert(entity);
            return new Upload(id, owner.connectionId(), name, payloadBytes.length, sha256, expiresAt, null);
        } catch (DataAccessException ex) {
            warnPersistenceFallbackOnce(ex);
            return storeBufferedBytesLocally(owner, id, name, payloadBytes, sha256, now, expiresAt);
        }
    }

    private Upload storeBufferedBytesLocally(ConnectionIdentity owner,
                                             String id,
                                             String name,
                                             byte[] payloadBytes,
                                             String sha256,
                                             Instant now,
                                             Instant expiresAt) {
        evictExpired(now);
        ensureLocalPendingCapacity(owner);
        Path target = directory.resolve(id);
        try {
            Files.createDirectories(directory);
            Files.write(target, payloadBytes);
            Upload upload = new Upload(id, owner.connectionId(), name, payloadBytes.length, sha256, expiresAt, target);
            uploads.put(id, upload);
            return upload;
        } catch (IOException failure) {
            delete(target);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "upload could not be stored");
        }
    }

    private Upload putLocal(ConnectionIdentity owner, String name, InputStream content, Instant now) {
        evictExpired(now);
        ensureLocalPendingCapacity(owner);
        String id = newUploadId();
        Path target = directory.resolve(id);
        try {
            Files.createDirectories(directory);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long size = 0;
            try (OutputStream out = new DigestOutputStream(Files.newOutputStream(target), digest)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = content.read(buffer)) != -1) {
                    size += read;
                    if (size > MAX_BYTES) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "upload exceeds 20MB");
                    out.write(buffer, 0, read);
                }
            }
            if (size == 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "upload is empty");
            Upload upload = new Upload(id, owner.connectionId(), name, size, HexFormat.of().formatHex(digest.digest()),
                    now.plusSeconds(TTL_SECONDS), target);
            uploads.put(id, upload);
            return upload;
        } catch (ResponseStatusException refused) {
            delete(target);
            throw refused;
        } catch (IOException | NoSuchAlgorithmException failure) {
            delete(target);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "upload could not be stored");
        }
    }

    private byte[] readLocal(ConnectionIdentity owner, String uploadId, boolean consume) {
        Upload upload = uploads.get(uploadId);
        if (upload == null || upload.connectionId() != owner.connectionId() || nowMicros().isAfter(upload.expiresAt())) {
            throw notFound();
        }
        if (consume && !uploads.remove(uploadId, upload)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "upload already used");
        }
        try {
            return Files.readAllBytes(upload.path());
        } catch (IOException failure) {
            throw notFound();
        } finally {
            if (consume) {
                delete(upload.path());
            }
        }
    }

    private Upload describeLocal(ConnectionIdentity owner, String uploadId) {
        Upload upload = uploads.get(uploadId);
        if (upload == null || upload.connectionId() != owner.connectionId() || nowMicros().isAfter(upload.expiresAt())) {
            throw notFound();
        }
        return upload;
    }

    private void ensureLocalPendingCapacity(ConnectionIdentity owner) {
        if (uploads.values().stream().filter(upload -> upload.connectionId() == owner.connectionId()).count() >= MAX_PENDING_PER_CONNECTION) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "too many pending uploads");
        }
    }

    private void evictExpired(Instant now) {
        uploads.values().removeIf(upload -> {
            if (!now.isAfter(upload.expiresAt())) return false;
            delete(upload.path());
            return true;
        });
    }

    private void warnPersistenceFallbackOnce(DataAccessException ex) {
        if (persistenceFallbackWarned.compareAndSet(false, true)) {
            log.warn("control_mcp_platform_upload persistence unavailable; falling back to local disk ({})",
                    ex.getClass().getSimpleName());
        }
    }

    private Instant nowMicros() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static Upload toUpload(McpPlatformUploadEntity row) {
        return new Upload(
                row.getUploadId(),
                row.getConnectionId(),
                row.getFileName(),
                row.getSizeBytes() == null ? 0L : row.getSizeBytes(),
                row.getSha256(),
                fromUtc(row.getExpiresAt()),
                null);
    }

    private static Long ownerUserId(ConnectionIdentity owner) {
        if (owner == null || owner.session() == null || owner.session().user() == null) {
            return null;
        }
        return owner.session().user().getId();
    }

    private static LocalDateTime toUtc(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }

    private static Instant fromUtc(LocalDateTime dateTime) {
        return dateTime.toInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    private static String newUploadId() {
        return "upl_" + UUID.randomUUID().toString().replace("-", "");
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "upload not found or expired");
    }

    private static String safeName(String fileName) {
        String name = fileName == null ? "" : fileName.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).trim();
        if (name.isEmpty() || name.length() > 200 || name.chars().anyMatch(Character::isISOControl)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "a file name is required");
        }
        return name;
    }

    private static void delete(Path path) {
        if (path == null) return;
        try { Files.deleteIfExists(path); } catch (IOException ignored) { }
    }
}
