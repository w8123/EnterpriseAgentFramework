package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.planner.ReadPlanner;

import java.util.Map;

/** Immutable route. Admission control is shared by all agents granted this profile on this replica. */
record ConfiguredReadAdapter(SupervisorReadTurn.Host host, String interactiveEngine, String interactiveBinding,
                             String profile, ReadPlanner planner, PlannerGate gate) implements SupervisorRuntimeAdapter {
    @Override public boolean readOnlyPlanner() { return true; }

    @Override public SupervisorResult execute(SupervisorRequest request) {
        try (var run = new ReadPlannerRun(this)) {
            return host.readTurn().run(request, interactiveEngine, run);
        }
    }

    static boolean matches(SupervisorRuntimeAdapter runtime, Map<String,Object> saved) {
        String engine = runtime.interactiveEngine();
        return engine != null && engine.equals(saved.get("engine"))
                && java.util.Objects.equals(runtime.interactiveBinding(), saved.get("plannerBinding"));
    }
}
