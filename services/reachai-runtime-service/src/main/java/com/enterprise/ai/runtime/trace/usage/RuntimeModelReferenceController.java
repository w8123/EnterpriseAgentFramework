package com.enterprise.ai.runtime.trace.usage;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import com.enterprise.ai.runtime.model.AgentModelSelection;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Direct configuration references, independent of invocation history. Never return graphs or prompts. */
@RestController
@RequiredArgsConstructor
public class RuntimeModelReferenceController {
    private final RuntimeModelReferenceMapper mapper;
    private final ObjectMapper json;

    public record Binding(String kind, String id, String name, String projectCode,
                          Set<String> modelIds, boolean complete) {}

    @GetMapping("/internal/runtime/usage/model-references")
    public ResponseEntity<List<Binding>> references(HttpServletRequest request) {
        if (!(request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR) instanceof VerifiedInternalServiceAuth auth)
                || !InternalServiceAuthHeaders.CALLER_CONTROL.equals(auth.caller())
                || !InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION.equals(auth.identitySource())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(collect());
    }

    List<Binding> collect() {
        List<Binding> result = new ArrayList<>();
        for (var agent : mapper.agents()) {
            if (agent.modelId() != null && !agent.modelId().isBlank()) {
                var ids = new LinkedHashSet<String>();
                ids.add(agent.modelId().trim());
                boolean complete = true;
                try {
                    AgentModelSelection.read(agent.configJson()).ifPresent(policy -> ids.addAll(policy.modelInstanceIds()));
                } catch (IllegalArgumentException invalid) {
                    complete = false;
                }
                result.add(new Binding("AGENT", agent.id(), agent.name(), agent.projectCode(), ids, complete));
            }
        }
        for (var draft : mapper.workingCopies()) addWorkflow(result, draft, false);
        for (var release : mapper.releases()) addWorkflow(result, release, true);
        return result;
    }

    private void addWorkflow(List<Binding> result, RuntimeModelReferenceMapper.WorkflowBinding row, boolean published) {
        Set<String> ids = new LinkedHashSet<>();
        add(ids, row.defaultModelId());
        boolean complete = true;
        try {
            if (published) {
                JsonNode snapshot = parse(row.snapshot());
                if (snapshot == null || !snapshot.isObject()) complete = false;
                else {
                    add(ids, snapshot.path("defaultModelInstanceId").asText(null));
                    resources(ids, snapshot.get("defaultResourceConfigJson"));
                }
            } else {
                resources(ids, parse(row.resources()));
            }
        } catch (JsonProcessingException invalid) {
            complete = false;
        }
        try {
            JsonNode graph = parse(row.graph());
            if (graph != null && graph.isObject()) {
                // Only GraphSpec node configuration counts. Canvas, schemas and sample payloads do not.
                collectNodes(ids, graph);
            } else if (published || graph != null) {
                complete = false;
            }
        } catch (JsonProcessingException invalid) {
            complete = false;
        }
        if (!ids.isEmpty() || !complete) {
            result.add(new Binding("WORKFLOW", row.id(), row.name(), row.projectCode(), ids, complete));
        }
    }

    private JsonNode parse(String value) throws JsonProcessingException {
        return value == null || value.isBlank() ? null : json.readTree(value);
    }

    private void resources(Set<String> ids, JsonNode config) throws JsonProcessingException {
        if (config != null && config.isTextual()) config = parse(config.textValue());
        if (config == null) return;
        if (config.isArray()) config.forEach(item -> collectResources(ids, item));
        else collectResources(ids, config);
    }

    private static void collectResources(Set<String> ids, JsonNode config) {
        if (config == null || !config.isContainerNode()) return;
        for (String field : List.of("modelInstanceId", "defaultModelInstanceId",
                "embeddingModelInstanceId", "rerankModelInstanceId")) {
            add(ids, config.path(field).textValue());
        }
        config.forEach(child -> collectResources(ids, child));
    }

    private static void collectNodes(Set<String> ids, JsonNode graph) {
        for (JsonNode node : graph.path("nodes")) {
            JsonNode config = node.path("config");
            for (String key : List.of("modelInstanceId", "embeddingModelInstanceId", "rerankModelInstanceId")) {
                add(ids, config.path(key).textValue());
            }
        }
    }

    private static void add(Set<String> ids, String id) {
        if (id != null && !id.isBlank()) ids.add(id.trim());
    }
}
