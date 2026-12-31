package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.client.runtime.RuntimeSandboxAdminGateway;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.InvalidPathException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class SandboxImageImportController {

    static final long MAX_BYTES = 4L * 1024 * 1024 * 1024;
    private static final Pattern HOST = Pattern.compile("^(?:localhost|[a-z0-9](?:[a-z0-9-]*[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]*[a-z0-9])?)+)(?::([1-9]\\d{0,4}))?$|^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?:([1-9]\\d{0,4})$");
    private static final Pattern REPO_PATH = Pattern.compile("^[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*(?:/[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*)*$");
    private static final Pattern DIGEST = Pattern.compile("^sha256:[0-9a-f]{64}$");

    private final PlatformRequestAuthorization authorization;
    private final RuntimeSandboxAdminGateway gateway;
    private final String repository;
    private final String skopeoPath;
    private final AtomicBoolean importing = new AtomicBoolean(false);

    public SandboxImageImportController(PlatformRequestAuthorization authorization, RuntimeSandboxAdminGateway gateway,
            @Value("${REACHAI_SANDBOX_IMPORT_REPOSITORY:}") String repository,
            @Value("${REACHAI_SANDBOX_IMPORT_SKOPEO:}") String skopeoPath) {
        this.authorization = authorization;
        this.gateway = gateway;
        this.repository = repository == null ? "" : repository;
        this.skopeoPath = skopeoPath == null ? "" : skopeoPath;
    }

    @GetMapping("/api/sandbox/image-import")
    public ApiResult<ImportStatus> status(HttpServletRequest request) {
        return ApiResult.ok(checkStatus(requireAdminActor(request)));
    }

    @PostMapping(value = "/api/sandbox/image-import", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ApiResult<ImportResult> importImage(HttpServletRequest request) {
        String actor = requireAdminActor(request);
        ImportStatus status = checkStatus(actor);
        if (!status.enabled()) throw new ResponseStatusException(HttpStatus.CONFLICT, status.reason());
        long len = request.getContentLengthLong();
        if (len > MAX_BYTES) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "镜像包大小超过 4GiB 限制");
        if (len == 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上传的镜像包不能为空");
        if (!importing.compareAndSet(false, true)) throw new ResponseStatusException(HttpStatus.CONFLICT, "已有镜像导入任务正在进行，请稍后重试");
        Path workDir = null;
        try {
            workDir = Files.createTempDirectory("reachai-sandbox-import-");
            streamTar(request, workDir.resolve("image.tar"));
            List<String> cmd = List.of(skopeoPath, "copy", "--dest-tls-verify=true", "--digestfile", "digest",
                    "docker-archive:image.tar", "docker://" + repository + ":import-" + UUID.randomUUID());
            if (runSkopeo(cmd, workDir) != 0) {
                String detail = classifySkopeoFailure(readSkopeoStderr(workDir.resolve("skopeo.err")));
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, detail);
            }
            return ApiResult.ok(new ImportResult(repository + "@" + readDigest(workDir.resolve("digest"))));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "镜像导入已中断");
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "镜像导入处理失败");
        } finally {
            try {
                deleteQuietly(workDir);
            } finally {
                importing.set(false);
            }
        }
    }

    int runSkopeo(List<String> command, Path workDir) throws IOException, InterruptedException {
        Path errFile = workDir.resolve("skopeo.err");
        Process process = new ProcessBuilder(command).directory(workDir.toFile())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.to(errFile.toFile()))
                .start();
        try {
            process.getOutputStream().close();
            if (!process.waitFor(10, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "镜像导入超时，请稍后重试");
            }
            return process.exitValue();
        } finally { if (process.isAlive()) process.destroyForcibly(); }
    }

    static String readSkopeoStderr(Path errFile) {
        if (errFile == null || !Files.isRegularFile(errFile)) {
            return "";
        }
        try (InputStream in = Files.newInputStream(errFile)) {
            String raw = new String(in.readNBytes(4096), java.nio.charset.StandardCharsets.UTF_8).trim();
            if (raw.isEmpty()) return "";
            String sanitized = raw
                    .replaceAll("(?i)(https?://)[^/\\s]+@", "$1***@")
                    .replaceAll("(?i)(--(?:dest-|src-)?(?:creds|registry-token))[=\\s]+\\S+", "$1=***");
            org.slf4j.LoggerFactory.getLogger(SandboxImageImportController.class)
                    .warn("Skopeo 离线镜像导入失败: {}", sanitized.replace('\n', ' ').replace('\r', ' '));
            return sanitized;
        } catch (IOException ignored) {
            return "";
        }
    }

    static String classifySkopeoFailure(String stderr) {
        if (stderr == null || stderr.isBlank()) {
            return "镜像导入失败，请确认镜像包格式及仓库状态";
        }
        String lower = stderr.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("x509:") || lower.contains("certificate")) {
            return "镜像导入失败：目标镜像仓库 TLS 证书校验未通过，请检查 Control 容器信任证书配置";
        }
        if (lower.contains("unauthorized") || lower.contains("authentication required")
                || lower.contains("access denied") || lower.contains("401") || lower.contains("403")) {
            return "镜像导入失败：目标镜像仓库鉴权被拒绝，请检查 Skopeo 仓库凭据权限";
        }
        if (lower.contains("manifest.json") || lower.contains("not a tar") || lower.contains("unexpected eof")
                || lower.contains("multiple images") || lower.contains("more than one image")) {
            return "镜像导入失败：归档包不是有效的单镜像 docker save .tar 文件";
        }
        if (lower.contains("no space left")) {
            return "镜像导入失败：临时目录或目标镜像仓库磁盘空间不足";
        }
        if (lower.contains("connection refused") || lower.contains("no such host") || lower.contains("i/o timeout")) {
            return "镜像导入失败：无法连接目标镜像仓库，请核对仓库地址与网络策略";
        }
        return "镜像导入失败，请确认镜像包格式及仓库状态";
    }

    private String requireAdminActor(HttpServletRequest request) {
        return authorization.requireGlobalPermission(request, PlatformPermissions.PLATFORM_ADMIN).user().getId().toString();
    }

    private ImportStatus checkStatus(String actor) {
        if (!isValidRepository(repository)) return new ImportStatus(false, "未配置导入仓库。请使用仓库地址或联系运维人员开启离线导入。", MAX_BYTES);
        if (!isValidSkopeo(skopeoPath)) return new ImportStatus(false, "请联系运维人员配置可执行的 Skopeo 路径。", MAX_BYTES);
        JsonNode overview;
        try { overview = gateway.execute(RuntimeSandboxAdminGateway.Action.OVERVIEW, actor, Map.of()); }
        catch (RuntimeException e) { return new ImportStatus(false, "无法获取沙箱运行状态", MAX_BYTES); }
        if (overview == null || !"opensandbox".equalsIgnoreCase(overview.path("backend").asText("").trim()))
            return new ImportStatus(false, "仅 opensandbox 后端支持离线镜像导入", MAX_BYTES);
        JsonNode prefixes = overview.path("allowedImagePrefixes");
        boolean hasPrefix = false;
        if (prefixes.isArray()) for (JsonNode item : prefixes) {
            String p = item.isTextual() ? item.asText().trim() : "";
            if (p.isEmpty()) continue;
            hasPrefix = true;
            if (p.endsWith("/") ? repository.startsWith(p) : repository.equals(p) || repository.startsWith(p + "/"))
                return new ImportStatus(true, "", MAX_BYTES);
        }
        return new ImportStatus(false, hasPrefix ? "目标仓库不在允许的镜像前缀范围内" : "未配置允许的镜像前缀", MAX_BYTES);
    }

    private static void streamTar(HttpServletRequest request, Path tarFile) throws IOException {
        long total = 0;
        byte[] buf = new byte[64 * 1024];
        try (InputStream in = request.getInputStream(); OutputStream out = Files.newOutputStream(tarFile)) {
            for (int n; (n = in.read(buf)) != -1; ) {
                total += n;
                if (total > MAX_BYTES) {
                    throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "镜像包大小超过 4 GiB 限制");
                }
                out.write(buf, 0, n);
            }
        }
        if (total == 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上传的镜像包不能为空");
    }

    private static String readDigest(Path digestFile) throws IOException {
        if (!Files.isRegularFile(digestFile) || Files.size(digestFile) > 256) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "镜像导入未生成有效摘要");
        String digest = Files.readString(digestFile).trim();
        if (!DIGEST.matcher(digest).matches()) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "镜像导入返回的摘要格式无效");
        return digest;
    }

    private static boolean isValidRepository(String value) {
        if (value.isEmpty() || value.length() > 185) return false;
        int slash = value.indexOf('/');
        if (slash <= 0 || slash == value.length() - 1) return false;
        Matcher hm = HOST.matcher(value.substring(0, slash));
        if (!hm.matches() || !REPO_PATH.matcher(value.substring(slash + 1)).matches()) return false;
        String port = hm.group(1) != null ? hm.group(1) : hm.group(2);
        return port == null || Integer.parseInt(port) <= 65535;
    }

    private static boolean isValidSkopeo(String value) {
        if (value.isBlank()) return false;
        try { Path p = Path.of(value); return p.isAbsolute() && Files.isRegularFile(p) && Files.isExecutable(p); }
        catch (InvalidPathException e) { return false; }
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) return;
        for (Path file : List.of(dir.resolve("image.tar"), dir.resolve("digest"), dir.resolve("skopeo.err"), dir)) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException ignored) {
                org.slf4j.LoggerFactory.getLogger(SandboxImageImportController.class)
                        .warn("沙箱镜像导入临时文件清理失败，请检查 Control 临时目录");
            }
        }
    }

    public record ImportStatus(boolean enabled, String reason, long maxBytes) {}
    public record ImportResult(String image) {}
}
