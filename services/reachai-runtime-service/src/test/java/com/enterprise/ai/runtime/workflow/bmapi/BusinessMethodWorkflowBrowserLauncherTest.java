package com.enterprise.ai.runtime.workflow.bmapi;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Path;

/**
 * Surefire entry point for the interactive browser gate.  It only delegates to
 * the existing fixture-backed launcher; the browser itself supplies the stop
 * sentinel after its real UI checks complete.
 */
class BusinessMethodWorkflowBrowserLauncherTest {

    @Test
    void staleSignalsAndManifestsAreNeverReused(@org.junit.jupiter.api.io.TempDir Path root) throws Exception {
        Path ready = root.resolve("ready.json");
        Path published = root.resolve("published");
        Path shutdown = root.resolve("shutdown");
        java.nio.file.Files.writeString(published, "prior run");
        org.junit.jupiter.api.Assertions.assertThrows(java.nio.file.FileAlreadyExistsException.class,
                () -> BusinessMethodWorkflowApiBrowserLauncher.run(ready, published, shutdown));
        org.junit.jupiter.api.Assertions.assertEquals("prior run", java.nio.file.Files.readString(published));
        java.nio.file.Files.writeString(ready, "prior manifest");
        org.junit.jupiter.api.Assertions.assertThrows(java.nio.file.FileAlreadyExistsException.class,
                () -> BusinessMethodWorkflowBrowserLauncher.run(ready, shutdown));
        org.junit.jupiter.api.Assertions.assertEquals("prior manifest", java.nio.file.Files.readString(ready));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> BusinessMethodWorkflowBrowserLauncher.run(shutdown, shutdown));
        org.junit.jupiter.api.Assertions.assertThrows(java.util.concurrent.TimeoutException.class,
                () -> BusinessMethodWorkflowBrowserLauncher.await(System.nanoTime(), shutdown));
    }

    @Test
    @EnabledIfSystemProperty(named = "bmapi.browser.readyManifest", matches = ".+")
    void startsExistingFixtureForInteractiveBrowserGate() throws Exception {
        String readyManifest = System.getProperty("bmapi.browser.readyManifest");
        String shutdownSentinel = System.getProperty("bmapi.browser.shutdownSentinel");
        if (readyManifest == null || shutdownSentinel == null) {
            throw new IllegalStateException("browser ready-manifest and shutdown-sentinel system properties are required");
        }
        BusinessMethodWorkflowBrowserLauncher.run(Path.of(readyManifest), Path.of(shutdownSentinel));
    }
}
