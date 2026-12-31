package com.enterprise.ai.runtime.planner;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PlannerCapacityTest {
    @Test void providerAndInstanceShareReservationsAcrossProfiles() {
        var pools = new PlannerCapacity(3);
        var a = pools.register("local", 2, "a", 1);
        var b = pools.register("local", 2, "b", 8);
        var c = pools.register("remote", 6, "c", 6);
        assertEquals(1, a.effectiveLimit());
        assertEquals(2, b.effectiveLimit());
        assertEquals(3, c.effectiveLimit());
        var meters = new SimpleMeterRegistry();
        try {
            pools.bind(meters);
            b.bind(meters);
            assertTrue(a.acquire());
            assertFalse(a.acquire());
            assertTrue(b.acquire());
            assertFalse(b.acquire());
            assertTrue(c.acquire());
            assertFalse(c.acquire());
            b.timedOut();
            assertEquals(1, meters.get("reachai.planner.timeouts").tag("name","b").functionCounter().count());
            assertEquals(3, meters.get("reachai.planner.rejected").tag("name","all").functionCounter().count());
            assertEquals(2, meters.get("reachai.planner.active").tag("name","local").gauge().value());
            a.release();
            assertTrue(b.acquire());
            b.release();
            b.release();
            c.release();
            assertEquals(0, meters.get("reachai.planner.active").tag("name","all").gauge().value());
            assertThrows(IllegalStateException.class, b::release);
        } finally {
            meters.close();
        }
    }

    @Test void raisedCapacityIsNotSubjectToAFixedProviderConstant() {
        var allocation = new PlannerCapacity(12).register("test", 10, "example", 9);
        for (int i = 0; i < 9; i++) assertTrue(allocation.acquire());
        assertFalse(allocation.acquire());
        for (int i = 0; i < 9; i++) allocation.release();
    }
}
