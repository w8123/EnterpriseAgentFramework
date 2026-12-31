package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class SupervisorWorkflowContinuationTest {
    @Test void versionFourRestoresRepeatedReadByPositionAndRejectsUnverifiedRepeats() {
        var value = continuation();
        value.put("continuationSchemaVersion", 4);
        value.put("plannedWorkflowToolNames", List.of("first", "first", "second"));
        value.put("recordedPlan", recorded(List.of("first", "first", "second")));
        value.put("plannedWorkflowCursor", 1);
        value.put("completedWorkflowToolNames", List.of("first"));
        value.put("completedPlanPositions", List.of(0));
        value.put("executionCallCounts", Map.of("workflow", 2, "a2a", 0, "managed", 0, "handoff", 0));
        var parsed = SupervisorWorkflowContinuation.parse(value, tools(), Set.of("first"));
        assertEquals(List.of(0), parsed.plan().completedPlanPositions());
        assertEquals(1, parsed.plan().cursor());
        assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, tools(), Set.of()));
        var write = RuntimeAgentWorkflowToolSnapshot.builder().toolName("first").riskLevel("WRITE").readOnly(false).build();
        assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(
                value, List.of(write, tool("second")), Set.of("first")));
        value.remove("completedPlanPositions");
        assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, tools(), Set.of("first")));
        value.put("completedPlanPositions", List.of(0, 1));
        assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, tools(), Set.of("first")));
        value.put("completedPlanPositions", List.of(0));
        value.put("executionCallCounts", Map.of("workflow", 1, "a2a", 0, "managed", 0, "handoff", 0));
        assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, tools(), Set.of("first")));
    }
    @Test void rejectsUnknownOrMissingRiskEvenForAReadOnlyTool() {
        for (String risk : new String[] { null, "", "READ_ONLY", "LEGACY" }) {
            var first = tool("first").toBuilder().riskLevel(risk).build();
            assertThrows(IllegalArgumentException.class,
                    () -> SupervisorWorkflowContinuation.parse(continuation(), List.of(first, tool("second"))));
        }
    }

    @Test void rejectsAnOldOrIncompleteCallBudgetSnapshot() {
        var value = continuation(); value.put("continuationSchemaVersion",2);
        assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value,tools()));
        value.put("continuationSchemaVersion",4); value.remove("executionCallCounts");
        assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value,tools()));
        value.put("executionCallCounts",Map.of("workflow",0,"a2a",0,"managed",0, "handoff", 0));
        assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value,tools()));
    }
    @Test void acceptsExactIntegralRepresentations() {
        for (Number version : List.of(4, 4L, new BigInteger("4"), new BigDecimal("4.0"))) {
            var value = continuation(); value.put("continuationSchemaVersion", version);
            value.put("plannedWorkflowCursor", new BigDecimal("0.0"));
            var result = SupervisorWorkflowContinuation.parse(value, tools());
            assertEquals(0, result.plan().cursor());
            assertEquals("first", result.waitingToolName());
        }
    }

    @Test void rejectsEmptyDuplicateOrUnpublishedPlans() {
        for (List<String> names : List.of(List.<String>of(), List.of("first", "first"), List.of("outside"))) {
            var value = continuation(); value.put("plannedWorkflowToolNames", names);
            assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, tools()));
        }
    }

    @Test void requiresCompletedPrefixAndMatchingWaitingStep() {
        var value = continuation(); value.put("plannedWorkflowCursor", 1);
        assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, tools()));
        value.put("waitingToolName", "second");
        assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, tools()));
        value.put("completedWorkflowToolNames", List.of("first"));
        value.put("executionCallCounts",Map.of("workflow",2,"a2a",0,"managed",0, "handoff", 0));
        value.put("blockedWorkflowToolNames", List.of("first"));
        assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, tools()));
        value.put("completedPlanPositions", List.of(0));
        assertEquals("second", SupervisorWorkflowContinuation.parse(value, tools()).waitingToolName());
        value.put("completedWorkflowToolNames", List.of("first", "second"));
        assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, tools()));
    }

    @Test void rejectsRecordedOrderDrift() {
        var value = continuation();
        value.put("recordedPlan", recorded(List.of("second", "first")));
        assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, tools()));
    }

    @Test void acceptedContractDoesNotRetainMutableInputLists() {
        var names = new ArrayList<>(List.of("first", "second"));
        var value = continuation(); value.put("plannedWorkflowToolNames", names);
        var result = SupervisorWorkflowContinuation.parse(value, tools());
        names.clear();
        assertEquals(List.of("first", "second"), result.plan().plannedToolNames());
        assertThrows(UnsupportedOperationException.class, () -> result.plan().plannedToolNames().clear());
    }

    @Test void rejectsLegacyEvenWhenNamesAreUniqueAndAllOtherFieldsArePresent() {
        for (Object version : List.of(3, 3L, "4", new BigDecimal("4.2"), 4294967300L)) {
            var value = continuation();
            value.put("continuationSchemaVersion", version);
            assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, tools()));
        }
    }

    @Test void requiresExplicitIdentityAndExactPositionLists() {
        for (var key : continuation().keySet()) {
            var value = continuation();
            value.put("toolName", "first");
            value.remove(key);
            assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, tools()), key);
        }
        Map<String,Object> invalid = Map.of(
                "planNo", 2, "toolName", "second", "plannedWorkflowToolNames", List.of("first", "", "second"),
                "blockedWorkflowToolNames", List.of("second"), "completedWorkflowToolNames", List.of(1),
                "recordedPlan", Map.of("workflowToolNames", List.of("first", "second")),
                "completedPlanPositions", List.of(1.5));
        invalid.forEach((key, wrong) -> {
            var value = continuation();
            value.put(key, wrong);
            assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, tools()), key);
        });
    }

    @Test void parallelCompletionCannotBeReopenedByDroppingItsPositionOrBlock() {
        var value = continuation();
        value.put("completedWorkflowToolNames", List.of("second"));
        value.put("blockedWorkflowToolNames", List.of("second"));
        value.put("executionCallCounts", Map.of("workflow",2,"a2a",0,"managed",0,"handoff",0));
        value.put("completedPlanPositions", List.of(1L));
        assertEquals(List.of(1), SupervisorWorkflowContinuation.parse(value, tools()).plan().completedPlanPositions());
        for (var positions : List.of(List.of(), List.of(1, 1), List.of(1.2), List.of(4294967297L))) {
            value.put("completedPlanPositions", positions);
            assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, tools()));
        }
        value.put("completedPlanPositions", List.of(1));
        value.put("blockedWorkflowToolNames", List.of());
        assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, tools()));
    }

    @Test void replanMayKeepOldCompletionsAndFailedWritesOutsideItsNewOrder() {
        var value = continuation();
        var names = List.of("first", "second");
        value.put("planNo", 2);
        value.put("recordedPlan", Map.of("workflowToolNames", names, "planNo", 2, "kind", "REPLAN", "steps", names));
        value.put("completedWorkflowToolNames", List.of("old", "first"));
        value.put("blockedWorkflowToolNames", List.of("old", "failed"));
        value.put("executionCallCounts", Map.of("workflow",4,"a2a",0,"managed",0,"handoff",0));
        var allowed = List.of(tool("first"), tool("second"), tool("old"), tool("failed"));
        assertTrue(SupervisorWorkflowContinuation.parse(value, allowed, Set.of("first")).plan().completedPlanPositions().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> SupervisorWorkflowContinuation.parse(value, allowed));
    }

    private static Map<String,Object> recorded(List<String> names) {
        return Map.of("workflowToolNames", names, "planNo", 1, "kind", "PLAN", "steps", names);
    }

    private Map<String, Object> continuation() {
        return new LinkedHashMap<>(Map.of("continuationSchemaVersion", 4, "plannedWorkflowCursor", 0,
                "planNo", 1, "completedPlanPositions", List.of(), "blockedWorkflowToolNames", List.of(),
                "executionCallCounts",Map.of("workflow",1,"a2a",0,"managed",0, "handoff", 0),
                "plannedWorkflowToolNames", List.of("first", "second"), "waitingToolName", "first",
                "recordedPlan", recorded(List.of("first", "second")), "completedWorkflowToolNames", List.of()));
    }

    private List<RuntimeAgentWorkflowToolSnapshot> tools() {
        return List.of(tool("first"), tool("second"));
    }

    private RuntimeAgentWorkflowToolSnapshot tool(String name) {
        return RuntimeAgentWorkflowToolSnapshot.builder().toolName(name).riskLevel("READ").readOnly(true).build();
    }
}
