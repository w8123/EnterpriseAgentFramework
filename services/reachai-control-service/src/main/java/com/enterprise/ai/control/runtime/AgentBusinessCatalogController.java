package com.enterprise.ai.control.runtime;

import com.enterprise.ai.common.agent.AgentCapabilityLoading;
import com.enterprise.ai.common.page.AssistantPageContract.Caller;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService;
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
    private final EmployeeOperationService employees;
    private final AssistantCapabilityService interfaces;
    private final AgentCapabilityModulePort modules;
    private final AgentBusinessPublication publication;
    private final AgentBusinessReferences references;
    private final InternalToolDirectory providers;
    private final BusinessApplicationDirectory applications;
    private final PersonalBusinessIdentity identities;
    private final ResourceAccessService resources;

    public record Request(Long projectId, String projectCode, String agentId, String externalUserId,
                          List<String> allowedRoles, Map<String, List<String>> permissionRoles,
                          List<String> allowedTenantIds, boolean workflowReferences,
                          String kind, String id, Long platformUserId) {}
    public record View(boolean opened, boolean modulesComplete, boolean canPreview, int maxBytes,
                       List<Item> items, AgentBusinessReferences.Result references) {}

    @GetMapping("/api/agents/business-systems")
    public ResponseEntity<List<InternalToolDirectory.Source>> systems(@RequestParam String kind, @RequestParam String id) {
        var app = new Application(kind, id);
        requireAuthor(app);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(providers.sources(app));
    }

    private com.enterprise.ai.control.identity.PlatformAuthenticatedSession requireAuthor(Application app) {
        if (!("AGENT".equals(app.kind()) || "WORKFLOW".equals(app.kind())) || !StringUtils.hasText(app.id())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择已保存的应用");
        }
        var read = "AGENT".equals(app.kind()) ? PlatformPermissions.AGENT_READ : PlatformPermissions.WORKFLOW_READ;
        var actor = access.require(read);
        var row = applications.requireRecipient(app);
        access.requireAction(actor, read, app.id(), row.get("projectId") instanceof Number n ? n.longValue() : null,
                (String) row.get("projectCode"));
        return actor;
    }

    @PostMapping("/api/agents/business-catalog")
    public ResponseEntity<View> catalog(@RequestBody Request request) {
        String project = request.projectCode();
        if (request.projectId() == null || request.projectId() <= 0 || !StringUtils.hasText(project)
                || !project.trim().equals(project))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先选择项目");
        if (request.kind() != null || request.id() != null || request.platformUserId() != null) {
            return applicationCatalog(request);
        }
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
        if (!request.projectId().equals(published.access().projectId()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "内部授权项目已变化");

        Map<String, Integer> visible = Map.of();
        List<String> roles = null;
        if (preview) {
            var session = employees.previewAssistant(project, employee)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "项目中没有匹配的已同步员工"));
            var system = session.systems().get(0);
            if (!system.access().equals(published.access()) || !Objects.equals(system.revision().id(), published.revisionId()))
                throw new ResponseStatusException(HttpStatus.CONFLICT, "内部授权版本已变更，请刷新");
            roles = Objects.requireNonNullElse(system.account().roles(), List.of());
            if (request.allowedRoles() != null && !request.allowedRoles().isEmpty() && Collections.disjoint(roles, request.allowedRoles())
                    || request.allowedTenantIds() != null && !request.allowedTenantIds().isEmpty() && !request.allowedTenantIds().contains("default"))
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "该员工不在 Agent 使用范围内");
            visible = interfaces.previewBytes(session);
        }

        var index = modules.index(request.projectId(), project, true, Set.of());
        var caller = new Caller("default", project, employee, Objects.toString(request.agentId(), ""),
                null, roles == null ? List.of() : roles, preview && request.permissionRoles() != null ? request.permissionRoles() : Map.of());
        var items = publication.inventory(published, caller, request.projectId(), roles, visible, index, true, true, null);
        var usages = request.workflowReferences() && access.allowsProject(actor, PlatformPermissions.WORKFLOW_READ, project)
                ? references.load(project, items.keySet(), String.valueOf(actor.user().getId())) : null;
        return response(new View(true, index.complete(), canPreview, AgentCapabilityLoading.MAX_BYTES, List.copyOf(items.values()), usages));
    }

    private ResponseEntity<View> applicationCatalog(Request request) {
        var app = new Application(request.kind(), request.id());
        var actor = requireAuthor(app);
        var recipient = applications.requireRecipient(app);
        var owner = (String)recipient.get("projectCode");
        if (owner != null && owner.equalsIgnoreCase(request.projectCode())) throw AgentBusinessPublication.changed();
        if (StringUtils.hasText(request.externalUserId())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var project = request.projectCode();
        var directory = employees.applicationDirectory(app, request.projectId(), project)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "应用未获该系统授权或授权已撤回"));
        boolean canPreview = actor.hasGlobalPermission(PlatformPermissions.BUSINESS_USER_READ)
                && (owner == null ? resources.allows(actor, app.kind(), app.id(), "DEBUG")
                   : access.allowsProject(actor, PlatformPermissions.AGENT_DEBUG, owner));
        Map<String, Integer> visible = Map.of();
        boolean preview = request.platformUserId() != null;
        if (preview) {
            if (!canPreview) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            long user = request.platformUserId();
            if (owner == null ? !applications.mayUse(user, app) : identities.resolve(user,owner).problem() != null) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "员工尚未获准使用此应用");
            var target = identities.resolve(user, project);
            if (target.problem() != null) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    target.problem() == PersonalBusinessIdentity.Problem.MISSING ? "员工尚未关联目标系统账号" : "目标系统账号不唯一");
            var session = employees.applicationSession(app, request.projectId(), project, target.target(), true)
                    .orElseThrow(AgentBusinessPublication::changed);
            if (!Objects.equals(session.systems().get(0).revision().id(), directory.revisionId())) {
                throw AgentBusinessPublication.changed();
            }
            visible = interfaces.previewBytes(session);
        }
        var index = modules.index(request.projectId(), project, true, Set.of());
        var items = publication.inventory(directory, null, request.projectId(), null, visible, index, true, false, null);
        return response(new View(true, index.complete(), canPreview, AgentCapabilityLoading.MAX_BYTES,
                items.values().stream().filter(item -> item.readOnly() && (!preview || item.bytes() != null)).toList(), null));
    }

    private static ResponseEntity<View> response(View result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
}
