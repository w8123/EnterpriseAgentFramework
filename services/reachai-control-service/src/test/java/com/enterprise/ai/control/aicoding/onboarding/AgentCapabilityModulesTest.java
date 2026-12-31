package com.enterprise.ai.control.aicoding.onboarding;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentCapabilityModulesTest {
    private final CapabilityProjectOnboardingClient client = mock(CapabilityProjectOnboardingClient.class);
    @Test void editorAndExecutionUseOnlyFormalOwners() {
        var modules = new AgentCapabilityModules(client, (id, project) -> java.util.Map.of(
                "CAPABILITY:shop:list", java.util.Map.of("project-module:7", "销售"),
                "PAGE:orders", java.util.Map.of("project-module:7", "销售")));
        String httpRef = "http-api:shop:dev:" + "a".repeat(64);
        when(client.listProjectTools(7L)).thenReturn(List.of(
                java.util.Map.of("projectCode", "shop", "qualifiedName", "shop:list", "title", "列表"),
                java.util.Map.of("projectCode", "shop", "qualifiedName", httpRef, "title", "物流"),
                java.util.Map.of("projectCode", "other", "qualifiedName", "other:list", "title", "外部")));
        var result = modules.index(7L, "shop", true, Set.of());
        assertTrue(result.complete());
        assertEquals("列表", result.titles().get("shop:list"));
        assertEquals(Set.of("project-module:7"), result.groupsFor("shop:list").keySet());
        assertEquals("物流", result.titles().get(httpRef));
        assertFalse(result.titles().containsKey("other:list"));
        assertTrue(result.groupsFor(httpRef).isEmpty());
        assertEquals("销售", result.pageGroups().get("PAGE:orders").get("project-module:7"));
        var active = modules.index(7L, "shop", false, Set.of("project-module:7"));
        assertEquals(result.groupsFor("shop:list"), active.groupsFor("shop:list"));
        for (var invalid : List.of("group:8", "module:orders"))
            assertThrows(IllegalArgumentException.class, () -> modules.index(7L, "shop", false, Set.of(invalid)));
        verify(client).listProjectTools(7L);
    }

    @Test void optionalTitlesNeverSupplyMissingModuleMembership() {
        var unavailable = new AgentCapabilityModules(client, (id, project) -> { throw new IllegalStateException(); });
        assertFalse(unavailable.index(7L, "shop", true, Set.of()).complete());
        assertThrows(IllegalStateException.class, () -> unavailable.index(7L, "shop", false, Set.of("project-module:7")));
        when(client.listProjectTools(7L)).thenThrow(new IllegalStateException("offline"));
        var available = new AgentCapabilityModules(client, (id, project) -> java.util.Map.of());
        assertTrue(available.index(7L, "shop", true, Set.of()).complete());
    }
}
