package com.enterprise.ai.runtime.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class OfficeWorkspaceStore {

    private static final int MAX_SCOPE_FILES = 32;
    private static final long MAX_SCOPE_BYTES = 24L * 1024 * 1024;
    private static final int MAX_SNAPSHOT_BYTES = 36 * 1024 * 1024;
    private static final int MAX_IDENTIFIER_LENGTH = 256;
    private static final long TTL_MILLIS = Duration.ofHours(24).toMillis();
    private final ObjectMapper mapper;
    private final Path rootDirectory;
    private final OfficeSnapshotBackend backend;
    private final Clock clock;

    public record Scope(
            String tenantId,
            String userId,
            String projectCode,
            String agentId,
            String sessionId,
            long epoch) {}

    public record Artifact(
            String id,
            String name,
            long size,
            String sha256,
            String kind,
            int version,
            long createdAt,
            long expiresAt,
            String skill,
            String runId,
            List<String> inputIds) {
        public Artifact {
            inputIds = inputIds == null ? List.of() : List.copyOf(inputIds);
        }
    }

    public record Download(Artifact artifact, String contentBase64) {
        @Override public String toString() { return "Download[" + artifact.id() + "]"; }
    }

    private record Snapshot(Map<String, Integer> versions, List<Download> entries, long expiresAt) {}

    @Autowired
    OfficeWorkspaceStore(ObjectMapper mapper,
                         @Value("${reachai.runtime.skill-sandbox.workspace-root:}") String root,
                         @Value("${reachai.runtime.skill-sandbox.office-storage:local}") String type,
                         java.util.Optional<OfficeSnapshotBackend> remote) {
        this(mapper, root, Clock.systemUTC(), remote.orElse(null));
        if (!(("local".equals(type) && backend == null) || ("s3".equals(type) && backend != null))) {
            throw new IllegalArgumentException("Unsupported office storage configuration");
        }
    }

    public OfficeWorkspaceStore(ObjectMapper mapper, String root) {
        this(mapper, root, Clock.systemUTC());
    }

    OfficeWorkspaceStore(ObjectMapper mapper, String root, Clock clock) {
        this(mapper, root, clock, null);
    }

    OfficeWorkspaceStore(ObjectMapper mapper, String root, Clock clock, OfficeSnapshotBackend backend) {
        this.backend = backend;
        if (mapper == null) {
            throw new IllegalArgumentException("ObjectMapper is required");
        }
        if (clock == null) {
            throw new IllegalArgumentException("Clock is required");
        }
        this.mapper = mapper.copy();
        this.clock = clock;
        if (backend != null || root == null || root.isBlank()) {
            this.rootDirectory = null;
        } else {
            try {
                Path configuredPath = Path.of(root.trim()).toAbsolutePath().normalize().resolve("reachai-office-v1");
                Files.createDirectories(configuredPath);
                this.rootDirectory = configuredPath;
            } catch (InvalidPathException exception) {
                throw new IllegalArgumentException("Invalid workspace root path");
            } catch (IOException exception) {
                throw new IllegalStateException("Workspace storage is unavailable");
            }
        }
    }

    public synchronized List<Artifact> list(Scope scope) {
        return load(key(scope)).snapshot().entries().stream().map(Download::artifact)
                .sorted(java.util.Comparator.comparingLong(Artifact::createdAt).reversed()).toList();
    }

    public synchronized Artifact upload(Scope scope, String name, String contentBase64) {
        String target = key(scope);
        return append(target, List.of(OfficeFiles.upload(name, contentBase64)), "UPLOAD", null, null, List.of()).get(0);
    }

    public synchronized Download download(Scope scope, String fileId) {
        Download download = load(key(scope)).snapshot().entries().stream()
                .filter(item -> item.artifact().id().equals(fileId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Workspace artifact not found"));
        Artifact artifact = download.artifact();
        if (!artifact.sha256().equals(SandboxHmacSigner.sha256Hex(Base64.getDecoder().decode(download.contentBase64())))) {
            throw new IllegalStateException("Workspace artifact digest mismatch");
        }
        return download;
    }

    public synchronized void delete(Scope scope, String fileId) {
        String target = key(scope);
        update(target, snapshot -> {
            if (!snapshot.entries().removeIf(item -> item.artifact().id().equals(fileId))) {
                throw new IllegalArgumentException("Workspace artifact not found");
            }
            return null;
        });
    }

    public synchronized List<Artifact> publish(Scope scope, List<SkillSandboxExecutor.WorkspaceFile> outputs,
                                               String skill, String runId, List<String> inputIds) {
        String target = key(scope);
        OfficeFiles.validate(outputs, List.of());
        if (outputs.isEmpty()) return List.of();
        return append(target, outputs, "OUTPUT", requireIdentifier(skill, "skill"),
                requireIdentifier(runId, "runId"), List.copyOf(inputIds));
    }

    private List<Artifact> append(String target, List<SkillSandboxExecutor.WorkspaceFile> files, String kind,
                                  String skill, String runId, List<String> inputIds) {
        return update(target, snapshot -> addEntries(snapshot, files, kind, skill, runId, inputIds));
    }

    private List<Artifact> addEntries(Snapshot snapshot, List<SkillSandboxExecutor.WorkspaceFile> files, String kind,
                                      String skill, String runId, List<String> inputIds) {
        long now = clock.millis();
        long size = snapshot.entries().stream().mapToLong(entry -> entry.artifact().size()).sum();
        List<Artifact> added = new ArrayList<>();
        for (var file : files) {
            int bytes = Base64.getDecoder().decode(file.contentBase64()).length;
            size += bytes;
            if (size > MAX_SCOPE_BYTES || snapshot.entries().size() >= MAX_SCOPE_FILES) {
                throw new IllegalArgumentException("Workspace quota exceeded");
            }
            int version = snapshot.versions().merge(file.name().toLowerCase(Locale.ROOT), 1, Integer::sum);
            if (snapshot.versions().size() > 4096) throw new IllegalArgumentException("Too many file names");
            Artifact artifact = new Artifact(UUID.randomUUID().toString(), file.name(), bytes, file.sha256(),
                    kind, version, now, now + TTL_MILLIS, skill, runId, inputIds);
            snapshot.entries().add(new Download(artifact, file.contentBase64()));
            added.add(artifact);
        }
        return List.copyOf(added);
    }

    private String key(Scope scope) {
        if (backend == null && rootDirectory == null) throw new IllegalStateException("Office workspace store is disabled");
        return scopeHash(normalizeScope(scope));
    }

    private Scope normalizeScope(Scope scope) {
        if (scope == null) {
            throw new IllegalArgumentException("Scope is required");
        }
        if (scope.epoch() < 0L) {
            throw new IllegalArgumentException("Scope epoch must be non-negative");
        }
        String tenantId = requireIdentifier(scope.tenantId(), "tenantId");
        String userId = requireIdentifier(scope.userId(), "userId");
        String projectCode = requireIdentifier(scope.projectCode(), "projectCode").toUpperCase(Locale.ROOT);
        String agentId = requireIdentifier(scope.agentId(), "agentId");
        String sessionId = requireIdentifier(scope.sessionId(), "sessionId");
        return new Scope(tenantId, userId, projectCode, agentId, sessionId, scope.epoch());
    }

    private String requireIdentifier(String value, String fieldName) {
        if (value == null) {
            throw new IllegalArgumentException(fieldName + " is required");
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_IDENTIFIER_LENGTH
                || List.of(trimmed.replace('\\', '/').split("/")).contains("..")) {
            throw new IllegalArgumentException("Invalid " + fieldName);
        }
        for (int index = 0; index < trimmed.length(); index++) {
            char character = trimmed.charAt(index);
            if (character < 0x20 || character == 0x7F) {
                throw new IllegalArgumentException("Invalid characters in " + fieldName);
            }
        }
        return trimmed;
    }

    private String scopeHash(Scope scope) {
        String canonical = scope.tenantId().length() + ":" + scope.tenantId()
                + "|" + scope.userId().length() + ":" + scope.userId()
                + "|" + scope.projectCode().length() + ":" + scope.projectCode()
                + "|" + scope.agentId().length() + ":" + scope.agentId()
                + "|" + scope.sessionId().length() + ":" + scope.sessionId()
                + "|" + scope.epoch();
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable");
        }
    }

    private record Loaded(Snapshot snapshot, String version) {}

    private Loaded load(String key) {
        try {
            OfficeSnapshotBackend.Revision revision;
            if (backend != null) {
                revision = backend.read(key);
            } else {
                Path target = rootDirectory.resolve(key + ".json");
                revision = new OfficeSnapshotBackend.Revision(
                        Files.notExists(target, LinkOption.NOFOLLOW_LINKS) ? null : readBoundedBytes(target), null);
            }
            byte[] data = revision.data();
            if (data == null) return new Loaded(emptySnapshot(), revision.version());
            if (data.length > MAX_SNAPSHOT_BYTES) throw new IllegalStateException("Workspace snapshot too large");
            Snapshot stored = mapper.readValue(data, Snapshot.class);
            long now = clock.millis();
            if (stored.expiresAt() <= now) return new Loaded(emptySnapshot(), revision.version());
            stored.entries().removeIf(item -> item.artifact().expiresAt() <= now);
            return new Loaded(stored, revision.version());
        } catch (IOException failure) {
            throw new IllegalStateException("Failed to read workspace snapshot");
        }
    }

    private <T> T update(String key, java.util.function.Function<Snapshot, T> mutation) {
        for (int attempt = 0; attempt < 6; attempt++) {
            Loaded loaded = load(key);
            Snapshot current = loaded.snapshot();
            T result = mutation.apply(current);
            long expiry = current.entries().stream().mapToLong(item -> item.artifact().expiresAt())
                    .max().orElse(current.expiresAt());
            Snapshot next = new Snapshot(current.versions(), current.entries(), expiry);
            if (backend == null) {
                write(rootDirectory.resolve(key + ".json"), next);
                return result;
            }
            try {
                byte[] bytes = mapper.writeValueAsBytes(next);
                if (bytes.length > MAX_SNAPSHOT_BYTES) throw new IllegalStateException("Workspace snapshot too large");
                if (backend.compareAndSet(key, loaded.version(), bytes)) return result;
            } catch (IOException failure) {
                throw new IllegalStateException("Cannot encode office snapshot");
            }
        }
        throw new IllegalStateException("Concurrent workspace updates, please refresh");
    }

    private Snapshot emptySnapshot() {
        return new Snapshot(new LinkedHashMap<>(), new ArrayList<>(), 0L);
    }

    private byte[] readBoundedBytes(Path file) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(
                file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) {
            throw new IllegalStateException("Workspace snapshot is not a regular file");
        }
        if (attributes.size() > MAX_SNAPSHOT_BYTES) {
            throw new IllegalStateException("Workspace snapshot exceeds maximum size");
        }
        try (InputStream stream = Files.newInputStream(file)) {
            byte[] data = stream.readNBytes(MAX_SNAPSHOT_BYTES + 1);
            if (data.length > MAX_SNAPSHOT_BYTES) {
                throw new IllegalStateException("Workspace snapshot exceeds maximum size");
            }
            return data;
        }
    }

    @Scheduled(fixedDelay = 3_600_000L)
    public void cleanup() {
        if (rootDirectory == null) return;
        try (DirectoryStream<Path> paths = Files.newDirectoryStream(rootDirectory)) {
            for (Path target : paths) {
                try {
                    cleanFile(target);
                } catch (IOException | IllegalStateException failure) {
                    LOG.warn("Office snapshot cleanup failed for {}", target.getFileName());
                }
            }
        } catch (IOException failure) {
            LOG.warn("Office workspace root unavailable");
        }
    }

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(OfficeWorkspaceStore.class);

    private synchronized void cleanFile(Path target) throws IOException {
        String name = target.getFileName().toString();
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) return;
        if (name.matches("[a-f0-9]{64}-[0-9]+[.]tmp")) {
            if (Files.getLastModifiedTime(target).toMillis() < clock.millis() - 3_600_000L) Files.deleteIfExists(target);
        } else if (name.matches("[a-f0-9]{64}[.]json")) {
            Snapshot current = mapper.readValue(readBoundedBytes(target), Snapshot.class);
            long now = clock.millis();
            if (current.expiresAt() <= now) Files.deleteIfExists(target);
            else if (current.entries().removeIf(item -> item.artifact().expiresAt() <= now)) write(target, current);
        }
    }

    private void write(Path snapshotFile, Snapshot snapshot) {
        Path directory = snapshotFile.getParent();
        String prefix = snapshotFile.getFileName().toString().substring(0, 64);
        Path tempFile = null;
        try {
            Files.createDirectories(directory);
            byte[] payload = mapper.writeValueAsBytes(snapshot);
            if (payload.length > MAX_SNAPSHOT_BYTES) {
                throw new IllegalStateException("Workspace snapshot exceeds maximum size");
            }
            tempFile = Files.createTempFile(directory, prefix + "-", ".tmp");
            Files.write(tempFile, payload, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
            try {
                Files.move(
                        tempFile,
                        snapshotFile,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unsupportedException) {
                Files.move(tempFile, snapshotFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to persist workspace snapshot");
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignoredException) {
                }
            }
        }
    }
}
