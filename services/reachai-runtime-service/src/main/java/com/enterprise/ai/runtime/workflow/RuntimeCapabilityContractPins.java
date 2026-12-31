package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.BusinessReadBinding;
import com.enterprise.ai.runtime.execution.business.RuntimeBusinessReadService;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.agent.graph.GraphSpecToolContract;
import com.enterprise.ai.agent.graph.GraphSpecSop;
import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.common.resources.SdkAgentDependencies.Method;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;

/** Immutable releases pin the owner-provided execution contract, never a caller-provided hash. */
@Service
public class RuntimeCapabilityContractPins {
    @org.springframework.beans.factory.annotation.Autowired
    private RuntimeBusinessReadService businessReads;

    private final RuntimeCapabilityCatalogClient catalog;
    private final ObjectMapper mapper;
    private final RuntimeWorkflowHttpApiService httpApis;

    public RuntimeCapabilityContractPins(RuntimeCapabilityCatalogClient catalog, ObjectMapper mapper,
                                         RuntimeWorkflowHttpApiService httpApis) {
        this.catalog = catalog;
        this.mapper = mapper;
        this.httpApis = Objects.requireNonNull(httpApis);
    }

    /** Check accepted method sources without persisting HTTP API pins or publishing a version. */
    public void validateBusinessMethodReferences(RuntimeWorkflowDefinitionEntity workflow) {
        GraphSpec graph = parse(workflow.getGraphSpecJson());
        for (GraphSpec.Node node : graph.getNodes()) {
            if (!"TOOL".equals(AgentGraphNodeType.normalize(node.getType()))) continue;
            if (BusinessReadBinding.present(node)) {
                if (workflow.getProjectId() != null || workflow.getProjectCode() != null
                        || "SDK".equals(workflow.getDefinitionAuthority()) || businessReads == null) {
                    throw new IllegalArgumentException("独立工作流来源不可用");
                }
                businessReads.verify(workflow.getId(), node);
                continue;
            }
            String reference = GraphSpecToolContract.resolve(node);
            if (!isHttpApi(node, reference)) resolveBusinessMethod(node, workflow, reference);
        }
    }

    /** Check each declared method with the release rules so the console can identify the blocking node. */
    public List<Method> methodReadiness(RuntimeWorkflowDefinitionEntity workflow) {
        var methods = new ArrayList<Method>();
        for (var node : parse(workflow.getGraphSpecJson()).getNodes()) {
            if (!"TOOL".equals(AgentGraphNodeType.normalize(node.getType()))) continue;
            if (BusinessReadBinding.present(node)) {
                BusinessReadBinding.read(node);
                continue;
            }
            String name = GraphSpecToolContract.resolve(node);
            if (isHttpApi(node, name)) continue;
            String status;
            if (name == null || name.contains(":") && !name.startsWith(workflow.getProjectCode() + ":")) {
                status = "INVALID_REFERENCE";
            } else {
                try {
                    resolveBusinessMethod(node, workflow, name);
                    status = "ACCEPTED";
                } catch (IllegalArgumentException invalid) {
                    status = "NOT_READY";
                } catch (feign.FeignException unavailable) {
                    status = unavailable.status() == 404 ? "NOT_READY" : "UNKNOWN";
                }
            }
            Object revision = node.getConfig() == null ? null : node.getConfig().get("implementationRevision");
            methods.add(new Method(node.getId(), name, status, revision instanceof String value ? value : null));
        }
        return List.copyOf(methods);
    }

    public String pin(String graphJson, RuntimeWorkflowDefinitionEntity workflow) {
        if (workflow == null) throw new IllegalArgumentException("Workflow is required to pin capability contracts");
        GraphSpec graph = parse(graphJson);
        boolean changed = false;
        for (GraphSpec.Node node : graph.getNodes() == null ? List.<GraphSpec.Node>of() : graph.getNodes()) {
            if (!"TOOL".equals(AgentGraphNodeType.normalize(node.getType()))) continue;
            if (BusinessReadBinding.present(node)) {
                if (workflow.getProjectId() != null || workflow.getProjectCode() != null
                        || "SDK".equals(workflow.getDefinitionAuthority()) || businessReads == null) {
                    throw new IllegalArgumentException("独立工作流来源不可用");
                }
                businessReads.publish(workflow.getId(), node);
                changed = true;
                continue;
            }
            String reference = GraphSpecToolContract.resolve(node);
            if (isHttpApi(node, reference)) {
                RuntimeWorkflowHttpApiService.ReleasePin pin = httpApis.pin(node, workflow, reference);
                GraphSpec.CapabilityRef ref = node.getRef() == null ? new GraphSpec.CapabilityRef() : node.getRef();
                Object apiId = node.getConfig() == null ? null : node.getConfig().get("httpApiAssetId");
                if (!(apiId instanceof Number asset) || asset.longValue() <= 0) {
                    throw new IllegalArgumentException("HTTP_API_OWNER_REFERENCE_REQUIRED");
                }
                requireMatchingOwner(ref, "HTTP_API", asset.longValue(), workflow.getProjectCode());
                ref.setKind("TOOL");
                ref.setQualifiedName(reference);
                ref.setDefinitionId(pin.id());
                ref.setContractHash(pin.acceptedContractHash());
                ref.setAssetType("HTTP_API");
                ref.setAssetId(asset.longValue());
                ref.setAcceptedRevisionId(null);
                ref.setBusinessContractHash(null);
                ref.setBindingHash(null);
                ref.setExecutionRevision(null);
                node.setRef(ref);
                changed = true;
                continue;
            }
            Map<String, Object> definition = resolveBusinessMethod(node, workflow, reference);
            GraphSpec.CapabilityRef ref = node.getRef();
            if (ref == null) ref = new GraphSpec.CapabilityRef();
            ref.setKind("TOOL");
            ref.setDefinitionId(null);
            ref.setAssetType("BUSINESS_METHOD");
            ref.setAssetId(((Number) definition.get("assetId")).longValue());
            ref.setAcceptedRevisionId(((Number) definition.get("acceptedRevisionId")).longValue());
            ref.setProjectCode(String.valueOf(definition.get("projectCode")));
            ref.setBusinessContractHash(String.valueOf(definition.get("businessContractHash")));
            ref.setBindingHash(String.valueOf(definition.get("bindingHash")));
            ref.setExecutionRevision(String.valueOf(definition.get("executionRevision")));
            ref.setQualifiedName(String.valueOf(definition.get("qualifiedName")));
            ref.setName(String.valueOf(definition.get("name")));
            ref.setContractHash(String.valueOf(definition.get("contractHash")));
            node.setRef(ref);
            changed = true;
        }
        if (!changed) return graphJson;
        try { return mapper.writeValueAsString(graph); }
        catch (Exception invalid) { throw new IllegalArgumentException("能力契约固定失败", invalid); }
    }

    private Map<String, Object> resolveBusinessMethod(GraphSpec.Node node, RuntimeWorkflowDefinitionEntity workflow,
                                                      String reference) {
        Map<String, Object> definition = requireDefinition(reference);
        if (node.getConfig() != null && node.getConfig().containsKey(GraphSpecSop.KEY)
                && !GraphSpecSop.FIXED.equals(GraphSpecSop.requirement(node))
                && !GraphSpecSop.readOnly(definition.get("sideEffect"))) {
            throw new IllegalArgumentException("GRAPH_SOP_TOOL_FIXED: 非只读业务方法只能固定执行");
        }
        Object revision = node.getConfig() == null ? null : node.getConfig().get("implementationRevision");
        if (revision != null && !revision.equals(definition.get("implementationRevision"))) {
            throw new IllegalArgumentException("BUSINESS_METHOD_IMPLEMENTATION_REVISION_MISMATCH");
        }
        if (!Objects.equals(workflow.getProjectCode(), definition.get("projectCode"))
                || !Objects.equals(workflow.getProjectId(), ((Number) definition.get("projectId")).longValue())) {
            throw new IllegalArgumentException("BUSINESS_METHOD_WORKFLOW_PROJECT_MISMATCH");
        }
        if (node.getRef() != null) {
            requireMatchingOwner(node.getRef(), "BUSINESS_METHOD", ((Number) definition.get("assetId")).longValue(),
                    String.valueOf(definition.get("projectCode")));
        }
        return definition;
    }

    private static void requireMatchingOwner(GraphSpec.CapabilityRef ref, String assetType, Long assetId, String projectCode) {
        if (ref.getAssetType() != null && !assetType.equals(ref.getAssetType())
                || ref.getAssetId() != null && !assetId.equals(ref.getAssetId())
                || ref.getProjectCode() != null && projectCode != null && !projectCode.equals(ref.getProjectCode())) {
            throw new IllegalArgumentException("WORKFLOW_ASSET_REFERENCE_MISMATCH");
        }
    }

    public void validatePinned(String graphJson) {
        GraphSpec graph = parse(graphJson);
        for (GraphSpec.Node node : graph.getNodes() == null ? List.<GraphSpec.Node>of() : graph.getNodes()) {
            if (!"TOOL".equals(AgentGraphNodeType.normalize(node.getType()))) continue;
            if (BusinessReadBinding.present(node)) {
                BusinessReadBinding.published(node);
                continue;
            }
            if (isHttpApi(node, GraphSpecToolContract.resolve(node))) {
                httpApis.validatePinned(node);
                continue;
            }
            assertBusinessMethodPin(node, requireDefinition(GraphSpecToolContract.resolve(node)));
        }
    }

    private void assertBusinessMethodPin(GraphSpec.Node node, Map<String, Object> definition) {
        if (!GraphSpecToolContract.matchesBusinessMethodPin(node, definition)) {
            throw new IllegalArgumentException("已发布能力契约不再匹配，请校验并重新发布 Workflow");
        }
    }

    /** Derive the side effect from the accepted release, never from author-editable graph config. */
    public Map<String,RuntimeWorkflowRehearsal.Contract> reviewContracts(String graphJson) {
        var result = new java.util.TreeMap<String,RuntimeWorkflowRehearsal.Contract>();
        for (var node : parse(graphJson).getNodes()) {
            if (!"TOOL".equals(AgentGraphNodeType.normalize(node.getType()))) continue;
            var ref = GraphSpecToolContract.resolve(node);
            RuntimeWorkflowRehearsal.Contract contract;
            if (BusinessReadBinding.present(node)) {
                BusinessReadBinding.published(node);
                contract = new RuntimeWorkflowRehearsal.Contract("READ", null);
            } else if (isHttpApi(node, ref)) {
                contract = httpApis.reviewContract(node);
            } else {
                var definition = requireDefinition(ref);
                assertBusinessMethodPin(node, definition);
                String effect = String.valueOf(definition.get("sideEffect")).toUpperCase(java.util.Locale.ROOT);
                if (!List.of("READ", "NONE", "READ_ONLY", "IDEMPOTENT_WRITE", "WRITE", "IRREVERSIBLE").contains(effect)) {
                    throw new IllegalArgumentException("未确认能力的读写类型，无法开展改进评测");
                }
                contract = new RuntimeWorkflowRehearsal.Contract(effect, null);
            }
            if (result.put(node.getId(), contract) != null) throw new IllegalArgumentException("工具节点标识重复");
        }
        return result;
    }

    /** Owner declarations are trusted only while every published business-method pin still matches. */
    public String businessMethodRiskFloor(String graphJson) {
        boolean found = false;
        boolean write = false;
        boolean irreversible = false;
        GraphSpec graph = parse(graphJson);
        for (GraphSpec.Node node : graph.getNodes()) {
            if (node == null) throw new IllegalArgumentException("WORKFLOW_NODE_INVALID");
            if (!"TOOL".equals(AgentGraphNodeType.normalize(node.getType()))) continue;
            if (BusinessReadBinding.present(node)) {
                BusinessReadBinding.published(node);
                found = true;
                continue;
            }
            String reference = GraphSpecToolContract.resolve(node);
            if (isHttpApi(node, reference)) continue;
            Map<String, Object> definition = requireDefinition(reference);
            assertBusinessMethodPin(node, definition);
            found = true;
            String sideEffect = String.valueOf(definition.getOrDefault("sideEffect", ""));
            if ("IRREVERSIBLE".equalsIgnoreCase(sideEffect)) irreversible = true;
            else if ("WRITE".equalsIgnoreCase(sideEffect) || "IDEMPOTENT_WRITE".equalsIgnoreCase(sideEffect)) write = true;
            else if (!"READ".equalsIgnoreCase(sideEffect) && !"READ_ONLY".equalsIgnoreCase(sideEffect)
                    && !"NONE".equalsIgnoreCase(sideEffect)) throw new IllegalArgumentException("BUSINESS_METHOD_SIDE_EFFECT_UNKNOWN");
        }
        return !found ? null : irreversible ? "IRREVERSIBLE" : write ? "WRITE" : "READ";
    }

    public void bindPublishedGraph(String graphJson, long versionId) {
        GraphSpec graph = parse(graphJson);
        for (GraphSpec.Node node : graph.getNodes() == null ? List.<GraphSpec.Node>of() : graph.getNodes()) {
            if (!"TOOL".equals(AgentGraphNodeType.normalize(node.getType()))) continue;
            if (BusinessReadBinding.present(node)) {
                BusinessReadBinding.published(node);
                continue;
            }
            if (isHttpApi(node, GraphSpecToolContract.resolve(node))) {
                httpApis.bindVersion(node, versionId);
            }
        }
    }

    /** Only the supported API owner chain contributes this scoped floor; not a platform-wide node risk inference. */
    public String httpApiRiskFloor(String graphJson) {
        GraphSpec graph = parse(graphJson);
        for (GraphSpec.Node node : graph.getNodes()) {
            if ("TOOL".equals(AgentGraphNodeType.normalize(node.getType())) && isHttpApi(node, GraphSpecToolContract.resolve(node))) {
                if ("WRITE".equals(httpApis.publishedRiskFloor(node))) return "WRITE";
            }
        }
        return null;
    }

    private boolean isHttpApi(GraphSpec.Node node, String reference) {
        return reference != null && reference.startsWith("http-api:")
                || node.getConfig() != null && node.getConfig().containsKey("httpApiAssetId");
    }

    private Map<String, Object> requireDefinition(String reference) {
        if (reference == null) throw new IllegalArgumentException("能力引用缺失");
        Map<String, Object> definition = catalog.getToolDefinition(reference);
        if (definition != null && "LEGACY_SCAN_TOOL_RETIRED".equals(definition.get("sourceAvailability"))) {
            throw new IllegalArgumentException("CAPABILITY_LEGACY_SCAN_TOOL_RETIRED: 扫描人工调用投影已退场；请在所属项目 API 目录确认来源/接纳/连接，再在节点“选择 API”重新选择并显式发布；旧草稿和发布引用保持不变。");
        }
        if (definition == null || !Boolean.TRUE.equals(definition.get("enabled"))
                || !"BUSINESS_METHOD".equals(definition.get("assetType"))
                || !(definition.get("assetId") instanceof Number id) || id.longValue() <= 0
                || !(definition.get("acceptedRevisionId") instanceof Number revision) || revision.longValue() <= 0
                || !(definition.get("projectId") instanceof Number project) || project.longValue() <= 0
                || !(definition.get("projectCode") instanceof String code) || code.isBlank()
                || !hash(definition.get("businessContractHash")) || !hash(definition.get("bindingHash"))
                || !hash(definition.get("executionRevision"))
                || !(definition.get("contractHash") instanceof String hash) || !hash.matches("[0-9a-f]{64}")
                || !(definition.get("qualifiedName") instanceof String name) || name.isBlank()
                || !"READY".equals(definition.get("sourceAvailability"))) {
            throw new IllegalArgumentException("能力来源或契约尚未就绪: " + reference);
        }
        return definition;
    }

    private boolean hash(Object value) { return value instanceof String text && text.matches("[0-9a-f]{64}"); }

    private GraphSpec parse(String graphJson) {
        try {
            GraphSpec graph = mapper.readValue(graphJson, GraphSpec.class);
            if (graph == null || graph.getNodes() == null) throw new IllegalArgumentException("GraphSpec nodes 缺失");
            return graph;
        }
        catch (Exception invalid) { throw new IllegalArgumentException("Workflow GraphSpec 无法读取", invalid); }
    }

}
