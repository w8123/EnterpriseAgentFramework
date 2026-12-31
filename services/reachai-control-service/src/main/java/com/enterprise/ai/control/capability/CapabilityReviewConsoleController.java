package com.enterprise.ai.control.capability;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Platform-console facade for capability snapshot review operations.
 *
 * <p>The Capability service still owns the registry model. Control gives the
 * management console a platform-session boundary and never trusts an operator
 * supplied by the browser.</p>
 */
@RestController
@RequestMapping("/api/capability-review")
@RequiredArgsConstructor
public class CapabilityReviewConsoleController {

    private final CapabilityReviewGateway capabilityReviewGateway;
    private final PlatformRequestAuthorization requestAuthorization;
    private final CapabilityChangeImpactService changeImpactService;
    private final BusinessMethodRevocationPort revocation;

    @GetMapping("/projects/{projectCode}/capabilities/{name}/references")
    public ResponseEntity<Object> capabilityReferences(HttpServletRequest request, @PathVariable String projectCode,
                                                        @PathVariable String name) {
        PlatformAuthenticatedSession session = requestAuthorization.requireResourcePermission(
                request, PlatformPermissions.PLATFORM_READ, "PROJECT", null, projectCode);
        String actor = actorId(session);
        ResponseEntity<Object> response = capabilityReviewGateway.getCapabilityIdentity(name, actor,
                CatalogReadAuthorization.resourceBody(session, PlatformPermissions.PLATFORM_READ));
        if (response == null) return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        if (!response.getStatusCode().is2xxSuccessful()) return ResponseEntity.status(response.getStatusCode()).body(response.getBody());
        if (!(response.getBody() instanceof Map<?, ?> tool)
                || !projectCode.equals(tool.get("projectCode"))
                || !(tool.get("qualifiedName") instanceof String qualifiedName)
                || !qualifiedName.startsWith(projectCode + ":")
                || !(tool.get("name") instanceof String storageName)
                || (!name.equals(storageName) && !name.equals(qualifiedName))
                || !(tool.get("projectId") instanceof Number projectId) || projectId.longValue() <= 0
                || !CatalogReadAuthorization.matchesOwner(response, projectId.longValue(), projectCode)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "当前项目下未找到该能力");
        }
        // Resolve both aliases from the owner, never from browser-supplied reference keys.
        return ResponseEntity.ok(changeImpactService.references(projectCode, qualifiedName, storageName, actor));
    }

    public ResponseEntity<Object> listChanges(HttpServletRequest request, String projectCode, String state,
                                              String keyword, int current, int size) {
        return listChanges(request, projectCode, state, keyword, current, size, null, false);
    }

    @GetMapping("/projects/{projectCode}/changes")
    public ResponseEntity<Object> listChanges(HttpServletRequest request, @PathVariable String projectCode,
                                              @RequestParam(defaultValue = "PENDING") String state,
                                              @RequestParam(defaultValue = "") String keyword,
                                              @RequestParam(defaultValue = "1") int current,
                                              @RequestParam(defaultValue = "20") int size,
                                              @RequestParam(required = false) String qualifiedName,
                                              @RequestParam(defaultValue = "false") boolean includePending) {
        PlatformAuthenticatedSession session = requestAuthorization.requireResourcePermission(
                request, PlatformPermissions.PLATFORM_READ, "PROJECT", null, projectCode);
        String actor = actorId(session);
        ResponseEntity<Object> page = capabilityReviewGateway.listChanges(
                projectCode, state, keyword, current, size, actor, qualifiedName, includePending);
        if (size == 0) {
            if (!page.getStatusCode().is2xxSuccessful()) return page;
            if (!(page.getBody() instanceof Map<?, ?> summary) || !Integer.valueOf(0).equals(summary.get("size"))
                    || !(summary.get("records") instanceof List<?> records) || !records.isEmpty()) {
                return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
            }
            return page;
        }
        return changeImpactService.enrich(page, projectCode, actor);
    }

    @PostMapping("/projects/{projectCode}/capabilities/diff")
    public ResponseEntity<Object> diffCapabilities(HttpServletRequest request,
                                                   @PathVariable String projectCode,
                                                   @RequestBody(required = false) Map<String, Object> body) {
        PlatformAuthenticatedSession session = requestAuthorization.requireResourcePermission(
                request, PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, projectCode);
        return capabilityReviewGateway.createPendingSnapshot(
                projectCode, bodyOrEmpty(body), actorId(session));
    }

    @PostMapping("/projects/{projectCode}/diff-items/{diffItemId}/review")
    public ResponseEntity<Object> reviewCapabilityDiffItem(HttpServletRequest request,
                                                           @PathVariable String projectCode,
                                                           @PathVariable Long diffItemId,
                                                           @RequestBody(required = false) Map<String, Object> body) {
        PlatformAuthenticatedSession session = requestAuthorization.requireResourcePermission(
                request, PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, projectCode);
        var result = capabilityReviewGateway.reviewDiffItem(
                projectCode, diffItemId, withAuthenticatedOperator(body, session), actorId(session));
        // The owner checks the candidate and its snapshot under lock. The browser cannot supply removal keys.
        if (result.getStatusCode().is2xxSuccessful() && result.getBody() instanceof Map<?, ?> receipt
                && "DELETED".equals(receipt.get("changeType")) && "APPLIED".equals(receipt.get("reviewStatus"))) {
            if (!projectCode.equals(receipt.get("projectCode"))
                    || !String.valueOf(diffItemId).equals(String.valueOf(receipt.get("id")))
                    || !(receipt.get("name") instanceof String name) || name.isBlank()
                    || !(receipt.get("qualifiedName") instanceof String qualifiedName)
                    || !qualifiedName.equals(projectCode + ":" + name)) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "业务方法移除回执与审核项目或差异不一致，请核对授权");
            }
            String alias = receipt.get("storageName") instanceof String storage && !storage.isBlank() ? storage : qualifiedName;
            try {
                try {
                    revocation.revoke(session, projectCode, qualifiedName, alias);
                } catch (TransientDataAccessException retryable) {
                    // Retry the local idempotent transaction only. The owner decision is already final.
                    revocation.revoke(session, projectCode, qualifiedName, alias);
                }
            } catch (RuntimeException failure) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                        "业务方法已移除，但关联授权和个人默认值清理失败，请联系管理员核对", failure);
            }
        }
        return result;
    }

    @PostMapping("/projects/{projectCode}/diff-items/{diffItemId}/rollback")
    public ResponseEntity<Object> rollbackCapabilityDiffItem(HttpServletRequest request,
                                                             @PathVariable String projectCode,
                                                             @PathVariable Long diffItemId,
                                                             @RequestBody(required = false) Map<String, Object> body) {
        PlatformAuthenticatedSession session = requestAuthorization.requireResourcePermission(
                request, PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, projectCode);
        return capabilityReviewGateway.rollbackDiffItem(
                projectCode, diffItemId, withAuthenticatedOperator(body, session), actorId(session));
    }

    private Map<String, Object> bodyOrEmpty(Map<String, Object> body) {
        return body == null ? Map.of() : body;
    }

    private String actorId(PlatformAuthenticatedSession session) {
        if (session.user() == null || session.user().getId() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "authenticated platform userId is required");
        }
        return String.valueOf(session.user().getId());
    }

    private Map<String, Object> withAuthenticatedOperator(Map<String, Object> body,
                                                          PlatformAuthenticatedSession session) {
        if (session.user() == null || !StringUtils.hasText(session.user().getUsername())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "authenticated platform username is required");
        }
        Map<String, Object> forwarded = new LinkedHashMap<>();
        if (body != null) {
            forwarded.putAll(body);
        }
        forwarded.put("operator", session.user().getUsername());
        return forwarded;
    }
}
