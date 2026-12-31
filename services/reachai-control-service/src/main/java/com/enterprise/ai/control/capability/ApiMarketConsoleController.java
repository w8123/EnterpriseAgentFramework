package com.enterprise.ai.control.capability;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.Set;

/** Global API market discovery. */
@RestController
@RequestMapping("/api/api-market")
@RequiredArgsConstructor
public class ApiMarketConsoleController {
    private final CapabilityReviewGateway capability;
    private final PlatformRequestAuthorization authorization;

    @GetMapping("/entries")
    public ResponseEntity<Object> entries(HttpServletRequest request, @RequestParam Map<String, String> parameters) {
        var session = discoverySession(request);
        if (!Set.of("current", "size", "keyword", "category", "authType", "verificationStatus", "specStatus", "source", "specAvailable").containsAll(parameters.keySet())) return invalid();
        return capability.readApiMarket("/entries", parameters, actor(session));
    }

    @GetMapping("/entries/{entryKey}")
    public ResponseEntity<Object> entry(HttpServletRequest request, @PathVariable String entryKey) {
        var session = discoverySession(request);
        if (!entryKey.matches("[a-z0-9][a-z0-9._-]{0,159}")) return invalid();
        return capability.readApiMarket("/entries/" + entryKey, Map.of(), actor(session));
    }

    @GetMapping({"/stats", "/categories", "/sources"})
    public ResponseEntity<Object> discovery(HttpServletRequest request) {
        var session = discoverySession(request);
        String path = request.getRequestURI();
        return capability.readApiMarket(path.substring(path.lastIndexOf('/')), Map.of(), actor(session));
    }

    private PlatformAuthenticatedSession discoverySession(HttpServletRequest request) {
        var actor = authorization.requireAuthenticated(request);
        boolean developer = actor.sessionId() != null && !actor.sessionId().startsWith("pai_")
                && actor.permissionGrants().stream().anyMatch(g ->
                        ("INDEPENDENT".equals(g.scopeType()) || "GLOBAL".equals(g.scopeType()))
                        && "*".equals(g.scopeValue()) && Set.of(PlatformPermissions.AGENT_READ, PlatformPermissions.AGENT_WRITE,
                        PlatformPermissions.WORKFLOW_READ, PlatformPermissions.WORKFLOW_WRITE).contains(g.permissionCode()));
        return developer ? actor : authorization.requirePermission(request, PlatformPermissions.PLATFORM_READ);
    }

    private String actor(PlatformAuthenticatedSession session) { return String.valueOf(session.user().getId()); }
    private ResponseEntity<Object> invalid() {
        return ResponseEntity.badRequest().body(Map.of("code", "API_MARKET_REQUEST_INVALID",
                "message", "请选择服务器确认的项目/目录范围；不能提交自制 owner、origin、认证或验证 proof"));
    }
}
