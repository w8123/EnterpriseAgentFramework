package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.PlatformPermissions;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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

/**
 * Platform-console management endpoints for configuring per-workflow external API access
 * (enable/disable toggle and named API keys).
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/workflows/{workflowId}/external-api")
public class WorkflowExternalApiManagementController {

    private final RuntimeManagementAccess access;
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
                externalApiService.requireReadable(access.require(PlatformPermissions.WORKFLOW_READ), workflowId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(externalApiService.getAccess(workflow));
    }

    @PutMapping
    public ResponseEntity<WorkflowExternalApiAccessService.AccessView> updateEnabled(
            @PathVariable String workflowId,
            @RequestBody(required = false) UpdateEnabledRequest body) {
        if (body == null || body.enabled() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "enabled is required");
        }
        var actor = access.require(PlatformPermissions.WORKFLOW_PUBLISH);
        WorkflowExternalApiAccessService.AccessView result =
                externalApiService.updateEnabled(actor, workflowId, body.enabled());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(result);
    }

    @GetMapping("/keys")
    public ResponseEntity<List<WorkflowExternalApiAccessService.KeyView>> listKeys(
            @PathVariable String workflowId) {
        WorkflowExternalApiAccessService.WorkflowMeta workflow =
                externalApiService.requireReadable(access.require(PlatformPermissions.WORKFLOW_READ), workflowId);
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
        var actor = access.require(PlatformPermissions.WORKFLOW_PUBLISH);
        WorkflowExternalApiAccessService.KeyCreationResult created = externalApiService.createKey(
                actor,
                workflowId,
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
        var actor = access.require(PlatformPermissions.WORKFLOW_PUBLISH);
        WorkflowExternalApiAccessService.KeyView revoked =
                externalApiService.revokeKey(actor, workflowId, keyId);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(revoked);
    }

}
