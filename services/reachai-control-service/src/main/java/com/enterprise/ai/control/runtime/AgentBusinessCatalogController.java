package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.agent.AgentCapabilityLoading;
import com.enterprise.ai.common.page.AssistantPageContract.Caller;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeProtocolService;
import com.enterprise.ai.control.mcp.application.port.AgentCapabilityModulePort;
import com.enterprise.ai.control.runtime.AgentPageCatalogPort.Item;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

/** Read-only authoring projection. No schema, invocation credentials or raw employee grants leave Control. */
@RestController
@RequiredArgsConstructor
public class AgentBusinessCatalogController {
    private final RuntimeManagementAccess access;
    private final McpEmployeeProtocolService employees;
    private final AssistantCapabilityService interfaces;
    private final AgentCapabilityModulePort modules;
    private final AgentPageCatalogPort pages;
    private final AgentBusinessReferences references;

    public record Request(Long projectId, String projectCode, String agentId, String externalUserId,
                          List<String> allowedRoles, Map<String, List<String>> permissionRoles,
                          List<String> allowedTenantIds, boolean workflowReferences) {}
    public record View(boolean opened, boolean modulesComplete, boolean canPreview, int maxBytes,
                       List<Item> items, AgentBusinessReferences.Result references) {}

    @PostMapping("/api/agents/business-catalog")
    public ResponseEntity<View> catalog(@RequestBody Request request) {
        String project = request.projectCode();
        if (request.projectId() == null || request.projectId() <= 0 || !StringUtils.hasText(project)
                || !project.trim().equals(project))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先选择项目");
        var actor = access.requireProject(PlatformPermissions.AGENT_READ, request.projectId(), project);
        boolean canPreview = actor.hasGlobalPermission(PlatformPermissions.BUSINESS_USER_READ)
                && access.allowsProject(actor, PlatformPermissions.AGENT_DEBUG, project);
        String employee = Objects.toString(request.externalUserId(), "").trim();
        boolean preview = !employee.isEmpty();
        if (preview && !canPreview) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        var directory = employees.assistantDirectory(project);
        if (directory.isEmpty()) return response(new View(false, true, canPreview, AgentCapabilityLoading.MAX_BYTES,
                List.of(), null));
        var published = directory.get();
        if (published.access().projectId() != null && !request.projectId().equals(published.access().projectId()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "员工发布项目已变化");

        Map<String, Integer> visible = Map.of();
        List<String> roles = null;
        if (preview) {
            var session = employees.previewAssistant(project, employee)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "项目中没有匹配的已同步员工"));
            var system = session.systems().get(0);
            if (!system.access().equals(published.access()) || !Objects.equals(system.revision().id(), published.revisionId()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "员工发布版本已变更，请刷新");
            roles = Objects.requireNonNullElse(system.account().roles(), List.of());
            if (request.allowedRoles() != null && !request.allowedRoles().isEmpty() && Collections.disjoint(roles, request.allowedRoles())
                    || request.allowedTenantIds() != null && !request.allowedTenantIds().isEmpty() && !request.allowedTenantIds().contains("default"))
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "该员工不在 Agent 使用范围内");
            visible = interfaces.previewBytes(session);
        }

        var index = modules.index(request.projectId(), project, true, Set.of());
        Map<String, Item> items = new LinkedHashMap<>();
        for (var tool : published.tools()) {
            String ref = tool.sourceRef();
            String kind = tool.sourceKind().name();
            String key = kind + ":" + ref;
            boolean read = "READ".equalsIgnoreCase(tool.riskLevel());
            var groups = "CAPABILITY".equals(kind) ? index.groupsFor(ref) : Map.<String, String>of();
            items.put(key, new Item(key, kind, tool.name(), index.titles().getOrDefault(ref, tool.name()),
                    tool.description(), read, !read && published.access().writeApprovalRequired(), groups, visible.get(tool.name())));
        }
        var caller = new Caller("default", project, employee, Objects.toString(request.agentId(), ""),
                null, roles == null ? List.of() : roles, preview && request.permissionRoles() != null ? request.permissionRoles() : Map.of());
        for (var row : pages.pageItems(caller, request.projectId(), roles)) items.put(row.key(), row);
        var usages = request.workflowReferences() && access.allowsProject(actor, PlatformPermissions.WORKFLOW_READ, project)
                ? references.load(project, items.keySet(), String.valueOf(actor.user().getId())) : null;
        return response(new View(true, index.complete(), canPreview, AgentCapabilityLoading.MAX_BYTES, List.copyOf(items.values()), usages));
    }

    private static ResponseEntity<View> response(View result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
}
