package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore.Artifact;
import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore.Scope;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ExecutionRequest;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ExecutionResult;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ManifestFileSpec;
import com.enterprise.ai.control.agentskill.AgentSkillPackageInspector;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "REACHAI_OFFICE_TEST", matches = "1")
class OfflineOfficeFlowTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void runsOfficeSummaryScriptsThroughSidecarAndVerifiesRoundtrip(@TempDir Path tempDir) throws Exception {
        Path repoRoot = findRepositoryRoot();
        Path skillRoot = repoRoot.resolve("examples/skills/office-summary");
        List<ManifestFileSpec> manifest = loadManifest(skillRoot);
        var archive = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(archive)) {
            for (var entry : manifest) {
                zip.putNextEntry(new ZipEntry("office-summary/" + entry.path()));
                Files.copy(skillRoot.resolve(entry.path()), zip);
                zip.closeEntry();
            }
        }
        var inspection = new AgentSkillPackageInspector(1048576, 1048576, 1048576, 100).inspect(archive.toByteArray());
        assertEquals("office-summary", inspection.name());
        assertEquals("1.0.0", inspection.declaredVersion());
        assertEquals(4, inspection.scriptFiles().size());
        String treeSha = inspection.contentTreeSha256();
        String packageSha = inspection.sourceSha256();

        String pythonCmd = resolvePythonCommand();
        Path inputXlsx = tempDir.resolve("source.xlsx");
        runPython(pythonCmd, String.join("\n",
                "import openpyxl, sys",
                "workbook = openpyxl.Workbook()",
                "sheet = workbook.active",
                "sheet.append(['部门', '金额'])",
                "sheet.append(['sales', 1.1])",
                "sheet.append(['sales', 0.4])",
                "sheet.append(['operations', 2.0])",
                "workbook.save(sys.argv[1])"), List.of(inputXlsx.toString()));

        OfficeWorkspaceStore store = new OfficeWorkspaceStore(objectMapper, tempDir.resolve("office-store").toString());
        Scope scope = new Scope("tenant-office", "user-office", "project-office", "agent-office", "session-office", 1L);
        String inputBase64 = Base64.getEncoder().encodeToString(Files.readAllBytes(inputXlsx));
        Artifact uploaded = store.upload(scope, "source.xlsx", inputBase64);
        OfficeTurnWorkspace turnWorkspace = new OfficeTurnWorkspace(store, scope, List.of(uploaded.id()));

        int port = findFreeLoopbackPort();
        String secret = "test-office-sidecar-secret-987654";
        String baseUrl = "http://127.0.0.1:" + port;
        Path cacheDir = Files.createDirectories(tempDir.resolve("worker-cache"));
        Path workDir = Files.createDirectories(tempDir.resolve("worker-runs"));
        StringBuffer workerLogs = new StringBuffer();

        ProcessBuilder builder = new ProcessBuilder("node", "workers/sandbox-worker/src/cli.mjs");
        builder.directory(repoRoot.toFile());
        builder.redirectErrorStream(true);
        Map<String, String> env = builder.environment();
        env.put("REACHAI_SANDBOX_HOST", "127.0.0.1");
        env.put("REACHAI_SANDBOX_PORT", Integer.toString(port));
        env.put("REACHAI_SANDBOX_SECRET", secret);
        env.put("REACHAI_SANDBOX_ALLOW_UNAUTHENTICATED", "false");
        env.put("REACHAI_SANDBOX_CACHE_DIR", cacheDir.toString());
        env.put("REACHAI_SANDBOX_WORK_DIR", workDir.toString());
        env.put("REACHAI_SANDBOX_ALLOWED_RUNTIMES", "python");
        env.put("REACHAI_SANDBOX_PYTHON_BIN", pythonCmd);
        env.put("REACHAI_SANDBOX_DEFAULT_TIMEOUT_MS", "30000");
        env.put("REACHAI_SANDBOX_MAX_TIMEOUT_MS", "60000");

        Process worker = builder.start();
        Thread logReader = new Thread(() -> drainStream(worker, workerLogs), "sandbox-worker-log-drain");
        logReader.setDaemon(true);
        logReader.start();
        try {
            waitForHealth(baseUrl, worker, workerLogs);
            SkillSandboxProperties props = new SkillSandboxProperties(
                    "sidecar", baseUrl, secret, 30_000, 60_000, 262_144, 6,
                    "python", "", "", "python:3.12-slim", 120);
            SidecarHttpSkillSandboxExecutor executor = new SidecarHttpSkillSandboxExecutor(props, objectMapper);
            assertTrue(executor.available());

            String skillId = "examples/office-summary";
            List<String> scripts = List.of(
                    "scripts/prepare.py",
                    "scripts/report.py",
                    "scripts/presentation.py",
                    "scripts/revise.py");
            List<Artifact> published = new ArrayList<>();
            for (int stepIndex = 0; stepIndex < scripts.size(); stepIndex++) {
                String scriptPath = scripts.get(stepIndex);
                ExecutionRequest request = new ExecutionRequest(
                        skillId, packageSha, treeSha, skillRoot, manifest,
                        scriptPath, "python", List.of(), "", Map.of(),
                        30_000, 262_144, turnWorkspace.input(skillId));
                ExecutionResult result = executor.execute(request);
                assertTrue(result.ok(), () -> scriptPath + " failed: " + result.errorCode()
                        + " " + result.errorMessage() + " stderr=" + result.stderr());
                assertEquals(0, result.exitCode());
                assertNotNull(result.workspace());
                published.addAll(turnWorkspace.accept(skillId, "run-" + (stepIndex + 1), result.workspace()));
            }

            Set<String> kinds = published.stream().map(item -> item.name().substring(item.name().lastIndexOf('.') + 1)).collect(Collectors.toSet());
            assertTrue(kinds.containsAll(Set.of("xlsx", "docx", "pptx")), "Outputs: " + kinds);

            List<Artifact> docxOutputs = published.stream().filter(item -> item.name().endsWith(".docx")).toList();
            assertTrue(docxOutputs.size() >= 2);
            Artifact initialDocx = docxOutputs.get(0);
            Artifact revisedDocx = docxOutputs.get(docxOutputs.size() - 1);
            assertEquals(1, initialDocx.version());
            assertEquals(2, revisedDocx.version());
            assertEquals(initialDocx.name().toLowerCase(Locale.ROOT), revisedDocx.name().toLowerCase(Locale.ROOT));

            Artifact xlsxOut = published.stream().filter(item -> item.name().endsWith(".xlsx"))
                    .reduce((first, second) -> second).orElseThrow();
            Artifact pptxOut = published.stream().filter(item -> item.name().endsWith(".pptx"))
                    .reduce((first, second) -> second).orElseThrow();

            var followUp = new OfficeTurnWorkspace(store, scope, List.of(uploaded.id(), initialDocx.id()));
            assertTrue(followUp.input(skillId).work().isEmpty());
            assertEquals(2, followUp.input(skillId).inputs().size());

            Path verifyXlsx = writeDownloaded(store, scope, xlsxOut, tempDir.resolve("out.xlsx"));
            Path verifyDocxV1 = writeDownloaded(store, scope, initialDocx, tempDir.resolve("out-v1.docx"));
            Path verifyDocxV2 = writeDownloaded(store, scope, revisedDocx, tempDir.resolve("out-v2.docx"));
            Path verifyPptx = writeDownloaded(store, scope, pptxOut, tempDir.resolve("out.pptx"));

            runPython(pythonCmd, String.join("\n",
                    "import docx, openpyxl, pptx, sys",
                    "workbook = openpyxl.load_workbook(sys.argv[1])",
                    "cells = [str(val).lower() for sheet in workbook.worksheets for row in sheet.iter_rows(values_only=True) for val in row if val is not None]",
                    "joined_cells = ' '.join(cells)",
                    "assert 'sales' in joined_cells and 'operations' in joined_cells, joined_cells",
                    "assert workbook.active['B4'].value == 3.5 and len(workbook.active._charts) == 1",
                    "first_doc = docx.Document(sys.argv[2])",
                    "second_doc = docx.Document(sys.argv[3])",
                    "def read_doc(target):",
                    "    parts = [para.text for para in target.paragraphs if para.text]",
                    "    for tbl in target.tables:",
                    "        for row in tbl.rows:",
                    "            for cell in row.cells:",
                    "                if cell.text:",
                    "                    parts.append(cell.text)",
                    "    return '\\n'.join(parts)",
                    "first_text = read_doc(first_doc)",
                    "second_text = read_doc(second_doc)",
                    "assert len(first_text.strip()) > 0 and len(second_text.strip()) > 0",
                    "assert '3.50' in first_text and '部门汇总附录' in second_text and '部门汇总附录' not in first_text",
                    "deck = pptx.Presentation(sys.argv[4])",
                    "assert len(deck.slides) == 1 and any(shape.has_table for shape in deck.slides[0].shapes)",
                    "slide_parts = []",
                    "for slide in deck.slides:",
                    "    for shape in slide.shapes:",
                    "        if shape.has_text_frame and shape.text_frame.text:",
                    "            slide_parts.append(shape.text_frame.text)",
                    "        if shape.has_table:",
                    "            for row in shape.table.rows:",
                    "                for cell in row.cells:",
                    "                    if cell.text:",
                    "                        slide_parts.append(cell.text)",
                    "assert len(' '.join(slide_parts).strip()) > 0"),
                    List.of(verifyXlsx.toString(), verifyDocxV1.toString(), verifyDocxV2.toString(), verifyPptx.toString()));
        } finally {
            worker.destroy();
            if (!worker.waitFor(5, TimeUnit.SECONDS)) {
                worker.destroyForcibly();
                worker.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private static Path writeDownloaded(OfficeWorkspaceStore store, Scope scope, Artifact artifact, Path target) throws Exception {
        byte[] decoded = Base64.getDecoder().decode(store.download(scope, artifact.id()).contentBase64());
        assertEquals(artifact.size(), decoded.length);
        assertEquals(artifact.sha256(), SandboxHmacSigner.sha256Hex(decoded));
        return Files.write(target, decoded);
    }

    private static Path findRepositoryRoot() {
        Path cursor = Path.of("").toAbsolutePath().normalize();
        while (cursor != null) {
            if (Files.isRegularFile(cursor.resolve("workers/sandbox-worker/src/cli.mjs"))
                    && Files.isDirectory(cursor.resolve("examples/skills/office-summary"))) {
                return cursor;
            }
            cursor = cursor.getParent();
        }
        throw new IllegalStateException("Repository root not found");
    }

    private static List<ManifestFileSpec> loadManifest(Path skillRoot) throws Exception {
        List<Path> files;
        try (Stream<Path> walk = Files.walk(skillRoot)) {
            files = walk.filter(Files::isRegularFile).sorted().toList();
        }
        List<ManifestFileSpec> specs = new ArrayList<>();
        for (Path file : files) {
            String relPath = skillRoot.relativize(file).toString().replace('\\', '/');
            if (relPath.startsWith(".") || relPath.contains("/.") || relPath.contains("__pycache__") || relPath.endsWith(".pyc")) {
                continue;
            }
            byte[] content = Files.readAllBytes(file);
            specs.add(new ManifestFileSpec(relPath, content.length, SandboxHmacSigner.sha256Hex(content)));
        }
        specs.sort(Comparator.comparing(ManifestFileSpec::path));
        return specs;
    }

    private static int findFreeLoopbackPort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    private static void waitForHealth(String baseUrl, Process worker, StringBuffer workerLogs) throws Exception {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (!worker.isAlive()) {
                throw new IllegalStateException("Sandbox worker exited early: " + workerLogs);
            }
            for (String path : List.of("/health", "/v1/health", "/healthz")) {
                try {
                    HttpRequest probe = HttpRequest.newBuilder(URI.create(baseUrl + path))
                            .timeout(Duration.ofSeconds(2)).GET().build();
                    HttpResponse<String> response = client.send(probe, HttpResponse.BodyHandlers.ofString());
                    if (response.statusCode() == 200) {
                        return;
                    }
                } catch (Exception ignored) {
                }
            }
            Thread.sleep(100L);
        }
        throw new IllegalStateException("Timed out waiting for sandbox health: " + workerLogs);
    }

    private static void drainStream(Process worker, StringBuffer logs) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(worker.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                logs.append(line).append('\n');
            }
        } catch (Exception ignored) {
        }
    }

    private static String resolvePythonCommand() {
        List<String> candidates = new ArrayList<>();
        String configured = System.getenv("REACHAI_SANDBOX_PYTHON_BIN");
        if (configured != null && !configured.isBlank()) {
            candidates.add(configured.trim());
        }
        candidates.add("python");
        candidates.add("python3");
        for (String candidate : candidates) {
            try {
                runPython(candidate, "import openpyxl, docx, pptx", List.of());
                return candidate;
            } catch (Exception ignored) {
            }
        }
        throw new IllegalStateException("No Python runtime with openpyxl, python-docx, python-pptx available");
    }

    private static void runPython(String pythonCmd, String code, List<String> extraArgs) throws Exception {
        List<String> command = new ArrayList<>(List.of(pythonCmd, "-I", "-X", "utf8", "-c", code));
        command.addAll(extraArgs);
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("Python command timed out");
        }
        if (process.exitValue() != 0) {
            throw new IllegalStateException("Python failed (" + process.exitValue() + "): " + output);
        }
    }
}
