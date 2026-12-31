package com.enterprise.ai.runtime.planner.provider;

import com.enterprise.ai.runtime.planner.DecisionProvider;
import com.enterprise.ai.runtime.planner.ReadPlanner;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** Claude Code is available only through an explicit business-decision grant. */
@Component
public final class ClaudeCodeProvider implements DecisionProvider {
    private final ObjectMapper mapper;
    private final Supplier<String> key;

    @Autowired
    public ClaudeCodeProvider(ObjectMapper mapper) {
        this(mapper, () -> System.getenv("REACHAI_CLAUDE_API_KEY"));
    }

    ClaudeCodeProvider(ObjectMapper mapper, Supplier<String> key) {
        this.mapper = mapper;
        this.key = key;
    }

    @Override public String type() { return "claude-code"; }
    @Override public String engine() { return "CLAUDE_CODE"; }
    @Override public int defaultConcurrency() { return 2; }

    @Override public ReadPlanner createDecision(Map<String,String> options) {
        if (!Set.of("executable", "model").containsAll(options.keySet()))
            throw new IllegalArgumentException("Unknown Claude Code setting");
        var executable = Path.of(options.getOrDefault("executable", ""));
        String model = options.getOrDefault("model", "");
        String apiKey = key.get();
        if (!IsolatedCliProcess.nativeCli(executable, "claude") || apiKey == null || apiKey.isBlank()
                || !model.isEmpty() && !model.matches("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}"))
            throw new IllegalArgumentException("CLAUDE_CODE_CONFIGURATION_INVALID");
        return context -> new ClaudeCodeProcess(mapper, executable, model, apiKey);
    }
}
