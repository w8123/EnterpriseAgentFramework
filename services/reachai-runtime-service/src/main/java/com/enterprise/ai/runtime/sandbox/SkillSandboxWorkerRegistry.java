package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.CheckItem;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.ImageInspection;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.WorkerComponentView;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.WorkerStatusView;
import com.enterprise.ai.runtime.sandbox.SkillSandboxAdminProperties.ConfiguredWorker;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Deployment-owned registry of pre-configured sandbox workers (Sidecar HTTP nodes or OpenSandbox
 * multi-image templates), per-worker {@link SkillSandboxExecutor} instances, and active probing.
 */
@Component
public class SkillSandboxWorkerRegistry {

    public static final String INSPECT_PATH = "/v1/admin/inspect";
    private static final int MAX_INSPECT_RESPONSE_BYTES = 1_048_576;
    private static final long COMPONENT_CACHE_TTL_MS = 30_000L;
    private static final Pattern WORKER_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,31}$");
    private static final Set<String> VALID_COMPONENT_KINDS = Set.of("language", "python", "node", "system");

    private static final List<CatalogComponentSpec> BUILTIN_CATALOG = List.of(
            new CatalogComponentSpec("python", "Python 3", "language", "Python 3 隔离脚本与 Workflow 代码节点运行时"),
            new CatalogComponentSpec("node", "Node.js", "language", "Node.js 隔离脚本运行时（ESM / CommonJS）"),
            new CatalogComponentSpec("shell", "POSIX Shell", "language", "POSIX Shell / Bash 隔离脚本运行时"),
            new CatalogComponentSpec("openpyxl", "openpyxl", "python", "Excel (.xlsx) 工作簿读写与图表生成"),
            new CatalogComponentSpec("pandas", "pandas", "python", "表格数据分析、透视汇总与清洗"),
            new CatalogComponentSpec("python-docx", "python-docx", "python", "Word (.docx) 文档读写与排版生成"),
            new CatalogComponentSpec("python-pptx", "python-pptx", "python", "PowerPoint (.pptx) 演示文稿生成与编辑"),
            new CatalogComponentSpec("matplotlib", "matplotlib", "python", "数据可视化与静态统计图表渲染"),
            new CatalogComponentSpec("pillow", "Pillow", "python", "Python 图像处理、裁剪缩放与格式转换"),
            new CatalogComponentSpec("pymupdf", "PyMuPDF", "python", "PDF 文本提取、页面渲染与文档解析"),
            new CatalogComponentSpec("numpy", "NumPy", "python", "多维数组与数值矩阵科学计算基础库"),
            new CatalogComponentSpec("dayjs", "Day.js", "node", "轻量级日期时间解析、计算与格式化"),
            new CatalogComponentSpec("exceljs", "ExcelJS", "node", "Node.js Excel 工作簿与流式电子表格读写"),
            new CatalogComponentSpec("sharp", "sharp", "node", "基于 libvips 的高性能图像缩放与转换"),
            new CatalogComponentSpec("lodash", "Lodash", "node", "JavaScript 集合、对象与函数式工具库"),
            new CatalogComponentSpec("libreoffice", "LibreOffice", "system", "无头办公文档排版与 PDF 格式转换引擎"),
            new CatalogComponentSpec("ffmpeg", "FFmpeg", "system", "音视频编解码、转码与媒体流处理工具"),
            new CatalogComponentSpec("chromium", "Chromium", "system", "无头浏览器网页渲染、截图与 PDF 导出"),
            new CatalogComponentSpec("tesseract", "Tesseract OCR", "system", "离线光学字符识别（OCR）文字提取引擎"),
            new CatalogComponentSpec("noto-cjk", "Noto CJK 字体", "system", "中日韩开源字库，保障图表与文档中文无乱码"));

    private final SkillSandboxProperties baseProperties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Clock clock;
    private final Map<String, WorkerDefinition> workersById;
    private final Map<String, SkillSandboxExecutor> executorsById;
    private final Map<String, CachedInspection> inspectionCache = new ConcurrentHashMap<>();
    private final Path verifiedImagesFile;
    private volatile CachedOpenSandboxProbe cachedOpenSandboxProbe;

    @Autowired
    public SkillSandboxWorkerRegistry(SkillSandboxProperties baseProperties,
                                      SkillSandboxAdminProperties adminProperties,
                                      SkillSandboxExecutor primaryExecutor,
                                      ObjectMapper objectMapper) {
        this(baseProperties, adminProperties, primaryExecutor, objectMapper,
                OpenSandboxHttpClient.create(baseProperties, Duration.ofSeconds(3)),
                Clock.systemUTC());
    }

    public SkillSandboxWorkerRegistry(SkillSandboxProperties baseProperties,
                                      SkillSandboxAdminProperties adminProperties,
                                      SkillSandboxExecutor primaryExecutor,
                                      ObjectMapper objectMapper,
                                      HttpClient httpClient,
                                      Clock clock) {
        this.baseProperties = Objects.requireNonNull(baseProperties, "baseProperties");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.clock = Objects.requireNonNull(clock, "clock");

        Map<String, ConfiguredWorker> mergedConfigs = mergeConfiguredWorkers(adminProperties, objectMapper);
        if ("opensandbox".equals(baseProperties.backend())) {
            populateBuiltInOpenSandboxImagePresets(mergedConfigs, baseProperties);
        }

        Map<String, WorkerDefinition> builtWorkers = new LinkedHashMap<>();
        Map<String, SkillSandboxExecutor> builtExecutors = new LinkedHashMap<>();

        ConfiguredWorker defaultOverride = mergedConfigs.remove(SandboxAdminModels.DEFAULT_WORKER_ID);
        WorkerDefinition defaultDef = buildWorkerDefinition(
                SandboxAdminModels.DEFAULT_WORKER_ID, defaultOverride, baseProperties, true);
        builtWorkers.put(SandboxAdminModels.DEFAULT_WORKER_ID, defaultDef);
        builtExecutors.put(
                SandboxAdminModels.DEFAULT_WORKER_ID,
                buildDefaultExecutor(defaultDef, defaultOverride, baseProperties, primaryExecutor, objectMapper, httpClient));

        for (Map.Entry<String, ConfiguredWorker> entry : mergedConfigs.entrySet()) {
            String workerId = entry.getKey();
            WorkerDefinition def = buildWorkerDefinition(workerId, entry.getValue(), baseProperties, false);
            builtWorkers.put(workerId, def);
            builtExecutors.put(workerId, buildExtraExecutor(def, baseProperties, objectMapper, httpClient));
        }

        this.workersById = Collections.unmodifiableMap(builtWorkers);
        this.executorsById = Collections.unmodifiableMap(builtExecutors);
        this.verifiedImagesFile = resolveVerifiedImagesFile(adminProperties);
        loadPersistedAttestedImages();
    }

    public SkillSandboxProperties baseProperties() {
        return baseProperties;
    }

    public Set<String> workerIds() {
        return workersById.keySet();
    }

    public Map<String, WorkerDefinition> workers() {
        return workersById;
    }

    public WorkerDefinition worker(String workerId) {
        if (!StringUtils.hasText(workerId)) {
            return null;
        }
        return workersById.get(workerId.trim());
    }

    public SkillSandboxExecutor executor(String workerId) {
        if (!StringUtils.hasText(workerId)) {
            return null;
        }
        return executorsById.get(workerId.trim());
    }

    public boolean anyExecutorAvailable() {
        return executorsById.values().stream().anyMatch(SkillSandboxExecutor::available);
    }

    public List<String> allowedOpenSandboxImagePrefixes() {
        if (!"opensandbox".equals(baseProperties.backend())) {
            return List.of();
        }
        Set<String> prefixes = new LinkedHashSet<>(baseProperties.openSandboxAllowedImagePrefixes());
        for (WorkerDefinition def : workersById.values()) {
            if (StringUtils.hasText(def.image())) {
                String derived = SkillSandboxProperties.deriveDefaultImagePrefix(def.image());
                if (StringUtils.hasText(derived)) {
                    prefixes.add(derived);
                }
            }
        }
        return List.copyOf(prefixes);
    }

    public boolean allowsOpenSandboxImage(String candidateImage) {
        if (!"opensandbox".equals(baseProperties.backend()) || !StringUtils.hasText(candidateImage)) {
            return false;
        }
        String trimmed = candidateImage.trim();
        if (baseProperties.allowsOpenSandboxImage(trimmed)) {
            return true;
        }
        for (WorkerDefinition def : workersById.values()) {
            if (trimmed.equals(def.image())) {
                return true;
            }
            if (StringUtils.hasText(def.image())) {
                String prefix = SkillSandboxProperties.deriveDefaultImagePrefix(def.image());
                if (StringUtils.hasText(prefix) && trimmed.startsWith(prefix)) {
                    return true;
                }
            }
        }
        return false;
    }

    // Share the reported Worker capacity across all environments that use it.
    int capacity(String workerId, String runtime) {
        String backend = baseProperties.backend();
        if (!"sidecar".equals(backend) && !"opensandbox".equals(backend)) return Integer.MAX_VALUE;
        WorkerStatusView view = currentInspection(workerId).view();
        if (!"UP".equals(view.status()) || view.allowedRuntimes() == null
                || !view.allowedRuntimes().contains(runtime)) return 0;
        Integer capacity = view.maxConcurrency();
        return capacity != null && capacity > 0 ? capacity : 0;
    }

    WorkerInspectionResult currentInspection(String workerId) {
        CachedInspection cached = latestCachedInspection(workerId);
        return cached != null && clock.millis() - cached.atMillis() <= COMPONENT_CACHE_TTL_MS
                ? cached.result() : inspect(workerId, false);
    }

    public CachedInspection latestCachedInspection(String workerId) {
        return workerId == null ? null : inspectionCache.get(workerId);
    }

    /**
     * Checks whether all {@code requiredComponents} are reported as {@code available=true} on {@code workerId}.
     */
    public List<String> findMissingRequiredComponents(String workerId,
                                                      String imageOverride,
                                                      List<String> requiredComponents) {
        if (requiredComponents == null || requiredComponents.isEmpty()) {
            return List.of();
        }
        String backend = baseProperties.backend();
        if (!"sidecar".equals(backend) && !"opensandbox".equals(backend)) {
            return List.of();
        }
        WorkerDefinition def = worker(workerId);
        if (def == null) {
            return List.copyOf(requiredComponents);
        }
        return missingComponents(def, imageOverride, requiredComponents, false);
    }

    List<String> missingComponents(WorkerDefinition def,
                                   String imageOverride,
                                   List<String> requiredComponents,
                                   boolean refresh) {
        if (requiredComponents == null || requiredComponents.isEmpty()) {
            return List.of();
        }
        WorkerInspectionResult inspection = refresh ? inspect(def.id(), true) : currentInspection(def.id());
        if (!"UP".equals(inspection.view().status())) {
            return List.copyOf(requiredComponents);
        }

        List<WorkerComponentView> componentInventory;
        if ("opensandbox".equals(baseProperties.backend())) {
            componentInventory = verifiedComponents(def, imageOverride);
        } else {
            if (!inspection.componentsReported() || inspection.view().components() == null) {
                return List.copyOf(requiredComponents);
            }
            componentInventory = inspection.view().components();
        }

        Set<String> availableIds = new LinkedHashSet<>();
        for (WorkerComponentView comp : componentInventory) {
            if (comp != null && comp.available() && StringUtils.hasText(comp.id())) {
                availableIds.add(comp.id().trim().toLowerCase(Locale.ROOT));
            }
        }
        List<String> missing = new ArrayList<>();
        for (String req : requiredComponents) {
            if (StringUtils.hasText(req)) {
                String normalized = req.trim().toLowerCase(Locale.ROOT);
                if (!availableIds.contains(normalized)) {
                    missing.add(normalized);
                }
            }
        }
        return List.copyOf(missing);
    }

    public List<WorkerInspectionResult> inspectAll(boolean activeCheck) {
        List<WorkerDefinition> defs = List.copyOf(workersById.values());
        if ("opensandbox".equals(baseProperties.backend())) {
            OpenSandboxSkillSandboxExecutor.ControlPlaneProbe probe = resolveOpenSandboxProbe(activeCheck);
            List<WorkerInspectionResult> results = new ArrayList<>(defs.size());
            for (int i = 0; i < defs.size(); i++) {
                results.add(buildOpenSandboxInspection(defs.get(i), probe, i == 0));
            }
            return List.copyOf(results);
        }
        if (defs.size() <= 1) {
            List<WorkerInspectionResult> single = new ArrayList<>(defs.size());
            for (WorkerDefinition def : defs) {
                single.add(inspectDefinition(def, activeCheck));
            }
            return List.copyOf(single);
        }
        List<CompletableFuture<WorkerInspectionResult>> futures = defs.stream()
                .map(def -> CompletableFuture.supplyAsync(() -> inspectDefinition(def, activeCheck)))
                .toList();
        List<WorkerInspectionResult> results = new ArrayList<>(defs.size());
        for (CompletableFuture<WorkerInspectionResult> future : futures) {
            results.add(future.join());
        }
        return List.copyOf(results);
    }

    public WorkerInspectionResult inspect(String workerId, boolean activeCheck) {
        WorkerDefinition def = worker(workerId);
        if (def == null) {
            return new WorkerInspectionResult(
                    new WorkerStatusView(workerId, "DOWN", "未找到部署预置的 Worker", null, null, null, null, null),
                    List.of(),
                    false);
        }
        return inspectDefinition(def, activeCheck);
    }

    private WorkerInspectionResult inspectDefinition(WorkerDefinition def, boolean activeCheck) {
        String backend = baseProperties.backend();
        List<String> configuredLangs = orderedRuntimes(def.allowedRuntimes());

        if ("disabled".equals(backend)) {
            return new WorkerInspectionResult(
                    new WorkerStatusView(def.id(), "UNKNOWN", "沙箱后端未启用", null, null, null, configuredLangs, null),
                    List.of(),
                    false);
        }
        if ("opensandbox".equals(backend)) {
            OpenSandboxSkillSandboxExecutor.ControlPlaneProbe probe = resolveOpenSandboxProbe(activeCheck);
            return buildOpenSandboxInspection(
                    def, probe, SandboxAdminModels.DEFAULT_WORKER_ID.equals(def.id()));
        }

        if (!StringUtils.hasText(def.url()) || !StringUtils.hasText(def.sharedSecret())) {
            return new WorkerInspectionResult(
                    new WorkerStatusView(def.id(), "DOWN", "Worker 未配置服务地址或共享密钥",
                            null, null, null, configuredLangs, null),
                    List.of(),
                    false);
        }

        try {
            URI endpoint = URI.create(def.url() + INSPECT_PATH);
            String canonicalPath = endpoint.getRawPath();
            byte[] rawBody = objectMapper.writeValueAsBytes(
                    activeCheck ? Map.of("check", true) : Map.of());
            Map<String, String> authHeaders = SandboxHmacSigner.sign(
                    def.sharedSecret(), "POST", canonicalPath, rawBody);

            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(endpoint)
                    // A cold inventory may have to start both interpreters and enumerate system packages.
                    .timeout(Duration.ofMillis(activeCheck || !inspectionCache.containsKey(def.id()) ? 15_000L : 4_000L))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(rawBody));
            authHeaders.forEach(builder::header);

            HttpResponse<InputStream> response = httpClient.send(
                    builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            byte[] responseBytes;
            try (InputStream bodyStream = response.body()) {
                responseBytes = readBounded(bodyStream, MAX_INSPECT_RESPONSE_BYTES);
            }
            if (responseBytes == null) {
                return new WorkerInspectionResult(
                        new WorkerStatusView(def.id(), "DOWN", "Worker 探测响应超过安全大小上限",
                                null, null, null, null, null),
                        List.of(),
                        false);
            }

            int status = response.statusCode();
            if (status == 200) {
                JsonNode json = responseBytes.length == 0 ? null : objectMapper.readTree(responseBytes);
                if (json == null || !json.isObject()) {
                    return new WorkerInspectionResult(
                            new WorkerStatusView(def.id(), "DOWN", "Worker 探测返回了无效的 JSON 响应",
                                    null, null, null, null, null),
                            List.of(),
                            false);
                }
                WorkerInspectionResult parsed = parseInspectJson(def, json);
                inspectionCache.put(def.id(), new CachedInspection(parsed, clock.millis()));
                return parsed;
            }

            if (status == 404) {
                return new WorkerInspectionResult(
                        new WorkerStatusView(def.id(), "DOWN", "Worker 未提供管理探测端点（HTTP 404）",
                                null, null, null, null, null),
                        List.of(),
                        false);
            }
            if (status == 401 || status == 403) {
                return new WorkerInspectionResult(
                        new WorkerStatusView(def.id(), "DOWN", "Worker 签名鉴权失败（HTTP " + status + "），请核对共享密钥",
                                null, null, null, null, null),
                        List.of(),
                        false);
            }
            return new WorkerInspectionResult(
                    new WorkerStatusView(def.id(), "DOWN", "Worker 探测返回异常状态（HTTP " + status + "）",
                            null, null, null, null, null),
                    List.of(),
                    false);
        } catch (HttpTimeoutException timeout) {
            return new WorkerInspectionResult(
                    new WorkerStatusView(def.id(), "DOWN", "Worker 探测请求超时",
                            null, null, null, null, null),
                    List.of(),
                    false);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new WorkerInspectionResult(
                    new WorkerStatusView(def.id(), "DOWN", "Worker 探测被中断",
                            null, null, null, null, null),
                    List.of(),
                    false);
        } catch (Exception ex) {
            return new WorkerInspectionResult(
                    new WorkerStatusView(def.id(), "DOWN", "Worker 不可达或尚未启动",
                            null, null, null, null, null),
                    List.of(),
                    false);
        }
    }

    private OpenSandboxSkillSandboxExecutor.ControlPlaneProbe resolveOpenSandboxProbe(boolean activeCheck) {
        CachedOpenSandboxProbe cached = this.cachedOpenSandboxProbe;
        long now = clock.millis();
        if (!activeCheck && cached != null && now - cached.atMillis() <= COMPONENT_CACHE_TTL_MS) {
            return cached.probe();
        }
        SkillSandboxExecutor exec = executorsById.get(SandboxAdminModels.DEFAULT_WORKER_ID);
        OpenSandboxSkillSandboxExecutor.ControlPlaneProbe probe;
        if (exec instanceof OpenSandboxSkillSandboxExecutor osb) {
            probe = osb.probeControlPlane(activeCheck);
        } else if (!StringUtils.hasText(baseProperties.openSandboxUrl())) {
            probe = new OpenSandboxSkillSandboxExecutor.ControlPlaneProbe(false, "OpenSandbox 服务地址未配置");
        } else {
            OpenSandboxSkillSandboxExecutor temp = new OpenSandboxSkillSandboxExecutor(
                    baseProperties, objectMapper, httpClient);
            probe = temp.probeControlPlane(activeCheck);
        }
        this.cachedOpenSandboxProbe = new CachedOpenSandboxProbe(probe, now);
        return probe;
    }

    private WorkerInspectionResult buildOpenSandboxInspection(
            WorkerDefinition def,
            OpenSandboxSkillSandboxExecutor.ControlPlaneProbe probe,
            boolean includeControlPlaneChecks) {
        List<String> configuredLangs = orderedRuntimes(def.allowedRuntimes());
        String resolvedProfile = inferOpenSandboxProfile(def.image(), def.profile(), def.explicitComponents());
        if (!StringUtils.hasText(def.image())) {
            return new WorkerInspectionResult(
                    new WorkerStatusView(def.id(), "DOWN", "未配置 OpenSandbox 目标镜像 URI",
                            resolvedProfile, null, null, configuredLangs, null,
                            def.maxTimeoutMs(), def.maxOutputBytes(), false, null),
                    List.of(),
                    false);
        }

        if (!probe.ok()) {
            WorkerInspectionResult down = new WorkerInspectionResult(
                    new WorkerStatusView(def.id(), "DOWN", probe.message(),
                            resolvedProfile, 0, baseProperties.openSandboxMaxConcurrency(),
                            configuredLangs, null,
                            def.maxTimeoutMs(), def.maxOutputBytes(),
                            baseProperties.openSandboxDynamicCode(), def.image()),
                    includeControlPlaneChecks
                            ? List.of(new CheckItem("OpenSandbox 控制面", false, probe.message()))
                            : List.of(),
                    false);
            inspectionCache.put(def.id(), new CachedInspection(down, clock.millis()));
            return down;
        }

        ImageInspection tested = cachedImage(def, "");
        List<WorkerComponentView> components = tested == null ? imageCatalog(def, Map.of()) : tested.components();
        List<CheckItem> checks = includeControlPlaneChecks
                ? List.of(
                        new CheckItem("OpenSandbox 控制面", true,
                                probe.message() + "（默认出网策略：" + baseProperties.openSandboxNetworkDefaultAction() + "）"))
                : List.of();
        WorkerInspectionResult up = new WorkerInspectionResult(
                new WorkerStatusView(
                        def.id(),
                        "UP",
                        tested == null ? "控制面已连接，镜像待检测" : "镜像已检测",
                        resolvedProfile,
                        0,
                        baseProperties.openSandboxMaxConcurrency(),
                        configuredLangs,
                        components,
                        def.maxTimeoutMs(),
                        def.maxOutputBytes(),
                        baseProperties.openSandboxDynamicCode(),
                        def.image()),
                checks,
                tested != null);
        inspectionCache.put(def.id(), new CachedInspection(up, clock.millis()));
        return up;
    }

    static String inferOpenSandboxProfile(String imageUri, String explicitProfile, Set<String> explicitComponents) {
        if (StringUtils.hasText(explicitProfile)) {
            return explicitProfile.trim().toLowerCase(Locale.ROOT);
        }
        if (explicitComponents != null && !explicitComponents.isEmpty()) {
            return "custom";
        }
        if (!StringUtils.hasText(imageUri)) {
            return "base";
        }
        String repo = stripTagAndDigest(imageUri.trim()).toLowerCase(Locale.ROOT);
        if (repo.endsWith("reachai-sandbox-full") || repo.endsWith("/sandbox-full")) {
            return "full";
        }
        if (repo.endsWith("reachai-sandbox-office") || repo.endsWith("/sandbox-office")) {
            return "office";
        }
        if (repo.endsWith("reachai-sandbox") || repo.endsWith("reachai-sandbox-lite")) {
            return "base";
        }
        if (repo.contains("python")) {
            return "base";
        }
        return "custom";
    }

    // Connectivity is not evidence that an image exists or includes a component.
    private static final String VERIFIED_IMAGES_FILE_NAME = "sandbox-verified-images.json";
    private final Map<ImageKey, ImageInspection> verifiedImages = new ConcurrentHashMap<>();
    private final Map<ImageKey, List<String>> attestedImages = new ConcurrentHashMap<>();
    private final Object verifiedImagesPersistLock = new Object();
    private final java.util.concurrent.Semaphore probeSlot = new java.util.concurrent.Semaphore(1);
    private record ImageKey(String worker, String image) {}
    private record PersistedVerifiedImage(String worker, String image, List<String> components) {}

    private static Path resolveVerifiedImagesFile(SkillSandboxAdminProperties adminProperties) {
        if (adminProperties == null || !StringUtils.hasText(adminProperties.getAdminDirectory())) {
            return null;
        }
        try {
            return Path.of(adminProperties.getAdminDirectory().trim())
                    .toAbsolutePath()
                    .normalize()
                    .resolve(VERIFIED_IMAGES_FILE_NAME);
        } catch (Exception ignored) {
            return null;
        }
    }

    private void loadPersistedAttestedImages() {
        if (verifiedImagesFile == null || !java.nio.file.Files.isRegularFile(verifiedImagesFile, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            if (java.nio.file.Files.size(verifiedImagesFile) > 512 * 1024) {
                return;
            }
            PersistedVerifiedImage[] entries = objectMapper.readValue(
                    java.nio.file.Files.readAllBytes(verifiedImagesFile), PersistedVerifiedImage[].class);
            if (entries == null) return;
            for (PersistedVerifiedImage entry : entries) {
                if (entry == null || !StringUtils.hasText(entry.worker()) || !StringUtils.hasText(entry.image())
                        || entry.components() == null || entry.components().isEmpty()) {
                    continue;
                }
                String worker = entry.worker().trim();
                String image = entry.image().trim();
                if (!WORKER_ID_PATTERN.matcher(worker).matches()
                        || !SandboxAdminConfigStore.OCI_IMAGE_PATTERN.matcher(image).matches()) {
                    continue;
                }
                List<String> cleanComps = entry.components().stream()
                        .filter(StringUtils::hasText)
                        .map(s -> s.trim().toLowerCase(Locale.ROOT))
                        .distinct()
                        .toList();
                if (!cleanComps.isEmpty() && attestedImages.size() < 64) {
                    attestedImages.put(new ImageKey(worker, image), cleanComps);
                }
            }
        } catch (Exception ignored) {
            // Best-effort cache restore; missing or stale cache falls back to probing.
        }
    }

    private void persistAttestedImagesQuietly() {
        if (verifiedImagesFile == null) {
            return;
        }
        synchronized (verifiedImagesPersistLock) {
            Path parent = verifiedImagesFile.getParent();
            if (parent == null || java.nio.file.Files.isSymbolicLink(parent)) {
                return;
            }
            Path temp = null;
            try {
                java.nio.file.Files.createDirectories(parent);
                List<PersistedVerifiedImage> list = attestedImages.entrySet().stream()
                        .limit(64)
                        .map(e -> new PersistedVerifiedImage(e.getKey().worker(), e.getKey().image(), e.getValue()))
                        .toList();
                byte[] bytes = objectMapper.writeValueAsBytes(list);
                temp = java.nio.file.Files.createTempFile(parent, "sandbox-verified-images-", ".tmp");
                java.nio.file.Files.write(temp, bytes);
                try {
                    java.nio.file.Files.move(temp, verifiedImagesFile,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                    java.nio.file.Files.move(temp, verifiedImagesFile,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (Exception ignored) {
                // Best-effort cache persistence.
            } finally {
                if (temp != null) {
                    try {
                        java.nio.file.Files.deleteIfExists(temp);
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    ImageInspection cachedImage(WorkerDefinition def, String override) {
        String image = StringUtils.hasText(override) ? override.trim() : def.image();
        ImageInspection result = verifiedImages.get(new ImageKey(def.id(), image));
        return result != null && result.expiresAt() > clock.millis() ? result : null;
    }

    List<String> attestedComponents(WorkerDefinition def, String override) {
        if (def == null) {
            return List.of();
        }
        String image = StringUtils.hasText(override) ? override.trim() : def.image();
        if (!StringUtils.hasText(image)) {
            return List.of();
        }
        ImageInspection live = cachedImage(def, override);
        if (live != null) {
            return live.components().stream()
                    .filter(c -> c != null && c.available() && StringUtils.hasText(c.id()))
                    .map(c -> c.id().trim().toLowerCase(Locale.ROOT))
                    .distinct()
                    .toList();
        }
        return attestedImages.getOrDefault(new ImageKey(def.id(), image), List.of());
    }

    List<ImageInspection> imageInspections() {
        long now = clock.millis();
        return verifiedImages.values().stream().filter(item -> item.expiresAt() > now).toList();
    }

    List<WorkerComponentView> verifiedComponents(WorkerDefinition def, String override) {
        ImageInspection cached = cachedImage(def, override);
        return (cached == null ? probeImage(def, override) : cached).components();
    }

    ImageInspection probeImage(WorkerDefinition def, String override) {
        String image = StringUtils.hasText(override) ? override.trim() : def.image();
        if (!allowsOpenSandboxImage(image) || !(executor(def.id()) instanceof OpenSandboxSkillSandboxExecutor osb)) {
            throw SandboxAdminException.badRequest("镜像不在允许范围内或未启用 OpenSandbox");
        }
        if (!probeSlot.tryAcquire()) {
            throw SandboxAdminException.conflict("已有镜像正在检测，请稍后重试");
        }
        ImageKey key = new ImageKey(def.id(), image);
        try {
            verifiedImages.remove(key);
            inspectionCache.remove(def.id());
            var versions = osb.inspectImage(image);
            var result = new ImageInspection(def.id(), image, imageCatalog(def, versions),
                    clock.millis() + Duration.ofMinutes(15).toMillis());
            verifiedImages.values().removeIf(v -> v.expiresAt() <= clock.millis());
            if (verifiedImages.size() >= 64) {
                verifiedImages.values().stream().min(java.util.Comparator.comparingLong(ImageInspection::expiresAt))
                        .ifPresent(old -> verifiedImages.remove(new ImageKey(old.worker(), old.image())));
            }
            verifiedImages.put(key, result);
            List<String> availableIds = result.components().stream()
                    .filter(c -> c != null && c.available() && StringUtils.hasText(c.id()))
                    .map(c -> c.id().trim().toLowerCase(Locale.ROOT))
                    .distinct()
                    .toList();
            if (!availableIds.isEmpty()) {
                if (attestedImages.size() >= 64 && !attestedImages.containsKey(key)) {
                    attestedImages.keySet().stream().findFirst().ifPresent(attestedImages::remove);
                }
                attestedImages.put(key, availableIds);
            } else {
                attestedImages.remove(key);
            }
            persistAttestedImagesQuietly();
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw SandboxAdminException.unavailable("镜像检测被中断");
        } catch (IOException | IllegalArgumentException failure) {
            attestedImages.remove(key);
            persistAttestedImagesQuietly();
            throw SandboxAdminException.badRequest("镜像检测失败，请检查镜像拉取权限、启动命令、execd 和 /workspace 读写权限");
        } finally {
            probeSlot.release();
        }
    }

    private static List<WorkerComponentView> imageCatalog(WorkerDefinition def, Map<String, String> versions) {
        return BUILTIN_CATALOG.stream().map(spec -> {
            boolean allowed = switch (spec.kind()) {
                case "language" -> def.allowedRuntimes().contains(spec.id());
                case "python", "node" -> def.allowedRuntimes().contains(spec.kind());
                default -> true;
            };
            boolean available = allowed && versions.containsKey(spec.id());
            return new WorkerComponentView(spec.id(), spec.name(), spec.kind(),
                    available ? versions.get(spec.id()) : "", available, spec.description());
        }).toList();
    }

    private static String stripTagAndDigest(String image) {
        int digestIdx = image.indexOf('@');
        String noDigest = digestIdx > 0 ? image.substring(0, digestIdx) : image;
        int slash = noDigest.lastIndexOf('/');
        int colon = noDigest.indexOf(':', Math.max(0, slash));
        return colon > 0 ? noDigest.substring(0, colon) : noDigest;
    }

    private static void populateBuiltInOpenSandboxImagePresets(
            Map<String, ConfiguredWorker> mergedConfigs,
            SkillSandboxProperties baseProperties) {
        String baseImage = baseProperties.openSandboxImage();
        if (!StringUtils.hasText(baseImage)) {
            return;
        }
        String trimmed = baseImage.trim();
        String repo = stripTagAndDigest(trimmed);
        String suffixTag = trimmed.substring(repo.length());
        if (suffixTag.isEmpty()) {
            suffixTag = ":dev";
        }

        String reachaiRepoPrefix = null;
        for (String variant : List.of("-full", "-office", "-lite")) {
            if (repo.endsWith("reachai-sandbox" + variant)) {
                reachaiRepoPrefix = repo.substring(0, repo.length() - variant.length());
                break;
            }
        }
        if (reachaiRepoPrefix == null && repo.endsWith("reachai-sandbox")) {
            reachaiRepoPrefix = repo;
        }
        if (reachaiRepoPrefix == null) {
            return;
        }

        if (!mergedConfigs.containsKey("office")) {
            ConfiguredWorker office = new ConfiguredWorker();
            office.setImage(reachaiRepoPrefix + "-office" + suffixTag);
            office.setProfile("office");
            mergedConfigs.put("office", office);
        }
        if (!mergedConfigs.containsKey("lite")) {
            ConfiguredWorker lite = new ConfiguredWorker();
            lite.setImage(reachaiRepoPrefix + suffixTag);
            lite.setProfile("base");
            mergedConfigs.put("lite", lite);
        }
    }

    private WorkerInspectionResult parseInspectJson(WorkerDefinition def, JsonNode json) {
        String status = normalizeWorkerStatus(textOrNull(json, "status"));
        String message = textOrNull(json, "message");
        String profile = textOrNull(json, "profile");
        Integer activeExec = intOrNull(json, "activeExecutions");
        Integer maxConc = intOrNull(json, "maxConcurrency");
        List<String> allowedRuntimes = parseAllowedRuntimes(json.get("allowedRuntimes"), def.allowedRuntimes());
        if (maxConc == null || maxConc < 1 || allowedRuntimes.isEmpty()) {
            status = "DOWN";
            message = "Worker 未报告有效并发或可用运行语言";
        }

        JsonNode componentsNode = json.get("components");
        boolean hasComponents = componentsNode != null && componentsNode.isArray();
        List<WorkerComponentView> components = hasComponents ? parseComponents(componentsNode) : null;
        List<CheckItem> checks = parseChecks(json.get("checks"));

        return new WorkerInspectionResult(
                new WorkerStatusView(
                        def.id(),
                        status,
                        message,
                        profile,
                        activeExec,
                        maxConc,
                        allowedRuntimes,
                        components,
                        effectiveLimit(json, "maxTimeoutMs", def.maxTimeoutMs()),
                        effectiveLimit(json, "maxOutputBytes", def.maxOutputBytes()),
                        json.path("dynamicCode").asBoolean(false),
                        null),
                checks,
                hasComponents);
    }

    private static List<WorkerComponentView> parseComponents(JsonNode arrayNode) {
        List<WorkerComponentView> list = new ArrayList<>(arrayNode.size());
        for (JsonNode item : arrayNode) {
            if (item == null || !item.isObject()) {
                continue;
            }
            String rawId = textOrNull(item, "id");
            if (!StringUtils.hasText(rawId)) {
                continue;
            }
            String id = rawId.trim().toLowerCase(Locale.ROOT);
            String name = StringUtils.hasText(textOrNull(item, "name")) ? textOrNull(item, "name").trim() : id;
            String rawKind = textOrNull(item, "kind");
            String kind = rawKind != null && VALID_COMPONENT_KINDS.contains(rawKind.trim().toLowerCase(Locale.ROOT))
                    ? rawKind.trim().toLowerCase(Locale.ROOT)
                    : "system";
            String version = textOrEmpty(item, "version");
            boolean available = item.path("available").asBoolean(false);
            String description = textOrEmpty(item, "description");
            list.add(new WorkerComponentView(id, name, kind, version, available, description));
        }
        return List.copyOf(list);
    }

    private static List<CheckItem> parseChecks(JsonNode arrayNode) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return List.of();
        }
        List<CheckItem> list = new ArrayList<>(arrayNode.size());
        for (JsonNode item : arrayNode) {
            if (item == null || !item.isObject()) {
                continue;
            }
            String name = textOrNull(item, "name");
            if (!StringUtils.hasText(name)) {
                continue;
            }
            boolean ok = item.path("ok").asBoolean(false);
            String message = textOrEmpty(item, "message");
            list.add(new CheckItem(name.trim(), ok, message));
        }
        return List.copyOf(list);
    }

    private static List<String> parseAllowedRuntimes(JsonNode arrayNode, Set<String> fallback) {
        if (arrayNode == null || !arrayNode.isArray()) {
            return List.of();
        }
        Set<String> parsed = new LinkedHashSet<>();
        for (JsonNode item : arrayNode) {
            if (item != null && item.isTextual()) {
                String lower = item.asText("").trim().toLowerCase(Locale.ROOT);
                if (SandboxAdminModels.CANONICAL_LANGUAGES.contains(lower) && fallback.contains(lower)) {
                    parsed.add(lower);
                }
            }
        }
        return orderedRuntimes(parsed);
    }

    private static String normalizeWorkerStatus(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "UNKNOWN";
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if ("UP".equals(upper)) {
            return "UP";
        }
        if ("DOWN".equals(upper)) {
            return "DOWN";
        }
        return "UNKNOWN";
    }

    private static Map<String, ConfiguredWorker> mergeConfiguredWorkers(
            SkillSandboxAdminProperties adminProperties,
            ObjectMapper objectMapper) {
        Map<String, ConfiguredWorker> merged = new LinkedHashMap<>();
        if (adminProperties == null) {
            return merged;
        }
        if (StringUtils.hasText(adminProperties.getWorkersJson())) {
            try {
                Map<String, ConfiguredWorker> parsed = objectMapper.readValue(
                        adminProperties.getWorkersJson(),
                        new TypeReference<Map<String, ConfiguredWorker>>() {});
                if (parsed != null) {
                    parsed.forEach((rawId, cfg) -> putNormalizedWorker(merged, rawId, cfg));
                }
            } catch (Exception ex) {
                throw new IllegalArgumentException(
                        "Invalid reachai.runtime.skill-sandbox.workers-json configuration", ex);
            }
        }
        if (adminProperties.getWorkers() != null) {
            adminProperties.getWorkers().forEach((rawId, cfg) -> putNormalizedWorker(merged, rawId, cfg));
        }
        return merged;
    }

    private static void putNormalizedWorker(Map<String, ConfiguredWorker> target,
                                            String rawId,
                                            ConfiguredWorker cfg) {
        if (!StringUtils.hasText(rawId) || cfg == null) {
            return;
        }
        String normalizedId = rawId.trim().toLowerCase(Locale.ROOT);
        if (!WORKER_ID_PATTERN.matcher(normalizedId).matches()) {
            throw new IllegalArgumentException("Invalid sandbox worker id: " + rawId);
        }
        target.put(normalizedId, cfg);
    }

    private static WorkerDefinition buildWorkerDefinition(String id,
                                                          ConfiguredWorker cfg,
                                                          SkillSandboxProperties base,
                                                          boolean inheritDefaultUrl) {
        String rawUrl = cfg != null && StringUtils.hasText(cfg.getUrl())
                ? cfg.getUrl()
                : (inheritDefaultUrl ? base.url() : "");
        String url = trimTrailingSlash(rawUrl);
        String secret = cfg != null && StringUtils.hasText(cfg.getSharedSecret())
                ? cfg.getSharedSecret().trim()
                : base.sharedSecret();

        Set<String> allowedRuntimes;
        if (cfg != null && StringUtils.hasText(cfg.getAllowedRuntimes())) {
            Set<String> workerSet = parseRuntimesCsv(cfg.getAllowedRuntimes());
            Set<String> intersected = new LinkedHashSet<>();
            for (String lang : SandboxAdminModels.CANONICAL_LANGUAGES) {
                if (workerSet.contains(lang) && base.allowsRuntime(lang)) {
                    intersected.add(lang);
                }
            }
            allowedRuntimes = Collections.unmodifiableSet(intersected);
        } else {
            allowedRuntimes = base.allowedRuntimes();
        }

        int maxTimeoutMs = cfg != null && cfg.getMaxTimeoutMs() != null && cfg.getMaxTimeoutMs() > 0
                ? Math.max(1_000, Math.min(300_000, cfg.getMaxTimeoutMs()))
                : base.maxTimeoutMs();
        int maxOutputBytes = cfg != null && cfg.getMaxOutputBytes() != null && cfg.getMaxOutputBytes() > 0
                ? Math.max(4_096, Math.min(1_048_576, cfg.getMaxOutputBytes()))
                : base.maxOutputBytes();

        String image = "";
        if ("opensandbox".equals(base.backend())) {
            image = cfg != null && StringUtils.hasText(cfg.getImage())
                    ? cfg.getImage().trim()
                    : base.openSandboxImage();
        }
        String profile = cfg != null && StringUtils.hasText(cfg.getProfile())
                ? cfg.getProfile().trim().toLowerCase(Locale.ROOT)
                : "";
        Set<String> explicitComponents = cfg != null && StringUtils.hasText(cfg.getComponents())
                ? parseComponentsCsv(cfg.getComponents())
                : Set.of();
        String cpu = cfg != null && StringUtils.hasText(cfg.getCpu())
                ? cfg.getCpu().trim()
                : base.openSandboxCpu();
        String memory = cfg != null && StringUtils.hasText(cfg.getMemory())
                ? cfg.getMemory().trim()
                : base.openSandboxMemory();

        return new WorkerDefinition(
                id, url, secret, allowedRuntimes, maxTimeoutMs, maxOutputBytes,
                image, profile, explicitComponents, cpu, memory);
    }

    private static SkillSandboxExecutor buildDefaultExecutor(WorkerDefinition defaultDef,
                                                             ConfiguredWorker defaultOverride,
                                                             SkillSandboxProperties base,
                                                             SkillSandboxExecutor primaryExecutor,
                                                             ObjectMapper objectMapper,
                                                             HttpClient httpClient) {
        boolean overriddenEndpoint = defaultOverride != null
                && (StringUtils.hasText(defaultOverride.getUrl())
                        || StringUtils.hasText(defaultOverride.getSharedSecret())
                        || StringUtils.hasText(defaultOverride.getImage())
                        || StringUtils.hasText(defaultOverride.getCpu())
                        || StringUtils.hasText(defaultOverride.getMemory()));
        if (!overriddenEndpoint && primaryExecutor != null) {
            return primaryExecutor;
        }
        return buildExtraExecutor(defaultDef, base, objectMapper, httpClient);
    }

    private static SkillSandboxExecutor buildExtraExecutor(WorkerDefinition def,
                                                           SkillSandboxProperties base,
                                                           ObjectMapper objectMapper,
                                                           HttpClient httpClient) {
        if ("opensandbox".equals(base.backend())) {
            return new OpenSandboxSkillSandboxExecutor(
                    base,
                    def.image(),
                    def.cpu(),
                    def.memory(),
                    objectMapper,
                    httpClient);
        }
        if (!"sidecar".equals(base.backend())) {
            return new DisabledSkillSandboxExecutor();
        }
        SkillSandboxProperties workerProps = new SkillSandboxProperties(
                "sidecar",
                def.url(),
                def.sharedSecret(),
                base.defaultTimeoutMs(),
                def.maxTimeoutMs(),
                Math.max(4_096, Math.min(1_048_576, def.maxOutputBytes())),
                base.maxCallsPerTurn(),
                String.join(",", def.allowedRuntimes()),
                "",
                "",
                base.openSandboxImage(),
                base.openSandboxTtlSeconds());
        return new SidecarHttpSkillSandboxExecutor(workerProps, objectMapper, httpClient);
    }

    private static Set<String> parseRuntimesCsv(String csv) {
        if (!StringUtils.hasText(csv)) {
            return Set.of();
        }
        Set<String> set = new LinkedHashSet<>();
        Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .map(s -> s.toLowerCase(Locale.ROOT))
                .filter(SandboxAdminModels.CANONICAL_LANGUAGES::contains)
                .forEach(set::add);
        return Collections.unmodifiableSet(set);
    }

    private static Set<String> parseComponentsCsv(String csv) {
        if (!StringUtils.hasText(csv)) {
            return Set.of();
        }
        Set<String> set = new LinkedHashSet<>();
        Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .map(s -> s.toLowerCase(Locale.ROOT))
                .forEach(set::add);
        return Collections.unmodifiableSet(set);
    }

    static List<String> orderedRuntimes(Set<String> runtimes) {
        if (runtimes == null || runtimes.isEmpty()) {
            return List.of();
        }
        return SandboxAdminModels.CANONICAL_LANGUAGES.stream()
                .filter(runtimes::contains)
                .toList();
    }

    private static String trimTrailingSlash(String raw) {
        if (!StringUtils.hasText(raw)) {
            return "";
        }
        String trimmed = raw.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static byte[] readBounded(InputStream input, int maxBytes) throws IOException {
        if (input == null) {
            return new byte[0];
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8_192];
        int total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                return null;
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static String textOrNull(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field) || !node.get(field).isTextual()) {
            return null;
        }
        String val = node.get(field).asText();
        return StringUtils.hasText(val) ? val.trim() : null;
    }

    private static String textOrEmpty(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) {
            return "";
        }
        JsonNode child = node.get(field);
        return child.isTextual() ? child.asText("").trim() : child.asText("").trim();
    }

    private static int effectiveLimit(JsonNode json, String key, int configured) {
        Integer reported = intOrNull(json, key);
        return reported != null && reported > 0 ? Math.min(reported, configured) : configured;
    }

    private static Integer intOrNull(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field)) {
            return null;
        }
        JsonNode child = node.get(field);
        return child.isIntegralNumber() && child.canConvertToInt() ? child.asInt() : null;
    }

    private record CatalogComponentSpec(
            String id,
            String name,
            String kind,
            String description) {
    }

    private record CachedOpenSandboxProbe(
            OpenSandboxSkillSandboxExecutor.ControlPlaneProbe probe,
            long atMillis) {
    }

    public record WorkerDefinition(
            String id,
            String url,
            String sharedSecret,
            Set<String> allowedRuntimes,
            int maxTimeoutMs,
            int maxOutputBytes,
            String image,
            String profile,
            Set<String> explicitComponents,
            String cpu,
            String memory) {

        public boolean allowsRuntime(String runtime) {
            return StringUtils.hasText(runtime)
                    && allowedRuntimes.contains(runtime.trim().toLowerCase(Locale.ROOT));
        }
    }

    public record WorkerInspectionResult(
            WorkerStatusView view,
            List<CheckItem> workerChecks,
            boolean componentsReported) {
    }

    public record CachedInspection(WorkerInspectionResult result, long atMillis) {
    }
}
