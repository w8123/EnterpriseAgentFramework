package com.enterprise.ai.runtime.supervisor;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;

class SupervisorDeadlineTest {
    @Test void recoveryAndFinalPassShareTheOriginalTimeBudget() {
        var clock = new AtomicLong();
        var deadline = new SupervisorDeadline(10_000L, clock::get);
        clock.addAndGet(Duration.ofSeconds(7).toNanos());
        assertEquals(Duration.ofSeconds(3), deadline.cap(30_000));
        clock.addAndGet(Duration.ofMillis(2800).toNanos());
        assertEquals(Duration.ofMillis(200), deadline.remaining());
        clock.addAndGet(Duration.ofMillis(200).toNanos());
        assertTrue(deadline.expired());
        assertThrows(IllegalStateException.class, deadline::remaining);
    }

    @Test void plannedCallBudgetIncludesHandoffsAcrossAContinuation() {
        var counts = new SupervisorExecutionCallCounts(1, 1, 1, 1);
        var restored = SupervisorExecutionCallCounts.parse(counts.snapshot());
        assertEquals(4, restored.total());
        assertThrows(IllegalArgumentException.class, () -> restored.validateBudget(3));
    }
}
