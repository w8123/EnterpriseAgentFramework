package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Platform-console management endpoints for configuring per-workflow external API access
 * (enable/disable toggle and single secret rotation).
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/workflows/{workflowId}/external-api")
public class WorkflowExternalApiManagementController {

    private final RuntimeManagementAccess access;
    private final RuntimeProxyClient runtimeProxyClient;
    private final WorkflowExternalApiAccessService externalApiService;

    public record UpdateEnabledRequest(Boolean enabled) {
    }

    public record CreateKeyRequest(
            String name,
            Integer expiresInDays,
            LocalDateTime expiresAt,
            Integer rateLimitPerMinute) {
    }

    @GetMapping
    public ResponseEntity<WorkflowExternalApiAccessService.AccessView> getAccess(@PathVariable String workflowId) {
        WorkflowExternalApiAccessService.WorkflowMeta workflow =
                requireAuthorizedWorkflow(workflowId, PlatformPermissions.WORKFLOW_READ).workflow();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(externalApiService.getAccess(workflow));
    }

    @PutMapping
    public ResponseEntity<WorkflowExternalApiAccessService.AccessMutationResult> updateEnabled(
            @PathVariable String workflowId,
            @RequestBody(required = false) UpdateEnabledRequest body) {
        if (body == null || body.enabled() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "enabled is required");
        }
        AuthorizedWorkflow authorized = requireAuthorizedWorkflow(workflowId, PlatformPermissions.WORKFLOW_PUBLISH);
        WorkflowExternalApiAccessService.AccessMutationResult result =
                externalApiService.updateEnabled(authorized.session(), authorized.workflow(), body.enabled());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(result);
    }

    @PostMapping("/rotate-secret")
    public ResponseEntity<WorkflowExternalApiAccessService.AccessMutationResult> rotateSecret(
            @PathVariable String workflowId) {
        AuthorizedWorkflow authorized = requireAuthorizedWorkflow(workflowId, PlatformPermissions.WORKFLOW_PUBLISH);
        WorkflowExternalApiAccessService.AccessMutationResult result =
                externalApiService.rotateSecret(authorized.session(), authorized.workflow());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(result);
    }

    @GetMapping("/keys")
    public ResponseEntity<List<WorkflowExternalApiAccessService.KeyView>> listKeys(
            @PathVariable String workflowId) {
        WorkflowExternalApiAccessService.WorkflowMeta workflow =
                requireAuthorizedWorkflow(workflowId, PlatformPermissions.WORKFLOW_READ).workflow();
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(externalApiService.listKeys(workflow));
    }

    @PostMapping("/keys")
    public ResponseEntity<WorkflowExternalApiAccessService.KeyCreationResult> createKey(
            @PathVariable String workflowId,
            @RequestBody(required = false) CreateKeyRequest body) {
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "request body is required");
        }
        LocalDateTime resolvedExpiresAt = body.expiresAt();
        if (resolvedExpiresAt == null && body.expiresInDays() != null) {
            int days = body.expiresInDays();
            if (days < 1 || days > 3650) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "expiresInDays must be between 1 and 3650");
            }
            resolvedExpiresAt = LocalDateTime.now().plusDays(days);
        }
        AuthorizedWorkflow authorized = requireAuthorizedWorkflow(workflowId, PlatformPermissions.WORKFLOW_PUBLISH);
        WorkflowExternalApiAccessService.KeyCreationResult created = externalApiService.createKey(
                authorized.session(),
                authorized.workflow(),
                body.name(),
                resolvedExpiresAt,
                body.rateLimitPerMinute());
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(created);
    }

    @DeleteMapping("/keys/{keyId}")
    public ResponseEntity<WorkflowExternalApiAccessService.KeyView> revokeKey(
            @PathVariable String workflowId,
            @PathVariable String keyId) {
        AuthorizedWorkflow authorized = requireAuthorizedWorkflow(workflowId, PlatformPermissions.WORKFLOW_PUBLISH);
        WorkflowExternalApiAccessService.KeyView revoked =
                externalApiService.revokeKey(authorized.session(), authorized.workflow(), keyId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(revoked);
    }

    private record AuthorizedWorkflow(
            PlatformAuthenticatedSession session,
            WorkflowExternalApiAccessService.WorkflowMeta workflow) {
    }

    private AuthorizedWorkflow requireAuthorizedWorkflow(String workflowId, String permission) {
        if (!WorkflowExternalApiAccessService.isValidWorkflowId(workflowId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid workflowId");
        }
        PlatformAuthenticatedSession session = access.require(permission);
        ResponseEntity<Object> response;
        try {
            response = runtimeProxyClient.workflowWorkingCopy(workflowId.trim());
        } catch (FeignException.NotFound ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow not found");
        } catch (FeignException ex) {
            int status = ex.status() > 0 ? ex.status() : 502;
            throw new ResponseStatusException(HttpStatus.valueOf(status), "Unable to load workflow");
        }
        if (response == null || !response.getStatusCode().is2xxSuccessful() || !(response.getBody() instanceof Map<?, ?> body)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow not found");
        }
        access.requireResponseProject(session, permission, response);
        return new AuthorizedWorkflow(session, parseWorkflowMeta(workflowId.trim(), body));
    }

    private static WorkflowExternalApiAccessService.WorkflowMeta parseWorkflowMeta(String workflowId, Map<?, ?> body) {
        Long projectId = longValue(body.get("projectId"));
        String projectCode = text(body.get("projectCode"));
        String name = text(body.get("name"));
        String keySlug = text(body.get("keySlug"));
        Long activeVersionId = null;
        Integer activeVersionNo = null;
        if (body.get("activeVersion") instanceof Map<?, ?> active) {
            activeVersionId = longValue(active.get("id"));
            activeVersionNo = intValue(active.get("versionNo"));
        }
        boolean hasPublishedVersion = activeVersionId != null && activeVersionId > 0;
        return new WorkflowExternalApiAccessService.WorkflowMeta(
                workflowId,
                projectId,
                projectCode,
                name,
                keySlug,
                hasPublishedVersion,
                activeVersionId,
                activeVersionNo);
    }

    private static String text(Object value) {
        if (value == null) return null;
        String s = String.valueOf(value).trim();
        return StringUtils.hasText(s) ? s : null;
    }

    private static Long longValue(Object value) {
        if (value instanceof Number n) return n.longValue();
        try {
            String s = text(value);
            return s == null ? null : Long.parseLong(s);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Integer intValue(Object value) {
        if (value instanceof Number n) return n.intValue();
        try {
            String s = text(value);
            return s == null ? null : Integer.parseInt(s);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
