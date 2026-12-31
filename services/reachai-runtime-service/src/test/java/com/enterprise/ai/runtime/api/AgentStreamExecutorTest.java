package com.enterprise.ai.runtime.api;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AgentStreamExecutorTest {
    @Test
    void concurrentStreamsDoNotOccupyThePoolCompletingTheirRequestsOrQueueExcessTurns() throws Exception {
        var executor = new AgentStreamExecutor(2);
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var commonPoolTurns = new AtomicInteger();
        Runnable waitForResponse = () -> {
            if (ForkJoinTask.inForkJoinPool()) commonPoolTurns.incrementAndGet();
            entered.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        };
        try {
            assertTrue(executor.tryStart(waitForResponse));
            assertTrue(executor.tryStart(waitForResponse));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertEquals(0, commonPoolTurns.get());
            assertFalse(executor.tryStart(() -> fail("excess turn must not start")));
            CompletableFuture.runAsync(release::countDown).get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            executor.destroy();
        }
        assertFalse(executor.tryStart(waitForResponse));
    }
}
