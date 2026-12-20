package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class AgentCapabilityScopeTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void dynamicReadModuleAllowsNewReadsButExclusionsWinAcrossGroups() throws Exception {
        var scope = AgentCapabilityScope.parse(mapper.readTree("""
                {"projectCode":"shop","mode":"CUSTOM","modules":{"module:orders":"READ","group:2":"ALL"},
                 "include":["CAPABILITY:shop:logistics"],"exclude":["CAPABILITY:shop:private"]}
                """));
        assertTrue(scope.permits("shop", "CAPABILITY:shop:new", true, List.of("module:orders")));
        assertFalse(scope.permits("shop", "CAPABILITY:shop:delete", false, List.of("module:orders")));
        assertTrue(scope.permits("shop", "CAPABILITY:shop:logistics", true, List.of()));
        assertFalse(scope.permits("shop", "CAPABILITY:shop:private", true, List.of("module:orders","group:2")));
        assertFalse(scope.permits("other", "CAPABILITY:shop:new", true, List.of("module:orders")));
        assertEquals(scope, mapper.readValue(mapper.writeValueAsBytes(scope), AgentCapabilityScope.class));
    }

    @Test void invalidRulesAndDifferentProjectsFailClosed() {
        for (String field : List.of("\"threshold\":0", "\"threshold\":65", "\"strategy\":\"OFF\"",
                "\"scope\":null", "\"scope\":{}", "\"scope\":{\"projectCode\":\"erp\",\"mode\":\"CUSTOM\"}",
                "\"scope\":{\"projectCode\":\"shop\",\"mode\":\"ALL\",\"excludee\":[]}")) {
            assertThrows(IllegalArgumentException.class, () -> RuntimeAgentConfigValidator.validateBusinessProject(
                    mapper, "{\"businessDiscovery\":{" + field + "}}", "shop"));
        }
    }
}
