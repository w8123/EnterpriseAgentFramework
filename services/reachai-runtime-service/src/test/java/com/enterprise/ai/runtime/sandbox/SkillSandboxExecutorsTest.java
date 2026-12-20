package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ExecutionRequest;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ExecutionResult;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ManifestFileSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkillSandboxExecutorsTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void sidecarExecutorSignsRequestsCachesPackagesAndRecoversFromCacheMiss(@TempDir Path tempDir) throws Exception {
        byte[] skillMd = "---\nname: calc\ndescription: demo\n---\n".getBytes(StandardCharsets.UTF_8);
        byte[] scriptPy = "print('ok')\n".getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(tempDir.resolve("scripts"));
        Files.write(tempDir.resolve("SKILL.md"), skillMd);
        Files.write(tempDir.resolve("scripts/run.py"), scriptPy);

        List<ManifestFileSpec> manifest = List.of(
                new ManifestFileSpec("SKILL.md", skillMd.length, SandboxHmacSigner.sha256Hex(skillMd)),
                new ManifestFileSpec("scripts/run.py", scriptPy.length, SandboxHmacSigner.sha256Hex(scriptPy)));

        AtomicInteger callIndex = new AtomicInteger();
        AtomicBoolean simulateRestartCacheMiss = new AtomicBoolean(false);
        List<Boolean> receivedFilesFlag = new ArrayList<>();
        AtomicReference<String> observedSignature = new AtomicReference<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/skills/execute", exchange -> {
            byte[] raw = exchange.getRequestBody().readAllBytes();
            observedSignature.set(exchange.getRequestHeaders().getFirst(SandboxHmacSigner.HEADER_SIGNATURE));
            JsonNode json = objectMapper.readTree(raw);
            boolean hasFiles = json.has("files") && json.get("files").isArray() && !json.get("files").isEmpty();
            receivedFilesFlag.add(hasFiles);
            int idx = callIndex.incrementAndGet();
            if (simulateRestartCacheMiss.getAndSet(false) && !hasFiles) {
                writeJson(exchange, 428, Map.of("ok", false, "code", "SANDBOX_PACKAGE_CACHE_MISS", "message", "miss"));
                return;
            }
            writeJson(exchange, 200, Map.of(
                    "ok", true,
                    "runtime", "python",
                    "scriptPath", "scripts/run.py",
                    "exitCode", 0,
                    "timedOut", false,
                    "durationMs", 12,
                    "stdout", "run-" + idx,
                    "stderr", ""));
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            SkillSandboxProperties props = new SkillSandboxProperties(
                    "sidecar", baseUrl, "shared-hmac-secret-123", 10_000, 30_000, 65_536, 6,
                    "python,node,shell", "", "", "python:3.12-slim", 120);
            SidecarHttpSkillSandboxExecutor executor = new SidecarHttpSkillSandboxExecutor(props, objectMapper);
            assertTrue(executor.available());

            ExecutionRequest req = new ExecutionRequest(
                    "company/calc",
                    "a".repeat(64),
                    "b".repeat(64),
                    tempDir,
                    manifest,
                    "scripts/run.py",
                    "python",
                    List.of("--fast"),
                    "",
                    Map.of(),
                    5_000,
                    65_536);

            // 1st call includes files
            ExecutionResult first = executor.execute(req);
            assertTrue(first.ok());
            assertEquals("run-1", first.stdout());
            assertNotNull(observedSignature.get());
            assertEquals(64, observedSignature.get().length());

            // 2nd call omits files (steady-state 1-RTT)
            ExecutionResult second = executor.execute(req);
            assertTrue(second.ok());
            assertEquals("run-2", second.stdout());

            // 3rd call simulates stateless replica restart (428 -> automatic retry with files)
            simulateRestartCacheMiss.set(true);
            ExecutionResult third = executor.execute(req);
            assertTrue(third.ok());
            assertEquals("run-4", third.stdout());

            assertEquals(List.of(true, false, false, true), receivedFilesFlag);

            // Local file tampering is caught before re-upload
            Files.writeString(tempDir.resolve("scripts/run.py"), "print('tampered!')\n");
            ExecutionRequest freshPkgReq = new ExecutionRequest(
                    "company/calc", "c".repeat(64), "d".repeat(64), tempDir, manifest,
                    "scripts/run.py", "python", List.of(), "", Map.of(), 5_000, 65_536);
            ExecutionResult tampered = executor.execute(freshPkgReq);
            assertFalse(tampered.ok());
            assertEquals("SKILL_PACKAGE_VERIFICATION_FAILED", tampered.errorCode());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void openSandboxRetriesTransientGetOnceButDoesNotRetryAuthorizationOrRunCode() throws Exception {
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger firstStatus = new AtomicInteger(503);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/sandboxes", exchange -> {
            try (exchange) {
                assertEquals("GET", exchange.getRequestMethod());
                exchange.sendResponseHeaders(reads.incrementAndGet() == 1 ? firstStatus.get() : 200, -1);
            }
        });
        server.start();
        try {
            SkillSandboxProperties props = new SkillSandboxProperties(
                    "opensandbox", "", "", 10_000, 30_000, 65_536, 6,
                    "python", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "test",
                    "sandbox:dev", 90);
            var executor = new OpenSandboxSkillSandboxExecutor(props, objectMapper);
            assertTrue(executor.probeControlPlane(false).ok());
            assertEquals(2, reads.get());
            firstStatus.set(403);
            reads.set(0);
            assertFalse(executor.probeControlPlane(false).ok());
            assertEquals(1, reads.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void openSandboxExecutorImplementsOfficialLifecycleEndpointsMultipartUploadSseStreamStdinAndWorkspace(
            @TempDir Path tempDir) throws Exception {
        byte[] skillMd = "---\nname: audit\ndescription: demo\n---\n".getBytes(StandardCharsets.UTF_8);
        byte[] scriptSh = "#!/bin/sh\necho ok\n".getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(tempDir.resolve("scripts"));
        Files.write(tempDir.resolve("SKILL.md"), skillMd);
        Files.write(tempDir.resolve("scripts/audit.sh"), scriptSh);

        List<ManifestFileSpec> manifest = List.of(
                new ManifestFileSpec("SKILL.md", skillMd.length, SandboxHmacSigner.sha256Hex(skillMd)),
                new ManifestFileSpec("scripts/audit.sh", scriptSh.length, SandboxHmacSigner.sha256Hex(scriptSh)));

        AtomicReference<String> apiKeyHeader = new AtomicReference<>();
        AtomicReference<JsonNode> createPayload = new AtomicReference<>();
        AtomicReference<String> execdTokenHeader = new AtomicReference<>();
        AtomicReference<String> multipartContentType = new AtomicReference<>();
        AtomicReference<String> multipartRawText = new AtomicReference<>();
        AtomicReference<JsonNode> commandPayload = new AtomicReference<>();
        AtomicInteger statusPolls = new AtomicInteger();
        AtomicReference<String> commandMode = new AtomicReference<>("sse_ok");
        AtomicBoolean createdDirectories = new AtomicBoolean(false);
        AtomicBoolean deletedSandbox = new AtomicBoolean(false);

        byte[] reportOutBytes = "quarter,total\nQ4,1280\n".getBytes(StandardCharsets.UTF_8);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/sandboxes", exchange -> {
            apiKeyHeader.set(exchange.getRequestHeaders().getFirst(OpenSandboxSkillSandboxExecutor.HEADER_API_KEY));
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            if ("GET".equals(method) && "/v1/sandboxes".equals(path)) {
                writeJson(exchange, 200, Map.of("items", List.of(), "total", 0));
                return;
            }
            if ("POST".equals(method) && "/v1/sandboxes".equals(path)) {
                createPayload.set(objectMapper.readTree(exchange.getRequestBody().readAllBytes()));
                statusPolls.set(0);
                writeJson(exchange, 202, Map.of(
                        "id", "sbx-99",
                        "status", Map.of("state", "Pending")));
                return;
            }
            if ("GET".equals(method) && "/v1/sandboxes/sbx-99".equals(path)) {
                int poll = statusPolls.incrementAndGet();
                writeJson(exchange, 200, Map.of(
                        "id", "sbx-99",
                        "status", Map.of("state", poll >= 1 ? "Running" : "Pending")));
                return;
            }
            if ("GET".equals(method) && "/v1/sandboxes/sbx-99/endpoints/44772".equals(path)) {
                // Official scheme-less endpoint + X-EXECD-ACCESS-TOKEN header
                String hostPort = "127.0.0.1:" + server.getAddress().getPort() + "/mock-execd";
                writeJson(exchange, 200, Map.of(
                        "endpoint", hostPort,
                        "headers", Map.of("X-EXECD-ACCESS-TOKEN", "execd-token-xyz")));
                return;
            }
            if ("DELETE".equals(method) && "/v1/sandboxes/sbx-99".equals(path)) {
                deletedSandbox.set(true);
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
                return;
            }
            writeJson(exchange, 404, Map.of());
        });
        server.createContext("/mock-execd/directories/list", exchange -> {
            execdTokenHeader.set(exchange.getRequestHeaders().getFirst("X-EXECD-ACCESS-TOKEN"));
            String query = exchange.getRequestURI().getQuery();
            if (query != null && query.contains("outputs")) {
                writeJson(exchange, 200, List.of(Map.of(
                        "path", "/workspace/.reachai_io/outputs/summary.csv",
                        "type", "file",
                        "size", reportOutBytes.length,
                        "mode", 644)));
                return;
            }
            writeJson(exchange, 200, List.of());
        });
        server.createContext("/mock-execd/directories", exchange -> {
            execdTokenHeader.set(exchange.getRequestHeaders().getFirst("X-EXECD-ACCESS-TOKEN"));
            JsonNode dirs = objectMapper.readTree(exchange.getRequestBody().readAllBytes());
            createdDirectories.set(dirs.has("/workspace"));
            writeJson(exchange, 200, Map.of());
        });
        server.createContext("/mock-execd/files/upload", exchange -> {
            execdTokenHeader.set(exchange.getRequestHeaders().getFirst("X-EXECD-ACCESS-TOKEN"));
            multipartContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            multipartRawText.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            writeJson(exchange, 200, Map.of());
        });
        server.createContext("/mock-execd/files/download", exchange -> {
            execdTokenHeader.set(exchange.getRequestHeaders().getFirst("X-EXECD-ACCESS-TOKEN"));
            exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
            exchange.sendResponseHeaders(200, reportOutBytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(reportOutBytes);
            }
        });
        server.createContext("/mock-execd/command", exchange -> {
            execdTokenHeader.set(exchange.getRequestHeaders().getFirst("X-EXECD-ACCESS-TOKEN"));
            commandPayload.set(objectMapper.readTree(exchange.getRequestBody().readAllBytes()));
            String mode = commandMode.get();
            if (mode.startsWith("bare_")) {
                String events = "{\"type\":\"init\",\"text\":\"id\"}\n\n{\"type\":\"ping\",\"text\":\"pong\"}\n\n"
                        + "{\"type\":\"stdout\",\"text\":\"REACHAI_PROBE_BEGIN\\n\"}\n\n"
                        + "{\"type\":\"stdout\",\"text\":\"REACHAI:python:3.12.16\\n\"}\n\n"
                        + "{\"type\":\"stdout\",\"text\":\"REACHAI_PROBE_END\\n\"}\n\n";
                writeSse(exchange, events + switch (mode) {
                    case "bare_no_exit" -> "{\"type\":\"execution_complete\"}\n\n";
                    case "bare_ok" -> "{\"type\":\"execution_complete\",\"exit_code\":0}\n\n";
                    case "bare_error" -> "{\"type\":\"error\",\"error\":{\"ename\":\"CommandExecError\",\"exit_code\":7}}\n\n";
                    default -> "";
                });
                return;
            }
            if ("incomplete_sse".equals(mode)) {
                writeSse(exchange, "data: {\"type\":\"init\",\"text\":\"cmd-1\"}\n\n"
                        + "data: {\"type\":\"stdout\",\"text\":\"partial\"}\n\n");
                return;
            }
            if ("timeout_sse".equals(mode)) {
                writeSse(exchange, "data: {\"type\":\"error\",\"error\":{\"ename\":\"CommandTimeout\",\"evalue\":\"timeout\"}}\n\n");
                return;
            }
            if ("nonzero_sse".equals(mode)) {
                writeSse(exchange, "data: {\"type\":\"stderr\",\"text\":\"boom\\n\"}\n\n"
                        + "data: {\"type\":\"error\",\"error\":{\"ename\":\"CommandExecError\",\"evalue\":\"7\",\"exit_code\":7}}\n\n");
                return;
            }
            writeSse(exchange, "data: {\"type\":\"init\",\"text\":\"cmd-1\"}\n\n"
                    + ": keepalive\n\n"
                    + "data: {\"type\":\"stdout\",\"text\":\"opensandbox-\"}\n\n"
                    + "data: {\"type\":\"stdout\",\"text\":\"ok\\n\"}\n\n"
                    + "data: {\"type\":\"execution_complete\",\"exit_code\":0,\"execution_time\":18}\n\n");
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            SkillSandboxProperties props = new SkillSandboxProperties(
                    "opensandbox", "", "", 10_000, 30_000, 65_536, 6,
                    "python,node,shell", baseUrl + "/v1", "osb-key-secret",
                    "ghcr.io/w8123/reachai-sandbox-full:dev", 90);
            OpenSandboxSkillSandboxExecutor executor = new OpenSandboxSkillSandboxExecutor(props, objectMapper);
            assertTrue(executor.available());
            assertTrue(executor.probeControlPlane(true).ok());

            byte[] seedBytes = "col\n1\n".getBytes(StandardCharsets.UTF_8);
            SkillSandboxExecutor.WorkspaceInput workspaceIn = new SkillSandboxExecutor.WorkspaceInput(
                    List.of(new SkillSandboxExecutor.WorkspaceFile(
                            "seed.csv",
                            java.util.Base64.getEncoder().encodeToString(seedBytes),
                            SandboxHmacSigner.sha256Hex(seedBytes))),
                    List.of());

            ExecutionRequest request = new ExecutionRequest(
                    "company/audit",
                    "e".repeat(64),
                    "f".repeat(64),
                    tempDir,
                    manifest,
                    "scripts/audit.sh",
                    "shell",
                    List.of("arg with space", "it's $(not-evaluated)"),
                    "hello-stdin",
                    Map.of("CUSTOM_FLAG", "yes", "PATH", "/evil"),
                    5_000,
                    65_536,
                    workspaceIn,
                    "ghcr.io/w8123/reachai-sandbox-office:v1.0.0");

            ExecutionResult res = executor.execute(request);
            assertTrue(res.ok(), res.errorMessage());
            assertEquals("OPENSANDBOX", res.backend());
            assertEquals("opensandbox-ok\n", res.stdout());
            assertEquals("osb-key-secret", apiKeyHeader.get());
            assertEquals("execd-token-xyz", execdTokenHeader.get());
            assertTrue(statusPolls.get() >= 1);
            assertTrue(createdDirectories.get());
            assertTrue(deletedSandbox.get());

            // Verify official CreateSandboxRequest fields & imageOverride
            JsonNode created = createPayload.get();
            assertEquals("ghcr.io/w8123/reachai-sandbox-office:v1.0.0", created.at("/image/uri").asText());
            assertEquals("tail", created.at("/entrypoint/0").asText());
            assertEquals("1000m", created.at("/resourceLimits/cpu").asText());
            assertEquals("1024Mi", created.at("/resourceLimits/memory").asText());
            assertEquals("deny", created.at("/networkPolicy/defaultAction").asText());
            assertEquals("company-audit", created.at("/metadata/reachai.skill").asText());
            assertTrue(created.at("/metadata/reachai.pkg").asText().length() <= 63);

            // Verify RFC 7578 multipart/form-data upload including manifest files, stdin, and workspace inputs
            assertTrue(multipartContentType.get().startsWith("multipart/form-data; boundary="));
            assertTrue(multipartRawText.get().contains("name=\"metadata\"; filename=\"metadata.json\"\r\n"));
            assertTrue(multipartRawText.get().contains("/workspace/scripts/audit.sh"));
            assertTrue(multipartRawText.get().contains("/tmp/.reachai_stdin"));
            assertTrue(multipartRawText.get().contains("/workspace/.reachai_io/inputs/seed.csv"));

            // Verify RunCommandRequest timeout, stdin redirection, forbidden env stripping, and workspace env vars
            JsonNode cmd = commandPayload.get();
            assertEquals(5_000, cmd.path("timeout").asInt());
            assertEquals(
                    "'sh' '/workspace/scripts/audit.sh' 'arg with space' 'it'\"'\"'s $(not-evaluated)' < '/tmp/.reachai_stdin'",
                    cmd.path("command").asText());
            assertEquals("yes", cmd.at("/envs/CUSTOM_FLAG").asText());
            assertFalse(cmd.path("envs").has("PATH"));
            assertEquals("/workspace/.reachai_io/outputs", cmd.at("/envs/REACHAI_OUTPUTS_DIR").asText());

            // Verify Office workspace output download & SHA-256 verification
            assertNotNull(res.workspace());
            assertEquals(1, res.workspace().outputs().size());
            assertEquals("summary.csv", res.workspace().outputs().get(0).name());
            assertEquals(SandboxHmacSigner.sha256Hex(reportOutBytes), res.workspace().outputs().get(0).sha256());

            commandMode.set("bare_ok");
            assertEquals(Map.of("python", "3.12.16"), executor.inspectImage(props.openSandboxImage()));
            commandMode.set("bare_error");
            assertEquals(7, executor.execute(request).exitCode());
            commandMode.set("bare_no_exit");
            assertEquals("OPENSANDBOX_INCOMPLETE_RESULT", executor.execute(request).errorCode());
            commandMode.set("bare_incomplete");
            assertEquals("OPENSANDBOX_INCOMPLETE_RESULT", executor.execute(request).errorCode());

            // Verify incomplete SSE stream -> fail closed + sandbox deleted
            commandMode.set("incomplete_sse");
            deletedSandbox.set(false);
            assertEquals("OPENSANDBOX_INCOMPLETE_RESULT", executor.execute(request).errorCode());
            assertTrue(deletedSandbox.get());

            // Verify CommandTimeout SSE event -> timedOut=true + SANDBOX_EXECUTION_TIMEOUT + sandbox deleted
            commandMode.set("timeout_sse");
            deletedSandbox.set(false);
            ExecutionResult timedOutRes = executor.execute(request);
            assertFalse(timedOutRes.ok());
            assertTrue(timedOutRes.timedOut());
            assertEquals("SANDBOX_EXECUTION_TIMEOUT", timedOutRes.errorCode());
            assertTrue(deletedSandbox.get());

            // Verify CommandExecError SSE event -> non-zero exitCode + stderr preserved
            commandMode.set("nonzero_sse");
            ExecutionResult nonZeroRes = executor.execute(request);
            assertFalse(nonZeroRes.ok());
            assertEquals(7, nonZeroRes.exitCode());
            assertEquals("boom\n", nonZeroRes.stderr());
            assertEquals("SANDBOX_NON_ZERO_EXIT", nonZeroRes.errorCode());
        } finally {
            server.stop(0);
        }
    }

    private void writeSse(com.sun.net.httpserver.HttpExchange exchange, String sseText) throws IOException {
        byte[] bytes = sseText.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private void writeJson(com.sun.net.httpserver.HttpExchange exchange, int status, Object payload) throws IOException {
        byte[] bytes = objectMapper.writeValueAsBytes(payload);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
