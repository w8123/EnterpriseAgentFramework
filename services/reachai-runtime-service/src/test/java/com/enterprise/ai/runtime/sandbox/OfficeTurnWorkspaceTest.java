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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OfficeTurnWorkspaceTest {

    @TempDir
    Path tempDir;

    @Test
    void emptySelectionStartsCleanAndPublishesAcceptedOutputs() {
        OfficeWorkspaceStore store = newStore("empty-turn");
        OfficeWorkspaceStore.Scope scope = defaultScope();
        OfficeTurnWorkspace workspace = new OfficeTurnWorkspace(store, scope, List.of());

        assertThat(workspace.prompt()).isNotNull();
        SkillSandboxExecutor.WorkspaceInput initialInput = workspace.input("xlsx");
        assertThat(initialInput.inputs()).isEmpty();
        assertThat(initialInput.work()).isEmpty();

        SkillSandboxExecutor.WorkspaceFile generatedSheet = workspaceFile("forecast.xlsx", "sheet-v1");
        SkillSandboxExecutor.WorkspaceFile scratchState = workspaceFile("formulas.tmp", "cached-ast");
        List<OfficeWorkspaceStore.Artifact> published = workspace.accept(
                "xlsx",
                "run-100",
                new SkillSandboxExecutor.WorkspaceOutput(List.of(generatedSheet), List.of(scratchState)));

        assertThat(published).hasSize(1);
        assertThat(published.get(0).name()).isEqualTo("forecast.xlsx");
        assertThat(published.get(0).skill()).isEqualTo("xlsx");
        assertThat(published.get(0).runId()).isEqualTo("run-100");
        assertThat(store.list(scope))
                .extracting(OfficeWorkspaceStore.Artifact::id)
                .containsExactly(published.get(0).id());
        assertThat(workspace.prompt()).isNotBlank().contains("forecast.xlsx");

        SkillSandboxExecutor.WorkspaceInput secondInput = workspace.input("xlsx");
        assertThat(secondInput.inputs()).containsExactly(generatedSheet);
        assertThat(secondInput.work()).containsExactly(scratchState);
    }

    @Test
    void overridesSelectedCaseInsensitivelyAndPreservesPreviousOutputsAcrossSkillCalls() {
        OfficeWorkspaceStore store = newStore("override-turn");
        OfficeWorkspaceStore.Scope scope = defaultScope();

        OfficeWorkspaceStore.Artifact selectedReport = store.upload(scope, "Report.xlsx", encodeUtf8("initial-report"));
        OfficeWorkspaceStore.Artifact selectedData = store.upload(scope, "metrics.csv", encodeUtf8("day,count\n1,10"));

        OfficeTurnWorkspace workspace = new OfficeTurnWorkspace(
                store,
                scope,
                List.of(selectedReport.id(), selectedData.id()));

        assertThat(workspace.prompt()).isNotBlank().contains("Report.xlsx", "metrics.csv");

        SkillSandboxExecutor.WorkspaceInput firstInput = workspace.input("xlsx");
        assertThat(firstInput.inputs())
                .extracting(SkillSandboxExecutor.WorkspaceFile::name)
                .containsExactlyInAnyOrder("Report.xlsx", "metrics.csv");
        assertThat(firstInput.work()).isEmpty();

        SkillSandboxExecutor.WorkspaceFile updatedReport = workspaceFile("report.xlsx", "revised-report-v2");
        SkillSandboxExecutor.WorkspaceFile chartFile = workspaceFile("trend.png", "chart-bytes");
        SkillSandboxExecutor.WorkspaceFile stepOneWork = workspaceFile("step1.cache", "intermediate-1");

        List<OfficeWorkspaceStore.Artifact> firstPublished = workspace.accept(
                "xlsx",
                "run-201",
                new SkillSandboxExecutor.WorkspaceOutput(
                        List.of(updatedReport, chartFile),
                        List.of(stepOneWork)));

        assertThat(firstPublished).hasSize(2);
        OfficeWorkspaceStore.Artifact publishedReport = firstPublished.stream()
                .filter(artifact -> artifact.name().equals("report.xlsx"))
                .findFirst()
                .orElseThrow();
        assertThat(publishedReport.version()).isEqualTo(2);
        assertThat(publishedReport.inputIds()).contains(selectedReport.id(), selectedData.id());

        SkillSandboxExecutor.WorkspaceInput secondInput = workspace.input("xlsx");
        assertThat(secondInput.inputs()).hasSize(3);
        assertThat(secondInput.inputs())
                .extracting(SkillSandboxExecutor.WorkspaceFile::name)
                .containsExactlyInAnyOrder("metrics.csv", "report.xlsx", "trend.png");
        SkillSandboxExecutor.WorkspaceFile activeReport = secondInput.inputs().stream()
                .filter(file -> file.name().equalsIgnoreCase("report.xlsx"))
                .findFirst()
                .orElseThrow();
        assertThat(decodeUtf8(activeReport.contentBase64())).isEqualTo("revised-report-v2");
        assertThat(secondInput.work()).containsExactly(stepOneWork);

        SkillSandboxExecutor.WorkspaceFile summaryFile = workspaceFile("notes.txt", "final-notes");
        SkillSandboxExecutor.WorkspaceFile stepTwoWork = workspaceFile("step2.cache", "intermediate-2");
        List<OfficeWorkspaceStore.Artifact> secondPublished = workspace.accept(
                "xlsx",
                "run-202",
                new SkillSandboxExecutor.WorkspaceOutput(
                        List.of(summaryFile),
                        List.of(stepTwoWork)));

        assertThat(secondPublished).hasSize(1);
        SkillSandboxExecutor.WorkspaceInput thirdInput = workspace.input("xlsx");
        assertThat(thirdInput.inputs())
                .extracting(SkillSandboxExecutor.WorkspaceFile::name)
                .containsExactlyInAnyOrder("metrics.csv", "report.xlsx", "trend.png", "notes.txt");
        assertThat(thirdInput.work()).containsExactly(stepTwoWork);
    }

    @Test
    void isolatesWorkScratchSnapshotsBySkill() {
        OfficeWorkspaceStore store = newStore("skill-isolation");
        OfficeWorkspaceStore.Scope scope = defaultScope();
        OfficeWorkspaceStore.Artifact seedCsv = store.upload(scope, "raw.csv", encodeUtf8("id,value\n1,99"));

        OfficeTurnWorkspace workspace = new OfficeTurnWorkspace(store, scope, List.of(seedCsv.id()));

        SkillSandboxExecutor.WorkspaceFile xlsxWork = workspaceFile("xlsx-state.bin", "xlsx-scratch");
        workspace.accept(
                "xlsx",
                "run-xlsx-1",
                new SkillSandboxExecutor.WorkspaceOutput(
                        List.of(workspaceFile("clean.xlsx", "xlsx-output")),
                        List.of(xlsxWork)));

        assertThat(workspace.input("pptx").work()).isEmpty();

        SkillSandboxExecutor.WorkspaceFile pptxWork = workspaceFile("pptx-layout.tmp", "pptx-scratch");
        workspace.accept(
                "pptx",
                "run-pptx-1",
                new SkillSandboxExecutor.WorkspaceOutput(
                        List.of(workspaceFile("deck.pptx", "slides-output")),
                        List.of(pptxWork)));

        assertThat(workspace.input("xlsx").work()).containsExactly(xlsxWork);
        assertThat(workspace.input("pptx").work()).containsExactly(pptxWork);
    }

    @Test
    void invalidOutputIsRejectedBeforePublishingOrMutatingWorkspaceState() {
        OfficeWorkspaceStore store = newStore("atomic-accept");
        OfficeWorkspaceStore.Scope scope = defaultScope();
        OfficeWorkspaceStore.Artifact seedFile = store.upload(scope, "seed.txt", encodeUtf8("seed-content"));

        OfficeTurnWorkspace workspace = new OfficeTurnWorkspace(store, scope, List.of(seedFile.id()));
        SkillSandboxExecutor.WorkspaceFile goodOutput = workspaceFile("valid.csv", "a,b\n1,2");
        SkillSandboxExecutor.WorkspaceFile goodWork = workspaceFile("good.tmp", "valid-scratch");
        workspace.accept(
                "xlsx",
                "run-good",
                new SkillSandboxExecutor.WorkspaceOutput(List.of(goodOutput), List.of(goodWork)));

        assertThatThrownBy(() -> workspace.accept(
                "xlsx",
                "run-bad-ext",
                new SkillSandboxExecutor.WorkspaceOutput(
                        List.of(workspaceFile("malicious.py", "import os")),
                        List.of())))
                .isInstanceOf(IllegalArgumentException.class);

        SkillSandboxExecutor.WorkspaceFile corruptedHash = new SkillSandboxExecutor.WorkspaceFile(
                "broken.txt",
                encodeUtf8("tampered"),
                "f".repeat(64));
        assertThatThrownBy(() -> workspace.accept(
                "xlsx",
                "run-bad-hash",
                new SkillSandboxExecutor.WorkspaceOutput(List.of(corruptedHash), List.of())))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> workspace.accept(
                "xlsx",
                "run-dup",
                new SkillSandboxExecutor.WorkspaceOutput(
                        List.of(workspaceFile("Dup.txt", "one"), workspaceFile("dup.TXT", "two")),
                        List.of())))
                .isInstanceOf(IllegalArgumentException.class);

        List<SkillSandboxExecutor.WorkspaceFile> tooManyOutputs = new ArrayList<>();
        for (int index = 1; index <= 9; index++) {
            tooManyOutputs.add(workspaceFile("out-" + index + ".txt", "row-" + index));
        }
        assertThatThrownBy(() -> workspace.accept(
                "xlsx",
                "run-overflow",
                new SkillSandboxExecutor.WorkspaceOutput(tooManyOutputs, List.of())))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(store.list(scope))
                .extracting(OfficeWorkspaceStore.Artifact::name)
                .containsExactlyInAnyOrder("seed.txt", "valid.csv");

        SkillSandboxExecutor.WorkspaceInput preserved = workspace.input("xlsx");
        assertThat(preserved.inputs())
                .extracting(SkillSandboxExecutor.WorkspaceFile::name)
                .containsExactlyInAnyOrder("seed.txt", "valid.csv");
        assertThat(preserved.work()).containsExactly(goodWork);
    }

    @Test
    void rejectsUnknownIdsDisabledStoreAndSelectionsExceedingWireLimits() {
        OfficeWorkspaceStore store = newStore("error-paths");
        OfficeWorkspaceStore.Scope scope = defaultScope();

        assertThatThrownBy(() -> {
            OfficeTurnWorkspace workspace = new OfficeTurnWorkspace(store, scope, List.of("missing-artifact-id"));
            workspace.input("xlsx");
        }).isInstanceOf(IllegalArgumentException.class);

        OfficeWorkspaceStore disabledStore = new OfficeWorkspaceStore(new ObjectMapper(), "", "local", java.util.Optional.empty());
        assertThatThrownBy(() -> {
            OfficeTurnWorkspace workspace = new OfficeTurnWorkspace(disabledStore, scope, List.of("id-1"));
            workspace.input("xlsx");
        }).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> {
            OfficeTurnWorkspace workspace = new OfficeTurnWorkspace(disabledStore, scope, List.of());
            workspace.accept(
                    "xlsx",
                    "run-disabled",
                    new SkillSandboxExecutor.WorkspaceOutput(
                            List.of(workspaceFile("report.txt", "hello")),
                            List.of()));
        }).isInstanceOf(IllegalStateException.class);

        List<String> nineIds = new ArrayList<>();
        for (int index = 1; index <= 9; index++) {
            nineIds.add(store.upload(scope, "doc-" + index + ".txt", encodeUtf8("part-" + index)).id());
        }
        assertThatThrownBy(() -> {
            OfficeTurnWorkspace workspace = new OfficeTurnWorkspace(store, scope, nineIds);
            workspace.input("xlsx");
        }).isInstanceOf(IllegalArgumentException.class);

        byte[] threeMiB = new byte[3 * 1024 * 1024];
        String threeMiBBase64 = Base64.getEncoder().encodeToString(threeMiB);
        List<String> oversizedSelectionIds = List.of(
                store.upload(scope, "large-1.pdf", threeMiBBase64).id(),
                store.upload(scope, "large-2.pdf", threeMiBBase64).id(),
                store.upload(scope, "large-3.pdf", threeMiBBase64).id());

        assertThatThrownBy(() -> {
            OfficeTurnWorkspace workspace = new OfficeTurnWorkspace(store, scope, oversizedSelectionIds);
            workspace.input("xlsx");
        }).isInstanceOf(IllegalArgumentException.class);
    }

    private OfficeWorkspaceStore newStore(String childDirectory) {
        return new OfficeWorkspaceStore(new ObjectMapper(), tempDir.resolve(childDirectory).toString(), "local", java.util.Optional.empty());
    }

    private static OfficeWorkspaceStore.Scope defaultScope() {
        return new OfficeWorkspaceStore.Scope(
                "tenant-turn",
                "user-turn",
                "proj-turn",
                "agent-turn",
                "session-turn",
                1L);
    }

    private static String encodeUtf8(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String decodeUtf8(String base64) {
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }

    private static SkillSandboxExecutor.WorkspaceFile workspaceFile(String name, String text) {
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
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
