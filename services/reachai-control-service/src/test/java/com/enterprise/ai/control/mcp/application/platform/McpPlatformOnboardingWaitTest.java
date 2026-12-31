package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.mcp.application.port.McpPlatformOnboardingCheckpointPort;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class McpPlatformOnboardingWaitTest {
    private static final String SELECT = "reachai_onboarding_modules_select";
    private final McpPlatformProtocolService context = mock(McpPlatformProtocolService.class);
    private final ConnectionIdentity identity = mock(ConnectionIdentity.class);
    private final McpPlatformOnboardingCheckpointPort checkpoint = mock(McpPlatformOnboardingCheckpointPort.class);

    private void query(Map<String, Object> arguments) {
        when(context.getOnboardingCheckpoint()).thenReturn(checkpoint);
        McpPlatformIntegrationCodingTools.dispatch(context, identity, "reachai_onboarding_await_decision", arguments);
    }

    @Test void checkpointSchemaPermitsTheFullModuleInventory() {
        var definition = McpPlatformIntegrationCodingTools.TOOLS.stream()
                .filter(t -> "reachai_onboarding_checkpoint_report".equals(t.name())).findFirst().orElseThrow();
        var operations = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(definition.properties())
                .at("/modules/items/properties/operations");
        assertEquals(2_000, operations.path("maxItems").intValue());
        assertEquals(64, operations.at("/items/properties/parameters/maxItems").intValue());
        assertFalse(definition.readOnly());
    }

    @Test void moduleSelectionUsesImmediateWriteAndOnlyTheAuthenticatedConnection() {
        var definition = McpPlatformIntegrationCodingTools.TOOLS.stream()
                .filter(t -> SELECT.equals(t.name())).findFirst().orElseThrow();
        assertFalse(definition.readOnly());
        assertEquals(List.of("projectCode", "selectedModuleKeys", "expectedRevision"), definition.required());
        assertEquals(McpPlatformWriteEffect.IMMEDIATE, McpPlatformWriteEffect.of(SELECT));
        when(context.getOnboardingCheckpoint()).thenReturn(checkpoint);
        var selected = List.of("first", "second");
        doReturn(ResponseEntity.ok("saved")).when(checkpoint).selectModules(identity, "shop", selected, 5);
        var result = McpPlatformIntegrationCodingTools.dispatch(context, identity, SELECT,
                Map.of("projectCode", "shop", "selectedModuleKeys", selected, "expectedRevision", 5L));
        assertEquals("saved", result.getBody());
        verify(checkpoint).selectModules(identity, "shop", selected, 5);
        verifyNoMoreInteractions(checkpoint);
    }

    @Test void missingOrMalformedSelectionNeverReachesTheCheckpoint() {
        for (Object value : List.of(-1, 0, 0.5, 1.5, "1", Long.MAX_VALUE)) {
            assertThrows(McpDomainException.class, () -> McpPlatformIntegrationCodingTools.dispatch(context, identity, SELECT,
                    Map.of("projectCode", "shop", "selectedModuleKeys", List.of("first"), "expectedRevision", value)));
        }
        assertThrows(McpDomainException.class, () -> McpPlatformIntegrationCodingTools.dispatch(context, identity, SELECT,
                Map.of("projectCode", "shop", "selectedModuleKeys", List.of("first"))));
        for (Object value : List.of("first", List.of(), List.of(1), List.of(" "), List.of("x".repeat(97)),
                List.of("first", " first "), java.util.Collections.nCopies(41, "first"))) {
            assertThrows(McpDomainException.class, () -> McpPlatformIntegrationCodingTools.dispatch(context, identity, SELECT,
                    Map.of("projectCode", "shop", "selectedModuleKeys", value, "expectedRevision", 1)));
        }
        verifyNoInteractions(checkpoint);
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
