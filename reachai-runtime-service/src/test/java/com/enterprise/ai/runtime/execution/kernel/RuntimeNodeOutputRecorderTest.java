package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeNodeOutputRecorderTest {

    @Test
    void recordsFlattenedNodeOutputAliasesAndSkipsLastOutputForBranchingNodes() {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("lastOutput", "initial");
        context.put("nodeOutput.step1.stale", "old");

        GraphSpec.Node step1 = new GraphSpec.Node();
        step1.setId("step1");
        step1.setType("TOOL");
        step1.setConfig(Map.of("outputAlias", "profile"));

        Map<String, Object> structured = Map.of("user", Map.of("name", "Alice"));
        RuntimeGraphSpecExecutionResult res1 = new RuntimeGraphSpecExecutionResult(
                true, "OK", "fallback", "step1", "TOOL", List.of(), Map.of("structuredOutput", structured));

        RuntimeNodeOutputRecorder.rememberNodeOutput(context, step1, res1);

        assertFalse(context.containsKey("nodeOutput.step1.stale"));
        assertEquals("Alice", context.get("nodeOutput.step1.user.name"));
        assertEquals("Alice", context.get("var.profile.user.name"));
        assertEquals("initial", context.get("previousOutput"));
        assertEquals(structured, context.get("lastOutput"));
        assertEquals("Alice", context.get("lastOutput.user.name"));

        GraphSpec.Node branchNode = new GraphSpec.Node();
        branchNode.setId("branch1");
        branchNode.setType("IF_ELSE");
        branchNode.setConfig(Map.of("outputAlias", "sys"));
        RuntimeGraphSpecExecutionResult branchRes = new RuntimeGraphSpecExecutionResult(
                true, "OK", "true", "branch1", "IF_ELSE", List.of(), Map.of());

        RuntimeNodeOutputRecorder.rememberNodeOutput(context, branchNode, branchRes);

        assertEquals("true", context.get("nodeOutput.branch1"));
        assertFalse(context.containsKey("var.sys"));
        assertTrue(context.get("lastOutput") instanceof Map);
        assertEquals(structured, context.get("lastOutput"));
    }
}
