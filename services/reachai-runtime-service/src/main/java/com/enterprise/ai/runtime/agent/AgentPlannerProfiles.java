package com.enterprise.ai.runtime.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;

/** Public facts about the read planners granted to a particular Agent. Provider options stay in Runtime. */
public interface AgentPlannerProfiles {
    record Option(String id, String label, String engine, boolean defaultRoute, int maxRequests,
                  long maxInputTokens, long maxOutputTokens, int timeoutMs) {}

    List<Option> choices(String project, String agentKey);

    static String selected(ObjectMapper mapper, String configJson) {
        if (configJson == null || configJson.isBlank()) return null;
        JsonNode root;
        try {
            root = mapper.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(configJson);
        } catch (JsonProcessingException malformed) {
            throw new IllegalArgumentException("Agent configJson must be valid JSON");
        }
        if (root == null || !root.isObject()) throw new IllegalArgumentException("Agent configJson must be a JSON object");
        var value = root.get("interactivePlanner");
        if (value == null || value.isNull() || value.isTextual() && value.textValue().isEmpty()) return null;
        if (!value.isTextual() || !value.textValue().matches("[a-zA-Z0-9_.-]{1,64}")) {
            throw new IllegalArgumentException("AGENT_PLANNER_INVALID");
        }
        return value.textValue();
    }
}
