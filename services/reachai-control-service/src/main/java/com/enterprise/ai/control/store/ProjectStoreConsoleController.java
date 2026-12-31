package com.enterprise.ai.control.store;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.api.management.McpHubManagementAccess;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Console inspection and governance controller for project-isolated entity store ({@code ReachStore}).
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/project-stores")
public class ProjectStoreConsoleController {

    private final ControlProjectStoreService storeService;
    private final McpHubManagementAccess access;
    private final PlatformAuthAuditService audit;
    private final CapabilityProjectOnboardingClient projects;

    @GetMapping("/namespaces")
    public ApiResult<List<ControlProjectStoreService.StoreNamespaceSummary>> listNamespaces(
            HttpServletRequest request,
            @RequestParam String projectCode,
            @RequestParam(required = false) String prefix,
            @RequestParam(required = false) Integer maxDepth,
            @RequestParam(required = false) Integer limit) {
        requireRead(request, projectCode);
        return ApiResult.ok(storeService.listNamespaces(projectId(projectCode), projectCode, prefix, maxDepth, limit));
    }

    @GetMapping("/items")
    public ApiResult<ControlProjectStoreService.StoreGetView> getItem(
            HttpServletRequest request,
            @RequestParam String projectCode,
            @RequestParam String namespace,
            @RequestParam String key) {
        requireRead(request, projectCode);
        return ApiResult.ok(storeService.getItem(projectId(projectCode), projectCode, namespace, key));
    }

    @PostMapping("/search")
    public ApiResult<List<ControlProjectStoreService.StoreSearchHit>> searchItems(
            HttpServletRequest request,
            @RequestBody ConsoleSearchRequest body) {
        String projectCode = body == null ? null : body.projectCode();
        requireRead(request, projectCode);
        return ApiResult.ok(storeService.searchItems(new ControlProjectStoreService.SearchStoreCommand(
                projectId(projectCode), projectCode,
                body == null ? null : body.namespacePrefix(),
                body == null ? null : body.query(),
                null,
                body == null ? null : body.filter(),
                body == null ? null : body.limit())));
    }

    @PutMapping("/items")
    public ApiResult<ControlProjectStoreService.StoreItemView> putItem(
            HttpServletRequest request,
            @RequestBody ConsolePutRequest body) {
        String projectCode = body == null ? null : body.projectCode();
        PlatformAuthenticatedSession session = requireWrite(request, projectCode);
        var saved = storeService.putItem(new ControlProjectStoreService.PutStoreItemCommand(
                projectId(projectCode), projectCode,
                body == null ? null : body.namespace(),
                body == null ? null : body.key(),
                body == null ? null : body.value(),
                body == null ? null : body.indexText(),
                null,
                null,
                body == null ? null : body.ttlSeconds()),
                access.actor(session));
        audit.record(session, "PROJECT_STORE_ITEM_SAVED", "PROJECT_ENTITY_STORE",
                saved.projectCode() + ":" + saved.namespacePath() + ":" + saved.key(),
                Map.of("digest", saved.contentDigest()));
        return ApiResult.ok(saved);
    }

    @DeleteMapping("/items")
    public ApiResult<ControlProjectStoreService.StoreDeleteView> deleteItem(
            HttpServletRequest request,
            @RequestParam String projectCode,
            @RequestParam String namespace,
            @RequestParam String key) {
        PlatformAuthenticatedSession session = requireWrite(request, projectCode);
        var deleted = storeService.deleteItem(projectId(projectCode), projectCode, namespace, key);
        audit.record(session, "PROJECT_STORE_ITEM_DELETED", "PROJECT_ENTITY_STORE",
                projectCode + ":" + deleted.namespacePath() + ":" + deleted.key(),
                Map.of("deleted", deleted.deleted()));
        return ApiResult.ok(deleted);
    }

    private long projectId(String projectCode) {
        String code = ControlProjectStoreService.normalizeProjectCode(projectCode);
        Map<String, Object> summary;
        try {
            summary = projects.getProjectByCode(code);
        } catch (FeignException.NotFound missing) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project not found");
        } catch (FeignException unavailable) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Project lookup unavailable", unavailable);
        }
        Long id = CapabilityProjectOnboardingClient.summaryProjectId(summary);
        if (id == null || !code.equals(summary.get("projectCode"))) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Project identity could not be verified");
        }
        return id;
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

    public record ConsoleSearchRequest(
            String projectCode,
            Object namespacePrefix,
            String query,
            Map<String, Object> filter,
            Integer limit) {
    }

    public record ConsolePutRequest(
            String projectCode,
            Object namespace,
            String key,
            Map<String, Object> value,
            String indexText,
            Integer ttlSeconds) {
    }
}
