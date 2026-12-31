package com.enterprise.ai.control.runtime;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkflowExternalApiRateLimiterTest {

    @Test
    void enforcesSlidingWindowAndCalculatesRetryAfter() {
        MutableClock clock = new MutableClock(1_000_000L);
        WorkflowExternalApiRateLimiter limiter = new WorkflowExternalApiRateLimiter(2, clock);

        WorkflowExternalApiRateLimiter.Decision d1 = limiter.tryAcquire("wf_1", null);
        assertTrue(d1.allowed());
        assertEquals(2, d1.limit());
        assertEquals(1, d1.remaining());
        assertEquals(0L, d1.retryAfterSeconds());

        clock.advanceMillis(10_000L);
        WorkflowExternalApiRateLimiter.Decision d2 = limiter.tryAcquire("wf_1", null);
        assertTrue(d2.allowed());
        assertEquals(0, d2.remaining());

        clock.advanceMillis(5_000L);
        WorkflowExternalApiRateLimiter.Decision rejected = limiter.tryAcquire("wf_1", null);
        assertFalse(rejected.allowed());
        assertEquals(0, rejected.remaining());
        assertEquals(45L, rejected.retryAfterSeconds());

        // Oldest timestamp (1_000_000) expires at 1_060_000
        clock.setMillis(1_060_000L);
        WorkflowExternalApiRateLimiter.Decision allowedAgain = limiter.tryAcquire("wf_1", null);
        assertTrue(allowedAgain.allowed());
        assertEquals(0, allowedAgain.remaining());
    }

    @Test
    void supportsPerKeyOverrideAndUnlimitedMode() {
        MutableClock clock = new MutableClock(1_000L);
        WorkflowExternalApiRateLimiter limiter = new WorkflowExternalApiRateLimiter(1, clock);

        assertTrue(limiter.tryAcquire("k1", 2).allowed());
        assertTrue(limiter.tryAcquire("k1", 2).allowed());
        assertFalse(limiter.tryAcquire("k1", 2).allowed());

        assertTrue(limiter.tryAcquire("k2", null).allowed());
        assertFalse(limiter.tryAcquire("k2", null).allowed());
        assertEquals(2, limiter.trackedBucketCount());

        WorkflowExternalApiRateLimiter unlimited = WorkflowExternalApiRateLimiter.unlimited();
        assertTrue(unlimited.tryAcquire("any", null).allowed());
        assertEquals(0, unlimited.trackedBucketCount());
    }

    @Test
    void evictsIdleBucketsAfterWindowElapsesEvenWithSmallEpochClock() {
        MutableClock clock = new MutableClock(0L);
        WorkflowExternalApiRateLimiter limiter = new WorkflowExternalApiRateLimiter(5, clock);

        for (int i = 0; i < 50; i++) {
            assertTrue(limiter.tryAcquire("idle-" + i, null).allowed());
        }
        assertEquals(50, limiter.trackedBucketCount());

        // Before WINDOW_MILLIS elapses, buckets stay tracked
        clock.advanceMillis(WorkflowExternalApiRateLimiter.WINDOW_MILLIS - 1);
        assertTrue(limiter.tryAcquire("active", null).allowed());
        assertEquals(51, limiter.trackedBucketCount());

        // Exactly at WINDOW_MILLIS from first sweep, idle-* buckets are swept while active remains
        clock.advanceMillis(1);
        assertTrue(limiter.tryAcquire("active-2", null).allowed());
        assertEquals(2, limiter.trackedBucketCount());

        // After another WINDOW_MILLIS with no active requests (probe with unlimited/blank), all buckets are evicted
        clock.advanceMillis(WorkflowExternalApiRateLimiter.WINDOW_MILLIS);
        assertTrue(limiter.tryAcquire("", null).allowed());
        assertEquals(0, limiter.trackedBucketCount());
    }

    @Test
    void concurrentTryAcquireRespectsQuotaWithoutLeakingOrCorruptingBuckets() throws Exception {
        MutableClock clock = new MutableClock(500_000L);
        WorkflowExternalApiRateLimiter limiter = new WorkflowExternalApiRateLimiter(10, clock);
        ExecutorService pool = Executors.newFixedThreadPool(8);
        AtomicInteger allowed = new AtomicInteger();
        List<Callable<Boolean>> tasks = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            tasks.add(() -> limiter.tryAcquire("shared-key", null).allowed());
        }
        List<Future<Boolean>> futures = pool.invokeAll(tasks);
        for (Future<Boolean> future : futures) {
            if (Boolean.TRUE.equals(future.get())) {
                allowed.incrementAndGet();
            }
        }
        pool.shutdownNow();
        assertEquals(10, allowed.get());
        assertEquals(1, limiter.trackedBucketCount());
    }

    private static final class MutableClock extends Clock {
        private final AtomicLong millis;

        private MutableClock(long initialMillis) {
            this.millis = new AtomicLong(initialMillis);
        }

        void setMillis(long value) {
            millis.set(value);
        }

        void advanceMillis(long delta) {
            millis.addAndGet(delta);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }

        @Override
        public long millis() {
            return millis.get();
        }
    }
}
