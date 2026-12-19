package com.enterprise.ai.runtime.agent;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;

/** Single location for policy fields. Invalid policy is never treated as unrestricted access. */
public final class AgentPolicyConfig {
    private static final Set<String> FIELDS = Set.of(
            "allowedTenantIds", "permissionRoles", "confirmPageActions", "irreversibleMode");

    private AgentPolicyConfig() {}

    public static JsonNode read(JsonNode config) {
        if (config == null || !config.isObject() || FIELDS.stream().anyMatch(config::has)) {
            throw new IllegalArgumentException("Use configJson.policy for Agent policy fields");
        }
        JsonNode policy = config.path("policy");
        if (policy.isMissingNode()) return policy;
        if (!policy.isObject()) throw new IllegalArgumentException("Agent policy must be an object");
        policy.fieldNames().forEachRemaining(key -> {
            if (!FIELDS.contains(key)) throw new IllegalArgumentException("Unsupported Agent policy field: " + key);
        });
        if (policy.has("allowedTenantIds")) requireNames(policy.get("allowedTenantIds"));
        if (policy.has("permissionRoles")) {
            var roles = policy.get("permissionRoles");
            if (!roles.isObject()) throw new IllegalArgumentException("permissionRoles must be an object");
            roles.forEach(AgentPolicyConfig::requireNames);
        }
        if (policy.has("confirmPageActions") && !policy.get("confirmPageActions").isBoolean()) {
            throw new IllegalArgumentException("confirmPageActions must be boolean");
        }
        if (policy.has("irreversibleMode") && !Set.of("DENY", "CONFIRM").contains(policy.path("irreversibleMode").asText())) {
            throw new IllegalArgumentException("Unsupported irreversibleMode");
        }
        return policy;
    }

    private static void requireNames(JsonNode names) {
        if (!names.isArray()) throw new IllegalArgumentException("Agent policy requires an array of names");
        for (JsonNode name : names) {
            if (!name.isTextual() || name.asText().isBlank()) throw new IllegalArgumentException("Invalid Agent policy name");
        }
    }
}
