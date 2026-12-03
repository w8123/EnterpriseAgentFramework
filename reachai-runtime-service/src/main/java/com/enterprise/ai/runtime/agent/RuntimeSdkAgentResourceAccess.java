package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.common.resources.SdkResourceBinding;
import com.enterprise.ai.runtime.client.control.RuntimeSdkResourceGuard;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;

/** Checks the bindings of one exact SDK Agent version against the project's current resource grants. */
@Component
@RequiredArgsConstructor
public class RuntimeSdkAgentResourceAccess {
    private final RuntimeSdkResourceGuard guard;
    private final ObjectMapper json;

    public void require(RuntimeAgentView agent, RuntimeAgentConfigSnapshot version) {
        try {
            JsonNode config = json.readTree(version.getConfigJson());
            if (config == null || !config.isObject() || !config.path("sdkModelAlias").isTextual()
                    || config.get("sdkModelAlias").asText().isBlank() || version.getModelInstanceId() == null
                    || version.getModelInstanceId().isBlank()) throw new IllegalArgumentException("Missing SDK model pin");
            var bindings = new ArrayList<SdkResourceBinding>();
            bindings.add(SdkResourceBinding.model(config.get("sdkModelAlias").textValue(), version.getModelInstanceId()));
            if (config.has("sdkExecutorAlias") || config.has("managedExecutor")) {
                JsonNode alias = config.path("sdkExecutorAlias");
                if (!alias.isTextual() || alias.asText().isBlank()
                        || !"ANALYZE_READONLY".equals(config.at("/managedExecutor/sandboxProfile").asText()))
                    throw new IllegalArgumentException("Missing SDK executor pin");
                bindings.add(SdkResourceBinding.executor(alias.textValue()));
            }
            guard.require(agent.projectId(), agent.projectCode(), bindings);
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Unreadable SDK Agent configuration", invalid);
        }
    }
}
