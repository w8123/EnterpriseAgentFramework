package com.enterprise.ai.control.resources;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.*;
import java.nio.file.attribute.FileTime;

class ProjectMediaFilesTest {
    @Test
    void boundToNumericProjectAndInstanceWithRestrictedCleanup(@TempDir Path root)
            throws Exception {
        var files = new ProjectMediaFiles(root.toString());
        String ref = files.store(7, "scan", "image/png", "AQIDBA==");
        assertEquals("AQIDBA==", files.load(7, "scan", ref).data());
        assertThrows(ResponseStatusException.class, () -> files.load(8, "scan", ref));
        assertThrows(ResponseStatusException.class, () -> files.load(7, "other", ref));
        assertThrows(
                ResponseStatusException.class,
                () -> files.load(7, "scan", "reachai-media://../file"));
        assertThrows(
                ResponseStatusException.class,
                () -> files.store(7, "scan", "text/html", "AQIDBA=="));
        Path path = root.resolve(ref.substring("reachai-media://".length()) + ".media");
        Path other = Files.createFile(root.resolve("unrelated.media"));
        Files.setLastModifiedTime(path, FileTime.fromMillis(1));
        Files.setLastModifiedTime(other, FileTime.fromMillis(1));
        files.cleanup();
        assertTrue(Files.exists(other));
        assertThrows(ResponseStatusException.class, () -> files.load(7, "scan", ref));
    }
}
