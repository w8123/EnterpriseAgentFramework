package com.enterprise.ai.control.resources;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Platform management API for dynamic project model, executor and knowledge alias grants. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/platform/project-resource-grants")
public class ProjectResourceGrantsAdminController {

    private static final String PROJECT_CODE_PATTERN = "[a-z0-9][a-z0-9_-]{0,95}";
    private static final String ALIAS_PATTERN = "[a-z][a-z0-9_-]{0,63}";
    private static final String EXECUTOR_ALIAS_PATTERN = "[a-z0-9][a-z0-9_-]{0,95}";
    private static final String WORKSPACE_ID_PATTERN = "[A-Za-z0-9][A-Za-z0-9_.-]{0,63}";

    private final PlatformRequestAuthorization requestAuthorization;
    private final ProjectResourceGrants grants;
    private final ProjectResourceGrantStore store;
    private final PlatformAuthAuditService auditService;
    private volatile CapabilityProjectOnboardingClient capabilityProjectClient;

    @Autowired(required = false)
    public void setCapabilityProjectClient(CapabilityProjectOnboardingClient capabilityProjectClient) {
        this.capabilityProjectClient = capabilityProjectClient;
    }

    @Autowired
    private com.enterprise.ai.control.client.model.ControlModelCatalogClient modelCatalog;

    private void validateChangedModels(String code, Map<String,String> requested) {
        if (requested.isEmpty() || modelCatalog == null) return;
        Map<String,String> previous = grants.findEffective(code).map(ProjectResourceGrants.Project::getModels)
                .orElseGet(Map::of);
        var checked = new java.util.HashSet<String>();
        requested.forEach((alias, id) -> {
            if (id.equals(previous.get(alias)) || !checked.add(id)) return;
            if (!id.matches("[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid model instance id");
            }
            try {
                var response = modelCatalog.getInternal(id);
                var row = response == null ? null : response.getBody();
                if (row == null || !response.getStatusCode().is2xxSuccessful() || !id.equals(row.get("id"))
                        || !"ACTIVE".equals(row.get("status")) || !row.containsKey("projectCode")
                        || row.get("projectCode") != null && !code.equals(row.get("projectCode"))) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "模型未启用或不在项目范围内");
                }
            } catch (FeignException error) {
                throw new ResponseStatusException(error.status() == 404 ? HttpStatus.BAD_REQUEST : HttpStatus.BAD_GATEWAY,
                        "无法核对授权模型，请检查实例和模型服务");
            }
        });
    }

    public record UpsertGrantRequest(
            Long projectId,
            String workspaceId,
            Map<String, String> models,
            Map<String, String> executors,
            Map<String, Long> knowledge) {
    }

    public record GrantView(
            String projectCode,
            Long projectId,
            String workspaceId,
            Map<String, String> models,
            Map<String, String> executors,
            Map<String, Long> knowledge,
            boolean hasYamlBaseline,
            boolean hasDynamicOverride) {
    }

    public record ModelGrantReference(String projectCode, String alias) {}

    /** Show only the effective project aliases. A dynamic grant replaces the YAML baseline. */
    @GetMapping("/references/model/{modelId}")
    public ResponseEntity<ApiResult<java.util.List<ModelGrantReference>>> modelReferences(
            HttpServletRequest request, @PathVariable String modelId) {
        requestAuthorization.requireGlobalPermission(request, PlatformPermissions.PLATFORM_READ);
        requestAuthorization.requireGlobalPermission(request, PlatformPermissions.MODEL_READ);
        var effective = new java.util.TreeMap<>(grants.getProjects());
        effective.putAll(store.allDynamicGrants());
        var refs = new java.util.ArrayList<ModelGrantReference>();
        effective.forEach((project, grant) -> {
            if (grant != null && grant.getModels() != null) grant.getModels().forEach((alias, id) -> {
                if (modelId.equals(id)) refs.add(new ModelGrantReference(project, alias));
            });
        });
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(refs));
    }

    @GetMapping("/{projectCode}")
    public ResponseEntity<ApiResult<GrantView>> get(HttpServletRequest request,
                                                    @PathVariable String projectCode) {
        String code = validateProjectCode(projectCode);
        requestAuthorization.requireResourcePermission(
                request, PlatformPermissions.PLATFORM_READ, "PROJECT", null, code);
        boolean hasYaml = grants.getProjects().containsKey(code);
        boolean hasDynamic = store.findByProjectCode(code).isPresent();
        ProjectResourceGrants.Project effective = grants.findEffective(code).orElse(null);
        if (effective == null) {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(new GrantView(
                    code, null, null, Map.of(), Map.of(), Map.of(), false, false)));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(new GrantView(
                code,
                effective.getProjectId(),
                effective.getWorkspaceId(),
                new LinkedHashMap<>(effective.getModels()),
                new LinkedHashMap<>(effective.getExecutors()),
                new LinkedHashMap<>(effective.getKnowledge()),
                hasYaml,
                hasDynamic)));
    }

    @PutMapping(value = "/{projectCode}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResult<GrantView>> upsert(HttpServletRequest request,
                                                       @PathVariable String projectCode,
                                                       @RequestBody UpsertGrantRequest body) {
        String code = validateProjectCode(projectCode);
        PlatformAuthenticatedSession actor = requestAuthorization.requireResourcePermission(
                request, PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, code);
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "request body is required");
        }
        Long authoritativeProjectId = resolveCanonicalProjectId(code, body.projectId());
        String workspaceId = sanitizeWorkspaceId(body.workspaceId());
        Map<String, String> models = sanitizeModels(body.models());
        validateChangedModels(code, models);
        Map<String, String> executors = sanitizeExecutors(body.executors());
        Map<String, Long> knowledge = sanitizeKnowledge(body.knowledge());
        try {
            String actorName = actor.user() == null ? null : actor.user().getUsername();
            store.upsert(authoritativeProjectId, code, workspaceId, models, executors, knowledge, actorName);
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.getMessage(), invalid);
        }
        auditService.record(actor, "PROJECT_RESOURCE_GRANT_UPDATED", "PROJECT", code, Map.of(
                "projectId", authoritativeProjectId,
                "modelCount", models.size(),
                "executorCount", executors.size(),
                "knowledgeCount", knowledge.size()));
        ProjectResourceGrants.Project effective = grants.findEffective(code).orElseThrow();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(new GrantView(
                code,
                effective.getProjectId(),
                effective.getWorkspaceId(),
                new LinkedHashMap<>(effective.getModels()),
                new LinkedHashMap<>(effective.getExecutors()),
                new LinkedHashMap<>(effective.getKnowledge()),
                grants.getProjects().containsKey(code),
                true)));
    }

    private Long resolveCanonicalProjectId(String projectCode, Long requestedProjectId) {
        CapabilityProjectOnboardingClient client = this.capabilityProjectClient;
        if (client == null) {
            if (requestedProjectId == null || requestedProjectId <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "projectId must be positive");
            }
            return requestedProjectId;
        }
        Map<String, Object> project;
        try {
            project = client.getProjectByCode(projectCode);
        } catch (FeignException.NotFound notFound) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "project not found: " + projectCode);
        } catch (FeignException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "unable to verify project identity");
        }
        if (project == null || project.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "project not found: " + projectCode);
        }
        Long actualId = parseLong(project.get("id"));
        if (actualId == null) {
            actualId = parseLong(project.get("projectId"));
        }
        String actualCode = project.get("projectCode") == null ? null : String.valueOf(project.get("projectCode")).trim();
        if (actualId == null || actualId <= 0 || !projectCode.equals(actualCode)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "invalid project identity from capability service");
        }
        if (requestedProjectId != null && !Objects.equals(actualId, requestedProjectId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "projectId does not match projectCode");
        }
        return actualId;
    }

    private static Long parseLong(Object value) {
        if (value instanceof Number number) return number.longValue();
        if (value == null) return null;
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String sanitizeWorkspaceId(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String trimmed = raw.trim();
        if (!trimmed.matches(WORKSPACE_ID_PATTERN)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid workspaceId");
        }
        return trimmed;
    }

    @DeleteMapping("/{projectCode}")
    public ResponseEntity<ApiResult<Map<String, Object>>> delete(HttpServletRequest request,
                                                                 @PathVariable String projectCode) {
        String code = validateProjectCode(projectCode);
        PlatformAuthenticatedSession actor = requestAuthorization.requireResourcePermission(
                request, PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, code);
        boolean deleted = store.deleteByProjectCode(code);
        auditService.record(actor, "PROJECT_RESOURCE_GRANT_DELETED", "PROJECT", code, Map.of("deleted", deleted));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResult.ok(Map.of(
                "projectCode", code,
                "deleted", deleted,
                "hasYamlBaseline", grants.getProjects().containsKey(code))));
    }

    private static String validateProjectCode(String projectCode) {
        if (projectCode == null || !projectCode.matches(PROJECT_CODE_PATTERN)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid projectCode");
        }
        return projectCode;
    }

    private static Map<String, String> sanitizeModels(Map<String, String> raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null) return out;
        if (raw.size() > 100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "too many model aliases");
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            String alias = entry.getKey() == null ? "" : entry.getKey().trim();
            String instanceId = entry.getValue() == null ? "" : entry.getValue().trim();
            if (!alias.matches(ALIAS_PATTERN) || instanceId.isBlank() || instanceId.length() > 128) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid model grant alias: " + alias);
            }
            out.put(alias, instanceId);
        }
        return out;
    }

    private static Map<String, String> sanitizeExecutors(Map<String, String> raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null) return out;
        if (raw.size() > 100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "too many executor aliases");
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            String alias = entry.getKey() == null ? "" : entry.getKey().trim();
            String mode = entry.getValue() == null ? "" : entry.getValue().trim();
            if (!alias.matches(EXECUTOR_ALIAS_PATTERN) || !"ANALYZE_READONLY".equals(mode)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid executor grant alias: " + alias);
            }
            out.put(alias, mode);
        }
        return out;
    }

    private static Map<String, Long> sanitizeKnowledge(Map<String, Long> raw) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (raw == null) return out;
        if (raw.size() > 100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "too many knowledge aliases");
        for (Map.Entry<String, Long> entry : raw.entrySet()) {
            String alias = entry.getKey() == null ? "" : entry.getKey().trim();
            Long baseId = entry.getValue();
            if (!alias.matches(ALIAS_PATTERN) || baseId == null || baseId <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid knowledge grant alias: " + alias);
            }
            out.put(alias, baseId);
        }
        return out;
    }
}
