package com.enterprise.ai.control.prompt;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.api.management.McpHubManagementAccess;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Console management controller for project-scoped versioned Prompt Registry
 * (create/publish versions, environment label promotion, version listing, and diffs).
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/prompts")
public class PromptRegistryController {

    private final ControlPromptRegistryService registryService;
    private final McpHubManagementAccess access;
    private final PlatformAuthAuditService audit;

    @GetMapping
    public ApiResult<List<ControlPromptRegistryService.PromptTemplateSummary>> listTemplates(
            HttpServletRequest request,
            @RequestParam String projectCode) {
        requireRead(request, projectCode);
        return ApiResult.ok(registryService.listTemplates(projectCode));
    }

    @GetMapping("/{promptKey}/versions")
    public ApiResult<List<ControlPromptRegistryService.PromptVersionView>> listVersions(
            HttpServletRequest request,
            @PathVariable String promptKey,
            @RequestParam String projectCode) {
        requireRead(request, projectCode);
        return ApiResult.ok(registryService.listVersions(projectCode, promptKey));
    }

    @GetMapping("/{promptKey}")
    public ApiResult<ControlPromptRegistryService.PromptVersionView> getPrompt(
            HttpServletRequest request,
            @PathVariable String promptKey,
            @RequestParam String projectCode,
            @RequestParam(required = false) Integer version,
            @RequestParam(required = false) String label) {
        requireRead(request, projectCode);
        return ApiResult.ok(registryService.getPrompt(projectCode, promptKey, version, label));
    }

    @GetMapping("/{promptKey}/diff")
    public ApiResult<ControlPromptRegistryService.PromptVersionDiffView> diffVersions(
            HttpServletRequest request,
            @PathVariable String promptKey,
            @RequestParam String projectCode,
            @RequestParam int fromVersion,
            @RequestParam int toVersion) {
        requireRead(request, projectCode);
        return ApiResult.ok(registryService.diffVersions(projectCode, promptKey, fromVersion, toVersion));
    }

    @PostMapping("/{promptKey}/render")
    public ApiResult<ControlPromptRegistryService.RenderedPromptView> renderPrompt(
            HttpServletRequest request,
            @PathVariable String promptKey,
            @RequestBody RenderPromptRequest body) {
        String projectCode = body == null ? null : body.projectCode();
        requireRead(request, projectCode);
        return ApiResult.ok(registryService.renderPrompt(
                projectCode,
                promptKey,
                body == null ? null : body.version(),
                body == null ? null : body.label(),
                body == null || body.variables() == null ? Map.of() : body.variables()));
    }

    @PostMapping
    public ApiResult<ControlPromptRegistryService.PromptVersionView> publishVersion(
            HttpServletRequest request,
            @RequestBody ControlPromptRegistryService.PublishPromptCommand command) {
        String projectCode = command == null ? null : command.projectCode();
        PlatformAuthenticatedSession session = requireWrite(request, projectCode);
        var published = registryService.publishVersion(command, access.actor(session));
        audit.record(session, "PROMPT_VERSION_PUBLISHED", "PROMPT_TEMPLATE",
                published.projectCode() + ":" + published.promptKey(),
                Map.of("version", published.version(), "digest", published.contentDigest()));
        return ApiResult.ok(published);
    }

    @PutMapping("/{promptKey}/labels/{label}")
    public ApiResult<ControlPromptRegistryService.PromptTemplateSummary> assignLabel(
            HttpServletRequest request,
            @PathVariable String promptKey,
            @PathVariable String label,
            @RequestBody AssignLabelRequest body) {
        String projectCode = body == null ? null : body.projectCode();
        int version = body == null || body.version() == null ? 0 : body.version();
        PlatformAuthenticatedSession session = requireWrite(request, projectCode);
        var updated = registryService.assignLabel(projectCode, promptKey, label, version, access.actor(session));
        audit.record(session, "PROMPT_LABEL_ASSIGNED", "PROMPT_TEMPLATE",
                updated.projectCode() + ":" + updated.promptKey(),
                Map.of("label", label, "version", version));
        return ApiResult.ok(updated);
    }

    private PlatformAuthenticatedSession requireRead(HttpServletRequest request, String projectCode) {
        return access.requireAnyScoped(request, projectCode,
                PlatformPermissions.PLATFORM_READ,
                PlatformPermissions.WORKFLOW_READ,
                PlatformPermissions.AGENT_READ);
    }

    private PlatformAuthenticatedSession requireWrite(HttpServletRequest request, String projectCode) {
        return access.requireAnyScoped(request, projectCode,
                PlatformPermissions.PLATFORM_WRITE,
                PlatformPermissions.WORKFLOW_WRITE,
                PlatformPermissions.AGENT_WRITE);
    }

    public record AssignLabelRequest(String projectCode, Integer version) {
    }

    public record RenderPromptRequest(String projectCode, Integer version, String label, Map<String, Object> variables) {
    }
}
