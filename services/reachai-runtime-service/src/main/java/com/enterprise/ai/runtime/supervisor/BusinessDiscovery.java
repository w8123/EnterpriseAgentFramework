package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.agent.AgentCapabilityLoading;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.Options;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

/** The server-loaded Agent configuration is the sole source of switches and model choices. */
record BusinessDiscovery(boolean interfaces, boolean pages, boolean actions, int limit, Options options,
                         Map<String, List<String>> permissionRoles, AgentCapabilityScope scope, AgentCapabilityLoading loading,
                         List<AgentBusinessSystem> systems, boolean ownerEnabled) {
    static BusinessDiscovery read(RuntimeAgentConfigSnapshot snapshot, ObjectMapper mapper) {
        try {
            String config = snapshot.getConfigJson();
            JsonNode root = mapper.readTree(config == null || config.isBlank() ? "{}" : config);
            JsonNode settings = root.path("businessDiscovery");
            JsonNode policy = com.enterprise.ai.runtime.agent.AgentPolicyConfig.read(root);
            var roles = new LinkedHashMap<String, List<String>>();
            policy.path("permissionRoles").fields().forEachRemaining(entry -> {
                var values = new ArrayList<String>();
                for (var role : entry.getValue()) if (role.isTextual() && !role.asText().isBlank())
                    values.add(role.asText().trim());
                roles.put(entry.getKey(), List.copyOf(values));
            });
            var options = new Options(settings.path("hybrid").asBoolean(true),
                    settings.path("embeddingModelInstanceId").asText(null),
                    settings.path("rerankModelInstanceId").asText(null));
            var scope = AgentCapabilityScope.parse(settings.path("scope"));
            boolean owner = AgentBusinessSystem.ownerEnabled(settings);
            boolean interfaces = owner && settings.path("interfaces").asBoolean(true);
            boolean pages = owner && settings.path("pages").booleanValue();
            boolean actions = owner && settings.path("actions").booleanValue();
            // Filter before AUTO probes the directory. Each owner tool family needs its own published grant.
            // Draft discovery and linked systems keep their independent selection rules.
            if ("ACTIVE".equalsIgnoreCase(snapshot.getStatus())) {
                var keys = scope == null || scope.pins() == null ? Set.<String>of() : scope.pins().keySet();
                interfaces = interfaces && keys.stream().anyMatch(key -> key.startsWith("CAPABILITY:")
                        || key.startsWith("HTTP_API:") || key.startsWith("WORKFLOW:"));
                pages = pages && keys.stream().anyMatch(key -> key.startsWith("PAGE:"));
                actions = actions && keys.stream().anyMatch(key -> key.startsWith("ACTION:"));
            }
            return new BusinessDiscovery(interfaces, pages, actions,
                    Math.max(1, Math.min(8, settings.path("limit").asInt(8))), options, Map.copyOf(roles),
                    scope == null ? null : scope.execution(), AgentCapabilityLoading.read(settings), AgentBusinessSystem.read(settings),
                    owner);
        } catch (Exception invalid) {
            return new BusinessDiscovery(false, false, false, 1, new Options(false, null, null), Map.of(), null,
                    new AgentCapabilityLoading("SEARCH", AgentCapabilityLoading.DEFAULT_THRESHOLD), List.of(), false);
        }
    }
}
