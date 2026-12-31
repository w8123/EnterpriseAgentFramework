package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.GraphSpecToolContract;
import com.enterprise.ai.common.resources.SdkWorkflowResourceAccess;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Execution configuration owned by one immutable Workflow release. */
public record RuntimePublishedWorkflowSnapshot(
        String workflowId,
        Long versionId,
        String graphSpecJson,
        String workflowKind,
        Long projectId,
        String projectCode,
        String defaultModelInstanceId,
        String defaultResourceConfigJson,
        SdkOutput sdkOutput) {

    public record SdkOutput(String workflowCode, JsonNode schema, String contract, Set<String> exits) { }

    private static final ObjectMapper JSON = new ObjectMapper();

    public static RuntimePublishedWorkflowSnapshot read(RuntimeWorkflowVersionEntity version) {
        return read(RuntimeWorkflowPublishedVersionView.fromEntity(version));
    }

    public static RuntimePublishedWorkflowSnapshot read(RuntimeWorkflowPublishedVersionView version) {
        if (version == null || version.getId() == null || version.getId() <= 0
                || version.getWorkflowId() == null || version.getWorkflowId().isBlank()
                || !Set.of("ACTIVE", "RETIRED").contains(String.valueOf(version.getStatus()))) {
            throw invalid("发布版本不存在或状态不可执行");
        }
        try {
            JsonNode snapshot = version.getSnapshotJson() == null ? null : JSON.readTree(version.getSnapshotJson());
            if (snapshot == null || !snapshot.isObject() || !snapshot.has("defaultModelInstanceId")) {
                throw invalid("发布快照缺少执行配置，请重新发布 Workflow");
            }
            String snapshotId = optionalText(snapshot, "id");
            if (!version.getWorkflowId().equals(snapshotId)) {
                throw invalid("发布快照与 Workflow 不匹配");
            }
            Long projectId = null;
            JsonNode project = snapshot.get("projectId");
            if (project != null && !project.isNull()) {
                if (!project.isIntegralNumber() || !project.canConvertToLong() || project.longValue() <= 0) {
                    throw invalid("发布快照的项目范围无效");
                }
                projectId = project.longValue();
            }
            if (WorkflowSemanticValues.AUTHORITY_SDK.equals(optionalText(snapshot, "definitionAuthority"))) {
                requireSdkResourceBindings(JSON.readTree(version.getGraphSpecSnapshotJson()), projectId, optionalText(snapshot, "projectCode"));
            }
            return new RuntimePublishedWorkflowSnapshot(
                    version.getWorkflowId(), version.getId(),
                    GraphSpecToolContract.requirePublishedPins(version.getGraphSpecSnapshotJson(), JSON),
                    optionalText(snapshot, "workflowKind"),
                    projectId, optionalText(snapshot, "projectCode"),
                    optionalText(snapshot, "defaultModelInstanceId"), optionalText(snapshot, "defaultResourceConfigJson"),
                    sdkOutput(snapshot, version.getGraphSpecSnapshotJson()));
        } catch (IllegalArgumentException invalid) {
            throw invalid;
        } catch (Exception invalid) {
            throw invalid("发布快照无法读取，请重新发布 Workflow");
        }
    }

    public static void requireSdkResourceBindings(RuntimeWorkflowDefinitionEntity source, String graph) {
        if (source == null || !WorkflowSemanticValues.AUTHORITY_SDK.equals(source.getDefinitionAuthority())) return;
        try { requireSdkResourceBindings(JSON.readTree(graph), source.getProjectId(), source.getProjectCode()); }
        catch (java.io.IOException malformed) { throw invalid("SDK Workflow GraphSpec 无法读取"); }
    }

    private static void requireSdkResourceBindings(JsonNode graph, Long projectId, String projectCode) {
        for (JsonNode node : graph.path("nodes")) {
            String type = node.path("type").asText();
            JsonNode config = node.path("config");
            if ("KNOWLEDGE_WRITE".equals(type)) throw invalid("SDK 项目仅获授权检索知识");
            if (!"KNOWLEDGE_RETRIEVAL".equals(type)
                    && !SdkWorkflowResourceAccess.requiresModel(type, config)) continue;
            JsonNode access = config.path(SdkWorkflowResourceAccess.FIELD);
            if (projectId == null || projectCode == null || access.path("projectId").asLong(-1) != projectId
                    || !projectCode.equals(access.path("projectCode").asText()) || !access.path("bindings").isArray()
                    || access.path("bindings").isEmpty()) {
                throw invalid("SDK Workflow 资源缺少项目授权绑定，请重新登记并发布");
            }
            if ("KNOWLEDGE_RETRIEVAL".equals(type)) {
                requireSdkRetrievalBindings(config, access.path("bindings"), projectCode);
            }
        }
    }

    private static void requireSdkRetrievalBindings(JsonNode config, JsonNode bindings, String projectCode) {
        JsonNode codes = config.path("knowledgeBaseCodes");
        JsonNode bases = config.path("sdkKnowledgeBindings");
        if (!codes.isArray() || codes.isEmpty() || !bases.isArray() || codes.size() != bases.size()) {
            throw invalid("SDK 检索节点缺少知识库绑定，请重新登记并发布");
        }
        for (int i = 0; i < codes.size(); i++) {
            JsonNode base = bases.get(i);
            if (!projectCode.equals(base.path("projectCode").textValue())
                    || !codes.get(i).isTextual() || !codes.get(i).equals(base.path("code"))
                    || base.path("baseId").asLong(-1) <= 0
                    || !hasBinding(bindings, "KNOWLEDGE", base.path("baseId").asText(), base.path("workspaceId").textValue())) {
                throw invalid("SDK 检索节点与知识库授权不匹配，请重新登记并发布");
            }
        }
        // A rewrite must not fall back to the caller's model when the release only pinned a knowledge base.
        if (config.path("queryRewriteEnabled").asBoolean(false)) {
            String model = config.path("queryRewriteModelInstanceId").textValue();
            if (model == null || model.isBlank() || !hasBinding(bindings, "MODEL", model, null)) {
                throw invalid("SDK 查询改写缺少匹配的模型授权，请重新登记并发布");
            }
        }
    }

    private static boolean hasBinding(JsonNode bindings, String kind, String target, String workspace) {
        for (JsonNode pin : bindings) {
            if (kind.equals(pin.path("kind").textValue()) && target.equals(pin.path("target").textValue())
                    && !pin.path("alias").asText("").isBlank()
                    && java.util.Objects.equals(workspace, pin.path("workspaceId").textValue())) return true;
        }
        return false;
    }

    private static SdkOutput sdkOutput(JsonNode snapshot, String graph) throws Exception {
        if (!WorkflowSemanticValues.AUTHORITY_SDK.equals(optionalText(snapshot, "definitionAuthority"))
                || !WorkflowSemanticValues.CHANNEL_SDK_SYNC.equals(optionalText(snapshot, "creationChannel"))) return null;
        String raw = optionalText(snapshot, "outputSchemaJson");
        if (raw == null) return null;
        JsonNode schema = requireSdkOutputSchema(raw);
        if (schema == null) return null;
        String extra = optionalText(snapshot, "extraJson");
        JsonNode source = extra == null ? null : JSON.readTree(extra).path("sdkGraph");
        if (source == null || !"SDK".equals(source.path("source").asText())
                || !source.path("projectCode").equals(snapshot.path("projectCode"))) throw invalid("SDK Workflow 来源无效");
        String code = optionalText(source, "graphCode");
        if (code == null) throw invalid("SDK Workflow 缺少来源编码");
        Set<String> exits = new java.util.LinkedHashSet<>();
        for (JsonNode id : JSON.readTree(graph).path("exitNodeIds")) {
            if (id.isTextual()) exits.add(id.asText());
        }
        byte[] canonical = JSON.writer(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                .writeValueAsBytes(JSON.convertValue(schema, Map.class));
        String contract = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                java.security.MessageDigest.getInstance("SHA-256").digest(canonical));
        return new SdkOutput(code, schema, contract, Set.copyOf(exits));
    }

    static JsonNode requireSdkOutputSchema(String raw) {
        if (raw == null || raw.isBlank()) return null;
        JsonNode schema;
        try { schema = JSON.readTree(raw); }
        catch (com.fasterxml.jackson.core.JsonProcessingException malformed) { throw invalid("SDK Workflow 输出契约不是 JSON"); }
        if (schema != null && schema.isObject() && schema.isEmpty()) return null;
        if (schema == null || !schema.isObject() || !schema.hasNonNull("type"))
            throw invalid("SDK Workflow 输出契约无效");
        boolean voidOutput = "null".equals(schema.path("type").asText()) && schema.size() == 1;
        if (!voidOutput && com.enterprise.ai.common.capability.HttpApiJsonBinding.unsupportedReason(schema) != null)
            throw invalid("SDK Workflow 输出契约不受支持");
        return schema;
    }

    /** An explicit null default also overrides caller-supplied model routing fields. */
    public Map<String, Object> executionInput(Map<String, Object> businessInput) {
        Map<String, Object> input = new LinkedHashMap<>(businessInput == null ? Map.of() : businessInput);
        // Studio parameter mappings use params.*. Published external callers such as MCP
        // supply schema fields at the root; expose the same business values under params
        // without changing existing root mappings or an explicit Agent-supplied params map.
        if (!input.containsKey("params")) {
            Map<String, Object> parameters = new LinkedHashMap<>(input);
            parameters.remove("workflowDefaultModelInstanceId");
            input.put("params", parameters);
        }
        input.put("workflowDefaultModelInstanceId", defaultModelInstanceId);
        if (workflowId != null && !workflowId.isBlank()) {
            input.putIfAbsent("workflowId", workflowId);
        }
        if (projectCode != null && !projectCode.isBlank()) {
            input.put("__workflowProjectCode", projectCode);
        }
        return input;
    }

    public RuntimeWorkflowDefinitionEntity validationDefinition() {
        var definition = new RuntimeWorkflowDefinitionEntity();
        definition.setId(workflowId);
        definition.setProjectId(projectId);
        definition.setProjectCode(projectCode);
        definition.setWorkflowKind(workflowKind);
        definition.setGraphSpecJson(graphSpecJson);
        definition.setDefaultModelInstanceId(defaultModelInstanceId);
        definition.setDefaultResourceConfigJson(defaultResourceConfigJson);
        return definition;
    }

    private static String optionalText(JsonNode snapshot, String field) {
        JsonNode value = snapshot.get(field);
        if (value == null || value.isNull()) return null;
        if (!value.isTextual()) throw invalid("发布快照字段类型无效: " + field);
        return value.asText().isBlank() ? null : value.asText().trim();
    }

    private static IllegalArgumentException invalid(String detail) {
        return new IllegalArgumentException("PUBLISHED_WORKFLOW_SNAPSHOT_INVALID: " + detail);
    }
}
