package com.enterprise.ai.runtime.decision;

import com.enterprise.ai.runtime.planner.DecisionProvider;

import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.planner.PlannerCapacity;
import com.enterprise.ai.runtime.planner.PlannerCircuit;
import com.enterprise.ai.runtime.planner.PlannerSettings;
import com.enterprise.ai.runtime.planner.ReadPlanner;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Server-side dispatch only. This layer has no tools, workflow executor, business identity or approval API. */
@Component
@EnableConfigurationProperties({DecisionSettings.class, PlannerSettings.class})
public final class DecisionEngines {
    public record Option(String id, String label, String engine, String binding, int maxRequests,
                         long maxInputTokens, long maxOutputTokens, int timeoutMs) {}
    public record Decision(String action, Map<String,Object> arguments, String answer) {}

    /** A session belongs to a single active run. Never retain it across a wait, approval or resume. */
    public interface Session extends AutoCloseable {
        Option option();
        Decision decide(Map<String,Object> context, Collection<String> allowedActions,
                        Duration remaining, RuntimeAgentExecutionCancellation cancellation);
        Map<String,Object> usage();
        @Override void close();
    }

    /** Never expose provider messages, raw output, command lines or upstream headers to the caller. */
    public static final class Failure extends IllegalStateException {
        Failure(String reason) { super("AGENT_ENGINE_" + reason); }
        public String code() { return getMessage(); }
    }

    private record Route(Option option, ReadPlanner transport, PlannerCircuit circuit) {}
    private final Map<String,Map<String,Route>> grants = new HashMap<>();
    private final List<PlannerCapacity.Allocation> allocations = new ArrayList<>();
    private final PlannerCapacity capacity;
    private final Route platform;

    public DecisionEngines(List<DecisionProvider> providers, DecisionSettings settings, PlannerSettings planning) {
        capacity = planning.sharedCapacity();
        var factories = new HashMap<String,DecisionProvider>();
        for (var provider : providers) {
            if (provider.type() == null || !provider.type().matches("[a-z][a-z0-9-]{0,63}")
                    || provider.engine() == null || !provider.engine().matches("[A-Z0-9_]{1,32}")
                    || factories.putIfAbsent(provider.type(), provider) != null)
                throw new IllegalArgumentException("Invalid or duplicate decision provider");
        }
        var gateway = factories.get("platform-model");
        // Not a selectable profile. Only internal node decisions use the Agent's own published model.
        platform = gateway == null ? null : configure("@platform", "Agent 模型", gateway, Map.of(),
                PlannerSettings.Limits.defaults(), planning);
        settings.profiles().forEach((id, profile) -> {
            var factory = factories.get(profile.provider());
            if (factory == null || !id.matches("[a-zA-Z0-9_.-]{1,64}"))
                throw new IllegalArgumentException("Unknown decision provider or invalid profile ID");
            var route = configure(id, profile.label(), factory, profile.options(), profile.limits(), planning);
            for (var pair : profile.agents()) {
                if (!pair.matches("[a-zA-Z0-9_.-]+/[a-zA-Z0-9_.-]+"))
                    throw new IllegalArgumentException("Configure exact projectCode/agentKey pairs");
                if (grants.computeIfAbsent(pair, ignored -> new TreeMap<>()).putIfAbsent(id, route) != null)
                    throw new IllegalArgumentException("Duplicate decision grant");
            }
        });
    }

    private Route configure(String id, String label, DecisionProvider factory, Map<String,String> options,
                            PlannerSettings.Limits limits, PlannerSettings planning) {
        var allocation = capacity.register(factory.type(), planning.capacity(factory), "decision:" + id, limits.concurrency());
        allocations.add(allocation);
        var option = new Option(id, label, factory.engine(), binding(id, factory, options, limits),
                limits.maxRequests(), limits.maxInputTokens(), limits.maxOutputTokens(), limits.timeoutMs());
        var circuit = new PlannerCircuit(limits, System::nanoTime, allocation, denied -> new Failure(denied.name()));
        return new Route(option, factory.createDecision(options), circuit);
    }

    @Autowired(required = false)
    void bindMetrics(MeterRegistry registry) {
        capacity.bind(registry);
        allocations.forEach(allocation -> allocation.bind(registry));
    }

    private static String binding(String id, DecisionProvider provider, Map<String,String> options,
                                  PlannerSettings.Limits limits) {
        try {
            byte[] bytes = new ObjectMapper().writeValueAsBytes(List.of("reachai.decision.v1", id, provider.type(),
                    provider.engine(), new TreeMap<>(options), limits));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Cannot bind decision profile");
        }
    }

    public List<Option> choices(String projectCode, String agentKey) {
        if (projectCode == null || agentKey == null) return List.of();
        return grants.getOrDefault(projectCode + "/" + agentKey, Map.of()).values().stream().map(Route::option).toList();
    }

    public Option require(String profileId, String projectCode, String agentKey) {
        return route(profileId, projectCode, agentKey).option();
    }

    private Route route(String profileId, String projectCode, String agentKey) {
        var route = profileId == null || projectCode == null || agentKey == null ? null
                : grants.getOrDefault(projectCode + "/" + agentKey, Map.of()).get(profileId);
        if (route == null) throw new IllegalArgumentException("AGENT_ENGINE_UNAVAILABLE");
        return route;
    }

    public Session open(String profileId, String projectCode, String agentKey, String modelId, String traceId) {
        return open(route(profileId, projectCode, agentKey), projectCode, modelId, traceId);
    }

    /** Called only with a verified Agent and the model pinned by its active version. No profile fallback. */
    public Session openPlatform(String projectCode, String agentKey, String modelId, String traceId) {
        if (platform == null || agentKey == null || agentKey.isBlank())
            throw new IllegalArgumentException("AGENT_ENGINE_UNAVAILABLE");
        return open(platform, projectCode, modelId, traceId);
    }

    private Session open(Route route, String projectCode, String modelId, String traceId) {
        var circuit = route.circuit();
        long permit = circuit.enter();
        try {
            var session = route.transport().open(new ReadPlanner.Context(traceId, projectCode, modelId));
            return new DecisionSession(route.option(), circuit, permit, session);
        } catch (IllegalArgumentException invalid) {
            circuit.leave(permit, PlannerCircuit.Outcome.NEUTRAL);
            throw new IllegalArgumentException("AGENT_ENGINE_CONTEXT");
        } catch (RuntimeException failed) {
            circuit.leave(permit, PlannerCircuit.Outcome.FAILURE);
            throw new Failure("PROVIDER");
        }
    }
}
