package com.enterprise.ai.control.market;

import com.enterprise.ai.control.client.runtime.RuntimeSandboxAdminGateway;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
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

import static com.enterprise.ai.control.market.PluginPackage.*;

/** Authoring and release permissions are separate from activation and installation. */
@RestController
@RequestMapping("/api/plugins/studio")
@RequiredArgsConstructor
public class PluginStudioController {
    private final PluginRegistry registry;
    private final PluginReleases releases;
    private final PlatformRequestAuthorization authorization;
    private final RuntimeSandboxAdminGateway sandbox;
    private final PlatformAuthAuditService audit;

    record Catalog(boolean canDevelop, boolean canManage, List<PluginReleases.Entry> items) {}

    @GetMapping("/releases")
    Catalog list(HttpServletRequest request) throws IOException {
        var actor = reader(request);
        return new Catalog(canDevelop(actor), actor.hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN),
                releases.visible(actor));
    }

    @GetMapping("/releases/{id}/{version}")
    ResponseEntity<Map<String, String>> source(HttpServletRequest request, @PathVariable String id,
                 @PathVariable String version, @RequestParam String revision) throws IOException {
        var data = releases.source(reader(request), id, version, revision);
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(Map.of("source", new String(data, StandardCharsets.UTF_8)));
    }

    @PostMapping("/check")
    PluginPackage.Summary inspect(HttpServletRequest request, @RequestParam MultipartFile file) throws IOException {
        reader(request);
        return registry.inspectPackage(PluginController.read(file)).summary();
    }

    @PostMapping("/test")
    JsonNode test(HttpServletRequest request, @RequestParam MultipartFile file, @RequestParam String sha256,
                  @RequestParam String tool, @RequestParam String inputs, @RequestParam boolean reviewed) throws IOException {
        var actor = developer(request);
        check(reviewed, "请核对当前草稿中的代码");
        var pkg = registry.inspectPackage(PluginController.read(file));
        check(pkg.summary().sha256().equals(sha256), "草稿与校验摘要不一致，请重新校验");
        var contribution = pkg.find(tool);
        check(contribution != null && "tool".equals(contribution.extension().kind()), "请选择包内计算工具");
        var spec = contribution.content();
        check(inputs.getBytes(StandardCharsets.UTF_8).length <= 8192, "测试输入不能超过 8 KiB");
        JsonNode values;
        try { values = JSON.readTree(inputs); }
        catch (IOException invalid) { throw invalid("测试输入必须是有效的 JSON，字段不能重复"); }
        validateInputs(values, spec.get("example"));
        var detail = Map.of("sha256", sha256, "tool", tool, "version", pkg.summary().version());
        String id = pkg.summary().id();
        audit.record(actor, "PLUGIN_DRAFT_TEST_REQUESTED", "PLUGIN", id, detail);
        JsonNode result;
        try {
            result = sandbox.execute(RuntimeSandboxAdminGateway.Action.PLUGIN_DRAFT_TEST, actor.user().getId().toString(),
                    Map.of("code", spec.get("code"), "inputs", values, "output", spec.get("output")));
        } catch (RuntimeException ex) {
            audit.record(actor, "PLUGIN_DRAFT_TEST_FAILED", "PLUGIN", id, detail);
            throw ex;
        }
        audit.record(actor, "PLUGIN_DRAFT_TEST_SUCCEEDED", "PLUGIN", id, detail);
        return result;
    }

    @PostMapping("/submit")
    PluginReleases.Entry submit(HttpServletRequest request, @RequestParam MultipartFile file,
                                @RequestParam String sha256) throws IOException {
        return releases.submit(developer(request), PluginController.read(file), sha256);
    }

    @PostMapping("/releases/{id}/{version}/review")
    PluginReleases.Entry review(HttpServletRequest request, @PathVariable String id, @PathVariable String version,
                                @RequestBody PluginReleases.Decision decision) throws IOException {
        var actor = authorization.requireGlobalPermission(request, PlatformPermissions.PLATFORM_ADMIN);
        return releases.review(actor, id, version, decision);
    }

    private PlatformAuthenticatedSession reader(HttpServletRequest request) {
        var actor = authorization.requireAuthenticated(request);
        if (actor.hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN)) return actor;
        return authorization.requireGlobalPermission(request, PlatformPermissions.PLATFORM_READ);
    }

    private boolean canDevelop(PlatformAuthenticatedSession actor) {
        return actor.hasGlobalPermission(PlatformPermissions.PLATFORM_ADMIN)
                || actor.hasGlobalPermission(PlatformPermissions.PLATFORM_WRITE);
    }

    private PlatformAuthenticatedSession developer(HttpServletRequest request) {
        var actor = reader(request);
        if (!canDevelop(actor)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "调试和提交插件需要全局平台写入权限");
        return actor;
    }

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Map<String, String>> rejected(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode()).body(Map.of("message",
                ex.getReason() == null ? "插件操作被拒绝" : ex.getReason()));
    }

    @ExceptionHandler(IOException.class)
    ResponseEntity<Map<String, String>> storageError() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("message", "插件目录不可用，请核对存储和发布记录后重试"));
    }
}
