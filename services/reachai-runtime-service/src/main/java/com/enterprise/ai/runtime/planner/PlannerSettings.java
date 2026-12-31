package com.enterprise.ai.runtime.planner;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import java.util.List;
import java.util.Map;

@ConfigurationProperties(prefix = "eaf.a2ui.planning", ignoreUnknownFields = false)
public final class PlannerSettings {
    private final Map<String, Profile> profiles;
    private final int instanceConcurrency;
    private final Map<String,Integer> providerConcurrency;
    private final PlannerCapacity sharedCapacity;

    public Map<String, Profile> profiles() { return profiles; }
    public int instanceConcurrency() { return instanceConcurrency; }
    public Map<String,Integer> providerConcurrency() { return providerConcurrency; }
    public PlannerCapacity sharedCapacity() { return sharedCapacity; }

    public PlannerSettings(Map<String, Profile> profiles) {
        this(profiles, 16, Map.of());
    }

    @org.springframework.boot.context.properties.bind.ConstructorBinding
    public PlannerSettings(Map<String, Profile> profiles, @DefaultValue("16") int instanceConcurrency,
                           Map<String,Integer> providerConcurrency) {
        this.profiles = profiles == null ? Map.of() : Map.copyOf(profiles);
        this.providerConcurrency = providerConcurrency == null ? Map.of() : Map.copyOf(providerConcurrency);
        this.instanceConcurrency = instanceConcurrency;
        this.sharedCapacity = new PlannerCapacity(instanceConcurrency);
        if (instanceConcurrency < 1 || instanceConcurrency > 256)
            throw new IllegalArgumentException("Planner instance concurrency must be 1..256");
        for (var entry : this.providerConcurrency.entrySet()) {
            if (entry.getKey().isBlank() || entry.getValue() < 1 || entry.getValue() > instanceConcurrency)
                throw new IllegalArgumentException("Invalid planner provider concurrency: " + entry.getKey());
        }
    }

    public int capacity(PlannerCapacity.Provider provider) {
        return Math.min(instanceConcurrency, providerConcurrency.getOrDefault(
                provider.type(), provider.defaultConcurrency()));
    }

    public record Profile(String provider, String label, List<String> agents, boolean defaultRoute,
                          Map<String,String> options, @DefaultValue Limits limits) {
        public Profile {
            if (provider == null || provider.isBlank() || label == null || label.isBlank() || label.length() > 80
                    || agents == null || agents.isEmpty()) throw new IllegalArgumentException("Incomplete planner profile");
            agents = List.copyOf(agents);
            options = options == null ? Map.of() : Map.copyOf(options);
            if (limits == null) throw new IllegalArgumentException("Missing planner limits");
        }
    }

    public record Limits(@DefaultValue("8") int maxRequests, @DefaultValue("100000") long maxInputTokens,
                         @DefaultValue("8000") long maxOutputTokens, @DefaultValue("90000") int timeoutMs,
                         @DefaultValue("2") int concurrency, @DefaultValue("3") int failureThreshold,
                         @DefaultValue("30000") int cooldownMs) {
        public Limits {
            if (maxRequests < 1 || maxRequests > 16 || maxInputTokens < 1 || maxOutputTokens < 1
                    || timeoutMs < 1 || timeoutMs > 300000 || concurrency < 1 || concurrency > 64
                    || failureThreshold < 1 || failureThreshold > 100 || cooldownMs < 1 || cooldownMs > 3600000)
                throw new IllegalArgumentException("Invalid planner limits");
        }
        public static Limits defaults() { return new Limits(8, 100000, 8000, 90000, 2, 3, 30000); }
    }
}
