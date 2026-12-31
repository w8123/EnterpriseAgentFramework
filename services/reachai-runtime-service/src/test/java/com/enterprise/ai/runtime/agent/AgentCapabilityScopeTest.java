package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class AgentCapabilityScopeTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void dynamicReadModuleAllowsNewReadsButExclusionsWinAcrossGroups() throws Exception {
        var scope = AgentCapabilityScope.parse(mapper.readTree("""
                {"projectCode":"shop","mode":"CUSTOM","modules":{"project-module:orders":"READ","project-module:shipping":"ALL"},
                 "include":["CAPABILITY:shop:logistics"],"exclude":["CAPABILITY:shop:private"]}
                """));
        assertTrue(scope.permits("shop", "CAPABILITY:shop:new", true, List.of("project-module:orders")));
        assertFalse(scope.permits("shop", "CAPABILITY:shop:delete", false, List.of("project-module:orders")));
        assertTrue(scope.permits("shop", "CAPABILITY:shop:logistics", true, List.of()));
        assertFalse(scope.permits("shop", "CAPABILITY:shop:private", true, List.of("project-module:orders","project-module:shipping")));
        assertFalse(scope.permits("other", "CAPABILITY:shop:new", true, List.of("project-module:orders")));
        assertEquals(scope, mapper.readValue(mapper.writeValueAsBytes(scope), AgentCapabilityScope.class));
    }

    @Test void anEmptySnapshotNeverRevertsToAHistoricalGrantDuringSerialization() throws Exception {
        var draft = AgentCapabilityScope.selection(mapper.createObjectNode(), "shop");
        String key = "CAPABILITY:shop:orders";
        assertTrue(draft.permits("shop", key, true, List.of()));
        assertFalse(mapper.valueToTree(draft).has("pins"));
        var locked = draft.withPins(Map.of());
        var roundTrip = AgentCapabilityScope.parse(mapper.readTree(mapper.writeValueAsBytes(locked)));
        assertEquals(locked, roundTrip);
        assertFalse(roundTrip.permits("shop", key, true, List.of(), "a".repeat(64)));
        assertFalse(roundTrip.execution().withPins(null).permits("shop", key, true, List.of()));
    }

    @Test void invalidGroupsAreRejectedAtParsingAndPublication() throws Exception {
        for (String key : List.of("module:orders", "group:1")) {
            var settings = Map.of("scope", Map.of("projectCode", "shop", "mode", "CUSTOM", "modules", Map.of(key, "READ")));
            var raw = mapper.writeValueAsString(Map.of("businessDiscovery", settings));
            assertThrows(IllegalArgumentException.class, () -> AgentCapabilityScope.parse(mapper.valueToTree(settings.get("scope"))));
            assertThrows(IllegalArgumentException.class, () -> RuntimeAgentConfigValidator.validateDraftBusinessProject(
                    mapper, raw, null, () -> "shop"));
            assertThrows(IllegalArgumentException.class, () -> RuntimeAgentConfigValidator.validateBusinessProject(mapper, raw, "shop"));
            assertThrows(IllegalArgumentException.class, () -> AgentCapabilityScope.selection(mapper.valueToTree(settings), "shop"));
        }
    }

    @Test void invalidRulesAndDifferentProjectsFailClosed() {
        for (String field : List.of("\"threshold\":0", "\"threshold\":65", "\"strategy\":\"OFF\"",
                "\"scope\":null", "\"scope\":{}", "\"scope\":{\"projectCode\":\"erp\",\"mode\":\"CUSTOM\"}",
                "\"scope\":{\"projectCode\":\"shop\",\"mode\":\"ALL\",\"pins\":null}",
                "\"scope\":{\"projectCode\":\"shop\",\"mode\":\"ALL\",\"pins\":{\"PAGE:order\":[]}}",
                "\"scope\":{\"projectCode\":\"shop\",\"mode\":\"ALL\",\"writes\":{\"PAGE:order\":\"bad\"}}",
                "\"scope\":{\"projectCode\":\"shop\",\"mode\":\"ALL\",\"excludee\":[]}")) {
            assertThrows(IllegalArgumentException.class, () -> RuntimeAgentConfigValidator.validateBusinessProject(
                    mapper, "{\"businessDiscovery\":{" + field + "}}", "shop"));
        }
    }
}
