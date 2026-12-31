package com.enterprise.ai.control.market;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.client.runtime.RuntimeSandboxAdminGateway;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/plugins")
@RequiredArgsConstructor
public class PluginController {
    private final PluginRegistry registry;
    private final PlatformRequestAuthorization authorization;
    private final PluginMarketplace marketplace;
    private final RuntimeSandboxAdminGateway sandbox;
    private final PlatformAuthAuditService audit;

    record Catalog(boolean canManage, List<PluginRegistry.Installation> items) {}
    record Action(String revision, String action) {}

    @GetMapping
    Catalog list(HttpServletRequest request) throws IOException {
        boolean admin = canReadCatalog(request);
        return new Catalog(admin, registry.list(admin));
    }

    @GetMapping("/market")
    PluginMarketplace.Catalog market(HttpServletRequest request) {
        requireGlobalReader(request);
        return marketplace.list();
    }

    @PostMapping("/market/preview")
    PluginMarketplace.Download previewMarket(HttpServletRequest request,
            @RequestBody PluginMarketplace.Selection selection) throws IOException {
        requireAdmin(request);
        return marketplace.download(selection, registry);
    }

    @PostMapping("/market/install")
    PluginRegistry.Installation installMarket(HttpServletRequest request,
            @RequestBody PluginMarketplace.Selection selection) throws IOException {
        var actor = requireAdmin(request);
        var download = marketplace.download(selection, registry);
        return registry.install(download.source().getBytes(StandardCharsets.UTF_8),
                selection.sha256(), selection.revision(), actor);
    }

    @PostMapping("/{id}/tools/{key}/run")
    JsonNode runTool(HttpServletRequest request, @PathVariable String id, @PathVariable String key,
                     @RequestBody JsonNode body) throws IOException {
        var actor = requireAdmin(request);
        return run(actor, id, key, body, false);
    }

    @PostMapping("/{id}/pages/{key}/run")
    JsonNode runPage(HttpServletRequest request, @PathVariable String id, @PathVariable String key,
                     @RequestBody JsonNode body) throws IOException {
        var actor = requireGlobalReader(request);
        return run(actor, id, key, body, true);
    }

    private JsonNode run(PlatformAuthenticatedSession actor, String id, String key, JsonNode body,
                         boolean page) throws IOException {
        if (page) {
            PluginPackage.check(body != null && body.isObject(), "请求格式无效");
            body.fieldNames().forEachRemaining(name -> PluginPackage.check(
                    List.of("revision", "inputs").contains(name), "包含未声明的字段: " + name));
            PluginPackage.check(body.has("revision") && body.has("inputs"), "缺少必要字段");
        } else {
            PluginPackage.fields(body, "revision", "reviewed", "inputs");
            PluginPackage.check(body.path("reviewed").isBoolean() && body.path("reviewed").booleanValue(),
                    "请先检查当前版本的工具源码");
        }
        String revision = PluginPackage.text(body, "revision", 64);
        var item = registry.contribution(id, revision, key);
        if (page) {
            PluginPackage.check(item.extension().kind().equals("page"), "未找到插件页面");
            item = registry.contribution(id, revision, item.content().get("tool").textValue());
        }
        PluginPackage.check(item.extension().kind().equals("tool"), "仅可试运行计算工具");
        JsonNode spec = item.content();
        JsonNode inputs = body.path("inputs");
        PluginPackage.validateInputs(inputs, spec.get("example"));
        String code = spec.get("code").textValue();
        Map<String, String> details = Map.of("revision", revision, "tool", item.extension().id(), "entry", key,
                "codeSha256", PluginPackage.digest(code.getBytes(StandardCharsets.UTF_8)));
        audit.record(actor, "PLUGIN_TEST_REQUESTED", "PLUGIN", id, details);
        JsonNode result;
        try {
            result = sandbox.execute(RuntimeSandboxAdminGateway.Action.PLUGIN_TOOL_TEST, actor.user().getId().toString(),
                    Map.of("code", code, "output", spec.get("output"), "inputs", inputs));
        } catch (RuntimeException ex) {
            audit.record(actor, "PLUGIN_TEST_FAILED", "PLUGIN", id, details);
            throw ex;
        }
        audit.record(actor, "PLUGIN_TEST_SUCCEEDED", "PLUGIN", id, details);
        return result;
    }

    @GetMapping("/{id}/contributions/{key}")
    PluginPackage.Contribution contribution(HttpServletRequest request, @PathVariable String id,
                                            @PathVariable String key, @RequestParam String revision) throws IOException {
        requireGlobalReader(request);
        return registry.contribution(id, revision, key);
    }

    @PostMapping("/preview")
    PluginRegistry.Preview preview(HttpServletRequest request, @RequestParam MultipartFile file) throws IOException {
        requireAdmin(request);
        return registry.preview(read(file));
    }

    @PostMapping("/install")
    PluginRegistry.Installation install(HttpServletRequest request, @RequestParam MultipartFile file,
                                        @RequestParam String sha256, @RequestParam String revision) throws IOException {
        PlatformAuthenticatedSession actor = requireAdmin(request);
        return registry.install(read(file), sha256, revision, actor);
    }

    @PostMapping("/{id}/state")
    ResponseEntity<PluginRegistry.Installation> update(HttpServletRequest request, @PathVariable String id,
                                                       @RequestBody Action body) throws IOException {
        PlatformAuthenticatedSession actor = requireAdmin(request);
        var item = registry.update(id, body.revision(), body.action(), actor);
        return item == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(item);
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> rejected(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode()).body(Map.of("message",
                ex.getReason() == null ? "插件操作被拒绝" : ex.getReason()));
    }

    @ExceptionHandler(IOException.class)
    ResponseEntity<Map<String, String>> storageError() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("message", "插件存储不可用，请核对目录、文件和权限后刷新状态"));
    }

    private boolean canReadCatalog(HttpServletRequest request) {
        var session = authorization.requireAuthenticated(request);
        if (session.hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN)) return true;
        List<String> allowed = List.of(
                PlatformPermissions.PLATFORM_READ,
                PlatformPermissions.AGENT_READ,
                PlatformPermissions.WORKFLOW_READ,
                PlatformPermissions.ALL);
        if (session.permissions() != null && allowed.stream().anyMatch(session.permissions()::contains)) {
            return false;
        }
        authorization.requireGlobalPermission(request, PlatformPermissions.PLATFORM_READ);
        return false;
    }

    private PlatformAuthenticatedSession requireGlobalReader(HttpServletRequest request) {
        var session = authorization.requireAuthenticated(request);
        if (session.hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN)) return session;
        return authorization.requireGlobalPermission(request, PlatformPermissions.PLATFORM_READ);
    }

    private PlatformAuthenticatedSession requireAdmin(HttpServletRequest request) {
        return authorization.requireGlobalPermission(request, PlatformPermissions.PLATFORM_ADMIN);
    }

    static byte[] read(MultipartFile file) throws IOException {
        if (file.getSize() > PluginPackage.MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "插件包不能超过 1 MiB");
        }
        return file.getBytes();
    }
}
