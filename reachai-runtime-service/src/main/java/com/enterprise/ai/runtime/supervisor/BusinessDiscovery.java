package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.Options;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

/** The server-loaded Agent configuration is the sole source of switches and model choices. */
record BusinessDiscovery(boolean interfaces, boolean pages, boolean actions, int limit, Options options,
                         Map<String, List<String>> permissionRoles) {
    static BusinessDiscovery read(String config, ObjectMapper mapper) {
        try {
            JsonNode root = mapper.readTree(config == null || config.isBlank() ? "{}" : config);
            JsonNode settings = root.path("businessDiscovery");
            JsonNode policy = root.path("policy").isEmpty() ? root : root.path("policy");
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
            return new BusinessDiscovery(!settings.has("interfaces") || settings.path("interfaces").booleanValue(),
                    settings.path("pages").booleanValue(), settings.path("actions").booleanValue(),
                    Math.max(1, Math.min(8, settings.path("limit").asInt(8))), options, Map.copyOf(roles));
        } catch (Exception invalid) {
            return new BusinessDiscovery(false, false, false, 1, new Options(false, null, null), Map.of());
        }
    }
}
