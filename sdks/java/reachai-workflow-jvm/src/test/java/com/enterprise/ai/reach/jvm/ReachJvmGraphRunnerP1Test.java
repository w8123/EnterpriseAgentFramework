package com.enterprise.ai.reach.jvm;

import com.enterprise.ai.reach.sdk.graph.ReachAgentGraph;
import com.enterprise.ai.reach.sdk.graph.ReachGraph;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReachJvmGraphRunnerP1Test {

    @Test
    void validatesLanguagesBeforeInvokingHostAndPinsChildVersion() {
        var runner = ReachJvmGraphRunner.builder()
                .codeRunner((language, code, inputs) -> { throw new AssertionError("Unexpected CODE invocation"); })
                .mockSubWorkflow("child", 2L, ReachGraph.workflow("child").answer("a", "ok").build()).build();
        for (String language : List.of("js", "py", "python3")) {
            var graph = ReachGraph.workflow("invalid").code("code", "x").build();
            graph.getGraphSpec().getNodes().get(0).setConfig(Map.of("language", language));
            assertEquals("JVM_GRAPH_INVALID", runner.run(graph, Map.of()).code());
        }
        var parent = ReachGraph.workflow("parent").subWorkflow("s", "child", 1L).build();
        var result = runner.run(parent, Map.of());
        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("versionId"));
    }

    @Test
    void variableAssignSeparatesSnapshotOrderedAndInvalidInputs() {
        var runner = ReachJvmGraphRunner.builder().build();
        var graph = ReachGraph.workflow("local-assignment")
                .variableAssign("seed").assign("var.n", 10)
                .variableAssign("step").assignOp("var.n", "increment", 2)
                .answer("done", "{{ var.n }}|{{ var.previous }}")
                .edge("seed", "step").edge("step", "done").exit("done").build();
        var step = graph.getGraphSpec().getNodes().get(1);
        var increment = Map.of("target", "var.n", "operator", "increment", "value", 2);
        assertEquals("12|", runner.run(graph, Map.of()).answer());

        var plain = new java.util.LinkedHashMap<String, Object>();
        plain.put("var.n", 2);
        plain.put("var.previous", "var.n");
        step.setConfig(Map.of("assignments", plain, "operations", List.of()));
        assertEquals("2|10", runner.run(graph, Map.of()).answer());

        step.setConfig(Map.of("assignments", Map.of(), "operations", List.of(
                increment, Map.of("target", "conversation.profile.count", "operator", "set", "value", "var.n"),
                Map.of("target", "var.previous", "operator", "set", "value", "conversation.profile.count"),
                Map.of("target", "var.tags", "operator", "append", "value", "old"),
                Map.of("target", "var.tags", "operator", "clear"),
                Map.of("target", "var.tags", "operator", "append", "value", "new"))));
        var ordered = runner.run(graph, Map.of());
        assertEquals("12|12", ordered.answer());
        assertEquals(List.of("new"), ((Map<?, ?>) ordered.nodeOutputs().get("step")).get("tags"));

        for (var invalid : List.<Map<String, Object>>of(
                Map.of("assignments", Map.of("var.n", 2), "operations", List.of(increment)),
                Map.of("assignments", Map.of("other", 2), "operations", List.of(increment)),
                Map.of("assignments", List.of(), "operations", List.of(increment)),
                Map.of("operations", List.of(increment, Map.of())),
                Map.of("operations", List.of(Map.of("target", "n", "operator", "overwrite", "value", 2))),
                Map.of("operations", List.of(Map.of("target", "n", "operator", "add", "value", 2))),
                Map.of("operations", List.of(Map.of("target", "n", "operator", "subtract", "value", 2))),
                Map.of("operations", List.of(Map.of("target", "n", "operator", "typo"))),
                Map.of("assignments", Map.of("n", 1, "var.n", 2)), Map.of())) {
            step.setConfig(invalid);
            var failure = runner.run(graph, Map.of());
            assertFalse(failure.success(), invalid.toString());
            assertEquals("JVM_GRAPH_INVALID", failure.code());
            assertTrue(failure.visitedNodeIds().isEmpty());
        }
        step.setConfig(Map.of("operations", List.of(increment,
                Map.of("target", "var.n", "operator", "divide", "value", 0))));
        var failed = runner.run(graph, Map.of());
        assertFalse(failed.success());
        assertTrue(failed.errorMessage().contains("Division by zero"), failed.errorMessage());
    }

    @Test
    void supportsControlledCyclicBackEdgeAndStopsWhenMaxTraversalsExceeded() {
        ReachAgentGraph graph = ReachGraph.workflow("local-cyclic")
                .variableAssign("inc")
                .assignOp("var.count", "increment", 1)
                .ifElse("check")
                .when("done", "var.count", "gte", 3)
                .defaultRoute("retry")
                .answer("finish", "COUNT={{ var.count }}")
                .edge("inc", "check")
                .routeEdge("check", "done", "finish")
                .cyclicEdge("check", "inc", "route:retry", 5)
                .exit("finish")
                .build();

        ReachJvmGraphRunner runner = ReachJvmGraphRunner.builder().build();
        var ok = runner.run(graph, Map.of());
        assertTrue(ok.success(), ok.errorMessage());
        assertEquals("COUNT=3", ok.answer());
        assertEquals(List.of("inc", "check", "inc", "check", "inc", "check", "finish"), ok.visitedNodeIds());

        ReachAgentGraph bounded = ReachGraph.workflow("local-cyclic-limit")
                .variableAssign("inc")
                .assignOp("var.count", "increment", 1)
                .ifElse("check")
                .when("done", "var.count", "gte", 10)
                .defaultRoute("retry")
                .answer("finish", "done")
                .edge("inc", "check")
                .routeEdge("check", "done", "finish")
                .cyclicEdge("check", "inc", "route:retry", 2)
                .exit("finish")
                .build();
        var limited = runner.run(bounded, Map.of());
        assertFalse(limited.success());
        assertEquals("GRAPH_LOOP_LIMIT_EXCEEDED", limited.code());
    }

    @Test
    void supportsDynamicMapParallelWithStateReducers() {
        ReachAgentGraph graph = ReachGraph.workflow("local-dynamic-map")
                .stateReducer("tags", "append")
                .stateReducer("scoreSum", "sum")
                .dynamicParallel("fan", "params.scores", "item", "idx", 10, 4, "join")
                .variableAssign("worker")
                .assignOp("var.tags", "append", "item_{{ var.idx }}={{ var.item }}")
                .assignOp("var.scoreSum", "set", "var.item")
                .answer("join", "SUM={{ var.scoreSum }};TAGS={{ var.tags }}")
                .edge("fan", "worker")
                .edge("worker", "join")
                .exit("join")
                .build();

        ReachJvmGraphRunner runner = ReachJvmGraphRunner.builder().build();
        var res = runner.run(graph, Map.of("scores", List.of(10, 20, 5)));
        assertTrue(res.success(), res.errorMessage());
        assertEquals("SUM=35;TAGS=[item_0=10, item_1=20, item_2=5]", res.answer());
    }

    @Test
    void supportsBreakpointsResumeAndLocalTimeTravelFork() {
        ReachAgentGraph graph = ReachGraph.workflow("local-time-travel")
                .variableAssign("step1").assign("var.tier", "STANDARD")
                .variableAssign("step2").assign("var.note", "tier={{ var.tier }}")
                .answer("done", "FINAL={{ var.note }}")
                .edge("step1", "step2")
                .edge("step2", "done")
                .exit("done")
                .build();

        ReachJvmGraphRunner runner = ReachJvmGraphRunner.builder().build();
        var paused = runner.run(graph, Map.of(), ReachJvmGraphRunner.LocalRunOptions.interruptBefore("step2"));
        assertTrue(paused.waiting());
        assertEquals("JVM_GRAPH_INTERRUPTED_BEFORE", paused.code());
        assertEquals("step2", paused.waitingNodeId());
        assertEquals(2, paused.stepCheckpoints().size());

        // Resume normally with patched variable
        var resumed = runner.resume(paused, "continue", Map.of("var.tier", "VIP"));
        assertTrue(resumed.success(), resumed.errorMessage());
        assertEquals("FINAL=tier=VIP", resumed.answer());

        // Fork from step1 AFTER checkpoint with another variable override
        var step1Cp = resumed.stepCheckpoints().get(0);
        var forked = runner.forkAndReplay(graph.getGraphSpec(), step1Cp, Map.of("var.tier", "ENTERPRISE"), null, null);
        assertTrue(forked.success(), forked.errorMessage());
        assertEquals("FINAL=tier=ENTERPRISE", forked.answer());
    }
}
