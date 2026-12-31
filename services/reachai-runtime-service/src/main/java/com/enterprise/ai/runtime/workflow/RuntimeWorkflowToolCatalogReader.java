package com.enterprise.ai.runtime.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

@Component
@RequiredArgsConstructor
public class RuntimeWorkflowToolCatalogReader implements RuntimeWorkflowToolCatalogQuery {
    private static final int BATCH_SIZE = 500;
    private final RuntimeWorkflowDefinitionMapper workflows;
    private final RuntimeWorkflowVersionMapper versions;
    private final ObjectMapper json;

    @Override
    public String resolveSdkWorkflow(Long projectId, String projectCode, String code) {
        return findSdkWorkflow(projectId, projectCode, code).map(RuntimeWorkflowDefinitionEntity::getId)
                .orElseThrow(() -> new IllegalArgumentException("No SDK Workflow " + code + " registered in project " + projectCode));
    }

    public Optional<RuntimeWorkflowDefinitionEntity> findSdkWorkflow(Long projectId, String projectCode, String code) {
        String slug = RuntimeSdkWorkflowSyncService.keySlug(projectCode, code);
        var workflow = workflows.selectOne(com.baomidou.mybatisplus.core.toolkit.Wrappers
                .<RuntimeWorkflowDefinitionEntity>lambdaQuery()
                .eq(RuntimeWorkflowDefinitionEntity::getKeySlug, slug)
                .eq(RuntimeWorkflowDefinitionEntity::getProjectId, projectId)
                .eq(RuntimeWorkflowDefinitionEntity::getProjectCode, projectCode)
                .eq(RuntimeWorkflowDefinitionEntity::getDefinitionAuthority, WorkflowSemanticValues.AUTHORITY_SDK)
                .eq(RuntimeWorkflowDefinitionEntity::getCreationChannel, WorkflowSemanticValues.CHANNEL_SDK_SYNC));
        if (workflow != null && StringUtils.hasText(workflow.getExtraJson())) {
            try {
                var source = json.readTree(workflow.getExtraJson()).path("sdkGraph");
                if ("SDK".equals(source.path("source").asText()) && code.equals(source.path("graphCode").asText())
                        && projectCode.equals(source.path("projectCode").asText())) {
                    return Optional.of(workflow);
                }
            } catch (java.io.IOException invalid) { throw new IllegalArgumentException("Invalid Workflow source metadata", invalid); }
        }
        return Optional.empty();
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Entry> current(List<String> workflowIds) {
        if (workflowIds == null || workflowIds.isEmpty()) return Map.of();
        var ids = workflowIds.stream().filter(StringUtils::hasText).distinct().toList();
        var definitions = batches(ids, workflows::selectBatchIds, RuntimeWorkflowDefinitionEntity::getId);
        var active = batches(ids, versions::listActiveByWorkflowIds, RuntimeWorkflowVersionEntity::getWorkflowId);
        var result = new LinkedHashMap<String, Entry>();
        for (String id : ids) {
            var definition = definitions.get(id);
            var version = active.get(id);
            result.put(id, entry(definition, isPublished(version) && "ACTIVE".equalsIgnoreCase(version.getStatus())
                    ? version : null));
        }
        return Collections.unmodifiableMap(result);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Reference, Entry> pinned(List<Reference> references) {
        if (references == null || references.isEmpty()) return Map.of();
        if (references.stream().anyMatch(Objects::isNull)) throw new IllegalArgumentException("Workflow reference is required");
        var ids = references.stream().map(Reference::workflowId).filter(StringUtils::hasText).distinct().toList();
        var versionIds = references.stream().map(Reference::versionId).filter(Objects::nonNull).distinct().toList();
        var definitions = batches(ids, workflows::selectBatchIds, RuntimeWorkflowDefinitionEntity::getId);
        var published = batches(versionIds, versions::selectBatchIds, RuntimeWorkflowVersionEntity::getId);
        var result = new LinkedHashMap<Reference, Entry>();
        for (Reference reference : references) {
            var definition = definitions.get(reference.workflowId());
            var version = published.get(reference.versionId());
            boolean belongs = definition != null && version != null && definition.getId().equals(version.getWorkflowId());
            result.put(reference, entry(definition, belongs && isPublished(version) ? version : null));
        }
        return Collections.unmodifiableMap(result);
    }

    private Entry entry(RuntimeWorkflowDefinitionEntity workflow, RuntimeWorkflowVersionEntity version) {
        if (workflow == null) return new Entry(null, null);
        var metadata = new Workflow(workflow.getId(), workflow.getKeySlug(), workflow.getName(), workflow.getDescription(),
                "ACTIVE".equalsIgnoreCase(workflow.getStatus()), workflow.getProjectId(), workflow.getProjectCode(),
                workflow.getDefinitionAuthority());
        var risk = personalRisk(workflow, version);
        var contract = version == null ? null : new Version(version.getId(), version.getVersion(),
                StringUtils.hasText(version.getGraphSpecSnapshotJson()),
                RuntimeWorkflowSchemaResolver.inputSchemaJson(json, null, version),
                RuntimeWorkflowSchemaResolver.outputSchemaJson(json, null, version), httpApiRiskFloor(version),
                businessMethodRiskFloor(version),
                risk.mounted(), risk.readOnly(), knowledgeBaseId(workflow, version));
        return new Entry(metadata, contract);
    }

    // Only a pinned independent QA template identifies a base. Codes and editable definitions are not unique.
    private Long knowledgeBaseId(RuntimeWorkflowDefinitionEntity workflow, RuntimeWorkflowVersionEntity version) {
        if (workflow.getProjectId() != null || workflow.getProjectCode() != null
                || !StringUtils.hasText(version.getSnapshotJson()) || !StringUtils.hasText(version.getGraphSpecSnapshotJson())) {
            return null;
        }
        try {
            JsonNode snapshot = json.readTree(version.getSnapshotJson());
            if (!workflow.getId().equals(snapshot.path("id").textValue())
                    || snapshot.hasNonNull("projectId") || snapshot.hasNonNull("projectCode")
                    || !snapshot.path("extraJson").isTextual()) return null;
            JsonNode extra = json.readTree(snapshot.get("extraJson").textValue());
            if (extra == null || !"KNOWLEDGE_QA".equals(extra.path("source").textValue())) return null;
            String code = extra.path("knowledgeBaseCode").textValue();
            if (!StringUtils.hasText(code)) return null;
            JsonNode graph = json.readTree(version.getGraphSpecSnapshotJson());
            JsonNode nodes = graph.path("nodes");
            if (!nodes.isArray() || nodes.size() != QA_NODES.size()
                    || !"user_input".equals(graph.path("entryNodeId").textValue())) return null;
            var remaining = new LinkedHashMap<>(QA_NODES);
            Long expected = null;
            for (JsonNode node : nodes) {
                String id = node.path("id").textValue();
                String type = remaining.remove(id);
                if (type == null || !type.equals(node.path("type").textValue())) return null;
                if (!"KNOWLEDGE_RETRIEVAL".equals(type)) continue;
                JsonNode config = node.path("config");
                JsonNode codes = config.path("knowledgeBaseCodes");
                JsonNode base = config.path("expectedBaseId");
                if (!codes.isArray() || codes.size() != 1 || !code.equals(codes.get(0).textValue())
                        || config.has("knowledgeBaseCode") || config.has("minScore") || config.has("sdkKnowledgeBindings")
                        || !"REQUIRED".equals(config.path("evidencePolicy").textValue())
                        || !base.isIntegralNumber() || !base.canConvertToLong() || base.longValue() <= 0) return null;
                expected = base.longValue();
            }
            return expected;
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            return null;
        }
    }

    private static final Map<String, String> QA_NODES = Map.of("user_input", "USER_INPUT", "kr", "KNOWLEDGE_RETRIEVAL",
            "answer_llm", "LLM", "answer", "ANSWER", "no_evidence_answer", "ANSWER");

    private RuntimeWorkflowPersonalRisk personalRisk(RuntimeWorkflowDefinitionEntity workflow, RuntimeWorkflowVersionEntity version) {
        if (version == null || workflow.getProjectId() != null || StringUtils.hasText(workflow.getProjectCode()))
            return RuntimeWorkflowPersonalRisk.NOT_APPLICABLE;
        return RuntimeWorkflowPersonalRisk.inspect(version.getGraphSpecSnapshotJson(), versions).forVersion(version.getStatus());
    }

    private String httpApiRiskFloor(RuntimeWorkflowVersionEntity version) {
        if (version == null || !StringUtils.hasText(version.getSnapshotJson())) return null;
        try {
            return "WRITE".equals(json.readTree(version.getSnapshotJson()).path("httpApiRiskFloor").asText()) ? "WRITE" : null;
        } catch (Exception invalid) { throw new IllegalArgumentException("WORKFLOW_PUBLISHED_RISK_INVALID", invalid); }
    }

    private String businessMethodRiskFloor(RuntimeWorkflowVersionEntity version) {
        try {
            var snapshot = StringUtils.hasText(version.getSnapshotJson())
                    ? json.readTree(version.getSnapshotJson()) : json.createObjectNode();
            var floor = snapshot.path("businessMethodRiskFloor");
            if (!floor.isMissingNode() && !floor.isNull()) {
                String value = floor.asText();
                if (!"READ".equals(value) && !"WRITE".equals(value) && !"IRREVERSIBLE".equals(value))
                    throw new IllegalArgumentException("WORKFLOW_PUBLISHED_RISK_INVALID");
                return value;
            }
            // Legacy versions never recorded a trusted business-method floor. Do not silently
            // allow a read-only Agent binding until the Workflow is republished with one.
            if (!StringUtils.hasText(version.getGraphSpecSnapshotJson())) return "WRITE";
            var nodes = json.readTree(version.getGraphSpecSnapshotJson()).path("nodes");
            if (!nodes.isArray()) return "WRITE";
            for (var node : nodes) {
                if (!"TOOL".equals(AgentGraphNodeType.normalize(node.path("type").asText()))) continue;
                String ref = node.path("ref").path("qualifiedName").asText();
                if (!ref.startsWith("http-api:") && !node.path("config").has("httpApiAssetId")) return "WRITE";
            }
            return null;
        } catch (Exception invalid) {
            throw new IllegalArgumentException("WORKFLOW_PUBLISHED_RISK_INVALID", invalid);
        }
    }

    private boolean isPublished(RuntimeWorkflowVersionEntity version) {
        return version != null && ("ACTIVE".equalsIgnoreCase(version.getStatus())
                || "RETIRED".equalsIgnoreCase(version.getStatus()));
    }

    private <K, T> Map<K, T> batches(List<K> ids, Function<List<K>, List<T>> query, Function<T, K> key) {
        var result = new LinkedHashMap<K, T>();
        for (int start = 0; start < ids.size(); start += BATCH_SIZE) {
            for (T value : query.apply(ids.subList(start, Math.min(start + BATCH_SIZE, ids.size())))) {
                result.putIfAbsent(key.apply(value), value);
            }
        }
        return result;
    }
}
