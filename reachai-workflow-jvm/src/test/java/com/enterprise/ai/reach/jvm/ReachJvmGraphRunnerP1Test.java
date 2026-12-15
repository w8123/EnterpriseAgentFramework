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
                .assign("var.scoreSum", "var.item")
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
