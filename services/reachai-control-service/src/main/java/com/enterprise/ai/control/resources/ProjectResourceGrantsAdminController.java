package com.enterprise.ai.control.resources;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.resources.ProjectResourceGrants.KnowledgeGrant;
import com.enterprise.ai.control.resources.ProjectResourceGrants.ModelGrant;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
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
    private final CapabilityProjectOnboardingClient capabilityProjectClient;
    private final com.enterprise.ai.control.client.model.ControlModelCatalogClient modelCatalog;

    private void validateChangedModels(String code, Map<String, ModelGrant> requested) {
        if (requested.isEmpty()) return;
        Map<String, ModelGrant> previous = grants.findEffective(code).map(ProjectResourceGrants.Project::getModels)
                .orElseGet(Map::of);
        var checked = new java.util.HashSet<String>();
        requested.forEach((alias, grant) -> {
            String id = grant.instanceId();
            ModelGrant old = previous.get(alias);
            // Removing a use must remain possible even if the model has been disabled.
            if (old != null && id.equals(old.instanceId())
                    && (!grant.direct() || old.direct()) && (!grant.definitions() || old.definitions())) return;
            if (!checked.add(id)) return;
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
            Map<String, ModelGrant> models,
            Map<String, String> executors,
            Map<String, KnowledgeGrant> knowledge) {
    }

    public record GrantView(
            String projectCode,
            Long projectId,
            String workspaceId,
            Map<String, ModelGrant> models,
            Map<String, String> executors,
            Map<String, KnowledgeGrant> knowledge,
            boolean hasYamlBaseline,
            boolean hasDynamicOverride) {
    }

    public record ModelGrantReference(String projectCode, String alias, boolean definitions, boolean direct) {}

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
            if (grant != null && grant.getModels() != null) grant.getModels().forEach((alias, model) -> {
                if (model != null && (model.definitions() || model.direct()) && modelId.equals(model.instanceId())) {
                    refs.add(new ModelGrantReference(project, alias, model.definitions(), model.direct()));
                }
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
        Map<String, ModelGrant> models = sanitizeModels(body.models());
        Map<String, String> executors = sanitizeExecutors(body.executors());
        Map<String, KnowledgeGrant> knowledge = sanitizeKnowledge(body.knowledge());
        validateChangedModels(code, models);
        ProjectResourceGrants.Project effective;
        try {
            String actorName = actor.user() == null ? null : actor.user().getUsername();
            effective = store.upsert(authoritativeProjectId, code, workspaceId, models, executors, knowledge, actorName);
        } catch (IllegalArgumentException invalid) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, invalid.getMessage(), invalid);
        }
        auditService.record(actor, "PROJECT_RESOURCE_GRANT_UPDATED", "PROJECT", code, Map.of(
                "projectId", authoritativeProjectId,
                "modelCount", models.size(),
                "executorCount", executors.size(),
                "knowledgeCount", knowledge.size(),
                "definitionModelCount", effective.definitionModels().size(),
                "directModelCount", effective.directModels().size(),
                "definitionKnowledgeCount", effective.definitionKnowledge().size(),
                "directKnowledgeCount", effective.directKnowledge().size()));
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
        Map<String, Object> project;
        try {
            project = capabilityProjectClient.getProjectByCode(projectCode);
        } catch (FeignException.NotFound notFound) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "project not found: " + projectCode);
        } catch (FeignException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "unable to verify project identity");
        }
        if (project == null || project.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "project not found: " + projectCode);
        }
        Long actualId = CapabilityProjectOnboardingClient.summaryProjectId(project);
        String actualCode = project.get("projectCode") == null ? null : String.valueOf(project.get("projectCode")).trim();
        if (actualId == null || actualId <= 0 || !projectCode.equals(actualCode)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "invalid project identity from capability service");
        }
        if (requestedProjectId != null && !Objects.equals(actualId, requestedProjectId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "projectId does not match projectCode");
        }
        return actualId;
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

    private static Map<String, ModelGrant> sanitizeModels(Map<String, ModelGrant> raw) {
        Map<String, ModelGrant> out = new LinkedHashMap<>();
        if (raw == null) return out;
        if (raw.size() > 100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "too many model aliases");
        for (Map.Entry<String, ModelGrant> entry : raw.entrySet()) {
            String alias = entry.getKey() == null ? "" : entry.getKey().trim();
            var grant = entry.getValue();
            String instanceId = grant == null || grant.instanceId() == null ? "" : grant.instanceId().trim();
            if (!alias.matches(ALIAS_PATTERN) || instanceId.isBlank() || instanceId.length() > 128
                    || out.containsKey(alias)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid model grant alias: " + alias);
            }
            if (!grant.definitions() && !grant.direct()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请为模型别名选择至少一种 SDK 用途");
            }
            out.put(alias, new ModelGrant(instanceId, grant.definitions(), grant.direct()));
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

    private static Map<String, KnowledgeGrant> sanitizeKnowledge(Map<String, KnowledgeGrant> raw) {
        Map<String, KnowledgeGrant> out = new LinkedHashMap<>();
        if (raw == null) return out;
        if (raw.size() > 100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "too many knowledge aliases");
        for (Map.Entry<String, KnowledgeGrant> entry : raw.entrySet()) {
            String alias = entry.getKey() == null ? "" : entry.getKey().trim();
            var grant = entry.getValue();
            if (!alias.matches(ALIAS_PATTERN) || grant == null || grant.baseId() == null || grant.baseId() <= 0
                    || out.containsKey(alias)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid knowledge grant alias: " + alias);
            }
            if (!grant.definitions() && !grant.direct()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请为知识库别名选择至少一种 SDK 用途");
            }
            out.put(alias, grant);
        }
        return out;
    }
}
