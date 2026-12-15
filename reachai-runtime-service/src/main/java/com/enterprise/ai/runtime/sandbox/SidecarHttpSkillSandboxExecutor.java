package com.enterprise.ai.runtime.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Stateless Sidecar HTTP executor targeting {@code reachai-sandbox} ({@code POST /v1/skills/execute}).
 *
 * <p>Uses content-addressed package caching: steady-state calls send only {@code packageSha256} and
 * {@code scriptPath} in a single lightweight RPC, and transparently self-heal on HTTP 428
 * ({@code SANDBOX_PACKAGE_CACHE_MISS}) across stateless or multi-replica sandbox pods.</p>
 */
public final class SidecarHttpSkillSandboxExecutor implements SkillSandboxExecutor {

    private static final String EXECUTE_PATH = "/v1/skills/execute";
    private static final int MAX_REMEMBERED_PACKAGES = 256;
    private static final String RESPONSE_TOO_LARGE_CODE = "SANDBOX_RESPONSE_TOO_LARGE";
    private static final long MAX_WORKSPACE_RAW_BYTES = 8L * 1024L * 1024L;
    private static final long MAX_WORKSPACE_JSON_BYTES = ((MAX_WORKSPACE_RAW_BYTES + 2L) / 3L) * 4L + (32L * 1024L);
    private static final long RESPONSE_ENVELOPE_BYTES = 256L * 1024L;
    private static final long MAX_BOUNDED_STREAM_OUTPUT_BYTES = 8L * 1024L * 1024L;
    private static final int STREAM_BUFFER_BYTES = 8_192;

    private final SkillSandboxProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Set<String> uploadedPackageDigests;

    public SidecarHttpSkillSandboxExecutor(SkillSandboxProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(3_000L))
                .build());
    }

    public SidecarHttpSkillSandboxExecutor(SkillSandboxProperties properties,
                                           ObjectMapper objectMapper,
                                           HttpClient httpClient) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.uploadedPackageDigests = Collections.newSetFromMap(Collections.synchronizedMap(
                new LinkedHashMap<>(64, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                        return size() > MAX_REMEMBERED_PACKAGES;
                    }
                }));
    }

    @Override
    public String backendName() {
        return "SIDECAR";
    }

    @Override
    public boolean available() {
        return StringUtils.hasText(properties.url()) && StringUtils.hasText(properties.sharedSecret());
    }

    @Override
    public ExecutionResult execute(ExecutionRequest request) {
        return execute(request, null);
    }

    @Override
    public ExecutionResult executeCode(ExecutionRequest request, String program) {
        return execute(request, Objects.requireNonNull(program, "program"));
    }

    ExecutionResult execute(ExecutionRequest request, String program) {
        long startedNs = System.nanoTime();
        if (!available()) {
            return ExecutionResult.failure(backendName(), request.runtime(), request.scriptPath(),
                    "SKILL_SANDBOX_MISCONFIGURED",
                    "Sidecar skill sandbox requires both reachai.runtime.skill-sandbox.url and shared-secret",
                    0L);
        }

        String packageDigest = program == null ? request.packageSha256().toLowerCase() : "";
        boolean alreadyUploaded = uploadedPackageDigests.contains(packageDigest);
        try {
            HttpOutcome outcome = sendExecuteRequest(request, program == null && !alreadyUploaded, program);
            if (program == null && !RESPONSE_TOO_LARGE_CODE.equals(outcome.errorCode())
                    && (outcome.statusCode() == 428 || "SANDBOX_PACKAGE_CACHE_MISS".equals(outcome.errorCode()))) {
                uploadedPackageDigests.remove(packageDigest);
                outcome = sendExecuteRequest(request, true, null);
            }
            long elapsedMs = Math.max(0L, (System.nanoTime() - startedNs) / 1_000_000L);
            if (outcome.statusCode() == 200 && outcome.json() != null) {
                if (program == null) uploadedPackageDigests.add(packageDigest);
                JsonNode body = outcome.json();
                boolean ok = body.path("ok").asBoolean(false);
                boolean timedOut = body.path("timedOut").asBoolean(false);
                Integer exitCode = body.hasNonNull("exitCode") && body.get("exitCode").canConvertToInt()
                        ? body.get("exitCode").asInt() : null;
                long reportedDuration = body.path("durationMs").asLong(elapsedMs);
                String resolvedRuntime = textOrDefault(body, "runtime", request.runtime());
                String resolvedScriptPath = textOrDefault(body, "scriptPath", request.scriptPath());
                WorkspaceOutput workspaceOutput = null;
                if (request.workspace() != null && ok) {
                    workspaceOutput = parseWorkspaceOutput(body.get("workspace"));
                    if (workspaceOutput == null) {
                        return ExecutionResult.failure(
                                backendName(),
                                resolvedRuntime,
                                resolvedScriptPath,
                                "SANDBOX_INVALID_WORKSPACE_RESPONSE",
                                "Skill sandbox sidecar omitted or returned malformed workspace response",
                                reportedDuration);
                    }
                }
                return new ExecutionResult(
                        ok,
                        backendName(),
                        resolvedRuntime,
                        resolvedScriptPath,
                        exitCode,
                        timedOut,
                        reportedDuration,
                        textOrDefault(body, "stdout", ""),
                        textOrDefault(body, "stderr", ""),
                        body.path("stdoutTruncated").asBoolean(false),
                        body.path("stderrTruncated").asBoolean(false),
                        ok ? null : (timedOut ? "SANDBOX_EXECUTION_TIMEOUT" : "SANDBOX_NON_ZERO_EXIT"),
                        ok ? null : (timedOut ? "Skill script timed out" : "Skill script exited with non-zero status"),
                        workspaceOutput);
            }

            String errCode = StringUtils.hasText(outcome.errorCode())
                    ? outcome.errorCode()
                    : "SANDBOX_HTTP_" + outcome.statusCode();
            String errMsg = StringUtils.hasText(outcome.errorMessage())
                    ? outcome.errorMessage()
                    : "Skill sandbox sidecar returned HTTP " + outcome.statusCode();
            return ExecutionResult.failure(backendName(), request.runtime(), request.scriptPath(),
                    errCode, errMsg, elapsedMs);
        } catch (IllegalStateException tamper) {
            long elapsedMs = Math.max(0L, (System.nanoTime() - startedNs) / 1_000_000L);
            return ExecutionResult.failure(backendName(), request.runtime(), request.scriptPath(),
                    "SKILL_PACKAGE_VERIFICATION_FAILED", tamper.getMessage(), elapsedMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            long elapsedMs = Math.max(0L, (System.nanoTime() - startedNs) / 1_000_000L);
            return ExecutionResult.failure(backendName(), request.runtime(), request.scriptPath(),
                    "SKILL_SANDBOX_INTERRUPTED", "Skill sandbox call was interrupted", elapsedMs);
        } catch (Exception ex) {
            long elapsedMs = Math.max(0L, (System.nanoTime() - startedNs) / 1_000_000L);
            return ExecutionResult.failure(backendName(), request.runtime(), request.scriptPath(),
                    "SKILL_SANDBOX_UNAVAILABLE", "Skill sandbox sidecar is unreachable: " + ex.getClass().getSimpleName(),
                    elapsedMs);
        }
    }

    private HttpOutcome sendExecuteRequest(ExecutionRequest request, boolean includeFiles, String program)
            throws IOException, InterruptedException {
        URI endpoint = URI.create(properties.url() + (program == null ? EXECUTE_PATH : "/v1/code/execute"));
        String canonicalPath = endpoint.getRawPath();
        Map<String, Object> payload = new LinkedHashMap<>();
        if (program != null) {
            payload.put("code", program);
        } else {
            payload.put("packageSha256", request.packageSha256());
            payload.put("scriptPath", request.scriptPath());
            payload.put("args", request.args());
        }
        if (StringUtils.hasText(request.contentTreeSha256())) {
            payload.put("contentTreeSha256", request.contentTreeSha256());
        }
        if (StringUtils.hasText(request.runtime())) {
            payload.put("runtime", request.runtime());
        }
        if (request.stdin() != null) {
            payload.put("stdin", request.stdin());
        }
        if (!request.env().isEmpty()) {
            payload.put("env", request.env());
        }
        payload.put("timeoutMs", request.timeoutMs());
        payload.put("maxOutputBytes", request.maxOutputBytes());
        if (includeFiles) {
            payload.put("files", readVerifiedPackageFiles(request));
        }
        if (request.workspace() != null) {
            payload.put("workspace", serializeWorkspaceInput(request.workspace()));
        }

        byte[] rawBody = objectMapper.writeValueAsBytes(payload);
        Map<String, String> authHeaders = SandboxHmacSigner.sign(
                properties.sharedSecret(), "POST", canonicalPath, rawBody);

        HttpRequest.Builder httpBuilder = HttpRequest.newBuilder()
                .uri(endpoint)
                .timeout(Duration.ofMillis(Math.max(5_000L, request.timeoutMs() + 5_000L)))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(rawBody));
        authHeaders.forEach(httpBuilder::header);

        long maxResponseBytes = maxAllowedResponseBytes(request);
        HttpResponse<InputStream> response = httpClient.send(
                httpBuilder.build(), HttpResponse.BodyHandlers.ofInputStream());
        byte[] responseBytes;
        try (InputStream responseStream = response.body()) {
            HttpHeaders headers = response.headers();
            if (headers != null && headers.firstValueAsLong("Content-Length").orElse(0L) > maxResponseBytes) {
                responseBytes = null;
            } else {
                responseBytes = readBoundedBytes(responseStream, maxResponseBytes);
            }
        }
        if (responseBytes == null) {
            return new HttpOutcome(
                    response.statusCode(),
                    null,
                    RESPONSE_TOO_LARGE_CODE,
                    "Skill sandbox sidecar response exceeded maximum allowed size of " + maxResponseBytes + " bytes");
        }
        JsonNode parsed = null;
        if (responseBytes.length > 0) {
            try {
                JsonNode candidate = objectMapper.readTree(responseBytes);
                if (candidate != null && candidate.isObject()) {
                    parsed = candidate;
                }
            } catch (Exception ignored) {
                parsed = null;
            }
        }
        String code = parsed != null && parsed.hasNonNull("code") ? parsed.get("code").asText() : null;
        String message = parsed != null && parsed.hasNonNull("message") ? parsed.get("message").asText() : null;
        return new HttpOutcome(response.statusCode(), parsed, code, message);
    }

    static List<Map<String, String>> readVerifiedPackageFiles(ExecutionRequest request) throws IOException {
        Path root = Objects.requireNonNull(request.materializedSkillRoot(), "materializedSkillRoot")
                .toAbsolutePath().normalize();
        List<Map<String, String>> entries = new ArrayList<>(request.manifestFiles().size());
        for (ManifestFileSpec spec : request.manifestFiles()) {
            Path target = root.resolve(spec.path().replace('/', java.io.File.separatorChar)).normalize();
            if (!target.startsWith(root) || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalStateException("Materialized Skill file is missing or symlinked: " + spec.path());
            }
            byte[] bytes = Files.readAllBytes(target);
            if (bytes.length != spec.size()) {
                throw new IllegalStateException("Materialized Skill file size mismatch: " + spec.path());
            }
            String actualSha = SandboxHmacSigner.sha256Hex(bytes);
            if (!actualSha.equalsIgnoreCase(spec.sha256())) {
                throw new IllegalStateException("Materialized Skill file SHA-256 mismatch: " + spec.path());
            }
            Map<String, String> item = new LinkedHashMap<>(3);
            item.put("path", spec.path());
            item.put("contentBase64", Base64.getEncoder().encodeToString(bytes));
            item.put("sha256", actualSha);
            entries.add(item);
        }
        return entries;
    }

    private static long maxAllowedResponseBytes(ExecutionRequest request) {
        long boundedOutputBytes = Math.min(
                Math.max(0L, (long) request.maxOutputBytes()),
                MAX_BOUNDED_STREAM_OUTPUT_BYTES);
        long workspaceBytes = request.workspace() == null ? 0L : MAX_WORKSPACE_JSON_BYTES;
        return RESPONSE_ENVELOPE_BYTES + (boundedOutputBytes * 3L) + workspaceBytes;
    }

    private static byte[] readBoundedBytes(InputStream inputStream, long maxBytes) throws IOException {
        if (inputStream == null) {
            return new byte[0];
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[STREAM_BUFFER_BYTES];
        long totalBytes = 0L;
        int bytesRead;
        while ((bytesRead = inputStream.read(buffer)) != -1) {
            totalBytes += bytesRead;
            if (totalBytes > maxBytes) {
                return null;
            }
            output.write(buffer, 0, bytesRead);
        }
        return output.toByteArray();
    }

    private static Map<String, Object> serializeWorkspaceInput(WorkspaceInput workspace) {
        Map<String, Object> serialized = new LinkedHashMap<>(2);
        serialized.put("inputs", serializeWorkspaceFiles(Objects.requireNonNull(workspace.inputs(), "inputs")));
        serialized.put("work", serializeWorkspaceFiles(Objects.requireNonNull(workspace.work(), "work")));
        return serialized;
    }

    private static List<Map<String, String>> serializeWorkspaceFiles(List<WorkspaceFile> files) {
        List<Map<String, String>> entries = new ArrayList<>(files.size());
        for (WorkspaceFile file : files) {
            Objects.requireNonNull(file, "workspaceFile");
            Map<String, String> item = new LinkedHashMap<>(3);
            item.put("name", file.name());
            item.put("contentBase64", file.contentBase64());
            item.put("sha256", file.sha256());
            entries.add(item);
        }
        return entries;
    }

    private static WorkspaceOutput parseWorkspaceOutput(JsonNode workspaceNode) {
        if (workspaceNode == null || !workspaceNode.isObject()) {
            return null;
        }
        List<WorkspaceFile> outputs = parseWorkspaceFiles(workspaceNode.get("outputs"));
        List<WorkspaceFile> work = parseWorkspaceFiles(workspaceNode.get("work"));
        if (outputs == null || work == null) {
            return null;
        }
        return new WorkspaceOutput(outputs, work);
    }

    private static List<WorkspaceFile> parseWorkspaceFiles(JsonNode filesNode) {
        if (filesNode == null || !filesNode.isArray()) {
            return null;
        }
        List<WorkspaceFile> files = new ArrayList<>(filesNode.size());
        for (JsonNode itemNode : filesNode) {
            if (itemNode == null || !itemNode.isObject()) {
                return null;
            }
            JsonNode nameNode = itemNode.get("name");
            JsonNode contentNode = itemNode.get("contentBase64");
            JsonNode shaNode = itemNode.get("sha256");
            if (nameNode == null || !nameNode.isTextual()
                    || contentNode == null || !contentNode.isTextual()
                    || shaNode == null || !shaNode.isTextual()) {
                return null;
            }
            files.add(new WorkspaceFile(nameNode.asText(), contentNode.asText(), shaNode.asText()));
        }
        return files;
    }

    private static String textOrDefault(JsonNode node, String field, String fallback) {
        return node != null && node.hasNonNull(field) ? node.get(field).asText(fallback) : fallback;
    }

    private record HttpOutcome(int statusCode, JsonNode json, String errorCode, String errorMessage) {
    }
}
