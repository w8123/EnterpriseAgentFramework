package com.enterprise.ai.control.resources;

import com.enterprise.ai.common.knowledge.ProjectKnowledgeBinding;
import com.enterprise.ai.common.resources.SdkResourceBinding;
import com.enterprise.ai.common.resources.SdkWorkflowResourceAccess;
import com.enterprise.ai.control.knowledge.CapabilityProjectRequestVerificationGateway.VerifiedProject;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class SdkWorkflowResourceBindings {
    private final ObjectMapper json;
    private final ProjectWorkflowResourceResolver resolver;

    public byte[] resolve(VerifiedProject project, byte[] signedBody) {
        try {
            JsonNode batch = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(signedBody);
            if (batch == null || !batch.isObject() || !batch.path("graphs").isArray()) throw invalid();
            Map<String, SdkResourceBinding> models = new HashMap<>();
            Map<String, ProjectKnowledgeBinding> knowledge = new HashMap<>();
            for (JsonNode graph : batch.path("graphs")) {
                if (!(graph instanceof ObjectNode definition)) throw invalid();
                JsonNode revision = definition.path("sourceRevision");
                if (!revision.isMissingNode() && !revision.isNull()
                        && (!revision.isIntegralNumber() || !revision.canConvertToLong() || revision.longValue() < 1)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "SDK Workflow source revision must be a positive integer");
                }
                SdkResourceBinding defaultModel = model(project, definition, models);
                for (JsonNode item : definition.path("graphSpec").path("nodes")) {
                    if (!(item instanceof ObjectNode node)) throw invalid();
                    String type = node.path("type").asText();
                    JsonNode raw = node.path("config");
                    if (raw.has(SdkWorkflowResourceAccess.FIELD) || raw.has("sdkKnowledgeBindings")
                            || raw.path("knowledgeConfig").has("sdkKnowledgeBindings")) throw invalid();
                    if ("KNOWLEDGE_WRITE".equals(type)) {
                        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "SDK project grants permit knowledge retrieval only");
                    }
                    if (!List.of("LLM", "PARAMETER_EXTRACT", "INTENT_CLASSIFIER", "KNOWLEDGE_RETRIEVAL").contains(type)) continue;
                    if (raw.isMissingNode() || raw.isNull()) raw = node.putObject("config");
                    if (!(raw instanceof ObjectNode config)) throw invalid();
                    List<SdkResourceBinding> bindings;
                    if ("KNOWLEDGE_RETRIEVAL".equals(type)) {
                        List<SdkResourceBinding> nested = config.path("knowledgeConfig") instanceof ObjectNode child
                                ? knowledge(project, child, knowledge) : List.of();
                        bindings = config.has("knowledgeBaseCodes") ? knowledge(project, config, knowledge) : nested;
                        if (bindings.isEmpty()) throw invalid();
                    } else {
                        String nestedKey = "INTENT_CLASSIFIER".equals(type) ? "classifierConfig" : "PARAMETER_EXTRACT".equals(type) ? "parameterConfig" : null;
                        SdkResourceBinding selected = nestedKey != null && config.path(nestedKey) instanceof ObjectNode child
                                ? model(project, child, models) : null;
                        if (config.hasNonNull("modelInstanceId")) selected = model(project, config, models);
                        if (selected == null) selected = defaultModel;
                        if (!SdkWorkflowResourceAccess.requiresModel(type, config)) continue;
                        if (selected == null) throw invalid();
                        config.put("modelInstanceId", selected.target());
                        bindings = List.of(selected);
                    }
                    config.set(SdkWorkflowResourceAccess.FIELD, json.valueToTree(
                            new SdkResourceBinding.Check(project.projectId(), project.projectCode(), bindings)));
                }
            }
            return models.isEmpty() && knowledge.isEmpty() ? signedBody : json.writeValueAsBytes(batch);
        } catch (java.io.IOException invalidJson) { throw invalid(); }
    }

    private SdkResourceBinding model(VerifiedProject project, ObjectNode config, Map<String, SdkResourceBinding> resolved) {
        JsonNode value = config.get("modelInstanceId");
        if (value == null || value.isNull()) return null;
        String operation=config.path("modelOperation").asText("");
        String ref=reference(value);
        var binding = operation.isBlank() ? resolved.computeIfAbsent(ref,key -> resolver.modelBinding(project,key))
                : resolved.computeIfAbsent(operation+":"+ref,key -> resolver.modelBinding(project,ref,operation));
        config.put("modelInstanceId", binding.target());
        return binding;
    }

    private List<SdkResourceBinding> knowledge(VerifiedProject project, ObjectNode config, Map<String, ProjectKnowledgeBinding> resolved) {
        if (!config.has("knowledgeBaseCodes")) return List.of();
        if (!(config.path("knowledgeBaseCodes") instanceof ArrayNode references) || references.isEmpty() || references.size() > 20) throw invalid();
        var codes = json.createArrayNode();
        var pins = json.createArrayNode();
        var grants = new ArrayList<SdkResourceBinding>();
        for (JsonNode item : references) {
            String reference = reference(item);
            var pin = resolved.computeIfAbsent(reference, key -> resolver.knowledge(project, key));
            codes.add(pin.code());
            pins.add((JsonNode) json.valueToTree(pin));
            grants.add(resolver.knowledgeBinding(project, reference, pin));
        }
        config.set("knowledgeBaseCodes", codes);
        config.set("sdkKnowledgeBindings", pins);
        return grants;
    }

    private static String reference(JsonNode node) {
        if (!node.isTextual() || node.textValue().isBlank() || node.textValue().length() > 128) throw invalid();
        return node.textValue();
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "SDK Workflow requires valid project resource bindings");
    }
}
