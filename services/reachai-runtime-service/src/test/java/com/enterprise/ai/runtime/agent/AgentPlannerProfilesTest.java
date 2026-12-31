package com.enterprise.ai.runtime.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AgentPlannerProfilesTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void onlyAnExplicitTopLevelProfileIdSelectsARoute() {
        assertNull(AgentPlannerProfiles.selected(json, null));
        for (String empty : List.of("", "{}", "{\"interactivePlanner\":null}", "{\"interactivePlanner\":\"\"}",
                "{\"metadata\":{\"interactivePlanner\":\"not-a-selection\"}}")) {
            assertNull(AgentPlannerProfiles.selected(json, empty));
        }
        String id = "demo.Planner-01_" + "x".repeat(48);
        assertEquals(64, id.length());
        assertEquals(id, AgentPlannerProfiles.selected(json, "{\"interactivePlanner\":\"" + id + "\"}"));
        var draft = new RuntimeAgentConfigViews.AgentDraftEditView("a", 7L, "demo", "revision", null, null, null, List.of(), List.of());
        assertEquals(List.of(), draft.plannerProfiles());
        assertEquals(List.of(), draft.engineProfiles());
    }

    @Test void malformedAmbiguousAndNonStringSelectionsFailRatherThanUseTheDefault() {
        for (String invalid : List.of("{", "[]", "null", "{} {}", "{\"interactivePlanner\":false}",
                "{\"interactivePlanner\":1}", "{\"interactivePlanner\":[]}", "{\"interactivePlanner\":{\"id\":\"p\"}}",
                "{\"interactivePlanner\":\"p\",\"interactivePlanner\":\"q\"}", "{\"interactivePlanner\":\" p\"}",
                "{\"interactivePlanner\":\"p/q\"}", "{\"interactivePlanner\":\"" + "p".repeat(65) + "\"}")) {
            assertThrows(IllegalArgumentException.class, () -> AgentPlannerProfiles.selected(json, invalid));
        }
    }
}
