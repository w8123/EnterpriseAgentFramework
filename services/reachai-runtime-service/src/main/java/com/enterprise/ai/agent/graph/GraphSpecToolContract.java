package com.enterprise.ai.agent.graph;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.Objects;

/** Same stable reference resolution for execution, publication and impact evidence. */
public final class GraphSpecToolContract {
    private GraphSpecToolContract() { }

    public static String requirePublishedPins(String graphJson, ObjectMapper mapper) {
        try {
            GraphSpec graph = mapper.readValue(graphJson, GraphSpec.class);
            if (graph == null || graph.getNodes() == null) throw new IllegalArgumentException("GraphSpec nodes 缺失");
            for (GraphSpec.Node node : graph.getNodes()) {
                if (node == null) throw new IllegalArgumentException("GraphSpec node 无效");
                String normalizedType = AgentGraphNodeType.normalize(node.getType());
                if ("SKILL".equals(normalizedType)) {
                    Map<String, Object> cfg = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                            .effectiveSkillConfig(node.getConfig());
                    Long skillId = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                            .positiveLong(cfg.get("skillId"));
                    Long versionId = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                            .positiveLong(cfg.get("skillVersionId"));
                    var pin = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.AttestedSkillSnapshot
                            .fromMap(cfg.get(com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.ATTESTED_SNAPSHOT_KEY));
                    if (skillId == null || versionId == null || pin == null
                            || !skillId.equals(pin.skillId()) || !versionId.equals(pin.skillVersionId())) {
                        throw new IllegalArgumentException("SKILL_PUBLISHED_PIN_REQUIRED: 已发布 Workflow 的 Skill 节点缺少受控版本快照");
                    }
                    continue;
                }
                if (!"TOOL".equals(normalizedType)) continue;
                if (BusinessReadBinding.present(node)) {
                    BusinessReadBinding.published(node);
                    continue;
                }
                String hash = node.getRef() == null ? null : node.getRef().getContractHash();
                if (hash == null || !hash.matches("[0-9a-f]{64}")) {
                    throw new IllegalArgumentException("CAPABILITY_PUBLISHED_CONTRACT_REQUIRED: 请重新校验并发布 Workflow");
                }
                var ref = node.getRef();
                String name = resolve(node);
                if (name == null || node.unsupportedConfigField() != null) {
                    throw new IllegalArgumentException("CAPABILITY_PUBLISHED_ASSET_REFERENCE_REQUIRED: 请重新选择源资产并发布 Workflow");
                }
                boolean api = name.startsWith("http-api:");
                if (ref.getAssetId() == null || ref.getAssetId() <= 0
                        || !(api ? "HTTP_API" : "BUSINESS_METHOD").equals(ref.getAssetType())
                        || !api && (ref.getAcceptedRevisionId() == null || ref.getAcceptedRevisionId() <= 0
                        || !validHash(ref.getBusinessContractHash()) || !validHash(ref.getBindingHash()) || !validHash(ref.getExecutionRevision())
                        || ref.getProjectCode() == null || ref.getProjectCode().isBlank())) {
                    throw new IllegalArgumentException("CAPABILITY_PUBLISHED_ASSET_REFERENCE_REQUIRED: 请重新选择源资产并发布 Workflow");
                }
            }
            return graphJson;
        } catch (IllegalArgumentException invalid) { throw invalid; }
        catch (Exception invalid) { throw new IllegalArgumentException("Workflow GraphSpec 无法读取", invalid); }
    }

    public static String requirePublishedPins(String graphJson) {
        return requirePublishedPins(graphJson, new ObjectMapper());
    }

    private static boolean validHash(String value) { return value != null && value.matches("[0-9a-f]{64}"); }

    /** Compare the entire immutable business method binding, including the accepted revision. */
    public static boolean matchesBusinessMethodPin(GraphSpec.Node node, Map<String, Object> definition) {
        var ref = node.getRef();
        return ref != null && "BUSINESS_METHOD".equals(ref.getAssetType()) && definition != null
                && definition.get("assetId") instanceof Number asset && asset.longValue() > 0
                && definition.get("acceptedRevisionId") instanceof Number revision && revision.longValue() > 0
                && Objects.equals(ref.getAssetId(), asset.longValue())
                && Objects.equals(ref.getAcceptedRevisionId(), revision.longValue())
                && ref.getProjectCode() != null && !ref.getProjectCode().isBlank()
                && Objects.equals(ref.getProjectCode(), definition.get("projectCode"))
                && validHash(ref.getBusinessContractHash()) && validHash(ref.getBindingHash())
                && validHash(ref.getExecutionRevision()) && validHash(ref.getContractHash())
                && Objects.equals(ref.getBusinessContractHash(), definition.get("businessContractHash"))
                && Objects.equals(ref.getBindingHash(), definition.get("bindingHash"))
                && Objects.equals(ref.getExecutionRevision(), definition.get("executionRevision"))
                && Objects.equals(ref.getContractHash(), definition.get("contractHash"));
    }

    public static String resolve(GraphSpec.Node node) {
        var ref = node.getRef();
        return ref == null ? null : first(ref.getQualifiedName(), ref.getName());
    }

    private static String first(Object... values) {
        for (Object value : values) {
            if (value instanceof String text && !text.isBlank()) return text.trim();
        }
        return null;
    }
}
