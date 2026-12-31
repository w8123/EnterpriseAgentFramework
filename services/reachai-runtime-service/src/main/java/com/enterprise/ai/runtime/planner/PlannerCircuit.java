package com.enterprise.ai.runtime.planner;

import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongSupplier;

/** One probe per profile after cooldown. A late concurrent success cannot close a newer circuit. */
public class PlannerCircuit {
    public enum Outcome { SUCCESS, FAILURE, NEUTRAL }
    public enum Denied { BUSY, CIRCUIT }

    public final PlannerSettings.Limits limits;
    public final PlannerCapacity.Allocation allocation;
    private final LongSupplier clock;
    private final Function<Denied, ? extends RuntimeException> rejection;
    private int failures;
    private long generation;
    private long retryAfter;
    private boolean probing;

    public PlannerCircuit(PlannerSettings.Limits limits, LongSupplier clock, PlannerCapacity.Allocation allocation,
                          Function<Denied, ? extends RuntimeException> rejection) {
        this.allocation = allocation;
        this.limits = limits;
        this.clock = clock;
        this.rejection = rejection;
    }

    public synchronized long enter() {
        boolean open = failures >= limits.failureThreshold();
        if (open && (probing || clock.getAsLong() - retryAfter < 0)) {
            allocation.rejected();
            throw rejection.apply(Denied.CIRCUIT);
        }
        if (!allocation.acquire()) throw rejection.apply(Denied.BUSY);
        probing = open;
        return generation;
    }

    public synchronized void leave(long admitted, Outcome outcome) {
        allocation.release();
        if (admitted != generation) return;
        probing = false;
        if (outcome == Outcome.SUCCESS) failures = 0;
        if (outcome == Outcome.FAILURE && ++failures >= limits.failureThreshold()) {
            generation++;
            retryAfter = clock.getAsLong() + TimeUnit.MILLISECONDS.toNanos(limits.cooldownMs());
        }
    }
}
