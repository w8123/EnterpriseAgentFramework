package com.enterprise.ai.control.resources;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Private volume shared by Control replicas. Handles never grant authority on their own. */
@Component
public class ProjectMediaFiles {
    private static final int MAX = 8 * 1024 * 1024;
    private static final long TTL = 900_000;
    private final Path root;

    public ProjectMediaFiles(
            @Value("${reachai.media.directory:./data/project-media}") String path) {
        root = Path.of(path).toAbsolutePath().normalize();
    }

    public record FileData(String mimeType, String data) {}

    public String store(long project, String instance, String mime, String data)
            throws IOException {
        if (!Set.of(
                        "image/jpeg",
                        "image/png",
                        "image/webp",
                        "application/pdf",
                        "audio/mp4",
                        "audio/wav",
                        "audio/ogg",
                        "audio/webm",
                        "audio/mpeg",
                        "audio/flac")
                .contains(mime)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(data);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        if (raw.length < 4 || raw.length > MAX)
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        Files.createDirectories(root);
        String key = UUID.randomUUID().toString();
        try (var out =
                new DataOutputStream(
                        Files.newOutputStream(
                                root.resolve(key + ".media"), StandardOpenOption.CREATE_NEW))) {
            out.writeLong(project);
            out.writeUTF(instance);
            out.writeLong(System.currentTimeMillis() + TTL);
            out.writeUTF(mime);
            out.write(raw);
        }
        return "reachai-media://" + key;
    }

    public FileData load(long project, String instance, String ref) throws IOException {
        if (!ref.matches("reachai-media://[0-9a-f-]{36}")) throw ProjectResourceGrants.denied();
        Path path = root.resolve(ref.substring("reachai-media://".length()) + ".media");
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            throw ProjectResourceGrants.denied();
        try (var in = new DataInputStream(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS))) {
            if (in.readLong() != project
                    || !in.readUTF().equals(instance)
                    || in.readLong() <= System.currentTimeMillis())
                throw ProjectResourceGrants.denied();
            return new FileData(
                    in.readUTF(), Base64.getEncoder().encodeToString(in.readNBytes(MAX)));
        }
    }

    @Scheduled(fixedDelay = 300000)
    public void cleanup() throws IOException {
        if (!Files.isDirectory(root)) return;
        try (var files = Files.newDirectoryStream(root, "*.media")) {
            for (Path path : files)
                if (path.getFileName().toString().matches("[0-9a-f-]{36}\\.media")
                        && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                        && Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis()
                                        + TTL
                                < System.currentTimeMillis()) Files.deleteIfExists(path);
        }
    }
}
