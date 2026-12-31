package com.enterprise.ai.runtime.planner.provider;

import com.enterprise.ai.runtime.planner.DecisionProvider;
import com.enterprise.ai.runtime.planner.ReadPlanner;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

@Component
public final class CodexReadPlannerProvider implements ReadPlanner.Provider, DecisionProvider {
    private final ObjectMapper mapper;
    public CodexReadPlannerProvider(ObjectMapper mapper) { this.mapper = mapper; }

    @Override public int defaultConcurrency() { return 2; }
    @Override public String type() { return "codex"; }
    @Override public String engine() { return "CODEX_CLI"; }

    @Override public ReadPlanner create(Map<String,String> options) {
        return create(options, "You are a read-only query planner. Return one JSON decision per turn. Never call tools.");
    }

    @Override public ReadPlanner createDecision(Map<String,String> options) {
        return create(options, DecisionProvider.INSTRUCTIONS);
    }

    private ReadPlanner create(Map<String,String> options, String instructions) {
        if (!Set.of("executable", "home", "model", "transport", "allow-unknown-config").containsAll(options.keySet()))
            throw new IllegalArgumentException("Unknown Codex planner setting");
        var executable = Path.of(options.getOrDefault("executable", ""));
        var home = Path.of(options.getOrDefault("home", ""));
        String model = options.getOrDefault("model", "");
        String allowUnknown = options.getOrDefault("allow-unknown-config", "false");
        if (!Set.of("true", "false").contains(allowUnknown)) throw new IllegalArgumentException("Invalid config mode");
        ReadPlanner factory = switch (options.getOrDefault("transport", "app-server")) {
            case "app-server" -> ctx -> new CodexAppServerSession(mapper, executable, home, model,
                    !"true".equals(allowUnknown), instructions);
            case "exec" -> ctx -> new CodexCliProcess(mapper, executable, home, model, instructions);
            default -> throw new IllegalArgumentException("Invalid Codex planner transport");
        };
        // Validate the installation eagerly. Both transports defer spawning until decide().
        factory.open(null).close();
        return factory;
    }
}
