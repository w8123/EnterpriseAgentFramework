package com.enterprise.ai.runtime.workflow.bmapi;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Starts the existing BMAPI-2D-B fixture for a real-browser check without
 * duplicating its SDK registration, Control/Runtime/Capability bridges, or
 * publication flow.  The ready manifest deliberately exposes no credential,
 * token, cookie, signature, or H2 connection detail.
 */
public final class BusinessMethodWorkflowBrowserLauncher {

    private BusinessMethodWorkflowBrowserLauncher() {
    }

    static long prepareGate(Path... paths) throws Exception {
        for (Path path : java.util.Set.of(paths)) {
            if (Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                throw new java.nio.file.FileAlreadyExistsException(path.toString());
            }
        }
        Files.createDirectories(paths[0].getParent());
        return System.nanoTime() + java.time.Duration.ofMinutes(90).toNanos();
    }

    static void await(long deadline, Path... signals) throws Exception {
        while (System.nanoTime() - deadline < 0) {
            for (Path signal : signals) {
                if (Files.isRegularFile(signal, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
            }
            Thread.sleep(200L);
        }
        throw new java.util.concurrent.TimeoutException("Browser fixture timed out waiting for " + java.util.List.of(signals));
    }

    static void run(Path readyManifestPath, Path shutdownSentinelPath) throws Exception {
        Path readyManifest = readyManifestPath.toAbsolutePath().normalize();
        Path shutdownSentinel = shutdownSentinelPath.toAbsolutePath().normalize();
        long deadline = prepareGate(readyManifest, shutdownSentinel);

        ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        BusinessMethodWorkflowMcpE2eIntegrationTest.Fixture fixture =
                new BusinessMethodWorkflowMcpE2eIntegrationTest.Fixture(json);
        try {
            fixture.start();
            BusinessMethodWorkflowMcpE2eIntegrationTest.BrowserSurface surface = fixture.prepareBrowserSurface();
            Map<String, Object> manifest = new LinkedHashMap<>();
            manifest.put("controlOrigin", surface.controlOrigin());
            manifest.put("workflowId", surface.workflowId());
            manifest.put("projectId", surface.projectId());
            manifest.put("projectCode", surface.projectCode());
            manifest.put("qualifiedNames", surface.qualifiedNames());
            manifest.put("isolation", "same-JVM loopback bridges with one ephemeral H2 fixture");
            Files.writeString(readyManifest, json.writeValueAsString(manifest), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            System.out.println("BMAPI_BROWSER_READY");
            await(deadline, shutdownSentinel);
        } finally {
            fixture.close();
        }
    }
}
