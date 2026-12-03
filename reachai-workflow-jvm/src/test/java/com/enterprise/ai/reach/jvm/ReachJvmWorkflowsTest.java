package com.enterprise.ai.reach.jvm;

import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachSideEffectLevel;
import com.enterprise.ai.reach.sdk.capability.ReachBusinessRefusal;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflow;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ReachJvmWorkflowsTest {
    private int calls;
    private final List<ReachJvmWorkflows.Event> events = new ArrayList<>();
    private final ReachJvmWorkflows runner = new ReachJvmWorkflows(new ReachJvmWorkflows.Host() {
        public void authorize(String workflowCode, ReachWorkflow.MethodStep step) {
            if (step.getId().equals("denied")) throw new SecurityException("refused");
        }
        public void record(ReachJvmWorkflows.Event event) { events.add(event); }
    });

    @ReachCapability(sideEffect = ReachSideEffectLevel.READ)
    public String quote(String value) { calls++; return value + "!"; }

    @ReachCapability
    public String submit(String value) { calls++; return value; }

    @Test void executesOriginalMethodsOnTheCallingThreadAndReportsMetadata() throws Exception {
        var flow = ReachWorkflow.define("quote", String.class, String.class).name("Quote")
                .step("first", this::quote).step("second", this::quote).build();
        var run = runner.run(flow, "private");
        assertEquals("private!!", run.output());
        assertEquals(2, calls);
        assertTrue(events.stream().allMatch(event -> event.runId().equals(run.runId())));
        assertEquals(List.of("STARTED", "first:STARTED", "first:COMPLETED", "second:STARTED", "second:COMPLETED", "COMPLETED"),
                events.stream().map(e -> (e.stepId() == null ? "" : e.stepId() + ":") + e.state()).toList());
        assertFalse(new ObjectMapper().writeValueAsString(flow).contains("methodSteps"));
    }

    @ReachCapability(sideEffect = ReachSideEffectLevel.READ)
    public String failing(String value) { throw new IllegalStateException("order unavailable"); }

    @ReachCapability(sideEffect = ReachSideEffectLevel.READ)
    public String refuse(String value) { throw new ReachBusinessRefusal("无法查询这笔订单。"); }

    @Test void exposesSingleReadRefusalsOnlyWhenTheirRunWasAudited() {
        var single = ReachWorkflow.define("lookup", String.class, String.class)
                .step("lookup", this::refuse).build();
        var denied = runner.bind(single).run("x");
        assertEquals(ReachBusinessRefusal.CODE, denied.getErrorCode());
        assertEquals("无法查询这笔订单。", denied.getPublicMessage());
        assertEquals(events.get(events.size() - 1).runId().toString(), denied.getRunId());
        var multiple = ReachWorkflow.define("chain", String.class, String.class)
                .step("first", this::quote).step("lookup", this::refuse).build();
        var incomplete = runner.bind(multiple).run("x");
        assertEquals("JVM_WORKFLOW_EXECUTION_FAILED", incomplete.getErrorCode());
        assertNull(incomplete.getPublicMessage());
        var unavailableAudit = new ReachJvmWorkflows(new ReachJvmWorkflows.Host() {
            public void authorize(String workflowCode, ReachWorkflow.MethodStep step) { }
            public void record(ReachJvmWorkflows.Event event) {
                if (event.state() == ReachJvmWorkflows.State.FAILED) throw new IllegalStateException("audit unavailable");
            }
        });
        var unaudited = unavailableAudit.bind(single).run("x");
        assertEquals("JVM_WORKFLOW_EXECUTION_FAILED", unaudited.getErrorCode());
        assertNull(unaudited.getPublicMessage());
    }

    @Test void boundWorkflowsKeepLocalFailuresAndCorrelateTheRecordedRun() {
        var flow = ReachWorkflow.define("quote", String.class, String.class).name("Quote")
                .inputName("orderId").step("first", this::quote).build();
        var ok = runner.bind(flow).run("x");
        assertTrue(ok.isSuccess());
        assertEquals("x!", ok.getOutput());
        assertEquals(events.get(0).runId().toString(), ok.getRunId());

        var failing = ReachWorkflow.define("broken", String.class, String.class).name("Broken")
                .step("fail", this::failing).build();
        var error = runner.bind(failing).run("x");
        assertEquals("JVM_WORKFLOW_EXECUTION_FAILED", error.getErrorCode());
        assertNull(error.getPublicMessage());
        assertEquals("order unavailable", error.getCause().getMessage());
        assertEquals(events.get(events.size() - 1).runId().toString(), error.getRunId());
        var denied = ReachWorkflow.define("denied", String.class, String.class).name("Denied")
                .step("denied", this::quote).build();
        var refusal = runner.bind(denied).run("x");
        assertEquals("JVM_WORKFLOW_ACCESS_DENIED", refusal.getErrorCode());
        assertNull(refusal.getRunId());
        assertEquals(1, calls);
    }

    @Test void rejectsTheWholePlanBeforeAnyIneligibleOrUnauthorizedStepRuns() {
        var write = ReachWorkflow.define("write", String.class, String.class).name("Write")
                .step("first", this::quote).step("submit", this::submit).build();
        var denied = ReachWorkflow.define("limited", String.class, String.class).name("Limited")
                .step("first", this::quote).step("denied", this::quote).build();
        assertThrows(IllegalArgumentException.class, () -> runner.run(write, "x"));
        assertThrows(SecurityException.class, () -> runner.run(denied, "x"));
        assertEquals(0, calls);
        assertTrue(events.isEmpty());
    }
}
