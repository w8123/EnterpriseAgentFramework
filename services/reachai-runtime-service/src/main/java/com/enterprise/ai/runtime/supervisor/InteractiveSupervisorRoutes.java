package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.planner.PlannerSettings;
import com.enterprise.ai.runtime.planner.PlannerCapacity;
import com.enterprise.ai.runtime.planner.ReadPlanner;

import com.enterprise.ai.runtime.agent.AgentPlannerProfiles;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Only an exact server grant plus a published profile ID can select a non-default planner. */
@Component
@EnableConfigurationProperties(PlannerSettings.class)
final class InteractiveSupervisorRoutes implements AgentPlannerProfiles {
    private static final SupervisorRuntimeAdapter UNAVAILABLE = new SupervisorRuntimeAdapter() {
        @Override public String interactiveEngine() { return "UNAVAILABLE"; }
        @Override public SupervisorResult execute(SupervisorRequest request) {
            return new SupervisorResult(false, "INTERACTIVE_PROFILE_UNAVAILABLE", "当前交互规划方案已不可用，请联系管理员。",
                    null, List.of(), Map.of(), null);
        }
    };
    private final ObjectMapper mapper;
    private final PlannerCapacity capacity;
    private final List<PlannerCapacity.Allocation> allocations = new java.util.ArrayList<>();

    @Autowired(required = false)
    void bindMetrics(io.micrometer.core.instrument.MeterRegistry registry) {
        capacity.bind(registry);
        allocations.forEach(entry -> entry.bind(registry));
    }
    private final Map<String,SupervisorRuntimeAdapter> defaults = new HashMap<>();
    private final Map<String,Map<String,Route>> routes = new HashMap<>();
    private record Route(Option option, SupervisorRuntimeAdapter adapter) {}

    InteractiveSupervisorRoutes(SupervisorReadTurn.Host platform, ObjectMapper mapper,
            List<PlannerCapacity.Provider> providers, PlannerSettings settings) {
        this.mapper = mapper;
        capacity = settings.sharedCapacity();
        var factories = new HashMap<String,ReadPlanner.Provider>();
        for (var entry : providers) {
            if (!(entry instanceof ReadPlanner.Provider provider)) continue;
            if (factories.putIfAbsent(provider.type(), provider) != null || !provider.engine().matches("[A-Z0-9_]{1,32}"))
                throw new IllegalArgumentException("Invalid or duplicate planner provider");
        }
        if (!providers.stream().map(PlannerCapacity.Provider::type).toList().containsAll(settings.providerConcurrency().keySet()))
            throw new IllegalArgumentException("Unknown provider in planner capacity configuration");
        new TreeMap<>(settings.profiles()).forEach((id, profile) -> {
            var factory = factories.get(profile.provider());
            if (factory == null || !id.matches("[a-zA-Z0-9_.-]{1,64}"))
                throw new IllegalArgumentException("Unknown planner provider or invalid profile ID");
            var limits = profile.limits();
            var option = new Option(id, profile.label(), factory.engine(), profile.defaultRoute(),
                    limits.maxRequests(), limits.maxInputTokens(), limits.maxOutputTokens(), limits.timeoutMs());
            var allocation = capacity.register(factory.type(), settings.capacity(factory), id, limits.concurrency());
            allocations.add(allocation);
            if (allocation.effectiveLimit() < limits.concurrency()) {
                org.slf4j.LoggerFactory.getLogger(getClass()).warn(
                        "Planner profile {} concurrency {} limited to {} by shared capacity",
                        id, limits.concurrency(), allocation.effectiveLimit());
            }
            var runtime = new ConfiguredReadAdapter(platform, factory.engine(), binding(id, profile), id,
                    factory.create(profile.options()), new PlannerGate(limits, System::nanoTime, allocation));
            for (var pair : profile.agents()) {
                validate(pair);
                if (routes.computeIfAbsent(pair, k -> new TreeMap<>()).putIfAbsent(id, new Route(option, runtime)) != null)
                    throw new IllegalArgumentException("Duplicate planner grant");
                if (profile.defaultRoute()) bindDefault(pair, runtime);
            }
        });
    }

    // No paths, options or secrets are persisted in the continuation.
    private static String binding(String id, PlannerSettings.Profile profile) {
        try {
            var bytes = new ObjectMapper().writeValueAsBytes(List.of(id, profile.provider(),
                    new TreeMap<>(profile.options()), profile.limits()));
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException | java.io.IOException e) {
            throw new IllegalStateException("Cannot bind planner profile");
        }
    }

    // A retired default must never silently switch existing agents to the built-in engine.
    @Autowired
    void validateConfiguration(Environment environment) {
        if (environment.containsProperty("eaf.a2ui.codex.enabled")) {
            throw new IllegalArgumentException("Unsupported planner setting: eaf.a2ui.codex.enabled");
        }
    }

    private static void validate(String pair) {
        if (!pair.matches("[a-zA-Z0-9_.-]+/[a-zA-Z0-9_.-]+"))
            throw new IllegalArgumentException("Configure exact projectCode/agentKey pairs");
    }
    private void bindDefault(String pair, SupervisorRuntimeAdapter runtime) {
        validate(pair);
        if (defaults.putIfAbsent(pair, runtime) != null)
            throw new IllegalArgumentException("Duplicate default planner binding");
    }

    @Override public List<Option> choices(String project, String agentKey) {
        if (project == null || agentKey == null) return List.of();
        return routes.getOrDefault(project + "/" + agentKey, Map.of()).values().stream().map(Route::option).toList();
    }

    SupervisorRuntimeAdapter select(RuntimeAgentView agent, String configJson, SupervisorRuntimeAdapter fallback) {
        String id;
        try {
            id = AgentPlannerProfiles.selected(mapper, configJson);
        } catch (IllegalArgumentException invalid) {
            return UNAVAILABLE;
        }
        if (agent == null || agent.projectCode() == null || agent.keySlug() == null)
            return id == null ? fallback : UNAVAILABLE;
        String key = agent.projectCode() + "/" + agent.keySlug();
        if (id == null) return defaults.getOrDefault(key, fallback);
        var route = routes.getOrDefault(key, Map.of()).get(id);
        return route == null ? UNAVAILABLE : route.adapter();
    }
}
