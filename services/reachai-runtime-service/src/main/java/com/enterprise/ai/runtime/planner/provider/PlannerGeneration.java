package com.enterprise.ai.runtime.planner.provider;

import com.enterprise.ai.runtime.planner.ReadPlanner;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Operator-declared features of a published model binding. No name-based capability guesses. */
record PlannerGeneration(int discovery, int selection, int presentation, int correction,
                         String format, String effort, String thinking, String tokenParameter) {
    private static final Set<String> KEYS = Set.of("discovery-tokens", "selection-tokens", "presentation-tokens",
            "correction-tokens", "response-format", "reasoning-effort", "thinking", "token-parameter");

    static PlannerGeneration from(Map<String,String> options) {
        if (!KEYS.containsAll(options.keySet())) throw new IllegalArgumentException("PLATFORM_MODEL_OPTIONS_FORBIDDEN");
        String effort = option(options, "reasoning-effort", "inherit", "low", "medium", "high");
        String thinking = option(options, "thinking", "inherit", "on", "off");
        if (!effort.equals("inherit") && !thinking.equals("inherit"))
            throw new IllegalArgumentException("Configure one reasoning control per planner");
        return new PlannerGeneration(tokens(options, "discovery-tokens", 1024),
                tokens(options, "selection-tokens", 2048), tokens(options, "presentation-tokens", 2048),
                tokens(options, "correction-tokens", 2048),
                option(options, "response-format", "json_object", "prompt"), effort, thinking,
                option(options, "token-parameter", "max_tokens", "max_completion_tokens"));
    }

    private static String option(Map<String,String> map, String key, String inherit, String... allowed) {
        String value = map.getOrDefault(key, inherit);
        if (!inherit.equals(value) && !Set.of(allowed).contains(value))
            throw new IllegalArgumentException("Invalid planner setting: " + key);
        return value;
    }

    private static int tokens(Map<String,String> options, String key, int fallback) {
        String raw = options.getOrDefault(key, Integer.toString(fallback));
        if (!raw.matches("[0-9]{1,5}") || Integer.parseInt(raw) < 128 || Integer.parseInt(raw) > 8192)
            throw new IllegalArgumentException("Planner output budget must be 128..8192 for " + key);
        return Integer.parseInt(raw);
    }

    Map<String,Object> options(ReadPlanner.Budget budget) {
        int max = switch (budget.step()) {
            case DISCOVERY -> discovery;
            case SELECTION -> selection;
            case PRESENTATION -> presentation;
            case CORRECTION -> correction;
        };
        var result = new LinkedHashMap<String,Object>();
        result.put(tokenParameter, (int) Math.min(max, budget.remainingOutput()));
        if (format.equals("json_object")) result.put("response_format", Map.of("type", "json_object"));
        if (!effort.equals("inherit")) result.put("reasoning_effort", effort);
        if (!thinking.equals("inherit")) result.put("enable_thinking", thinking.equals("on"));
        return Map.copyOf(result);
    }
}
