package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.client.runtime.RuntimeSandboxAdminGateway;
import com.enterprise.ai.control.client.runtime.RuntimeSandboxAdminGateway.Action;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.UUID;

/** The shared inbox is a deployment setting. Only Runtime may approve an uploaded digest. */
@RestController
@RequestMapping("/api/sandbox")
public class SandboxExecutorController {
    private static final long LIMIT = 512L * 1024 * 1024;
    private final PlatformRequestAuthorization authorization;
    private final RuntimeSandboxAdminGateway gateway;
    private final Path inbox;

    public SandboxExecutorController(PlatformRequestAuthorization authorization, RuntimeSandboxAdminGateway gateway,
            @Value("${REACHAI_EXECUTOR_HOME:}") String home) {
        this.authorization = authorization;
        this.gateway = gateway;
        this.inbox = home.isBlank() ? null : Path.of(home).toAbsolutePath().normalize().resolve("inbox");
    }

    @GetMapping("/executor-options")
    public ResponseEntity<ApiResult<JsonNode>> options(HttpServletRequest request) {
        return call(authorization.requireAuthenticated(request).user().getId().toString(), Action.EXECUTOR_OPTIONS, Map.of());
    }

    @GetMapping("/executors")
    public ResponseEntity<ApiResult<JsonNode>> list(HttpServletRequest request) {
        return call(admin(request), Action.EXECUTORS, Map.of());
    }

    public record Change(String action, String provider, String version, long revision, String environmentId) {}

    @PostMapping("/executors")
    public ResponseEntity<ApiResult<JsonNode>> change(HttpServletRequest request, @RequestBody Change body) {
        return call(admin(request), Action.EXECUTOR_CHANGE, body);
    }

    @PostMapping(value = "/executors/import", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ResponseEntity<ApiResult<JsonNode>> upload(HttpServletRequest request,
            @RequestParam("provider") String provider, @RequestParam("version") String version,
            @RequestParam("revision") long revision) {
        String actor = admin(request);
        if (inbox == null || Files.isSymbolicLink(inbox)) return fail(409, "未配置共享执行器收件目录");
        if (request.getContentLengthLong() > LIMIT) return fail(413, "安装包超过 512 MiB");
        String id = UUID.randomUUID().toString();
        Path target = inbox.resolve(id + ".upload");
        boolean created = false;
        try {
            Files.createDirectories(inbox);
            try (var in = request.getInputStream(); var out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
                created = true;
                long total = 0;
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) != -1;) {
                    total += n;
                    if (total > LIMIT) return fail(413, "安装包超过 512 MiB");
                    out.write(buf, 0, n);
                }
                if (total == 0) return fail(400, "安装包为空");
            }
            return call(actor, Action.EXECUTOR_CHANGE, Map.of("action", "INSTALL", "provider", provider,
                    "version", version, "revision", revision, "uploadId", id));
        } catch (IOException e) {
            return fail(503, "无法暂存安装包，请检查共享目录权限和空间");
        } finally {
            if (created) try { Files.deleteIfExists(target); } catch (IOException ignored) {
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("执行器安装临时文件清理失败");
            }
        }
    }

    private String admin(HttpServletRequest req) {
        return authorization.requireGlobalPermission(req, PlatformPermissions.PLATFORM_ADMIN).user().getId().toString();
    }

    private ResponseEntity<ApiResult<JsonNode>> call(String actor, Action action, Object payload) {
        try {
            JsonNode result = gateway.execute(action, actor, payload);
            if (action != Action.EXECUTOR_OPTIONS && result instanceof com.fasterxml.jackson.databind.node.ObjectNode object) {
                object.put("canImport", inbox != null && !Files.isSymbolicLink(inbox) && result.path("canImport").asBoolean());
            }
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(result));
        } catch (ResponseStatusException e) {
            return fail(e.getStatusCode().value(), e.getReason());
        }
    }

    private static ResponseEntity<ApiResult<JsonNode>> fail(int code, String message) {
        return ResponseEntity.status(code).cacheControl(CacheControl.noStore()).body(ApiResult.fail(code, message));
    }
}
