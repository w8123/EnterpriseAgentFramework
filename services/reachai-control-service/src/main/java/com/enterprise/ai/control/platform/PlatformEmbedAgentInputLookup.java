package com.enterprise.ai.control.platform;

import com.enterprise.ai.control.memory.PersonalMemoryIdentityResolver.PersonalMemoryPrincipal;
import com.enterprise.ai.control.runtime.A2uiNegotiation;
import com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway;
import com.enterprise.ai.control.runtime.RuntimeTrustedAgentExecutionGateway.ActiveInput;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read Runtime outside the lease transaction using only the verified session and the server's pending ID. */
final class PlatformEmbedAgentInputLookup {
    private PlatformEmbedAgentInputLookup() { }

    static ActiveInput lookup(RuntimeTrustedAgentExecutionGateway gateway, PlatformEmbedSessionEntity session,
                              PlatformEmbedTokenClaims claims, PlatformEmbedTurnLeaseService.PendingInput pending) {
        String user = session.getExternalUserId();
        String tenant = session.getTenantId();
        if (gateway == null || !StringUtils.hasText(user) || !StringUtils.hasText(tenant)
                || !StringUtils.hasText(session.getAppId()) || !StringUtils.hasText(session.getProjectCode())) {
            return ActiveInput.UNAVAILABLE;
        }
        Map<String, Object> lookup = new LinkedHashMap<>();
        lookup.put("agentId", session.getAgentId());
        lookup.put("sessionId", session.getSessionId());
        lookup.put("interactionId", pending.interactionId());
        lookup.put("projectCode", session.getProjectCode());
        lookup.put("roles", claims.getRoles() == null ? List.of() : claims.getRoles());
        lookup.put("appId", session.getAppId());
        A2uiNegotiation.declare(lookup, A2uiNegotiation.VERSION);
        try {
            return gateway.activeEmbedInput(lookup, tenant, user.trim(),
                    PersonalMemoryPrincipal.business(tenant, user.trim(), session.getProjectCode()));
        } catch (IllegalStateException unavailable) {
            return ActiveInput.UNAVAILABLE;
        }
    }
}
