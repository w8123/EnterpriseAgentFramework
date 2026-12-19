package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.mcp.application.port.McpPlatformOnboardingCheckpointPort;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class McpPlatformOnboardingWaitTest {
    private final McpPlatformProtocolService context = mock(McpPlatformProtocolService.class);
    private final ConnectionIdentity identity = mock(ConnectionIdentity.class);
    private final McpPlatformOnboardingCheckpointPort checkpoint = mock(McpPlatformOnboardingCheckpointPort.class);

    private void query(Map<String, Object> arguments) {
        when(context.requireOnboardingCheckpoint()).thenReturn(checkpoint);
        McpPlatformIntegrationCodingTools.dispatch(context, identity, "reachai_onboarding_await_decision", arguments);
    }

    @Test void immediatePollDefaultAndUpperBoundReachTheCheckpoint() {
        query(Map.of("projectCode", "shop", "waitSeconds", 0));
        query(Map.of("projectCode", "shop"));
        query(Map.of("projectCode", "shop", "waitSeconds", 25));
        for (int seconds : new int[] {0, 15, 25}) verify(checkpoint).awaitDecision(identity, "shop", seconds);
    }

    @Test void invalidDurationNeverReachesTheCheckpoint() {
        for (Object value : new Object[] {-1, 26, 0.5, "0", Long.MAX_VALUE}) {
            assertThrows(McpDomainException.class, () -> query(Map.of("projectCode", "shop", "waitSeconds", value)));
        }
        verifyNoInteractions(checkpoint);
    }
}
