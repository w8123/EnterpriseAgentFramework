package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class RuntimeAgentTargetInternalController {
    private final RuntimeAgentService agents;

    public record Query(String lookup) {}
    public record Target(String id, Long projectId, String projectCode, Boolean enabled, Long activeConfigVersionId) {}

    @PostMapping("/internal/runtime/agents/execution-target")
    public ResponseEntity<Target> executionTarget(HttpServletRequest request, @RequestBody Query query) {
        if (!(request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR) instanceof VerifiedInternalServiceAuth auth)
                || !InternalServiceAuthHeaders.CALLER_CONTROL.equals(auth.caller())
                || !"AGENT".equals(auth.identitySource()) || !"default".equals(auth.identityTenantId())) {
            return ResponseEntity.status(401).build();
        }
        return agents.findByIdOrKeySlug(query.lookup())
                .map(a -> ResponseEntity.ok(new Target(a.id(), a.projectId(), a.projectCode(),
                        a.enabled(), a.activeConfigVersionId())))
                .orElse(ResponseEntity.notFound().build());
    }
}
