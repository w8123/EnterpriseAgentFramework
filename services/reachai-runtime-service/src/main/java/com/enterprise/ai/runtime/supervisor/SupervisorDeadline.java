package com.enterprise.ai.runtime.supervisor;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** One monotonic clock per active turn. A human reply starts a new turn. */
final class SupervisorDeadline {
    private final LongSupplier clock;
    private final long start;
    private final long budget;

    SupervisorDeadline(long timeoutMs) {
        this(timeoutMs, System::nanoTime);
    }

    SupervisorDeadline(long timeoutMs, LongSupplier clock) {
        this.clock = clock;
        this.start = clock.getAsLong();
        this.budget = TimeUnit.MILLISECONDS.toNanos(timeoutMs);
    }

    boolean expired() {
        return clock.getAsLong() - start >= budget;
    }

    Duration remaining() {
        long left = budget - (clock.getAsLong() - start);
        if (left <= 0) throw new IllegalStateException("Supervisor turn deadline exceeded");
        return Duration.ofNanos(left);
    }

    Duration cap(long operationMs) {
        return Duration.ofNanos(Math.min(remaining().toNanos(), TimeUnit.MILLISECONDS.toNanos(operationMs)));
    }
}
