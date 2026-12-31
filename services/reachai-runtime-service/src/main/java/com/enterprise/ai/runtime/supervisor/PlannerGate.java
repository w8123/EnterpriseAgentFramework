package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.planner.PlannerCapacity;
import com.enterprise.ai.runtime.planner.PlannerCircuit;
import com.enterprise.ai.runtime.planner.PlannerSettings;

import java.util.function.LongSupplier;

/** Keep read-only planner failures on the original interactive error contract. */
final class PlannerGate extends PlannerCircuit {
    PlannerGate(PlannerSettings.Limits limits) { this(limits, System::nanoTime); }
    PlannerGate(PlannerSettings.Limits limits, LongSupplier clock) {
        this(limits, clock, new PlannerCapacity(limits.concurrency()).register("default",
                limits.concurrency(), "default", limits.concurrency()));
    }
    PlannerGate(PlannerSettings.Limits limits, LongSupplier clock, PlannerCapacity.Allocation allocation) {
        super(limits, clock, allocation, denied -> (denied == Denied.CIRCUIT
                ? ReadPlannerRun.Stop.CIRCUIT : ReadPlannerRun.Stop.BUSY).error());
    }
}
