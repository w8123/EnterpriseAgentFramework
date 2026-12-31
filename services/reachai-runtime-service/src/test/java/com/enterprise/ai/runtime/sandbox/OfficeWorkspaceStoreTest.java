package com.enterprise.ai.runtime.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OfficeWorkspaceStoreTest {

    @TempDir
    Path tempDir;

    @Test
    void concurrentReplicasRetryAndRetainBothVersions() throws Exception {
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        var backend = new OfficeSnapshotBackend() {
            private volatile Revision current = new Revision(null, null);
            private int sequence;

            public Revision read(String key) {
                Revision before = current;
                if (before.version() == null) {
                    try {
                        barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (Exception failure) {
                        throw new AssertionError(failure);
                    }
                }
                return before;
            }

            public synchronized boolean compareAndSet(String key, String expected, byte[] data) {
                if (!java.util.Objects.equals(current.version(), expected)) return false;
                current = new Revision(data, String.valueOf(++sequence));
                return true;
            }
        };
        var left = new OfficeWorkspaceStore(new ObjectMapper(), "", java.time.Clock.systemUTC(), backend);
        var right = new OfficeWorkspaceStore(new ObjectMapper(), "", java.time.Clock.systemUTC(), backend);
        var scope = defaultScope();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var one = pool.submit(() -> left.upload(scope, "report.txt", encodeUtf8("first")));
            var two = pool.submit(() -> right.upload(scope, "report.txt", encodeUtf8("second")));
            var a = one.get(10, java.util.concurrent.TimeUnit.SECONDS);
            var b = two.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(List.of(a.version(), b.version())).containsExactlyInAnyOrder(1, 2);
            assertThat(right.download(scope, a.id()).contentBase64()).isEqualTo(encodeUtf8("first"));
            assertThat(left.download(scope, b.id()).contentBase64()).isEqualTo(encodeUtf8("second"));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void disabledWhenWorkspaceRootIsBlank() {
        OfficeWorkspaceStore emptyRootStore = new OfficeWorkspaceStore(new ObjectMapper(), "", "local", java.util.Optional.empty());
        OfficeWorkspaceStore whitespaceRootStore = new OfficeWorkspaceStore(new ObjectMapper(), "   ", "local", java.util.Optional.empty());
        OfficeWorkspaceStore.Scope scope = defaultScope();
        String contentBase64 = encodeUtf8("budget-data");

        assertThatThrownBy(() -> emptyRootStore.upload(scope, "budget.xlsx", contentBase64))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> whitespaceRootStore.download(scope, "artifact-1"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> whitespaceRootStore.delete(scope, "artifact-1"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> emptyRootStore.publish(
                scope,
                List.of(workspaceFile("report.pdf", "pdf-body")),
                "pdf-skill",
                "run-1",
                List.of()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void uploadListDownloadDeleteAndPersistAcrossStoreInstances() {
        Path rootDir = tempDir.resolve("persistence");
        OfficeWorkspaceStore store = new OfficeWorkspaceStore(new ObjectMapper(), rootDir.toString(), "local", java.util.Optional.empty());
        OfficeWorkspaceStore.Scope scope = defaultScope();
        byte[] payload = "quarter,revenue\nQ1,1200\n".getBytes(StandardCharsets.UTF_8);
        String encoded = Base64.getEncoder().encodeToString(payload);

        assertThat(store.list(scope)).isEmpty();

        OfficeWorkspaceStore.Artifact uploaded = store.upload(scope, "revenue.csv", encoded);
        assertThat(uploaded.id()).isNotBlank();
        assertThat(uploaded.name()).isEqualTo("revenue.csv");
        assertThat(uploaded.size()).isEqualTo(payload.length);
        assertThat(uploaded.sha256()).isEqualTo(sha256Hex(payload));
        assertThat(uploaded.kind()).isNotBlank();
        assertThat(uploaded.version()).isEqualTo(1);
        assertThat(uploaded.createdAt()).isPositive();
        assertThat(uploaded.expiresAt()).isGreaterThan(uploaded.createdAt());

        OfficeWorkspaceStore.Download directDownload = store.download(scope, uploaded.id());
        assertThat(directDownload.artifact().id()).isEqualTo(uploaded.id());
        assertThat(Base64.getDecoder().decode(directDownload.contentBase64())).isEqualTo(payload);

        OfficeWorkspaceStore reloadedStore = new OfficeWorkspaceStore(new ObjectMapper(), rootDir.toString(), "local", java.util.Optional.empty());
        assertThat(reloadedStore.list(scope))
                .extracting(OfficeWorkspaceStore.Artifact::id)
                .containsExactly(uploaded.id());
        OfficeWorkspaceStore.Download reloadedDownload = reloadedStore.download(scope, uploaded.id());
        assertThat(Base64.getDecoder().decode(reloadedDownload.contentBase64())).isEqualTo(payload);

        reloadedStore.delete(scope, uploaded.id());
        assertThat(reloadedStore.list(scope)).isEmpty();
        assertThatThrownBy(() -> reloadedStore.download(scope, uploaded.id()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> reloadedStore.delete(scope, ""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> reloadedStore.delete(scope, "../escape"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void publishRecordsMetadataLineageAndIncrementsVersionCaseInsensitively() {
        OfficeWorkspaceStore store = new OfficeWorkspaceStore(new ObjectMapper(), tempDir.resolve("publish").toString(), "local", java.util.Optional.empty());
        OfficeWorkspaceStore.Scope scope = defaultScope();

        OfficeWorkspaceStore.Artifact reportVersionOne = store.upload(scope, "Report.xlsx", encodeUtf8("v1-bytes"));
        OfficeWorkspaceStore.Artifact inputCsv = store.upload(scope, "inputs.csv", encodeUtf8("col1,col2"));

        SkillSandboxExecutor.WorkspaceFile reportOutput = workspaceFile("report.xlsx", "v2-updated-bytes");
        SkillSandboxExecutor.WorkspaceFile chartOutput = workspaceFile("chart.png", "png-binary-content");

        List<OfficeWorkspaceStore.Artifact> published = store.publish(
                scope,
                List.of(reportOutput, chartOutput),
                "spreadsheet",
                "run-202",
                List.of(reportVersionOne.id(), inputCsv.id()));

        assertThat(published).hasSize(2);
        OfficeWorkspaceStore.Artifact reportVersionTwo = published.stream()
                .filter(artifact -> artifact.name().equalsIgnoreCase("report.xlsx"))
                .findFirst()
                .orElseThrow();
        OfficeWorkspaceStore.Artifact publishedChart = published.stream()
                .filter(artifact -> artifact.name().equals("chart.png"))
                .findFirst()
                .orElseThrow();

        assertThat(reportVersionTwo.id()).isNotBlank().isNotEqualTo(reportVersionOne.id());
        assertThat(reportVersionTwo.version()).isEqualTo(2);
        assertThat(reportVersionTwo.skill()).isEqualTo("spreadsheet");
        assertThat(reportVersionTwo.runId()).isEqualTo("run-202");
        assertThat(reportVersionTwo.inputIds()).containsExactlyInAnyOrder(reportVersionOne.id(), inputCsv.id());
        assertThat(reportVersionTwo.sha256()).isEqualTo(reportOutput.sha256());

        assertThat(publishedChart.version()).isEqualTo(1);
        assertThat(publishedChart.skill()).isEqualTo("spreadsheet");
        assertThat(publishedChart.runId()).isEqualTo("run-202");
        assertThat(publishedChart.inputIds()).containsExactlyInAnyOrder(reportVersionOne.id(), inputCsv.id());

        OfficeWorkspaceStore.Download downloadedReport = store.download(scope, reportVersionTwo.id());
        assertThat(new String(Base64.getDecoder().decode(downloadedReport.contentBase64()), StandardCharsets.UTF_8))
                .isEqualTo("v2-updated-bytes");
    }

    @Test
    void isolatesScopesAndRejectsInvalidScopeInputs() {
        OfficeWorkspaceStore store = new OfficeWorkspaceStore(new ObjectMapper(), tempDir.resolve("scopes").toString(), "local", java.util.Optional.empty());
        OfficeWorkspaceStore.Scope epochOneScope = defaultScope();
        OfficeWorkspaceStore.Scope epochTwoScope = new OfficeWorkspaceStore.Scope(
                "tenant-main", "user-main", "proj-main", "agent-main", "session-main", 2L);
        OfficeWorkspaceStore.Scope otherTenantScope = new OfficeWorkspaceStore.Scope(
                "tenant-other", "user-main", "proj-main", "agent-main", "session-main", 1L);

        OfficeWorkspaceStore.Artifact uploaded = store.upload(epochOneScope, "memo.docx", encodeUtf8("confidential"));

        assertThat(store.list(epochTwoScope)).isEmpty();
        assertThat(store.list(otherTenantScope)).isEmpty();
        assertThatThrownBy(() -> store.download(epochTwoScope, uploaded.id()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.download(otherTenantScope, uploaded.id()))
                .isInstanceOf(IllegalArgumentException.class);

        OfficeWorkspaceStore.Scope blankTenantScope = new OfficeWorkspaceStore.Scope(
                "", "user-main", "proj-main", "agent-main", "session-main", 1L);
        OfficeWorkspaceStore.Scope traversalScope = new OfficeWorkspaceStore.Scope(
                "../escape", "user-main", "proj-main", "agent-main", "session-main", 1L);

        assertThatThrownBy(() -> store.list(blankTenantScope))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.upload(traversalScope, "notes.txt", encodeUtf8("text")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void officeFilesValidatesAllowedExtensionsBasenamesHashesAndWireLimits() {
        List<SkillSandboxExecutor.WorkspaceFile> allowedFiles = List.of(
                OfficeFiles.upload("sheet.xlsx", encodeUtf8("xlsx-data")),
                OfficeFiles.upload("document.docx", encodeUtf8("docx-data")),
                OfficeFiles.upload("slides.pptx", encodeUtf8("pptx-data")),
                OfficeFiles.upload("table.csv", encodeUtf8("csv-data")),
                OfficeFiles.upload("readme.txt", encodeUtf8("txt-data")),
                OfficeFiles.upload("payload.json", encodeUtf8("{\"ok\":true}")),
                OfficeFiles.upload("figure.png", encodeUtf8("png-data")),
                OfficeFiles.upload("summary.pdf", encodeUtf8("pdf-data")));
        assertThatCode(() -> OfficeFiles.validate(allowedFiles, List.of())).doesNotThrowAnyException();

        String maxLengthName = "a".repeat(115) + ".xlsx";
        SkillSandboxExecutor.WorkspaceFile maxLengthFile = OfficeFiles.upload(maxLengthName, encodeUtf8("ok"));
        assertThat(maxLengthFile.name()).isEqualTo(maxLengthName);

        List<SkillSandboxExecutor.WorkspaceFile> workFiles = List.of(
                workspaceFile("scratch.tmp", "work-one"),
                workspaceFile("rawcache", "work-two"));
        assertThatCode(() -> OfficeFiles.validate(List.of(allowedFiles.get(0)), workFiles))
                .doesNotThrowAnyException();

        assertThatThrownBy(() -> OfficeFiles.upload("script.py", encodeUtf8("print(1)")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OfficeFiles.upload("macro.xlsm", encodeUtf8("macro")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OfficeFiles.upload("noextension", encodeUtf8("plain")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OfficeFiles.upload(".hidden.txt", encodeUtf8("dot")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OfficeFiles.upload("backup~1.txt", encodeUtf8("tilde")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OfficeFiles.upload("nested/file.txt", encodeUtf8("slash")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OfficeFiles.upload("nested\\file.txt", encodeUtf8("backslash")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OfficeFiles.upload("a".repeat(117) + ".xlsx", encodeUtf8("too-long")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OfficeFiles.upload("bad.txt", "***not-valid-base64***"))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> OfficeFiles.validate(
                List.of(),
                List.of(workspaceFile(".dotwork", "bad"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OfficeFiles.validate(
                List.of(),
                List.of(workspaceFile("tilde~work", "bad"))))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> OfficeFiles.validate(
                List.of(workspaceFile("Data.csv", "one"), workspaceFile("data.CSV", "two")),
                List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OfficeFiles.validate(
                List.of(),
                List.of(workspaceFile("Cache.tmp", "one"), workspaceFile("cache.TMP", "two"))))
                .isInstanceOf(IllegalArgumentException.class);

        SkillSandboxExecutor.WorkspaceFile validSample = workspaceFile("hello.txt", "hello");
        SkillSandboxExecutor.WorkspaceFile wrongHashFile = new SkillSandboxExecutor.WorkspaceFile(
                validSample.name(),
                validSample.contentBase64(),
                "0".repeat(64));
        SkillSandboxExecutor.WorkspaceFile uppercaseHashFile = new SkillSandboxExecutor.WorkspaceFile(
                validSample.name(),
                validSample.contentBase64(),
                validSample.sha256().toUpperCase(Locale.ROOT));
        assertThatThrownBy(() -> OfficeFiles.validate(List.of(wrongHashFile), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OfficeFiles.validate(List.of(uppercaseHashFile), List.of()))
                .isInstanceOf(IllegalArgumentException.class);

        byte[] oversizedSingle = new byte[4 * 1024 * 1024 + 1];
        assertThatThrownBy(() -> OfficeFiles.upload("huge.pdf", Base64.getEncoder().encodeToString(oversizedSingle)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OfficeFiles.validate(
                List.of(workspaceFileBytes("huge.pdf", oversizedSingle)),
                List.of()))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> OfficeFiles.validate(
                allowedFiles,
                List.of(workspaceFile(" ninth.tmp".trim(), "overflow"))))
                .isInstanceOf(IllegalArgumentException.class);

        byte[] threeMiB = new byte[3 * 1024 * 1024];
        assertThatThrownBy(() -> OfficeFiles.validate(
                List.of(workspaceFileBytes("part1.pdf", threeMiB), workspaceFileBytes("part2.pdf", threeMiB)),
                List.of(workspaceFileBytes("scratch.bin", threeMiB))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void enforcesStoreFileCountAndTotalSizeLimits() {
        OfficeWorkspaceStore countStore = new OfficeWorkspaceStore(
                new ObjectMapper(), tempDir.resolve("quota-count").toString(), "local", java.util.Optional.empty());
        OfficeWorkspaceStore.Scope scope = defaultScope();
        List<OfficeWorkspaceStore.Artifact> created = new ArrayList<>();

        for (int index = 1; index <= 32; index++) {
            created.add(countStore.upload(scope, "item-" + index + ".txt", encodeUtf8("line-" + index)));
        }
        assertThat(countStore.list(scope)).hasSize(32);

        assertThatThrownBy(() -> countStore.upload(scope, "item-33.txt", encodeUtf8("overflow")))
                .isInstanceOfAny(IllegalArgumentException.class, IllegalStateException.class);
        assertThat(countStore.list(scope)).hasSize(32);

        countStore.delete(scope, created.get(0).id());
        OfficeWorkspaceStore.Artifact replacement = countStore.upload(scope, "item-33.txt", encodeUtf8("fits-now"));
        assertThat(replacement.name()).isEqualTo("item-33.txt");
        assertThat(countStore.list(scope)).hasSize(32);

        OfficeWorkspaceStore byteStore = new OfficeWorkspaceStore(
                new ObjectMapper(), tempDir.resolve("quota-bytes").toString(), "local", java.util.Optional.empty());
        byte[] chunk = new byte[3_900_000];
        String chunkBase64 = Base64.getEncoder().encodeToString(chunk);
        List<OfficeWorkspaceStore.Artifact> largeArtifacts = new ArrayList<>();

        for (int index = 1; index <= 6; index++) {
            largeArtifacts.add(byteStore.upload(scope, "pack-" + index + ".pdf", chunkBase64));
        }
        assertThatThrownBy(() -> byteStore.upload(scope, "pack-7.pdf", chunkBase64))
                .isInstanceOfAny(IllegalArgumentException.class, IllegalStateException.class);
        assertThat(byteStore.list(scope)).hasSize(6);

        byteStore.delete(scope, largeArtifacts.get(0).id());
        OfficeWorkspaceStore.Artifact afterDelete = byteStore.upload(scope, "pack-7.pdf", chunkBase64);
        assertThat(afterDelete.name()).isEqualTo("pack-7.pdf");
    }

    @Test
    void expiryIsEnforcedBeforeCleanupAndCleanupIgnoresUnrelatedFiles() throws Exception {
        Path root = tempDir.resolve("ttl");
        var original = new OfficeWorkspaceStore(new ObjectMapper(), root.toString(), "local", java.util.Optional.empty());
        var unrelated = java.nio.file.Files.writeString(root.resolve("other.json"), "preserve");
        var item = original.upload(defaultScope(), "report.txt", "b2ZmaWNl");
        var future = new OfficeWorkspaceStore(new ObjectMapper(), root.toString(),
                java.time.Clock.fixed(java.time.Instant.ofEpochMilli(item.expiresAt()), java.time.ZoneOffset.UTC), null);
        assertThat(future.list(defaultScope())).isEmpty();
        assertThatThrownBy(() -> future.download(defaultScope(), item.id())).isInstanceOf(IllegalArgumentException.class);
        future.cleanup();
        assertThat(original.list(defaultScope())).isEmpty();
        assertThat(java.nio.file.Files.readString(unrelated)).isEqualTo("preserve");
    }

    private static OfficeWorkspaceStore.Scope defaultScope() {
        return new OfficeWorkspaceStore.Scope(
                "tenant-main",
                "user-main",
                "proj-main",
                "agent-main",
                "session-main",
                1L);
    }

    private static String encodeUtf8(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static SkillSandboxExecutor.WorkspaceFile workspaceFile(String name, String text) {
        return workspaceFileBytes(name, text.getBytes(StandardCharsets.UTF_8));
    }

    private static SkillSandboxExecutor.WorkspaceFile workspaceFileBytes(String name, byte[] payload) {
        return new SkillSandboxExecutor.WorkspaceFile(
                name,
                Base64.getEncoder().encodeToString(payload),
                sha256Hex(payload));
    }

    private static String sha256Hex(byte[] payload) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(payload));
        } catch (NoSuchAlgorithmException algorithmException) {
            throw new IllegalStateException(algorithmException);
        }
    }
}
