package com.enterprise.ai.runtime.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AgentPolicyConfigTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void requiresOnePolicyLocationAndTypedValues() throws Exception {
        var root = json.readTree("""
                {"policy":{"allowedTenantIds":["orders"],"permissionRoles":{"read":["staff"]},
                  "confirmPageActions":true,"irreversibleMode":"DENY"}}
                """);
        assertEquals(root.get("policy"), AgentPolicyConfig.read(root));
        for (String invalid : new String[]{"{\"allowedTenantIds\":[\"orders\"]}",
                "{\"policy\":{\"permissionRoles\":{\"read\":\"staff\"}}}",
                "{\"policy\":{\"confirmPageActions\":\"false\"}}",
                "{\"policy\":{\"middleware\":{}}}", "{\"policy\":\"invalid\"}"}) {
            assertThrows(IllegalArgumentException.class, () -> AgentPolicyConfig.read(json.readTree(invalid)));
        }
    }
}
