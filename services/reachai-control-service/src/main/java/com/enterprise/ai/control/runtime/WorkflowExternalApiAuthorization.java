package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** Resolve the current owner from Runtime. Writers call this only after taking the workflow lock. */
@Component
@RequiredArgsConstructor
class WorkflowExternalApiAuthorization {
    private final RuntimeManagementAccess access;
    private final RuntimeProxyClient runtimeProxyClient;

    WorkflowExternalApiAccessService.WorkflowMeta require(PlatformAuthenticatedSession session,
                                                          String workflowId, String permission) {
        ResponseEntity<Object> response;
        try {
            response = runtimeProxyClient.workflowWorkingCopy(workflowId);
        } catch (FeignException.NotFound ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow not found");
        } catch (FeignException ex) {
            HttpStatus status = HttpStatus.resolve(ex.status());
            throw new ResponseStatusException(status == null ? HttpStatus.BAD_GATEWAY : status, "Unable to load workflow");
        }
        if (response == null || !response.getStatusCode().is2xxSuccessful() || !(response.getBody() instanceof Map<?, ?> body)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Workflow not found");
        }
        if (!workflowId.equals(body.get("workflowId"))
                || (body.containsKey("id") && !workflowId.equals(body.get("id")))) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Workflow identity mismatch");
        }
        var meta = parseWorkflowMeta(workflowId, body);
        access.requireAction(session, permission, workflowId, meta.projectId(), meta.projectCode());
        return meta;
    }

    private static WorkflowExternalApiAccessService.WorkflowMeta parseWorkflowMeta(String workflowId, Map<?, ?> body) {
        Long projectId = longValue(body.get("projectId"));
        if (body.get("projectId") != null && projectId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid workflow project");
        }
        String projectCode = text(body.get("projectCode"));
        String name = text(body.get("name"));
        String keySlug = text(body.get("keySlug"));
        Long activeVersionId = null;
        String activeVersion = null;
        if (body.get("activeVersion") instanceof Map<?, ?> active) {
            activeVersionId = longValue(active.get("id"));
            activeVersion = active.get("version") instanceof String label ? text(label) : null;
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
                activeVersion);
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
}
