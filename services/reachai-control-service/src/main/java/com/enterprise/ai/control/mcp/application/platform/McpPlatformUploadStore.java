package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.mcp.infrastructure.persistence.McpPlatformUploadEntity;
import com.enterprise.ai.control.mcp.infrastructure.persistence.McpPlatformUploadMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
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

/**
 * Files a platform AI connection sends out of band, because the MCP body cap keeps them out of tool arguments. An
 * upload belongs to the connection that sent it, expires after an hour and is consumed by the one tool call that uses
 * it; tools that only inspect it leave it in place.
 * Control replicas share one persistence layer for upload ownership, expiry and atomic consumption.
 */
@Service
public class McpPlatformUploadStore {

    public static final long MAX_BYTES = 20L * 1024 * 1024;
    private static final int MAX_PENDING_PER_CONNECTION = 5;
    private static final long TTL_SECONDS = 3600;
    private static final int CLEANUP_BATCH_LIMIT = 64;

    private final Clock clock;
    private final McpPlatformUploadMapper mapper;

    @Autowired
    public McpPlatformUploadStore(McpPlatformUploadMapper mapper) {
        this(mapper, Clock.systemUTC());
    }

    McpPlatformUploadStore(McpPlatformUploadMapper mapper, Clock clock) {
        this.mapper = mapper;
        this.clock = clock;
    }

    public record Upload(String uploadId, long connectionId, String fileName, long size, String sha256, Instant expiresAt) {
        public Map<String, Object> view() {
            return Map.of("uploadId", uploadId, "fileName", fileName, "size", size, "sha256", sha256, "expiresAt", expiresAt.toString());
        }
    }

    public Upload put(ConnectionIdentity owner, String fileName, InputStream content) {
        String name = safeName(fileName);
        Instant now = nowMicros();
        LocalDateTime nowUtc = toUtc(now);
        try {
            mapper.deleteExpiredBefore(nowUtc, CLEANUP_BATCH_LIMIT);
            if (mapper.countActiveByConnection(owner.connectionId(), nowUtc) >= MAX_PENDING_PER_CONNECTION) {
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "too many pending uploads");
            }
            return store(owner, name, content, now);
        } catch (DataAccessException failure) {
            throw unavailable();
        }
    }

    /** The upload's bytes, only for the connection that sent it; with consume the upload is removed first, so it runs once. */
    public byte[] read(ConnectionIdentity owner, String uploadId, boolean consume) {
        if (uploadId == null || uploadId.isBlank()) {
            throw notFound();
        }
        LocalDateTime nowUtc = toUtc(nowMicros());
        try {
            McpPlatformUploadEntity row = mapper.selectActiveWithContent(uploadId, owner.connectionId(), nowUtc);
            if (row == null) throw notFound();
            byte[] content = row.getContentBytes();
            if (content == null || content.length == 0 || row.getSizeBytes() == null || row.getSizeBytes() != content.length) {
                throw unavailable();
            }
            if (consume && mapper.consumeActive(uploadId, owner.connectionId(), nowUtc) != 1) {
                throw notFound();
            }
            return content;
        } catch (DataAccessException failure) {
            throw unavailable();
        }
    }

    public Upload describe(ConnectionIdentity owner, String uploadId) {
        if (uploadId == null || uploadId.isBlank()) {
            throw notFound();
        }
        try {
            McpPlatformUploadEntity row = mapper.selectActiveMetadata(uploadId, owner.connectionId(), toUtc(nowMicros()));
            if (row == null) throw notFound();
            return toUpload(row);
        } catch (DataAccessException failure) {
            throw unavailable();
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "upload storage unavailable");
    }

    private Upload store(ConnectionIdentity owner, String name, InputStream content, Instant now) {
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
        if (mapper.insert(entity) != 1) throw unavailable();
        return new Upload(id, owner.connectionId(), name, payloadBytes.length, sha256, expiresAt);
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
                fromUtc(row.getExpiresAt()));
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
}
