package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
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

import java.util.LinkedHashMap;
import java.util.Map;

/** Decisions are made by people in the console, never delegated to platform MCP. */
@RestController
@RequestMapping("/api/me/workflow-approvals")
@RequiredArgsConstructor
public class WorkflowApprovalController {
    private final PlatformRequestAuthorization authorization;
    private final WorkflowApprovalGateway gateway;
    private final RuntimeProxyClient runtimeProxyClient;

    public record DecisionBody(String decision, String comment) { }

    @GetMapping
    public ResponseEntity<Map<String, Object>> list(HttpServletRequest request,
                                                    @RequestParam(defaultValue = "pending") String scope,
                                                    @RequestParam(defaultValue = "50") int limit,
                                                    @RequestParam(required = false) String cursor,
                                                    @RequestParam(required = false) String interactionId) {
        PlatformAuthenticatedSession session = authorization.requireInteractive(request);
        String normalized = switch (scope == null ? "" : scope.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "decided" -> "decided";
            case "all" -> "all";
            default -> "pending";
        };
        if ("all".equals(normalized) && !gateway.isAdmin(session)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "只有平台管理员可以查看全部审批");
        }
        return noStore(gateway.query(session, normalized, limit, cursor, interactionId));
    }

    @GetMapping("/count")
    public ResponseEntity<Map<String, Object>> count(HttpServletRequest request) {
        return noStore(gateway.query(authorization.requireInteractive(request), "count", 1, null, null));
    }

    @PostMapping("/{interactionId}/decision")
    public ResponseEntity<Map<String, Object>> decide(HttpServletRequest request,
                                                      @PathVariable String interactionId,
                                                      @RequestBody DecisionBody body) {
        PlatformAuthenticatedSession session = authorization.requireInteractive(request);
        if (interactionId == null || !interactionId.matches("[A-Za-z0-9_:-]{1,96}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "审批编号无效");
        }
        Map<String, Object> command = new LinkedHashMap<>();
        command.put("decision", body == null ? null : body.decision());
        command.put("comment", body == null ? null : body.comment());
        return noStore(gateway.post("/internal/runtime/workflow-approvals/" + interactionId + "/decision", command, session));
    }

    /** Status of a waiting card in the console's own Agent conversation. */
    @GetMapping("/runner-status/{interactionId}")
    public ResponseEntity<Map<String, Object>> runnerStatus(HttpServletRequest request,
                                                            @PathVariable String interactionId,
                                                            @RequestParam String sessionId) {
        PlatformAuthenticatedSession session = authorization.requireInteractive(request);
        try {
            return noStore(runtimeProxyClient.workflowApprovalRunnerStatus(interactionId, sessionId,
                    gateway.runtimeUserId(session.user()), null));
        } catch (feign.FeignException.NotFound notFound) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "审批不存在");
        }
    }


    private static ResponseEntity<Map<String, Object>> noStore(ResponseEntity<Map<String, Object>> response) {
        return ResponseEntity.status(response.getStatusCode()).cacheControl(CacheControl.noStore()).body(response.getBody());
    }
}
