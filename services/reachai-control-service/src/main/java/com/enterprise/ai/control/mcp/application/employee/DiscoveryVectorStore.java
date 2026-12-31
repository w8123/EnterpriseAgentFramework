package com.enterprise.ai.control.mcp.application.employee;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * Rebuildable, node-local project cache. No queries, business documents, identities, tool IDs or
 * grants are persisted. Current authorised content digests are always the source of candidate IDs.
 */
@Component
final class DiscoveryVectorStore {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(DiscoveryVectorStore.class);
    private static final int FORMAT = 1;
    private static final long SCOPE_LIMIT = 64L << 20;
    private static final long TOTAL_LIMIT = 256L << 20;
    private static final long TTL = TimeUnit.DAYS.toMillis(7);
    private final Path root;

    DiscoveryVectorStore(@Value("${REACHAI_DISCOVERY_CACHE_DIRECTORY:./.reachai/discovery-vectors}") String directory) {
        root = directory == null || directory.isBlank() ? null : Path.of(directory).toAbsolutePath().normalize();
    }

    record Entry(String modelDigest, float[] unit, long generatedAt) {}

    void read(String scope, Set<String> wanted, BiConsumer<String, Entry> restore) {
        if (root == null || wanted.isEmpty()) return;
        Path file = root.resolve(scope + ".vectors");
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > SCOPE_LIMIT) return;
            try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
                if (in.readInt() != FORMAT || !scope.equals(in.readUTF())) return;
                long now = System.currentTimeMillis();
                for (int i = 0; i < 12000 && in.readBoolean(); i++) {
                    String key = in.readUTF(), model = in.readUTF();
                    long generated = in.readLong();
                    int size = in.readInt();
                    if (size < 1 || size > 8192) return;
                    if (!wanted.contains(key) || generated > now || now - generated > TTL) {
                        in.skipNBytes(4L * size);
                        continue;
                    }
                    float[] values = new float[size];
                    double norm = 0;
                    for (int j = 0; j < size; j++) {
                        values[j] = in.readFloat();
                        norm += (double) values[j] * values[j];
                    }
                    if (Double.isFinite(norm) && Math.abs(norm - 1.0) < 0.001)
                        restore.accept(key, new Entry(model, values, generated));
                }
            }
        } catch (IOException | SecurityException ignored) {
            log.debug("Discovery vector cache unreadable, rebuilding missing vectors");
        }
    }

    synchronized void save(String scope, Map<String, Entry> vectors) {
        if (root == null || vectors.isEmpty()) return;
        try {
            Files.createDirectories(root);
            var file = Files.createTempFile(root, "discovery-", ".tmp");
            try {
                try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file)))) {
                    out.writeInt(FORMAT);
                    out.writeUTF(scope);
                    int count = 0;
                    for (var row : vectors.entrySet()) {
                        var entry = row.getValue();
                        if (++count > 12000 || out.size() + 160 + 4L * entry.unit.length > SCOPE_LIMIT) break;
                        out.writeBoolean(true);
                        out.writeUTF(row.getKey());
                        out.writeUTF(entry.modelDigest);
                        out.writeLong(entry.generatedAt);
                        out.writeInt(entry.unit.length);
                        for (float v : entry.unit) out.writeFloat(v);
                    }
                    out.writeBoolean(false);
                }
                Files.move(file, root.resolve(scope + ".vectors"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(file);
            }
            prune();
        } catch (IOException | SecurityException ignored) {
            log.debug("Discovery vector cache unavailable, using memory only");
        }
    }

    private void prune() throws IOException {
        var times = new HashMap<Path, Long>();
        try (var files = Files.newDirectoryStream(root, "*.vectors")) {
            for (Path file : files) if (file.getFileName().toString().matches("[a-f0-9]{64}\\.vectors")
                    && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                times.put(file, Files.getLastModifiedTime(file).toMillis());
            }
        }
        long total = 0, oldest = System.currentTimeMillis() - TTL;
        for (Path file : times.keySet().stream().sorted(Comparator.comparing(times::get).reversed()).toList()) {
            if (times.get(file) < oldest || (total += Files.size(file)) > TOTAL_LIMIT) Files.deleteIfExists(file);
        }
    }
}
