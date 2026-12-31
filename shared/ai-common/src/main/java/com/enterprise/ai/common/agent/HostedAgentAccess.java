package com.enterprise.ai.common.agent;

import java.util.List;

/** Verified Control-to-Runtime context. The business login token and account never travel with the model input. */
public record HostedAgentAccess(String grantId, String sessionId, long expiresAt, List<String> systems) {
    public HostedAgentAccess {
        if (grantId == null || !grantId.matches("[0-9a-f]{32}") || sessionId == null
                || !sessionId.matches("embed-[0-9a-f]{32}") || expiresAt <= 0 || systems == null
                || systems.isEmpty() || systems.size() > 8 || systems.stream().distinct().count() != systems.size()
                || systems.stream().anyMatch(code -> code == null || !code.matches("[A-Za-z0-9_.-]{1,96}"))) {
            throw new IllegalArgumentException("无效的应用入口授权");
        }
        systems = List.copyOf(systems);
    }

    public boolean live() {
        return expiresAt > java.time.Instant.now().getEpochSecond();
    }
}
