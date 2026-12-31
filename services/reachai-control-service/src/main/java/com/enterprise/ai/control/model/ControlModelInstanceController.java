package com.enterprise.ai.control.model;

import com.enterprise.ai.control.client.model.ControlModelCatalogClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import com.enterprise.ai.control.identity.ResourceAccessService;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Normal console entry for configuring the model required by a published Agent. */
@RestController
@RequestMapping("/model/instances")
@RequiredArgsConstructor
public class ControlModelInstanceController {
    private final ControlModelCatalogClient models;
    private final PlatformRequestAuthorization authorization;
    private final ModelReferenceSummary references;
    private final ResourceAccessService access;
    private static final Set<String> CREATE_FIELDS = Set.of("id", "name", "provider", "modelType",
            "modelName", "protocol", "projectCode", "connection", "defaultOptions", "paramsSchema", "status", "remark");

    private static final Set<String> PICKER_FIELDS = Set.of("id","name","provider","modelType","modelName",
            "protocol","status","capabilities","capabilityMode","capabilitySources","capabilityLimits","speechOptions");

    @GetMapping
    public ResponseEntity<Map<String, Object>> list(HttpServletRequest request,
                                                   @RequestParam Map<String, String> parameters) {
        if (!Set.of("projectCode", "modelType", "provider", "includeArchived", "includeReferences",
                "forUse", "appKind", "appId").containsAll(parameters.keySet())) return invalid();
        for (String flag : List.of("includeArchived","includeReferences","forUse")) {
            if (parameters.containsKey(flag) && !Set.of("true","false").contains(parameters.get(flag))) return invalid();
        }
        boolean forUse = Boolean.parseBoolean(parameters.get("forUse"));
        boolean referencesRequested = Boolean.parseBoolean(parameters.get("includeReferences"));
        boolean archived = Boolean.parseBoolean(parameters.get("includeArchived"));
        String project = projectCode(parameters.get("projectCode"));
        String appKind = parameters.get("appKind");
        String appId = parameters.get("appId");
        var session = forUse ? authorization.requireAuthenticated(request)
                : authorization.requirePermission(request, PlatformPermissions.MODEL_READ);
        if (forUse && (archived || referencesRequested || project != null)) return invalid();
        Set<String> appModels = Set.of();
        if (appKind != null || appId != null) {
            if (!forUse || !("AGENT".equals(appKind) || "WORKFLOW".equals(appKind)) || !validId(appId)) return invalid();
            if (!access.allows(session,appKind,appId,"WRITE")) throw forbidden();
            appModels = access.allowedDependencyIds(appKind,appId,"MODEL");
        }
        if (project != null) requireScope(request, PlatformPermissions.MODEL_READ, project);
        var owner = models.list(project, parameters.get("modelType"), parameters.get("provider"), archived);
        if (!owner.getStatusCode().is2xxSuccessful() || owner.getBody() == null) return owner;
        Object raw = owner.getBody().get("data");
        if (!(raw instanceof List<?> items)) return ownerFailure();
        var granted = access.actionsById(session,"MODEL");
        Set<String> registered = !forUse && project == null ? access.registeredResourceIds("MODEL") : Set.of();
        List<Object> visible = new ArrayList<>();
        for (Object item : items) {
            if (!(item instanceof Map<?,?> model) || !(model.get("id") instanceof String id)) continue;
            String scope = modelProject(model);
            if (project != null && !project.equals(scope)) continue;
            var actions = scope == null ? granted.getOrDefault(id,Set.of()) : Set.<String>of();
            if (forUse) {
                // A user's own USE grant does not authorize an existing application.
                boolean usable = appKind == null ? actions.contains("USE") : appModels.contains(id);
                if (scope != null || !"ACTIVE".equals(model.get("status")) || !usable) continue;
                var basic = new LinkedHashMap<String,Object>();
                PICKER_FIELDS.forEach(key -> { if (model.containsKey(key)) basic.put(key,model.get(key)); });
                basic.put("resourceActions",actions);
                basic.put("applicationUse",appModels.contains(id));
                visible.add(basic);
            } else if (actions.contains("READ") || canRead(session, model)) {
                visible.add(withAccess(model, actions,
                        registrable(model, scope, id) ? registered.contains(id) : null));
            }
        }
        var body = new LinkedHashMap<>(owner.getBody());
        body.put("data", referencesRequested && !visible.isEmpty() ? references.attach(session, visible) : visible);
        return ResponseEntity.status(owner.getStatusCode()).body(body);
    }

    @GetMapping("/{id}")
    public ResponseEntity<Map<String, Object>> get(HttpServletRequest request, @PathVariable String id) {
        var session = authorization.requirePermission(request, PlatformPermissions.MODEL_READ);
        if (!validId(id)) return invalid();
        var owner = models.get(id);
        if (!owner.getStatusCode().is2xxSuccessful() || owner.getBody() == null) return owner;
        if (!(owner.getBody().get("data") instanceof Map<?, ?> model)
                || !id.equals(model.get("id"))) return ownerFailure();
        String project = modelProject(model);
        var actions = project == null ? access.actions(session,"MODEL",id) : Set.<String>of();
        if (!actions.contains("READ")) requireScope(request, PlatformPermissions.MODEL_READ, project);
        var body = new LinkedHashMap<>(owner.getBody());
        body.put("data",withAccess(model, actions,
                registrable(model, project, id) ? access.isRegistered("MODEL", id) : null));
        return ResponseEntity.status(owner.getStatusCode()).body(body);
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(HttpServletRequest request,
                                                     @RequestBody Map<String, Object> body) {
        var session = authorization.requirePermission(request, PlatformPermissions.MODEL_MANAGE);
        if (body == null || !CREATE_FIELDS.containsAll(body.keySet())
                || body.get("projectCode") != null && !(body.get("projectCode") instanceof String)) return invalid();
        String project = projectCode((String) body.get("projectCode"));
        if (project == null) {
            if (!access.canCreate(session,"MODEL")) throw forbidden();
            if (body.get("id") != null && (!(body.get("id") instanceof String id) || !validId(id))) return invalid();
        } else requireScope(request, PlatformPermissions.MODEL_MANAGE, project);
        var command = new LinkedHashMap<>(body);
        command.put("projectCode", project);
        var created = models.create(command);
        if (project != null || !created.getStatusCode().is2xxSuccessful()) return created;
        if (created.getBody() == null || !(created.getBody().get("data") instanceof Map<?,?> model)
                || !(model.get("id") instanceof String id) || !validId(id) || modelProject(model) != null) {
            return ownerFailure();
        }
        return registered(session,created,model,id);
    }

    /** Existing provider models may be enrolled only by a global model manager, never by a scoped editor. */
    @PostMapping("/{id}/resource-access")
    public ResponseEntity<Map<String,Object>> registerExisting(HttpServletRequest request, @PathVariable String id) {
        var session = authorization.requireGlobalPermission(request,PlatformPermissions.MODEL_MANAGE);
        if (!access.canCreate(session,"MODEL")) throw forbidden();
        if (!validId(id)) return invalid();
        var existing = models.get(id);
        if (!existing.getStatusCode().is2xxSuccessful()) return existing;
        if (existing.getBody() == null || !(existing.getBody().get("data") instanceof Map<?,?> model)
                || !id.equals(model.get("id"))) return ownerFailure();
        if (!registrable(model, modelProject(model), id)) throw forbidden();
        return registered(session,existing,model,id);
    }

    private ResponseEntity<Map<String,Object>> registered(PlatformAuthenticatedSession session,
            ResponseEntity<Map<String,Object>> response, Map<?,?> model, String id) {
        access.register(session,"MODEL",id);
        var body = new LinkedHashMap<>(response.getBody());
        body.put("data", withAccess(model, access.actions(session,"MODEL",id), true));
        return ResponseEntity.status(response.getStatusCode()).body(body);
    }

    private boolean registrable(Map<?,?> model, String project, String id) {
        return project == null && validId(id) && !"ARCHIVED".equals(model.get("status"));
    }

    private Map<?,?> withAccess(Map<?,?> model, Set<String> actions, Boolean registered) {
        var data = new LinkedHashMap<Object,Object>(model);
        data.remove("resourceActions");
        data.remove("resourceRegistered");
        if (registered != null) data.put("resourceRegistered", registered);
        if (!actions.isEmpty()) data.put("resourceActions", actions);
        return data;
    }

    private ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN,"无权管理该独立资源");
    }

    private boolean canRead(PlatformAuthenticatedSession session, Map<?, ?> model) {
        String project = modelProject(model);
        return project == null ? session.hasGlobalPermission(PlatformPermissions.MODEL_READ)
                : session.hasResourcePermission(PlatformPermissions.MODEL_READ, "PROJECT", null, project);
    }

    private String modelProject(Map<?, ?> model) {
        Object raw = model.get("projectCode");
        if (raw != null && !(raw instanceof String)) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                "Model owner returned an invalid project scope");
        return projectCode((String) raw);
    }

    private void requireScope(HttpServletRequest request, String permission, String project) {
        if (project == null) authorization.requireGlobalPermission(request, permission);
        else authorization.requireResourcePermission(request, permission, "PROJECT", null, project);
    }

    private String projectCode(String value) { return value == null || value.isBlank() ? null : value.trim(); }
    private boolean validId(String value) { return value != null && value.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}"); }
    private ResponseEntity<Map<String, Object>> invalid() {
        return ResponseEntity.badRequest().body(Map.of("code", "MODEL_INSTANCE_REQUEST_INVALID",
                "message", "请使用当前模型实例与服务器授权的项目范围；不能提交自制身份"));
    }
    private ResponseEntity<Map<String, Object>> ownerFailure() {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("code", "MODEL_INSTANCE_OWNER_UNAVAILABLE",
                "message", "模型目录响应不完整，请稍后重试"));
    }
}
