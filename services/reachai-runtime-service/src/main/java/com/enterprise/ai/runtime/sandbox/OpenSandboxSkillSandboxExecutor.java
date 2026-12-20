package com.enterprise.ai.runtime.sandbox;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Native Alibaba OpenSandbox executor aligned with {@code specs/sandbox-lifecycle.yml} and
 * {@code specs/execd-api.yaml}.
 *
 * <p>Lifecycle flow per governed invocation:
 * <ol>
 *   <li>{@code POST /v1/sandboxes} with target OCI image, {@code entrypoint}, {@code resourceLimits},
 *       {@code timeout >= 60}, and default-deny {@code networkPolicy}.</li>
 *   <li>Wait for {@code status.state == "Running"} (polling {@code GET /v1/sandboxes/{id}} when async)
 *       and discover the data-plane {@code execd} endpoint + token headers via
 *       {@code GET /v1/sandboxes/{id}/endpoints/44772}.</li>
 *   <li>Initialize {@code /workspace} directories via {@code POST /directories} and upload
 *       SHA-256-verified Skill files, optional {@code stdin}, and optional Office {@link WorkspaceInput}
 *       files via RFC 7578 {@code multipart/form-data} {@code POST /files/upload}.</li>
 *   <li>Execute the POSIX-quoted command via {@code POST /command} and stream bounded SSE
 *       {@code ServerStreamEvent} frames ({@code stdout}, {@code stderr}, {@code execution_complete},
 *       {@code error}: {@code CommandTimeout} / {@code CommandExecError}).</li>
 *   <li>Collect Office {@link WorkspaceOutput} artifacts via {@code GET /directories/list} and
 *       {@code GET /files/download}, then destroy the sandbox in {@code finally} via
 *       {@code DELETE /v1/sandboxes/{id}}.</li>
 * </ol></p>
 */
public final class OpenSandboxSkillSandboxExecutor implements SkillSandboxExecutor {

    public static final String HEADER_API_KEY = "OPEN-SANDBOX-API-KEY";
    public static final String HEADER_EXECD_TOKEN = "X-EXECD-ACCESS-TOKEN";
    public static final int EXECD_PORT = 44772;

    private static final String WORKSPACE_ROOT = "/workspace";
    private static final String IO_ROOT = "/workspace/.reachai_io";
    private static final String INPUTS_DIR = IO_ROOT + "/inputs";
    private static final String WORK_DIR = IO_ROOT + "/work";
    private static final String OUTPUTS_DIR = IO_ROOT + "/outputs";
    private static final String STDIN_FILE = "/tmp/.reachai_stdin";
    private static final String PYTHON_BOOT_SCRIPT =
            "import os,runpy,sys;p=os.path.abspath(sys.argv[1]);sys.argv=sys.argv[1:];"
                    + "sys.path.insert(0,os.path.dirname(p));runpy.run_path(p,run_name='__main__')";

    private static final int MAX_WORKSPACE_FILES_PER_DIRECTION = 8;
    private static final int MAX_WORKSPACE_FILE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_WORKSPACE_TOTAL_BYTES = 8 * 1024 * 1024;
    private static final int MAX_BASENAME_LENGTH = 120;
    private static final int MAX_SSE_LINE_BYTES = 512 * 1024;
    private static final int MAX_JSON_CONTROL_BYTES = 256 * 1024;
    private static final long PROVISION_READY_TIMEOUT_MS = 20_000L;
    private static final long PROVISION_POLL_INTERVAL_MS = 250L;

    private static final Pattern ENV_KEY_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{0,63}$");
    private static final Pattern SHA256_PATTERN = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final Set<String> ALLOWED_IO_EXTENSIONS = Set.of(
            ".xlsx", ".docx", ".pptx", ".csv", ".txt", ".json", ".png", ".pdf");
    private static final Set<String> FORBIDDEN_ENV_KEYS = Set.of(
            "PATH", "HOME", "USER", "LOGNAME", "SHELL", "TMPDIR", "TEMP", "TMP",
            "IFS", "ENV", "BASH_ENV", "CDPATH", "PYTHONPATH", "PYTHONHOME",
            "PYTHONSTARTUP", "PYTHONINSPECT", "NODE_OPTIONS", "NODE_PATH", "NODE_EXTRA_CA_CERTS");

    private final SkillSandboxProperties properties;
    private final String defaultImage;
    private final String cpuLimit;
    private final String memoryLimit;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenSandboxSkillSandboxExecutor(SkillSandboxProperties properties, ObjectMapper objectMapper) {
        this(properties,
                properties.openSandboxImage(),
                properties.openSandboxCpu(),
                properties.openSandboxMemory(),
                objectMapper,
                OpenSandboxHttpClient.create(properties, Duration.ofSeconds(5)));
    }

    public OpenSandboxSkillSandboxExecutor(SkillSandboxProperties properties,
                                           ObjectMapper objectMapper,
                                           HttpClient httpClient) {
        this(properties,
                properties.openSandboxImage(),
                properties.openSandboxCpu(),
                properties.openSandboxMemory(),
                objectMapper,
                httpClient);
    }

    public OpenSandboxSkillSandboxExecutor(SkillSandboxProperties properties,
                                           String defaultImage,
                                           String cpuLimit,
                                           String memoryLimit,
                                           ObjectMapper objectMapper,
                                           HttpClient httpClient) {
        this.properties = Objects.requireNonNull(properties, "properties");
        this.defaultImage = StringUtils.hasText(defaultImage) ? defaultImage.trim() : properties.openSandboxImage();
        this.cpuLimit = StringUtils.hasText(cpuLimit) ? cpuLimit.trim() : properties.openSandboxCpu();
        this.memoryLimit = StringUtils.hasText(memoryLimit) ? memoryLimit.trim() : properties.openSandboxMemory();
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
    }

    public String defaultImage() {
        return defaultImage;
    }

    @Override
    public String backendName() {
        return "OPENSANDBOX";
    }

    @Override
    public boolean available() {
        return StringUtils.hasText(properties.openSandboxUrl());
    }

    @Override
    public ExecutionResult execute(ExecutionRequest request) {
        return doExecute(request, null);
    }

    @Override
    public ExecutionResult executeCode(ExecutionRequest request, String program) {
        return doExecute(request, Objects.requireNonNull(program, "program"));
    }

    /**
     * Probes the OpenSandbox Lifecycle control plane ({@code GET /v1/sandboxes?page=1&pageSize=1})
     * to verify network reachability and {@code OPEN-SANDBOX-API-KEY} validity without booting containers.
     */
    public ControlPlaneProbe probeControlPlane(boolean activeCheck) {
        // Retry only the read-only preflight, never a provisioning or execution request.
        return probeControlPlaneOnce(activeCheck, true);
    }

    private ControlPlaneProbe probeControlPlaneOnce(boolean activeCheck, boolean retry) {
        if (!available()) {
            return new ControlPlaneProbe(false, "OpenSandbox 服务地址未配置");
        }
        try {
            String base = lifecycleBaseUrl(properties.openSandboxUrl());
            URI uri = URI.create(base + "/sandboxes?page=1&pageSize=1");
            HttpRequest req = lifecycleRequestBuilder(uri, activeCheck ? 6_000L : 3_000L)
                    .GET()
                    .build();
            HttpResponse<InputStream> res = httpClient.send(req, HttpResponse.BodyHandlers.ofInputStream());
            byte[] bodyBytes;
            try (InputStream in = res.body()) {
                bodyBytes = readBounded(in, MAX_JSON_CONTROL_BYTES);
            }
            int code = res.statusCode();
            if (code == 200) {
                if (bodyBytes == null) {
                    return new ControlPlaneProbe(false, "OpenSandbox 控制面探测响应超过安全上限");
                }
                if (bodyBytes.length > 0) {
                    JsonNode json = objectMapper.readTree(bodyBytes);
                    if (json == null || !json.isObject()) {
                        return new ControlPlaneProbe(false, "OpenSandbox 控制面返回了无效的 JSON 响应");
                    }
                }
                return new ControlPlaneProbe(true, "OpenSandbox 控制面在线");
            }
            if (code == 401 || code == 403) {
                return new ControlPlaneProbe(false, "OpenSandbox API Key 鉴权失败（HTTP " + code + "）");
            }
            if (retry && (code == 502 || code == 503 || code == 504)) {
                return probeControlPlaneOnce(activeCheck, false);
            }
            return new ControlPlaneProbe(false, "OpenSandbox 控制面返回异常状态（HTTP " + code + "）");
        } catch (HttpTimeoutException timeout) {
            if (retry) return probeControlPlaneOnce(activeCheck, false);
            return new ControlPlaneProbe(false, "OpenSandbox 控制面连接超时");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new ControlPlaneProbe(false, "OpenSandbox 控制面探测被中断");
        } catch (Exception ex) {
            if (retry && ex instanceof IOException && !(ex instanceof javax.net.ssl.SSLException)
                    && !(ex instanceof com.fasterxml.jackson.core.JsonProcessingException)
                    && !Thread.currentThread().isInterrupted()) {
                return probeControlPlaneOnce(activeCheck, false);
            }
            return new ControlPlaneProbe(false, "OpenSandbox 控制面不可达或尚未启动");
        }
    }

    private ExecutionResult doExecute(ExecutionRequest request, String program) {
        long startedNs = System.nanoTime();
        if (!available()) {
            return ExecutionResult.failure(backendName(), request.runtime(), request.scriptPath(),
                    "OPENSANDBOX_URL_MISSING",
                    "OpenSandbox backend requires reachai.runtime.skill-sandbox.opensandbox.url",
                    0L);
        }

        String targetImage = StringUtils.hasText(request.imageOverride())
                ? request.imageOverride().trim()
                : defaultImage;
        if (!StringUtils.hasText(targetImage)) {
            return ExecutionResult.failure(backendName(), request.runtime(), request.scriptPath(),
                    "OPENSANDBOX_IMAGE_MISSING",
                    "OpenSandbox target image is not configured",
                    0L);
        }

        String sandboxId = null;
        try {
            List<StagedUpload> uploads = prepareUploads(request, program);
            ProvisionedSandbox sandbox = createAndResolveSandbox(request, targetImage);
            sandboxId = sandbox.id();
            initializeDirectories(sandbox, request, uploads);
            uploadFilesMultipart(sandbox, uploads);
            CommandOutcome cmd = runCommandStream(sandbox, request, program != null);
            long elapsedMs = Math.max(0L, (System.nanoTime() - startedNs) / 1_000_000L);
            if (cmd.failureResult() != null) {
                return cmd.failureResult();
            }

            boolean ok = !cmd.timedOut() && cmd.exitCode() != null && cmd.exitCode() == 0;
            WorkspaceOutput workspaceOutput = null;
            if (ok && request.workspace() != null) {
                workspaceOutput = collectWorkspaceOutput(sandbox);
            }

            return new ExecutionResult(
                    ok,
                    backendName(),
                    request.runtime(),
                    request.scriptPath(),
                    cmd.timedOut() ? null : cmd.exitCode(),
                    cmd.timedOut(),
                    elapsedMs,
                    cmd.stdout(),
                    cmd.stderr(),
                    cmd.stdoutTruncated(),
                    cmd.stderrTruncated(),
                    ok ? null : (cmd.timedOut() ? "SANDBOX_EXECUTION_TIMEOUT" : "SANDBOX_NON_ZERO_EXIT"),
                    ok ? null : (cmd.timedOut()
                            ? "OpenSandbox command timed out"
                            : "OpenSandbox command exited with " + cmd.exitCode()),
                    workspaceOutput);
        } catch (SandboxWorkspaceValidationException workspaceError) {
            long elapsedMs = Math.max(0L, (System.nanoTime() - startedNs) / 1_000_000L);
            return ExecutionResult.failure(backendName(), request.runtime(), request.scriptPath(),
                    workspaceError.code(), workspaceError.getMessage(), elapsedMs);
        } catch (IllegalStateException verificationFailure) {
            long elapsedMs = Math.max(0L, (System.nanoTime() - startedNs) / 1_000_000L);
            return ExecutionResult.failure(backendName(), request.runtime(), request.scriptPath(),
                    "SKILL_PACKAGE_VERIFICATION_FAILED", verificationFailure.getMessage(), elapsedMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            long elapsedMs = Math.max(0L, (System.nanoTime() - startedNs) / 1_000_000L);
            return ExecutionResult.failure(backendName(), request.runtime(), request.scriptPath(),
                    "OPENSANDBOX_INTERRUPTED", "OpenSandbox execution was interrupted", elapsedMs);
        } catch (Exception ex) {
            long elapsedMs = Math.max(0L, (System.nanoTime() - startedNs) / 1_000_000L);
            return ExecutionResult.failure(backendName(), request.runtime(), request.scriptPath(),
                    "OPENSANDBOX_EXECUTION_FAILED",
                    "OpenSandbox request failed: " + ex.getMessage(),
                    elapsedMs);
        } finally {
            if (StringUtils.hasText(sandboxId)) {
                deleteSandboxQuietly(sandboxId);
            }
        }
    }

    private List<StagedUpload> prepareUploads(ExecutionRequest request, String program) throws IOException {
        List<StagedUpload> uploads = new ArrayList<>();
        if (program != null) {
            String cleanScript = sanitizeRelativePath(request.scriptPath());
            uploads.add(new StagedUpload(
                    WORKSPACE_ROOT + "/" + cleanScript,
                    fileNameOf(cleanScript),
                    program.getBytes(StandardCharsets.UTF_8),
                    600));
        } else {
            Path root = Objects.requireNonNull(request.materializedSkillRoot(), "materializedSkillRoot")
                    .toAbsolutePath().normalize();
            for (ManifestFileSpec spec : request.manifestFiles()) {
                String cleanRel = sanitizeRelativePath(spec.path());
                Path target = root.resolve(cleanRel.replace('/', java.io.File.separatorChar)).normalize();
                if (!target.startsWith(root) || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IllegalStateException("Materialized Skill file missing or symlinked: " + spec.path());
                }
                byte[] bytes = Files.readAllBytes(target);
                if (bytes.length != spec.size()
                        || !SandboxHmacSigner.sha256Hex(bytes).equalsIgnoreCase(spec.sha256())) {
                    throw new IllegalStateException("Materialized Skill file failed integrity check: " + spec.path());
                }
                int octalMode = cleanRel.matches(".*\\.(sh|bash|py|js|mjs|cjs)$") ? 755 : 644;
                uploads.add(new StagedUpload(
                        WORKSPACE_ROOT + "/" + cleanRel,
                        fileNameOf(cleanRel),
                        bytes,
                        octalMode));
            }
        }

        if (request.stdin() != null && !request.stdin().isEmpty()) {
            uploads.add(new StagedUpload(
                    STDIN_FILE,
                    ".reachai_stdin",
                    request.stdin().getBytes(StandardCharsets.UTF_8),
                    600));
        }

        if (request.workspace() != null) {
            WorkspaceBudget budget = new WorkspaceBudget();
            stageWorkspaceFiles(uploads, request.workspace().inputs(), INPUTS_DIR, "inputs", true, budget);
            stageWorkspaceFiles(uploads, request.workspace().work(), WORK_DIR, "work", false, budget);
        }
        return uploads;
    }

    private static void stageWorkspaceFiles(List<StagedUpload> uploads,
                                            List<WorkspaceFile> files,
                                            String targetDir,
                                            String label,
                                            boolean restrictExtension,
                                            WorkspaceBudget budget) {
        if (files == null || files.isEmpty()) {
            return;
        }
        Set<String> seenLower = new LinkedHashSet<>();
        for (WorkspaceFile item : files) {
            if (item == null) {
                throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_INVALID",
                        "Workspace " + label + " entry must not be null");
            }
            String cleanName = validateWorkspaceBasename(item.name(), restrictExtension, seenLower, label);
            if (++budget.fileCount > MAX_WORKSPACE_FILES_PER_DIRECTION) {
                throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_LIMIT_EXCEEDED",
                        "Workspace exceeds 8 file limit");
            }
            String sha = item.sha256();
            if (sha == null || !SHA256_PATTERN.matcher(sha).matches()) {
                throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_INVALID",
                        "Invalid sha256 in " + label);
            }
            String b64 = item.contentBase64();
            if (b64 == null || (b64.length() % 4) != 0) {
                throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_INVALID",
                        "Invalid base64 payload in " + label);
            }
            byte[] decoded;
            try {
                decoded = Base64.getDecoder().decode(b64);
            } catch (IllegalArgumentException badB64) {
                throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_INVALID",
                        "Invalid base64 payload in " + label);
            }
            if (decoded.length > MAX_WORKSPACE_FILE_BYTES
                    || (budget.totalBytes += decoded.length) > MAX_WORKSPACE_TOTAL_BYTES) {
                throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_LIMIT_EXCEEDED",
                        "Workspace exceeds byte limit");
            }
            if (!SandboxHmacSigner.sha256Hex(decoded).equalsIgnoreCase(sha)) {
                throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_INVALID",
                        "Workspace sha256 mismatch in " + label);
            }
            uploads.add(new StagedUpload(targetDir + "/" + cleanName, cleanName, decoded, 644));
        }
    }

    private ProvisionedSandbox createAndResolveSandbox(ExecutionRequest request, String targetImage)
            throws IOException, InterruptedException {
        return createAndResolveSandbox(request, targetImage, properties.openSandboxTtlSeconds(),
                properties.openSandboxNetworkDefaultAction(), List.of());
    }

    private ProvisionedSandbox createAndResolveSandbox(ExecutionRequest request, String targetImage,
                                                        int ttl, String networkDefault, List<Map<String, String>> egress)
            throws IOException, InterruptedException {
        String lifecycleBase = lifecycleBaseUrl(properties.openSandboxUrl());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("image", Map.of("uri", targetImage));
        body.put("timeout", Math.max(60, ttl));
        body.put("entrypoint", List.of("tail", "-f", "/dev/null"));
        body.put("resourceLimits", Map.of("cpu", cpuLimit, "memory", memoryLimit));
        body.put("networkPolicy", Map.of(
                "defaultAction", networkDefault,
                "egress", egress));

        Map<String, String> metadata = new LinkedHashMap<>();
        String safeSkill = toKubernetesLabelValue(request.skillIdentity());
        if (!safeSkill.isEmpty()) {
            metadata.put("reachai.skill", safeSkill);
        }
        String safePkg = toKubernetesLabelValue(request.packageSha256());
        if (!safePkg.isEmpty()) {
            metadata.put("reachai.pkg", safePkg);
        }
        if (!metadata.isEmpty()) {
            body.put("metadata", metadata);
        }

        HttpRequest createReq = lifecycleRequestBuilder(URI.create(lifecycleBase + "/sandboxes"), 30_000L)
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofByteArray(objectMapper.writeValueAsBytes(body)))
                .build();

        HttpResponse<String> res = httpClient.send(createReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (res.statusCode() < 200 || res.statusCode() >= 300) {
            throw new IOException("OpenSandbox create returned HTTP " + res.statusCode());
        }
        JsonNode created = objectMapper.readTree(res.body());
        String id = created.path("id").asText("");
        if (!StringUtils.hasText(id)) {
            throw new IOException("OpenSandbox response did not include sandbox id");
        }

        try {
            JsonNode readySandbox = waitForRunningState(lifecycleBase, id, created);
            ExecdTarget target = resolveExecdTarget(lifecycleBase, id, readySandbox);
            return new ProvisionedSandbox(id, target.baseUrl(), target.headers());
        } catch (Exception postCreateFailure) {
            deleteSandboxQuietly(id);
            throw postCreateFailure;
        }
    }

    private JsonNode waitForRunningState(String lifecycleBase, String sandboxId, JsonNode initial)
            throws IOException, InterruptedException {
        String state = initial.path("status").path("state").asText("");
        if (state.isEmpty() || "Running".equalsIgnoreCase(state)) {
            return initial;
        }
        if (isTerminalFailureState(state)) {
            String msg = initial.path("status").path("message").asText(state);
            throw new IOException("OpenSandbox provisioning failed (" + msg + ")");
        }

        String encodedId = URLEncoder.encode(sandboxId, StandardCharsets.UTF_8);
        URI getUri = URI.create(lifecycleBase + "/sandboxes/" + encodedId);
        long deadline = System.nanoTime() + Duration.ofMillis(PROVISION_READY_TIMEOUT_MS).toNanos();
        JsonNode latest = initial;
        while (System.nanoTime() < deadline) {
            Thread.sleep(PROVISION_POLL_INTERVAL_MS);
            HttpRequest getReq = lifecycleRequestBuilder(getUri, 5_000L).GET().build();
            HttpResponse<String> res = httpClient.send(getReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                throw new IOException("OpenSandbox status poll returned HTTP " + res.statusCode());
            }
            latest = objectMapper.readTree(res.body());
            String current = latest.path("status").path("state").asText("");
            if ("Running".equalsIgnoreCase(current)) {
                return latest;
            }
            if (isTerminalFailureState(current)) {
                String msg = latest.path("status").path("message").asText(current);
                throw new IOException("OpenSandbox provisioning failed (" + msg + ")");
            }
        }
        throw new IOException("OpenSandbox did not reach Running state within " + PROVISION_READY_TIMEOUT_MS + "ms");
    }

    private static boolean isTerminalFailureState(String state) {
        return "Failed".equalsIgnoreCase(state)
                || "Terminated".equalsIgnoreCase(state)
                || "Stopping".equalsIgnoreCase(state);
    }

    private ExecdTarget resolveExecdTarget(String lifecycleBase, String sandboxId, JsonNode sandboxJson)
            throws IOException, InterruptedException {
        String encodedId = URLEncoder.encode(sandboxId, StandardCharsets.UTF_8);
        URI endpointUri = URI.create(lifecycleBase + "/sandboxes/" + encodedId + "/endpoints/" + EXECD_PORT);
        HttpRequest req = lifecycleRequestBuilder(endpointUri, 10_000L).GET().build();
        HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (res.statusCode() >= 200 && res.statusCode() < 300 && StringUtils.hasText(res.body())) {
            JsonNode endpointJson = objectMapper.readTree(res.body());
            String rawEndpoint = endpointJson.path("endpoint").asText("");
            if (StringUtils.hasText(rawEndpoint)) {
                Map<String, String> headers = new LinkedHashMap<>();
                JsonNode headersNode = endpointJson.get("headers");
                if (headersNode != null && headersNode.isObject()) {
                    headersNode.fields().forEachRemaining(entry -> {
                        if (entry.getValue() != null && entry.getValue().isTextual()
                                && StringUtils.hasText(entry.getKey())) {
                            headers.put(entry.getKey().trim(), entry.getValue().asText());
                        }
                    });
                }
                return new ExecdTarget(normalizeEndpointUrl(rawEndpoint, properties.openSandboxUrl()), Map.copyOf(headers));
            }
        }

        if (sandboxJson.hasNonNull("execdUrl") && StringUtils.hasText(sandboxJson.get("execdUrl").asText())) {
            return new ExecdTarget(
                    normalizeEndpointUrl(sandboxJson.get("execdUrl").asText(), properties.openSandboxUrl()),
                    Map.of());
        }
        JsonNode endpoints = sandboxJson.path("endpoints");
        if (endpoints.isObject() && endpoints.hasNonNull("execd")) {
            String raw = endpoints.get("execd").asText();
            if (StringUtils.hasText(raw)) {
                return new ExecdTarget(normalizeEndpointUrl(raw, properties.openSandboxUrl()), Map.of());
            }
        }
        if (res.statusCode() != 404) {
            throw new IOException("OpenSandbox execd endpoint lookup returned HTTP " + res.statusCode());
        }
        return new ExecdTarget(lifecycleBase + "/sandboxes/" + encodedId + "/execd", Map.of());
    }

    private void initializeDirectories(ProvisionedSandbox sandbox,
                                       ExecutionRequest request,
                                       List<StagedUpload> uploads)
            throws IOException, InterruptedException {
        Map<String, Map<String, Object>> dirs = new LinkedHashMap<>();
        dirs.put(WORKSPACE_ROOT, Map.of("mode", 755));
        for (StagedUpload upload : uploads) {
            int lastSlash = upload.targetPath().lastIndexOf('/');
            if (lastSlash > 0) {
                String parent = upload.targetPath().substring(0, lastSlash);
                if (parent.startsWith(WORKSPACE_ROOT)) {
                    dirs.put(parent, Map.of("mode", 755));
                }
            }
        }
        if (request.workspace() != null) {
            dirs.put(INPUTS_DIR, Map.of("mode", 755));
            dirs.put(WORK_DIR, Map.of("mode", 755));
            dirs.put(OUTPUTS_DIR, Map.of("mode", 755));
        }

        HttpRequest req = execdRequestBuilder(sandbox, URI.create(sandbox.execdBaseUrl() + "/directories"), 10_000L)
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofByteArray(objectMapper.writeValueAsBytes(dirs)))
                .build();
        HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (res.statusCode() != 404 && (res.statusCode() < 200 || res.statusCode() >= 300)) {
            throw new IOException("OpenSandbox execd directory setup returned HTTP " + res.statusCode());
        }
    }

    private void uploadFilesMultipart(ProvisionedSandbox sandbox, List<StagedUpload> uploads)
            throws IOException, InterruptedException {
        if (uploads.isEmpty()) {
            return;
        }
        String boundary = "----ReachAiOpenSandbox" + UUID.randomUUID().toString().replace("-", "");
        byte[] multipartBody = buildMultipartUploadBody(boundary, uploads);

        HttpRequest req = execdRequestBuilder(sandbox, URI.create(sandbox.execdBaseUrl() + "/files/upload"), 30_000L)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(multipartBody))
                .build();
        HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (res.statusCode() < 200 || res.statusCode() >= 300) {
            throw new IOException("OpenSandbox execd file upload returned HTTP " + res.statusCode());
        }
    }

    private byte[] buildMultipartUploadBody(String boundary, List<StagedUpload> uploads) throws IOException {
        byte[] crlf = "\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] boundaryPrefix = ("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        for (StagedUpload item : uploads) {
            byte[] metaJson = objectMapper.writeValueAsBytes(Map.of(
                    "path", item.targetPath(),
                    "mode", item.octalMode()));
            out.write(boundaryPrefix);
            // execd expects a multipart file for each metadata entry, paired with the next file.
            out.write("Content-Disposition: form-data; name=\"metadata\"; filename=\"metadata.json\"\r\n"
                    .getBytes(StandardCharsets.UTF_8));
            out.write("Content-Type: application/json; charset=utf-8\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            out.write(metaJson);
            out.write(crlf);

            String safeFileName = item.fileName().replace("\"", "_").replace("\r", "").replace("\n", "");
            out.write(boundaryPrefix);
            out.write(("Content-Disposition: form-data; name=\"file\"; filename=\"" + safeFileName + "\"\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            out.write("Content-Type: application/octet-stream\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            out.write(item.bytes());
            out.write(crlf);
        }
        out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return out.toByteArray();
    }

    Map<String, String> inspectImage(String image) throws IOException, InterruptedException {
        ExecutionRequest probe = new ExecutionRequest("reachai-probe", "", "", null, List.of(),
                "probe.sh", "shell", List.of(), "", Map.of(), 45_000, 16_384, null, image);
        ProvisionedSandbox sandbox = createAndResolveSandbox(probe, image);
        try {
            initializeDirectories(sandbox, probe, List.of());
            CommandOutcome result = sendCommand(sandbox, probe, OpenSandboxImageProbe.COMMAND);
            if (result.failureResult() != null || result.timedOut() || result.stdoutTruncated()
                    || !Integer.valueOf(0).equals(result.exitCode())) {
                throw new IOException("Image probe failed");
            }
            return OpenSandboxImageProbe.parse(result.stdout());
        } finally {
            deleteSandboxQuietly(sandbox.id());
        }
    }

    private CommandOutcome runCommandStream(ProvisionedSandbox sandbox,
                                            ExecutionRequest request,
                                            boolean dynamicCode)
            throws IOException, InterruptedException {
        boolean hasStdin = request.stdin() != null && !request.stdin().isEmpty();
        String commandLine = buildSafePosixCommand(
                request.runtime(),
                request.scriptPath(),
                request.args(),
                hasStdin ? STDIN_FILE : null,
                !dynamicCode);
        return sendCommand(sandbox, request, commandLine);
    }

    private CommandOutcome sendCommand(ProvisionedSandbox sandbox, ExecutionRequest request, String commandLine)
            throws IOException, InterruptedException {

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("command", commandLine);
        payload.put("cwd", WORKSPACE_ROOT);
        payload.put("background", false);
        payload.put("timeout", request.timeoutMs());
        payload.put("envs", buildExecutionEnvironment(request));

        HttpRequest req = execdRequestBuilder(
                sandbox,
                URI.create(sandbox.execdBaseUrl() + "/command"),
                Math.max(10_000L, request.timeoutMs() + 10_000L))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "text/event-stream, application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(objectMapper.writeValueAsBytes(payload)))
                .build();

        HttpResponse<InputStream> res = httpClient.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (res.statusCode() < 200 || res.statusCode() >= 300) {
            try (InputStream ignored = res.body()) {
                readBounded(ignored, 16_384);
            }
            return CommandOutcome.failure(ExecutionResult.failure(
                    backendName(),
                    request.runtime(),
                    request.scriptPath(),
                    "OPENSANDBOX_COMMAND_HTTP_" + res.statusCode(),
                    "OpenSandbox execd command returned HTTP " + res.statusCode(),
                    0L));
        }

        String contentType = res.headers().firstValue("Content-Type").orElse("").toLowerCase(Locale.ROOT);
        try (InputStream bodyStream = res.body()) {
            if (contentType.contains("text/event-stream")) {
                return parseSseCommandStream(bodyStream, request);
            }
            byte[] rawBytes = readBounded(bodyStream, Math.max(MAX_JSON_CONTROL_BYTES, request.maxOutputBytes() * 4));
            if (rawBytes == null) {
                return CommandOutcome.failure(ExecutionResult.failure(
                        backendName(),
                        request.runtime(),
                        request.scriptPath(),
                        "SANDBOX_RESPONSE_TOO_LARGE",
                        "OpenSandbox execd response exceeded safe size ceiling",
                        0L));
            }
            String text = new String(rawBytes, StandardCharsets.UTF_8);
            String trimmed = text.stripLeading();
            if (trimmed.startsWith("data:") || trimmed.startsWith("event:") || trimmed.startsWith(":")) {
                return parseSseCommandStream(
                        new java.io.ByteArrayInputStream(rawBytes), request);
            }
            return parseJsonCommandResponse(rawBytes, request);
        }
    }

    private CommandOutcome parseSseCommandStream(InputStream stream, ExecutionRequest request) throws IOException {
        BoundedUtf8Collector stdout = new BoundedUtf8Collector(request.maxOutputBytes());
        BoundedUtf8Collector stderr = new BoundedUtf8Collector(request.maxOutputBytes());
        boolean completed = false;
        boolean timedOut = false;
        Integer exitCode = null;
        String fatalErrorCode = null;
        String fatalErrorMessage = null;

        BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8), 8_192);
        StringBuilder dataLines = new StringBuilder();
        while (true) {
            String line = readBoundedLine(reader, MAX_SSE_LINE_BYTES);
            String frame;
            if (line == null || line.isEmpty()) {
                if (dataLines.isEmpty()) {
                    if (line == null) break;
                    continue;
                }
                frame = dataLines.toString();
                dataLines.setLength(0);
            } else if (line.startsWith("data:")) {
                String chunk = line.substring(5);
                if (chunk.startsWith(" ")) chunk = chunk.substring(1);
                if (!dataLines.isEmpty()) dataLines.append('\n');
                if (dataLines.length() + chunk.length() > MAX_SSE_LINE_BYTES) {
                    throw new IOException("OpenSandbox event exceeds size limit");
                }
                dataLines.append(chunk);
                continue;
            } else if (line.stripLeading().startsWith("{")) {
                // execd 1.3 emits bare JSON objects with text/event-stream, one per line.
                if (!dataLines.isEmpty()) throw new IOException("Mixed OpenSandbox event framing");
                frame = line;
            } else {
                continue;
            }
            SseStep step = applySseEventJson(frame, stdout, stderr);
            if (step.timedOut) timedOut = true;
            if (step.completed) completed = true;
            if (step.exitCode != null) exitCode = step.exitCode;
            if (step.fatalErrorCode != null) {
                fatalErrorCode = step.fatalErrorCode;
                fatalErrorMessage = step.fatalErrorMessage;
            }
            if (line == null) break;
        }

        if (fatalErrorCode != null) {
            return CommandOutcome.failure(new ExecutionResult(
                    false,
                    backendName(),
                    request.runtime(),
                    request.scriptPath(),
                    null,
                    false,
                    0L,
                    stdout.asString(),
                    stderr.asString(),
                    stdout.truncated(),
                    stderr.truncated(),
                    fatalErrorCode,
                    fatalErrorMessage));
        }

        if (!completed || (!timedOut && exitCode == null)) {
            return CommandOutcome.failure(ExecutionResult.failure(
                    backendName(),
                    request.runtime(),
                    request.scriptPath(),
                    "OPENSANDBOX_INCOMPLETE_RESULT",
                    "OpenSandbox execd stream closed without completion event",
                    0L));
        }

        return new CommandOutcome(
                exitCode,
                timedOut,
                stdout.asString(),
                stderr.asString(),
                stdout.truncated(),
                stderr.truncated(),
                null);
    }

    private SseStep applySseEventJson(String rawData,
                                      BoundedUtf8Collector stdout,
                                      BoundedUtf8Collector stderr) throws IOException {
        String trimmed = rawData.trim();
        if (trimmed.isEmpty() || "[DONE]".equals(trimmed)) {
            return SseStep.NONE;
        }
        JsonNode event = objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(trimmed);
        if (event == null || !event.isObject()) {
            return SseStep.NONE;
        }
        String type = event.path("type").asText("");
        return switch (type) {
            case "stdout" -> {
                stdout.append(event.path("text").asText(""));
                yield SseStep.NONE;
            }
            case "stderr" -> {
                stderr.append(event.path("text").asText(""));
                yield SseStep.NONE;
            }
            case "execution_complete" -> {
                JsonNode exit = event.path("exit_code");
                if (!exit.isIntegralNumber() || !exit.canConvertToInt()) {
                    yield new SseStep(true, false, null, "OPENSANDBOX_INCOMPLETE_RESULT",
                            "Missing or invalid command exit code");
                }
                yield new SseStep(true, false, exit.intValue(), null, null);
            }
            case "error" -> {
                JsonNode err = event.path("error");
                String ename = err.path("ename").asText("");
                String evalue = err.path("evalue").asText("");
                Integer errExit = err.hasNonNull("exit_code") && err.get("exit_code").canConvertToInt()
                        ? err.get("exit_code").asInt()
                        : null;
                if ("CommandTimeout".equals(ename)) {
                    yield new SseStep(true, true, errExit, null, null);
                }
                if ("CommandExecError".equals(ename) || errExit != null) {
                    int resolvedCode = errExit != null ? errExit : parseExitCodeOrDefault(evalue, 1);
                    yield new SseStep(true, false, resolvedCode, null, null);
                }
                if (!evalue.isEmpty() && stderr.isEmpty()) {
                    stderr.append(evalue);
                }
                yield new SseStep(
                        true,
                        false,
                        null,
                        "OPENSANDBOX_COMMAND_ERROR",
                        StringUtils.hasText(evalue) ? evalue : "OpenSandbox execd reported execution error");
            }
            default -> SseStep.NONE;
        };
    }

    private CommandOutcome parseJsonCommandResponse(byte[] rawBytes, ExecutionRequest request) throws IOException {
        JsonNode json = objectMapper.reader()
                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .readTree(rawBytes);
        boolean timedOut = json.path("timedOut").asBoolean(false);
        JsonNode exit = json.hasNonNull("exitCode") ? json.get("exitCode") : json.path("exit_code");
        if (!timedOut && (!exit.isIntegralNumber() || !exit.canConvertToInt())) {
            return CommandOutcome.failure(ExecutionResult.failure(
                    backendName(),
                    request.runtime(),
                    request.scriptPath(),
                    "OPENSANDBOX_INCOMPLETE_RESULT",
                    "Missing or invalid command exit code",
                    0L));
        }
        Integer exitCode = timedOut ? null : exit.intValue();
        BoundedUtf8Collector stdout = new BoundedUtf8Collector(request.maxOutputBytes());
        BoundedUtf8Collector stderr = new BoundedUtf8Collector(request.maxOutputBytes());
        extractJsonStream(json, "stdout", stdout);
        extractJsonStream(json, "stderr", stderr);
        return new CommandOutcome(
                exitCode,
                timedOut,
                stdout.asString(),
                stderr.asString(),
                stdout.truncated(),
                stderr.truncated(),
                null);
    }

    private static void extractJsonStream(JsonNode root, String streamName, BoundedUtf8Collector collector) {
        if (root.hasNonNull(streamName) && root.get(streamName).isTextual()) {
            collector.append(root.get(streamName).asText(""));
        } else if (root.path("logs").path(streamName).isArray()) {
            for (JsonNode entry : root.path("logs").path(streamName)) {
                collector.append(entry.isTextual() ? entry.asText() : entry.path("text").asText(""));
            }
        }
    }

    private WorkspaceOutput collectWorkspaceOutput(ProvisionedSandbox sandbox)
            throws IOException, InterruptedException {
        WorkspaceBudget budget = new WorkspaceBudget();
        List<WorkspaceFile> outputs = collectRemoteDirectory(sandbox, OUTPUTS_DIR, "outputs", true, budget);
        List<WorkspaceFile> work = collectRemoteDirectory(sandbox, WORK_DIR, "work", false, budget);
        return new WorkspaceOutput(outputs, work);
    }

    private List<WorkspaceFile> collectRemoteDirectory(ProvisionedSandbox sandbox,
                                                       String remoteDir,
                                                       String label,
                                                       boolean restrictExtension,
                                                       WorkspaceBudget budget)
            throws IOException, InterruptedException {
        String encodedDir = URLEncoder.encode(remoteDir, StandardCharsets.UTF_8);
        URI listUri = URI.create(sandbox.execdBaseUrl() + "/directories/list?path=" + encodedDir + "&depth=1");
        HttpRequest listReq = execdRequestBuilder(sandbox, listUri, 10_000L).GET().build();
        HttpResponse<InputStream> listRes = httpClient.send(listReq, HttpResponse.BodyHandlers.ofInputStream());
        byte[] listBytes;
        try (InputStream in = listRes.body()) {
            listBytes = readBounded(in, MAX_JSON_CONTROL_BYTES);
        }
        if (listRes.statusCode() == 404) {
            return List.of();
        }
        if (listRes.statusCode() < 200 || listRes.statusCode() >= 300 || listBytes == null) {
            throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_INVALID",
                    "Failed to list OpenSandbox workspace directory " + label);
        }
        JsonNode entries = objectMapper.readTree(listBytes);
        if (entries == null || !entries.isArray()) {
            throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_INVALID",
                    "Malformed directory listing in " + label);
        }

        Set<String> seenLower = new LinkedHashSet<>();
        List<WorkspaceFile> collected = new ArrayList<>();
        for (JsonNode item : entries) {
            String fullPath = item.path("path").asText("");
            String type = item.path("type").asText("file");
            if (!"file".equalsIgnoreCase(type)) {
                throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_INVALID",
                        "Unsafe non-regular entry in " + label);
            }
            if (!fullPath.startsWith(remoteDir + "/")) {
                throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_INVALID",
                        "Workspace entry escaped " + label);
            }
            String relName = fullPath.substring(remoteDir.length() + 1);
            String cleanName = validateWorkspaceBasename(relName, restrictExtension, seenLower, label);
            long declaredSize = item.path("size").asLong(0L);
            if (++budget.fileCount > MAX_WORKSPACE_FILES_PER_DIRECTION
                    || declaredSize > MAX_WORKSPACE_FILE_BYTES
                    || budget.totalBytes + declaredSize > MAX_WORKSPACE_TOTAL_BYTES) {
                throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_LIMIT_EXCEEDED",
                        "Workspace output exceeds limit");
            }

            String encodedFile = URLEncoder.encode(fullPath, StandardCharsets.UTF_8);
            URI dlUri = URI.create(sandbox.execdBaseUrl() + "/files/download?path=" + encodedFile);
            HttpRequest dlReq = execdRequestBuilder(sandbox, dlUri, 20_000L)
                    .header("Accept", "application/octet-stream")
                    .GET()
                    .build();
            HttpResponse<InputStream> dlRes = httpClient.send(dlReq, HttpResponse.BodyHandlers.ofInputStream());
            byte[] fileBytes;
            try (InputStream in = dlRes.body()) {
                fileBytes = readBounded(in, MAX_WORKSPACE_FILE_BYTES);
            }
            if (dlRes.statusCode() != 200) {
                throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_INVALID",
                        "Failed to download workspace file from " + label);
            }
            if (fileBytes == null || (budget.totalBytes += fileBytes.length) > MAX_WORKSPACE_TOTAL_BYTES) {
                throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_LIMIT_EXCEEDED",
                        "Workspace output exceeds byte limit");
            }
            collected.add(new WorkspaceFile(
                    cleanName,
                    Base64.getEncoder().encodeToString(fileBytes),
                    SandboxHmacSigner.sha256Hex(fileBytes)));
        }
        collected.sort(Comparator.comparing(WorkspaceFile::name));
        return List.copyOf(collected);
    }

    private Map<String, String> buildExecutionEnvironment(ExecutionRequest request) {
        Map<String, String> envs = new LinkedHashMap<>();
        envs.put("MPLCONFIGDIR", "/tmp");
        envs.put("OPENBLAS_NUM_THREADS", "1");
        envs.put("OMP_NUM_THREADS", "1");
        envs.put("NODE_PATH", "/opt/reachai-node/node_modules");
        if (request.env() != null) {
            request.env().forEach((k, v) -> {
                if (k != null && v != null) {
                    String key = k.trim();
                    if (ENV_KEY_PATTERN.matcher(key).matches() && !FORBIDDEN_ENV_KEYS.contains(key)) {
                        envs.put(key, v);
                    }
                }
            });
        }
        if (request.workspace() != null) {
            envs.put("REACHAI_INPUTS_DIR", INPUTS_DIR);
            envs.put("REACHAI_WORK_DIR", WORK_DIR);
            envs.put("REACHAI_OUTPUTS_DIR", OUTPUTS_DIR);
        }
        return envs;
    }

    private static ExecutionRequest executorRequest(String image) {
        return new ExecutionRequest("reachai-executor", "", "", null, List.of(), "executor", "shell",
                List.of(), "", Map.of(), 45_000, 16_384, null, image);
    }

    // Chunks keep the HTTP body and heap bounded even for a large native CLI.
    private void stageRelease(ProvisionedSandbox sandbox, ExecutionRequest request, Path binary,
                              ExecutorReleaseStore.Release release) throws IOException, InterruptedException {
        initializeDirectories(sandbox, request, List.of());
        int count = 0;
        try (var in = Files.newInputStream(binary, LinkOption.NOFOLLOW_LINKS)) {
            for (byte[] chunk; (chunk = in.readNBytes(8 * 1024 * 1024)).length > 0;) {
                if (++count > 64) throw new IOException("Executor package too large");
                String file = String.format(Locale.ROOT, ".reachai-part-%03d", count);
                uploadFilesMultipart(sandbox, List.of(new StagedUpload("/workspace/" + file, file, chunk, 600)));
            }
        }
        if (count == 0 || !release.sha256().matches("[0-9a-f]{64}")) throw new IOException("Invalid executable");
        String script = "set -eu\numask 077\nmkdir /tmp/reachai-bin\n"
                + "cat .reachai-part-* > /tmp/reachai-bin/executor\nrm .reachai-part-*\n"
                + "echo '" + release.sha256() + "  /tmp/reachai-bin/executor' | sha256sum -c -\n"
                + "chmod 500 /tmp/reachai-bin/executor\n/tmp/reachai-bin/executor --version";
        CommandOutcome result = sendCommand(sandbox, request, script);
        if (result.failureResult() != null || result.timedOut() || result.stdoutTruncated()
                || !Integer.valueOf(0).equals(result.exitCode())
                || !Pattern.compile("(?<![0-9A-Za-z.+-])v?" + Pattern.quote(release.version()) + "(?![0-9A-Za-z.+-])")
                           .matcher(result.stdout()).find()) {
            throw new IOException("Executor version mismatch or missing runtime dependencies");
        }
    }

    void testRelease(ExecutorReleaseStore.Pin pin, Path binary) throws IOException, InterruptedException {
        ExecutionRequest request = executorRequest(pin.image());
        var sandbox = createAndResolveSandbox(request, pin.image(), 180, "deny", List.of());
        try {
            stageRelease(sandbox, request, binary, pin.release());
        } finally {
            deleteSandboxQuietly(sandbox.id());
        }
    }

    public String startManagedWorker(ExecutorCatalogService.Selected selected, int ttl,
                              List<Map<String,String>> egress, Map<String,String> env,
                              String token, String commands, String bootstrap) throws Exception {
        var pin = selected.pin();
        ExecutionRequest request = executorRequest(pin.image());
        var sandbox = createAndResolveSandbox(request, pin.image(), ttl, "deny", egress);
        try {
            if (!sandbox.id().matches("[a-z0-9][a-z0-9.-]{0,127}")) throw new IOException("Invalid sandbox handle");
            stageRelease(sandbox, request, selected.binary(), pin.release());
            uploadFilesMultipart(sandbox, List.of(
                    new StagedUpload("/tmp/reachai-bin/token", "token", token.getBytes(StandardCharsets.UTF_8), 600),
                    new StagedUpload("/tmp/reachai-bin/acceptance.json", "acceptance.json", commands.getBytes(StandardCharsets.UTF_8), 600)));
            var payload = Map.of("command", bootstrap, "cwd", WORKSPACE_ROOT, "background", true,
                    "envs", env, "timeout", ttl * 1000L);
            var req = execdRequestBuilder(sandbox, URI.create(sandbox.execdBaseUrl() + "/command"), 15_000)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(objectMapper.writeValueAsBytes(payload))).build();
            var response = httpClient.send(req, HttpResponse.BodyHandlers.ofInputStream());
            try (var in = response.body()) {
                if (response.statusCode() / 100 != 2) throw new IOException("Worker launch rejected");
                var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                String line;
                do {
                    line = readBoundedLine(reader, MAX_SSE_LINE_BYTES);
                    if (line == null) throw new IOException("Missing worker initialization");
                } while (line.isBlank() || line.startsWith(":") || line.startsWith("event:"));
                JsonNode init = objectMapper.readTree(line.replaceFirst("^data:\\s*", ""));
                if (!"init".equals(init.path("type").asText()) || init.path("text").asText("").isBlank())
                    throw new IOException("Worker did not initialize");
            }
            return sandbox.id();
        } catch (Exception failure) {
            deleteSandboxQuietly(sandbox.id());
            throw failure;
        }
    }

    public void destroyManagedWorker(String id) throws IOException, InterruptedException {
        if (!id.matches("[a-z0-9][a-z0-9.-]{0,127}")) throw new IOException("Invalid sandbox id");
        var uri = URI.create(lifecycleBaseUrl(properties.openSandboxUrl()) + "/sandboxes/" + id);
        int status = httpClient.send(lifecycleRequestBuilder(uri, 10_000).DELETE().build(),
                HttpResponse.BodyHandlers.discarding()).statusCode();
        if (status != 404 && status / 100 != 2) throw new IOException("Worker cleanup failed");
    }

    private void deleteSandboxQuietly(String sandboxId) {
        try {
            String lifecycleBase = lifecycleBaseUrl(properties.openSandboxUrl());
            String encoded = URLEncoder.encode(sandboxId, StandardCharsets.UTF_8);
            HttpRequest req = lifecycleRequestBuilder(
                    URI.create(lifecycleBase + "/sandboxes/" + encoded), 5_000L)
                    .DELETE()
                    .build();
            httpClient.send(req, HttpResponse.BodyHandlers.discarding());
        } catch (Exception ignored) {
            // Best-effort cleanup; server-side TTL guarantees final reclamation.
        }
    }

    private HttpRequest.Builder lifecycleRequestBuilder(URI uri, long timeoutMs) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofMillis(timeoutMs))
                .header("Accept", "application/json");
        if (StringUtils.hasText(properties.openSandboxApiKey())) {
            builder.header(HEADER_API_KEY, properties.openSandboxApiKey());
        }
        return builder;
    }

    private HttpRequest.Builder execdRequestBuilder(ProvisionedSandbox sandbox, URI uri, long timeoutMs) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofMillis(timeoutMs))
                .header("Accept", "application/json");
        if (StringUtils.hasText(properties.openSandboxApiKey())) {
            builder.header(HEADER_API_KEY, properties.openSandboxApiKey());
        }
        sandbox.execdHeaders().forEach(builder::header);
        return builder;
    }

    static String lifecycleBaseUrl(String rawUrl) {
        String trimmed = trimSlash(rawUrl);
        if (trimmed.endsWith("/v1")) {
            return trimmed;
        }
        return trimmed + "/v1";
    }

    static String normalizeEndpointUrl(String rawEndpoint, String controlPlaneUrl) {
        String trimmed = trimSlash(rawEndpoint);
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed;
        }
        String scheme = controlPlaneUrl != null && controlPlaneUrl.trim().toLowerCase(Locale.ROOT).startsWith("https://")
                ? "https://"
                : "http://";
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        return scheme + trimmed;
    }

    static String toKubernetesLabelValue(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        String cleaned = raw.trim().replaceAll("[^A-Za-z0-9_.-]+", "-");
        while (cleaned.startsWith("-") || cleaned.startsWith(".") || cleaned.startsWith("_")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.length() > 63) {
            cleaned = cleaned.substring(0, 63);
        }
        while (cleaned.endsWith("-") || cleaned.endsWith(".") || cleaned.endsWith("_")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        return cleaned;
    }

    static String buildSafePosixCommand(String runtime, String scriptPath, List<String> args) {
        return buildSafePosixCommand(runtime, scriptPath, args, null, false);
    }

    static String buildSafePosixCommand(String runtime,
                                        String scriptPath,
                                        List<String> args,
                                        String stdinFilePath,
                                        boolean usePythonSysPathBootstrap) {
        String cleanScript = sanitizeRelativePath(scriptPath);
        List<String> tokens = new ArrayList<>();
        switch (runtime == null ? "" : runtime.toLowerCase(Locale.ROOT)) {
            case "python" -> {
                tokens.add("python3");
                tokens.add("-I");
                tokens.add("-X");
                tokens.add("utf8");
                if (usePythonSysPathBootstrap) {
                    tokens.add("-c");
                    tokens.add(PYTHON_BOOT_SCRIPT);
                }
            }
            case "node" -> {
                tokens.add("node");
                tokens.add("--disable-proto=delete");
            }
            case "shell" -> tokens.add("sh");
            default -> throw new IllegalArgumentException("Unsupported OpenSandbox runtime: " + runtime);
        }
        tokens.add(WORKSPACE_ROOT + "/" + cleanScript);
        if (args != null) {
            tokens.addAll(args);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tokens.size(); i++) {
            if (i > 0) sb.append(' ');
            sb.append(posixQuote(tokens.get(i)));
        }
        if (StringUtils.hasText(stdinFilePath)) {
            sb.append(" < ").append(posixQuote(stdinFilePath));
        }
        return sb.toString();
    }

    static String posixQuote(String token) {
        String safe = token == null ? "" : token;
        return "'" + safe.replace("'", "'\"'\"'") + "'";
    }

    private static String sanitizeRelativePath(String rawPath) {
        if (!StringUtils.hasText(rawPath)) {
            throw new IllegalArgumentException("Sandbox script/file path must not be blank");
        }
        String normalized = rawPath.trim().replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (normalized.isEmpty() || normalized.contains("\0")) {
            throw new IllegalArgumentException("Invalid sandbox relative path");
        }
        String[] segments = normalized.split("/");
        List<String> clean = new ArrayList<>(segments.length);
        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg) || "..".equals(seg)) {
                throw new IllegalArgumentException("Traversal segment not allowed in sandbox path: " + rawPath);
            }
            clean.add(seg);
        }
        return String.join("/", clean);
    }

    private static String validateWorkspaceBasename(String rawName,
                                                    boolean restrictExtension,
                                                    Set<String> seenLower,
                                                    String label) {
        if (rawName == null || rawName.isBlank() || !rawName.equals(rawName.trim())) {
            throw new SandboxWorkspaceValidationException("SANDBOX_PATH_INVALID", "Invalid workspace file name");
        }
        String clean;
        try {
            clean = sanitizeRelativePath(rawName);
        } catch (IllegalArgumentException bad) {
            throw new SandboxWorkspaceValidationException("SANDBOX_PATH_INVALID",
                    "Workspace file name is not a valid portable path");
        }
        if (clean.contains("/") || clean.length() > MAX_BASENAME_LENGTH
                || clean.startsWith(".") || clean.contains("~")) {
            throw new SandboxWorkspaceValidationException("SANDBOX_PATH_INVALID",
                    "Workspace file name violates flat basename rules");
        }
        int dot = clean.lastIndexOf('.');
        String ext = dot >= 0 ? clean.substring(dot).toLowerCase(Locale.ROOT) : "";
        if (restrictExtension && !ALLOWED_IO_EXTENSIONS.contains(ext)) {
            throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_INVALID",
                    "Disallowed workspace extension in " + label);
        }
        String lower = clean.toLowerCase(Locale.ROOT);
        if (!seenLower.add(lower)) {
            throw new SandboxWorkspaceValidationException("SANDBOX_WORKSPACE_INVALID",
                    "Duplicate workspace file name in " + label);
        }
        return clean;
    }

    private static String fileNameOf(String cleanRelPath) {
        int slash = cleanRelPath.lastIndexOf('/');
        return slash >= 0 ? cleanRelPath.substring(slash + 1) : cleanRelPath;
    }

    private static int parseExitCodeOrDefault(String raw, int fallback) {
        if (!StringUtils.hasText(raw)) return fallback;
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static byte[] readBounded(InputStream input, int maxBytes) throws IOException {
        if (input == null) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8_192];
        int total = 0;
        int n;
        while ((n = input.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                return null;
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String readBoundedLine(BufferedReader reader, int maxChars) throws IOException {
        StringBuilder sb = new StringBuilder();
        int ch;
        while ((ch = reader.read()) != -1) {
            if (ch == '\n') {
                return sb.toString();
            }
            if (ch != '\r') {
                if (sb.length() >= maxChars) throw new IOException("OpenSandbox line exceeds size limit");
                sb.append((char) ch);
            }
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    private static String trimSlash(String url) {
        if (url == null) return "";
        String trimmed = url.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    public record ControlPlaneProbe(boolean ok, String message) {
    }

    private record ExecdTarget(String baseUrl, Map<String, String> headers) {
    }

    private record ProvisionedSandbox(String id, String execdBaseUrl, Map<String, String> execdHeaders) {
    }

    private record StagedUpload(String targetPath, String fileName, byte[] bytes, int octalMode) {
    }

    private record CommandOutcome(
            Integer exitCode,
            boolean timedOut,
            String stdout,
            String stderr,
            boolean stdoutTruncated,
            boolean stderrTruncated,
            ExecutionResult failureResult) {

        static CommandOutcome failure(ExecutionResult result) {
            return new CommandOutcome(null, false, "", "", false, false, result);
        }
    }

    private record SseStep(
            boolean completed,
            boolean timedOut,
            Integer exitCode,
            String fatalErrorCode,
            String fatalErrorMessage) {
        static final SseStep NONE = new SseStep(false, false, null, null, null);
    }

    private static final class WorkspaceBudget {
        int fileCount;
        int totalBytes;
    }

    private static final class SandboxWorkspaceValidationException extends RuntimeException {
        private final String code;

        SandboxWorkspaceValidationException(String code, String message) {
            super(message);
            this.code = code;
        }

        String code() {
            return code;
        }
    }

    private static final class BoundedUtf8Collector {
        private final int maxBytes;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private boolean truncated;

        BoundedUtf8Collector(int maxBytes) {
            this.maxBytes = Math.max(1_024, maxBytes);
        }

        void append(String chunk) {
            if (chunk == null || chunk.isEmpty()) return;
            byte[] bytes = chunk.getBytes(StandardCharsets.UTF_8);
            int remaining = maxBytes - buffer.size();
            if (remaining <= 0) {
                truncated = true;
                return;
            }
            if (bytes.length <= remaining) {
                buffer.writeBytes(bytes);
            } else {
                int safeLen = trimToUtf8CharBoundary(bytes, remaining);
                if (safeLen > 0) {
                    buffer.write(bytes, 0, safeLen);
                }
                truncated = true;
            }
        }

        boolean truncated() {
            return truncated;
        }

        boolean isEmpty() {
            return buffer.size() == 0;
        }

        String asString() {
            return buffer.toString(StandardCharsets.UTF_8);
        }

        private static int trimToUtf8CharBoundary(byte[] bytes, int limit) {
            int end = Math.min(bytes.length, limit);
            while (end > 0 && (bytes[end - 1] & 0xC0) == 0x80) {
                end--;
            }
            if (end > 0) {
                int lead = bytes[end - 1] & 0xFF;
                int expectedLen = lead >= 0xF0 ? 4 : lead >= 0xE0 ? 3 : lead >= 0xC0 ? 2 : 1;
                if (end - 1 + expectedLen > limit) {
                    end--;
                }
            }
            return Math.max(0, end);
        }
    }
}
