package com.enterprise.ai.runtime.planner;

import io.micrometer.core.instrument.MeterRegistry;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;

/** One admission per active planning phase. All three counters change under the same short lock. */
public final class PlannerCapacity {
    /** Admission limits are shared even when the read and decision protocols differ. */
    public interface Provider {
        String type();
        String engine();
        default int defaultConcurrency() { return 4; }
    }

    private final Pool instance;
    private final Map<String,Pool> providers = new HashMap<>();
    private MeterRegistry registry;

    public PlannerCapacity(int limit) { instance = new Pool("instance", "all", limit); }

    public synchronized Allocation register(String provider, int capacity, String profile, int requested) {
        if (capacity < 1 || requested < 1) throw new IllegalArgumentException("Invalid planner capacity");
        Pool shared = providers.computeIfAbsent(provider, key -> {
            Pool pool = new Pool("provider", key, capacity);
            if (registry != null) pool.bind(registry);
            return pool;
        });
        if (shared.limit != capacity) throw new IllegalArgumentException("Inconsistent provider capacity");
        return new Allocation(shared, new Pool("profile", profile, requested));
    }

    private static final class Pool {
        final String scope;
        final String name;
        final int limit;
        volatile int active;
        final LongAdder rejected = new LongAdder();
        final LongAdder timeouts = new LongAdder();

        Pool(String scope, String name, int limit) {
            this.scope = scope;
            this.name = name;
            this.limit = limit;
        }

        void bind(MeterRegistry registry) {
            var tags = io.micrometer.core.instrument.Tags.of("scope", scope, "name", name);
            registry.gauge("reachai.planner.capacity", tags, this, p -> p.limit);
            registry.gauge("reachai.planner.active", tags, this, p -> p.active);
            registry.more().counter("reachai.planner.rejected", tags, rejected, LongAdder::doubleValue);
            registry.more().counter("reachai.planner.timeouts", tags, timeouts, LongAdder::doubleValue);
        }
    }

    public final class Allocation {
        private final Pool provider;
        private final Pool profile;
        private Allocation(Pool provider, Pool profile) {
            this.provider = provider;
            this.profile = profile;
        }

        public int effectiveLimit() { return Math.min(instance.limit, Math.min(provider.limit, profile.limit)); }
        public int active() { return profile.active; }

        public boolean acquire() {
            synchronized (PlannerCapacity.this) {
                if (profile.active >= profile.limit || provider.active >= provider.limit || instance.active >= instance.limit) {
                    rejected();
                    return false;
                }
                instance.active++;
                provider.active++;
                profile.active++;
                return true;
            }
        }

        public void release() {
            synchronized (PlannerCapacity.this) {
                if (profile.active == 0) throw new IllegalStateException("No active planner reservation");
                profile.active--;
                provider.active--;
                instance.active--;
            }
        }

        public void rejected() {
            instance.rejected.increment();
            provider.rejected.increment();
            profile.rejected.increment();
        }

        public void timedOut() {
            instance.timeouts.increment();
            provider.timeouts.increment();
            profile.timeouts.increment();
        }

        public void bind(MeterRegistry registry) {
            profile.bind(registry);
            registry.gauge("reachai.planner.effective", io.micrometer.core.instrument.Tags.of("profile", profile.name),
                    this, Allocation::effectiveLimit);
        }
    }

    public synchronized void bind(MeterRegistry registry) {
        if (this.registry == registry) return;
        this.registry = registry;
        instance.bind(registry);
        providers.values().forEach(p -> p.bind(registry));
    }
}
