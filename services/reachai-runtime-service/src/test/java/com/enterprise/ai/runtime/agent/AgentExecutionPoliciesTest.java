package com.enterprise.ai.runtime.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class AgentExecutionPoliciesTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void routingAndExecutionAreIndependentAndDenyUnlistedRequiredTargets() {
        var policies = AgentExecutionPolicies.parse(mapper, """
            {"workflowPolicies":{"A":{"mode":"SMART","routing":"PREFER","scope":"AGENT_READ"},
                                 "B":{"mode":"SUPERVISED","routing":"REQUIRED"}}}
            """);
        assertEquals("B", policies.required());
        assertTrue(policies.allows("B"));
        assertFalse(policies.allows("A"));
        assertFalse(policies.allows("another"));
        assertEquals(AgentExecutionPolicies.Mode.SMART, policies.workflows().get("A").mode());
        assertEquals(AgentExecutionPolicies.Scope.WORKFLOW, policies.workflows().get("B").scope());
        assertThrows(UnsupportedOperationException.class, () -> policies.workflows().clear());
        assertTrue(AgentExecutionPolicies.parse(mapper, "{}").allows("A"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "[]", "{}{}", "{\"workflowPolicies\":null}", "{\"engineProfile\":\"../shell\"}",
            "{\"engineProfile\":\"a\",\"interactivePlanner\":\"b\"}",
            "{\"workflowPolicies\":{\"A\":{\"mode\":\"SMART\",\"allowWrite\":true}}}",
            "{\"workflowPolicies\":{\"A\":{\"mode\":\"SMART\",\"scope\":\"ALL\"}}}",
            "{\"workflowPolicies\":{\"A\":{\"mode\":\"SMART\",\"maxDecisions\":21}}}",
            "{\"workflowPolicies\":{\"A\":{\"mode\":\"SMART\",\"maxExtraCalls\":-1}}}",
            "{\"workflowPolicies\":{\"A\":{\"mode\":\"SMART\",\"maxExtraCalls\":2.1}}}",
            "{\"workflowPolicies\":{\"A\":{\"mode\":\"SMART\",\"mode\":\"STRICT\"}}}",
            "{\"workflowPolicies\":{\"A\":{\"mode\":\"STRICT\",\"routing\":\"REQUIRED\"},\"B\":{\"mode\":\"SMART\",\"routing\":\"REQUIRED\"}}}"
    })
    void malformedPoliciesFailBeforeExecution(String json) {
        assertThrows(IllegalArgumentException.class, () -> AgentExecutionPolicies.parse(mapper, json));
    }
}
