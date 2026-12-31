package com.enterprise.ai.control.platform;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PlatformRequestAuthorization;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.platform.EmbedApplicationGrants.Grant;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class EmbedApplicationGrantController {
    private final PlatformRequestAuthorization auth;
    private final ResourceAccessService resources;
    private final EmbedApplicationGrants grants;
    public record Decision(String action) {}

    @GetMapping("/api/agents/{agentId}/host-grants")
    public List<Grant> agent(HttpServletRequest request, @PathVariable String agentId) {
        manager(request, agentId);
        return grants.byAgent(agentId);
    }

    @PostMapping("/api/agents/{agentId}/host-grants")
    public Grant propose(HttpServletRequest request, @PathVariable String agentId,
                         @RequestBody EmbedApplicationGrants.Proposal body) {
        return grants.propose(manager(request, agentId), agentId, body);
    }

    @PostMapping("/api/agents/{agentId}/host-grants/{grantId}/revoke")
    public Grant revoke(HttpServletRequest request, @PathVariable String agentId, @PathVariable String grantId) {
        var actor = manager(request, agentId);
        var grant = grants.get(grantId);
        if (!agentId.equals(grant.agentId())) throw denied();
        return grants.decide(actor, grant, "REVOKE");
    }

    @GetMapping("/api/registry/projects/{projectCode}/host-grants")
    public List<Grant> host(HttpServletRequest request, @PathVariable String projectCode) {
        auth.requireResourcePermission(request, PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, projectCode);
        return grants.byHost(projectCode);
    }

    @PostMapping("/api/registry/projects/{projectCode}/host-grants/{grantId}/decision")
    public Grant decide(HttpServletRequest request, @PathVariable String projectCode,
                        @PathVariable String grantId, @RequestBody Decision body) {
        var actor = auth.requireResourcePermission(request, PlatformPermissions.PLATFORM_WRITE, "PROJECT", null, projectCode);
        var grant = grants.get(grantId);
        if (!projectCode.equals(grant.projectCode())) throw denied();
        return grants.decide(actor, grant, body.action());
    }

    private PlatformAuthenticatedSession manager(HttpServletRequest request, String agent) {
        var actor = auth.requireAuthenticated(request);
        if (!resources.allows(actor, "AGENT", agent, "MANAGE")) throw denied();
        return actor;
    }

    private static ResponseStatusException denied() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "无权管理此应用或宿主授权");
    }
}
