package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.BusinessReadBinding;
import com.enterprise.ai.runtime.execution.business.RuntimeBusinessReadService;
import com.enterprise.ai.runtime.execution.market.MarketBinding;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketExecution;
import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.agent.graph.GraphSpecSop;
import com.enterprise.ai.runtime.prompt.RuntimePromptReferences;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityDescriptor;
import com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.firstText;
import static com.enterprise.ai.runtime.workflow.RuntimeWorkflowValidationSupport.text;

@Service
public class RuntimeWorkflowReleaseValidationService {
    @org.springframework.beans.factory.annotation.Autowired
    private RuntimeBusinessReadService businessReads;
    @Autowired
    private RuntimeWorkflowVersionMapper versions;

    private final ObjectMapper objectMapper;
    private final RuntimeControlCatalogClient controlCatalogClient;
    private final RuntimeWorkflowNodeCapabilityRegistry nodeCapabilityRegistry;
    private final RuntimeWorkflowGraphValidator graphValidator = new RuntimeWorkflowGraphValidator();
    private final RuntimeWorkflowInteractionValidator interactionValidator = new RuntimeWorkflowInteractionValidator();
    private final RuntimeWorkflowNodeConfigValidator nodeConfigValidator = new RuntimeWorkflowNodeConfigValidator();
    @Autowired
    private com.enterprise.ai.runtime.client.ResourceUseClient resourceUse;
    @Autowired(required = false)
    private RuntimeMarketExecution market;
    private final RuntimeWorkflowResourceValidator resourceValidator;

    public RuntimeWorkflowReleaseValidationService(
            RuntimeControlCatalogClient controlCatalogClient,
            ObjectMapper objectMapper,
            RuntimeWorkflowNodeCapabilityRegistry nodeCapabilityRegistry,
            RuntimeWorkflowResourceBindingService resourceBindingService) {
        this.objectMapper = objectMapper;
        this.controlCatalogClient = controlCatalogClient;
        this.nodeCapabilityRegistry = java.util.Objects.requireNonNull(nodeCapabilityRegistry);
        this.resourceValidator = new RuntimeWorkflowResourceValidator(controlCatalogClient,
                java.util.Objects.requireNonNull(resourceBindingService));
    }

    @Autowired(required=false)
    private com.enterprise.ai.runtime.client.model.RuntimeModelCatalogClient modelCatalog;

    private RuntimePublishedWorkflowSnapshotQuery publishedSnapshots;
    private com.enterprise.ai.runtime.sandbox.SandboxConsumerService sandboxConsumerService;
    @Autowired(required = false)
    private com.enterprise.ai.runtime.managed.ManagedExecutionService managedExecutions;

    @Autowired(required = false)
    public void setPublishedSnapshots(RuntimePublishedWorkflowSnapshotQuery publishedSnapshots) {
        this.publishedSnapshots = publishedSnapshots;
    }

    @Autowired(required = false)
    public void setSandboxConsumerService(com.enterprise.ai.runtime.sandbox.SandboxConsumerService sandboxConsumerService) {
        this.sandboxConsumerService = sandboxConsumerService;
    }

    private static final java.util.Set<String> SUB_WORKFLOW_FORBIDDEN_CHILD_TYPES =
            java.util.Set.of("HUMAN_APPROVAL", "PAGE_ACTION", "SUB_WORKFLOW");

    /** A pinned child must belong to the same project. Only allowPause permits human interaction, never page actions. */
    private void validatePinnedSubWorkflow(RuntimeWorkflowDefinitionEntity workflow, GraphSpec.Node node,
                                           String workflowId, Long versionId,
                                           RuntimeWorkflowReleaseValidationResult.Builder report) {
        if (publishedSnapshots == null) {
            report.warn("GRAPH_SUB_WORKFLOW_UNVERIFIED", node.getId(), "无法在发布时检查子流程版本");
            return;
        }
        RuntimePublishedWorkflowSnapshot snapshot;
        try {
            snapshot = publishedSnapshots.resolve(workflowId, versionId);
        } catch (RuntimeException ex) {
            report.error("GRAPH_SUB_WORKFLOW_NOT_FOUND", node.getId(), "子流程的发布版本不存在或已不可用，请重新选择");
            return;
        }
        if (!java.util.Objects.equals(workflow.getProjectCode(), snapshot.projectCode())) {
            report.error("GRAPH_SUB_WORKFLOW_PROJECT_MISMATCH", node.getId(), "子流程必须属于同一个项目");
        }
        Map<String, Object> subConfig = node.configOrEmpty();
        boolean allowPause = Boolean.TRUE.equals(subConfig.get("allowPause"))
                || "true".equalsIgnoreCase(text(subConfig.get("allowPause")));
        try {
            GraphSpec child = objectMapper.readValue(snapshot.graphSpecJson(), GraphSpec.class);
            if (RuntimeBusinessWorkflowPolicy.mounted(child) && (allowPause
                    || !RuntimeBusinessWorkflowPolicy.readOnly(child)
                    || workflow.getProjectId() != null || StringUtils.hasText(workflow.getProjectCode())
                    || workflow.getGraphSpecJson() == null
                    || !RuntimeBusinessWorkflowPolicy.localParent(workflow.getGraphSpecJson()))) {
                report.error("GRAPH_SUB_WORKFLOW_EGRESS_DENIED", node.getId(), "挂载业务来源的子流程只能由无外发和暂停操作的独立父流程引用");
                return;
            }
            for (GraphSpec.Node childNode : child.getNodes() == null ? java.util.List.<GraphSpec.Node>of() : child.getNodes()) {
                String childType = AgentGraphNodeType.normalize(childNode.getType());
                if (childNode.unsupportedConfigField() != null) {
                    report.error("GRAPH_SUB_WORKFLOW_CHILD_UNSUPPORTED", node.getId(),
                            "子流程节点配置不受支持，请更新子流程：" + childNode.getId());
                    return;
                }
                if ("PAGE_ACTION".equals(childType)) {
                    report.error("GRAPH_SUB_WORKFLOW_CHILD_UNSUPPORTED", node.getId(),
                            "子流程里不能有页面动作节点：" + childNode.getId());
                    return;
                }
                if (allowPause) {
                    continue;
                }
                boolean blockingInteraction = "INTERACTION".equals(childType)
                        && com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionType
                        .resolve(childNode.configOrEmpty()).blocking();
                if (SUB_WORKFLOW_FORBIDDEN_CHILD_TYPES.contains(childType) || blockingInteraction) {
                    report.error("GRAPH_SUB_WORKFLOW_CHILD_UNSUPPORTED", node.getId(),
                            "子流程里不能有人工审批、页面动作、交互暂停或再嵌套子流程（如需在子流程暂停恢复请开启 allowPause）：" + childNode.getId());
                    return;
                }
            }
        } catch (Exception ex) {
            report.error("GRAPH_SUB_WORKFLOW_NOT_FOUND", node.getId(), "子流程的发布版本无法读取");
        }
    }

    private void validateApplicationResource(RuntimeWorkflowDefinitionEntity workflow, GraphSpec.Node node, String type,
                                             RuntimeWorkflowReleaseValidationResult.Builder report) {
        if (BusinessReadBinding.present(node)) {
            try {
                if (workflow == null || workflow.getProjectId() != null || StringUtils.hasText(workflow.getProjectCode())
                        || "SDK".equals(workflow.getDefinitionAuthority()) || businessReads == null) {
                    throw new IllegalArgumentException();
                }
                businessReads.verify(workflow.getId(), node);
            } catch (RuntimeException error) {
                report.error("WORKFLOW_BUSINESS_READ_DENIED", node.getId(), "请核对独立流程、业务系统授权与只读版本");
            }
            return;
        }
        if ("HTTP_REQUEST".equals(type) && MarketBinding.present(node.getConfig())) {
            try {
                if (market == null || workflow == null || workflow.getProjectId() != null
                        || StringUtils.hasText(workflow.getProjectCode()) || "SDK".equals(workflow.getDefinitionAuthority())) {
                    throw new IllegalArgumentException("请选择独立工作流");
                }
                market.requireWorkflow(workflow.getId(), node.getConfig());
            } catch (RuntimeException denied) {
                report.error("WORKFLOW_MARKET_OPERATION_DENIED", node.getId(), "请核对市场连接、应用授权、修订和参数映射");
            }
            return;
        }
        if (workflow == null || workflow.getProjectId() != null || StringUtils.hasText(workflow.getProjectCode())
                || resourceUse == null) return;
        try {
            if ("KNOWLEDGE_RETRIEVAL".equals(type)) {
                var config = node.configOrEmpty();
                if (config.get("expectedBaseId") == null || config.containsKey("sdkKnowledgeBindings")) {
                    throw new IllegalArgumentException("请选择有授权的知识库");
                }
                resourceUse.require("WORKFLOW", workflow.getId(), "KNOWLEDGE", String.valueOf(config.get("expectedBaseId")));
            } else if ("SUB_WORKFLOW".equals(type)) {
                var config = node.configOrEmpty();
                resourceUse.require("WORKFLOW", workflow.getId(), "WORKFLOW", text(config.get("workflowId")));
            } else if ("KNOWLEDGE_WRITE".equals(type) || "PAGE_ACTION".equals(type) || "TOOL".equals(type)
                    || "HTTP_REQUEST".equals(type)) {
                throw new IllegalArgumentException("独立工作流不能使用未授权的业务操作或网络出口");
            } else {
                if (!Set.of("LLM", "INTENT_CLASSIFIER", "PARAMETER_EXTRACT", "SKILL").contains(type)) return;
                var config = node.configOrEmpty();
                String model = text(config.get("modelInstanceId"));
                if (!StringUtils.hasText(model)) model = workflow.getDefaultModelInstanceId();
                if (StringUtils.hasText(model)) resourceUse.require("WORKFLOW", workflow.getId(), "MODEL", model);
            }
        } catch (RuntimeException denied) {
            report.error("WORKFLOW_RESOURCE_DENIED", node.getId(), "未获资源使用授权或当前无法核验");
        }
    }

    public RuntimeWorkflowReleaseValidationResult validate(RuntimeWorkflowDefinitionEntity workflow) {
        RuntimeWorkflowReleaseValidationResult.Builder report = RuntimeWorkflowReleaseValidationResult.builder();
        if (workflow == null) {
            report.error("WORKFLOW_NOT_FOUND", null, "Workflow does not exist");
            return report.build();
        }
        Set<String> boundPageKeys = resourceValidator.validateResourceBindings(workflow, report);
        GraphSpec graph = readGraph(workflow.getGraphSpecJson(), report);
        if (graph == null) {
            return report.build();
        }
        validateGraph(workflow, graph, boundPageKeys, report);
        validateWorkflowKindContract(workflow, graph, report);
        validateTrustedPageDraft(workflow, graph, workflow.getGraphSpecJson(), report);
        return report.build();
    }

    public RuntimeWorkflowReleaseValidationResult validateProposed(RuntimeWorkflowDefinitionEntity workflow,
                                                                  GraphSpec graphSpec) {
        RuntimeWorkflowReleaseValidationResult.Builder report = RuntimeWorkflowReleaseValidationResult.builder();
        if (workflow == null) {
            report.error("WORKFLOW_NOT_FOUND", null, "Workflow does not exist");
            return report.build();
        }
        Set<String> boundPageKeys = resourceValidator.validateResourceBindings(workflow, report);
        if (graphSpec == null) {
            report.error("GRAPH_SPEC_MISSING", null, "GraphSpec is required");
            return report.build();
        }
        validateGraph(workflow, graphSpec, boundPageKeys, report);
        validateWorkflowKindContract(workflow, graphSpec, report);
        try {
            validateTrustedPageDraft(workflow, graphSpec, objectMapper.writeValueAsString(graphSpec), report);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            report.error("PAGE_DRAFT_GRAPH_INVALID", null, "受信页面草稿无法序列化");
        }
        return report.build();
    }

    private void validateTrustedPageDraft(RuntimeWorkflowDefinitionEntity workflow, GraphSpec graph, String graphJson,
                                          RuntimeWorkflowReleaseValidationResult.Builder report) {
        if (graph.getEnv() == null || !graph.getEnv().containsKey("reachaiTrustedPageDraft")) return;
        if (!Boolean.TRUE.equals(graph.getEnv().get("reachaiTrustedPageDraft"))) {
            report.error("PAGE_DRAFT_MARKER_INVALID", null, "受信页面草稿标记必须为布尔 true"); return;
        }
        try {
            String workflowId = StringUtils.hasText(workflow.getId()) ? workflow.getId() : "preview";
            var target = new RuntimeTrustedWorkflowTarget.Snapshot(
                    RuntimeWorkflowExecutionView.builder().id(workflowId).projectCode(workflow.getProjectCode()).build(),
                    RuntimeWorkflowPublishedVersionView.builder().id(1L).workflowId(workflowId).version("validation")
                            .status("ACTIVE").graphSpecSnapshotJson(graphJson).build());
            var guard = new TrustedPageActionWorkflowGuard();
            var candidate = guard.candidate(target).orElseThrow();
            var approved = controlCatalogClient.resolvePageEffect(new RuntimeControlCatalogClient.TrustedPageEffectRequest(
                    candidate.projectCode(), candidate.pageKey(), candidate.actionKey()));
            if (approved == null) throw new IllegalArgumentException("review unavailable");
            String schema = approved.inputSchema() instanceof String s ? s : objectMapper.writeValueAsString(approved.inputSchema());
            var declaration = new TrustedPageActionWorkflowGuard.TrustedActionDeclaration(
                    approved.approvalId(), approved.revision(), approved.pageId(), approved.actionId(), approved.projectCode(),
                    approved.pageKey(), approved.actionKey(), approved.effect(), approved.catalogHash(), approved.implementationVersion(),
                    approved.targetAlias(), approved.actionTitle(), approved.actionDescription(), approved.routePattern(), schema,
                    approved.fieldLabels(), approved.active());
            if (guard.pin(target, declaration).isEmpty()) throw new IllegalArgumentException("reviewed contract mismatch");
        } catch (Exception unavailableOrInvalid) {
            report.error("PAGE_DRAFT_REVIEW_INVALID", null, "页面动作审核不可用或与受信草稿不匹配，请重新审核并检查图结构");
        }
    }

    /**
     * Workflow-kind constraints stay beside Runtime release validation so a
     * GraphSpec accepted through AI Coding cannot be rejected later by Studio
     * for a rule that was never exposed by the public contract.
     */
    private void validateWorkflowKindContract(
            RuntimeWorkflowDefinitionEntity workflow,
            GraphSpec graph,
            RuntimeWorkflowReleaseValidationResult.Builder report) {
        if (workflow != null
                && WorkflowSemanticValues.KIND_PAGE_ASSISTANT.equals(workflow.getWorkflowKind())) {
            RuntimeWorkflowInputContract.validatePageAssistant(graph, report);
        }
    }

    public GraphSpec readGraph(String graphSpecJson, RuntimeWorkflowReleaseValidationResult.Builder report) {
        if (!StringUtils.hasText(graphSpecJson)) {
            report.error("GRAPH_SPEC_MISSING", null, "Workflow publishing requires GraphSpec");
            return null;
        }
        try {
            GraphSpec graph = objectMapper.readValue(graphSpecJson, GraphSpec.class);
            if (graph == null) {
                report.error("GRAPH_SPEC_INVALID", null, "GraphSpec JSON must be an object");
                return null;
            }
            return graph;
        } catch (Exception ex) {
            report.error("GRAPH_SPEC_INVALID", null, "GraphSpec JSON is invalid: " + ex.getMessage());
            return null;
        }
    }

    private void validateGraph(RuntimeWorkflowDefinitionEntity workflow,
                               GraphSpec graph,
                               Set<String> boundPageKeys,
                               RuntimeWorkflowReleaseValidationResult.Builder report) {
        if (!Integer.valueOf(2).equals(graph.getSchemaVersion())) {
            report.error("GRAPH_SCHEMA_VERSION_INVALID", null, "GraphSpec schemaVersion must be 2");
        }
        nodeConfigValidator.validateConversationVariables(graph.getConversationVariables(), report);
        if (RuntimeBusinessWorkflowPolicy.mounted(graph) && !RuntimeBusinessWorkflowPolicy.readOnly(graph)) {
            report.error("WORKFLOW_BUSINESS_EGRESS_DENIED", null, "跨系统只读流程仅支持本地数据处理与已授权的业务查询");
        }
        List<GraphSpec.Node> nodes = graph.getNodes() == null ? List.of() : graph.getNodes();
        if (versions != null && workflow != null && workflow.getProjectId() == null
                && !StringUtils.hasText(workflow.getProjectCode()) && nodes.stream().anyMatch(n ->
                n != null && "SUB_WORKFLOW".equals(AgentGraphNodeType.normalize(n.getType())))) {
            var risk = RuntimeWorkflowPersonalRisk.inspect(objectMapper.valueToTree(graph).toString(), versions);
            if (risk.mounted() && !risk.readOnly()) {
                report.error("GRAPH_SUB_WORKFLOW_EGRESS_DENIED", null, "含业务查询的流程必须核验所有子流程，禁止混合外发或暂停");
            }
        }
        if (nodes.isEmpty()) {
            report.error("GRAPH_NODE_EMPTY", null, "GraphSpec requires at least one node");
            return;
        }
        List<GraphSpec.Edge> edges = graph.getEdges() == null ? List.of() : graph.getEdges();
        Map<String, GraphSpec.Node> byId = new LinkedHashMap<>();
        Map<String, String> outputAliases = new LinkedHashMap<>();
        Map<String, RuntimeControlCatalogClient.PageActionCatalogEntry> pageActionsByNodeId =
                new LinkedHashMap<>();
        // First pass: index all nodes so LOOP body ownership checks see the full graph.
        for (GraphSpec.Node node : nodes) {
            if (node == null || !StringUtils.hasText(node.getId())) {
                report.error("GRAPH_NODE_ID_EMPTY", null, "GraphSpec node id is required");
                continue;
            }
            String nodeId = node.getId().trim();
            if (byId.putIfAbsent(nodeId, node) != null) {
                report.error("GRAPH_DUPLICATE_NODE_ID", nodeId, "Duplicate node id: " + nodeId);
            }
        }
        for (GraphSpec.Node node : byId.values()) {
            String nodeId = node.getId().trim();
            AgentGraphNodeType canonicalType = AgentGraphNodeType.find(node.getType()).orElse(null);
            boolean knownType = canonicalType != null && canonicalType.type().equals(node.getType());
            String type = knownType ? canonicalType.type() : String.valueOf(node.getType());
            String unsupported = node.unsupportedConfigField();
            if (unsupported != null) {
                report.error("GRAPH_NODE_CONFIG_UNSUPPORTED", nodeId,
                        "GraphSpec " + type + " 的 config." + unsupported + " 不受支持或类型错误");
                continue;
            }
            if (node.getConfig() != null && node.getConfig().containsKey(GraphSpecSop.KEY)) {
                try {
                    GraphSpecSop.requirement(node);
                } catch (IllegalArgumentException invalid) {
                    report.error("GRAPH_SOP_REQUIREMENT_INVALID", nodeId, invalid.getMessage());
                }
            }
            validateApplicationResource(workflow, node, type, report);
            RuntimeWorkflowNodeCapabilityDescriptor capability = nodeCapabilityRegistry.find(type).orElse(null);
            boolean runtimeExecutable = capability != null && capability.runtimeExecutable();
            boolean publishable = capability != null
                    && nodeCapabilityRegistry.isPublishable(type, node.getConfig());
            if (!knownType) {
                report.error("GRAPH_NODE_TYPE_UNSUPPORTED", nodeId,
                        "Graph node type must use a canonical value: " + node.getType());
            } else if (canonicalType == AgentGraphNodeType.TOOL
                    && node.getRef() != null
                    && StringUtils.hasText(node.getRef().getKind())
                    && !"TOOL".equals(node.getRef().getKind())) {
                report.error("GRAPH_TOOL_REF_KIND_INVALID", nodeId,
                        "GraphSpec TOOL node ref.kind must be TOOL");
            } else if (!runtimeExecutable) {
                report.error("GRAPH_NODE_RUNTIME_UNSUPPORTED", nodeId,
                        "Graph node type is known but not executable by the current Runtime: " + type);
            } else if (!publishable) {
                String reason = capability == null || !StringUtils.hasText(capability.unavailableReason())
                        ? ("Graph node type is not publishable: " + type)
                        : capability.unavailableReason();
                report.error("GRAPH_NODE_NOT_PUBLISHABLE", nodeId, reason);
                if ("LOOP".equals(type)) {
                    graphValidator.validateLoopNode(node, byId, edges, report);
                    nodeConfigValidator.validateOutputAlias(node, outputAliases, report);
                    nodeConfigValidator.validateRetryPolicy(node, report);
                }
            } else {
                if ("INTENT_CLASSIFIER".equals(type)) {
                    Map<String, Object> config = node.configOrEmpty();
                    nodeConfigValidator.validateIntentClassifier(node, config, edges, report);
                    if (nodeConfigValidator.classifierRequiresModelInstance(config)) {
                        resourceValidator.validateModelInstance(workflow, node, config, report);
                    }
                } else if ("IF_ELSE".equals(type)) {
                    nodeConfigValidator.validateConditionRoutes(node, node.configOrEmpty(), edges, report);
                } else if ("LLM".equals(type)) {
                    Map<String,Object> mediaConfig=node.configOrEmpty();
                    String operation=java.util.Objects.toString(mediaConfig.get("modelOperation"),"");
                    if (!operation.isBlank()) {
                        String id=java.util.Objects.toString(mediaConfig.get("modelInstanceId"),"");
                        String input=java.util.Objects.toString(mediaConfig.get("mediaInput"),"");
                        boolean valid=false;
                        if (modelCatalog!=null && java.util.Set.of("OCR","ASR","TTS").contains(operation)
                                && !id.isBlank() && !input.isBlank() && workflow!=null && StringUtils.hasText(workflow.getProjectCode())) {
                            try {
                                var entries=modelCatalog.listInternal(operation,"ACTIVE").getBody();
                                valid=entries!=null && entries.stream().anyMatch(e->id.equals(e.get("id")) && operation.equals(e.get("modelType"))
                                    && "ACTIVE".equals(e.get("status")) && e.containsKey("projectCode")
                                    && (e.get("projectCode")==null || workflow.getProjectCode().equals(e.get("projectCode"))));
                            } catch (RuntimeException unavailable) { valid=false; }
                        }
                        if (!valid) report.error("GRAPH_MEDIA_INVALID",node.getId(),"请选择本项目或全局启用的匹配模型，并填写输入变量");
                    } else {
                    nodeConfigValidator.validateLlm(node, report);
                    try {
                        new RuntimePromptReferences(controlCatalogClient).llm(
                                workflow.getProjectId(), workflow.getProjectCode() == null ? workflow.getId() : null,
                                node.configOrEmpty());
                    } catch (IllegalArgumentException ex) {
                        report.error("GRAPH_LLM_PROMPT_REFERENCE_INVALID", node.getId(), ex.getMessage());
                    }
                    resourceValidator.validateModelInstance(workflow, node, report);
                    }
                } else if ("PARAMETER_EXTRACT".equals(type)) {
                    Map<String, Object> config = node.configOrEmpty();
                    nodeConfigValidator.validateParameterExtract(node, config, report);
                    if ("llm".equals(config.get("extractMode"))) {
                        resourceValidator.validateModelInstance(workflow, node, config, report);
                    }
                } else if ("TOOL".equals(type)) {
                    if (!BusinessReadBinding.present(node)) nodeConfigValidator.validateToolReference(node, type, report);
                } else if ("INTERACTION".equals(type)) {
                    interactionValidator.validateInteractionNode(node, edges, graph.getExitNodeIds(), report);
                } else if ("HUMAN_APPROVAL".equals(type)) {
                    if ((graph.getExitNodeIds() == null || !graph.getExitNodeIds().contains(nodeId))
                            && !RuntimeWorkflowValidationSupport.hasRouteEdge(edges, nodeId, "approved")) {
                        report.error("GRAPH_APPROVAL_APPROVED_ROUTE_REQUIRED", nodeId, "人工确认需要明确连接批准分支");
                    }
                    if (!RuntimeWorkflowValidationSupport.hasRouteEdge(edges, nodeId, "rejected")) {
                        report.warn("GRAPH_APPROVAL_REJECTED_ROUTE_MISSING", nodeId, "拒绝时流程将在此安全结束");
                    }
                    nodeConfigValidator.validateHumanApproval(node, node.configOrEmpty(), edges, report);
                } else if ("VARIABLE_ASSIGN".equals(type)) {
                    nodeConfigValidator.validateVariableAssign(node, report);
                } else if ("TEMPLATE".equals(type)) {
                    nodeConfigValidator.validateTemplateNode(node, report);
                } else if ("VARIABLE_AGGREGATOR".equals(type)) {
                    nodeConfigValidator.validateVariableAggregator(node, report);
                } else if ("KNOWLEDGE_RETRIEVAL".equals(type)) {
                    nodeConfigValidator.validateKnowledgeRetrieval(node, byId, edges, report);
                } else if ("HTTP_REQUEST".equals(type)) {
                    nodeConfigValidator.validateHttpRequest(node, report);
                } else if ("LOOP".equals(type)) {
                    graphValidator.validateLoopNode(node, byId, edges, report);
                } else if ("PARALLEL".equals(type)) {
                    graphValidator.validateParallelNode(node, byId, edges, graph.getExitNodeIds(), report);
                } else if ("CODE".equals(type)) {
                    nodeConfigValidator.validateCode(node, report);
                    validateCodeSandboxReadiness(workflow, node, report);
                } else if ("SKILL".equals(type)) {
                    nodeConfigValidator.validateSkill(node, report);
                    Map<String, Object> skillConfig = node.configOrEmpty();
                    if ("AI".equalsIgnoreCase(text(skillConfig.get("mode")))) {
                        resourceValidator.validateModelInstance(workflow, node, skillConfig, report);
                    }
                    validateSkillBindingAndSandbox(workflow, node, skillConfig, report);
                } else if ("LIST_OPERATOR".equals(type)) {
                    nodeConfigValidator.validateListOperator(node, report);
                } else if ("FILE_INPUT".equals(type) || "FILE_OUTPUT".equals(type)) {
                    nodeConfigValidator.validateFileNode(node, report);
                } else if ("DOCUMENT_EXTRACT".equals(type)) {
                    nodeConfigValidator.validateDocumentExtract(node, report);
                } else if ("MCP_CALL".equals(type)) {
                    nodeConfigValidator.validateMcpCall(node, report);
                } else if ("KNOWLEDGE_WRITE".equals(type)) {
                    nodeConfigValidator.validateKnowledgeWrite(node, report);
                    report.warn("GRAPH_KNOWLEDGE_WRITE", nodeId, "该节点会写入知识库；发布到员工 MCP 时按写操作处理");
                } else if ("SUB_WORKFLOW".equals(type)) {
                    String[] pin = nodeConfigValidator.validateSubWorkflowReference(node, workflow.getId(), report);
                    if (pin != null) validatePinnedSubWorkflow(workflow, node, pin[0], Long.parseLong(pin[1]), report);
                }
                if ("PAGE_ACTION".equals(type)) {
                    RuntimeControlCatalogClient.PageActionCatalogEntry action =
                            resourceValidator.validatePageActionNode(workflow, node, boundPageKeys, report);
                    if (action != null) {
                        pageActionsByNodeId.put(nodeId, action);
                    }
                }
                nodeConfigValidator.validateOutputAlias(node, outputAliases, report);
                nodeConfigValidator.validateRetryPolicy(node, report);
            }
        }

        for (GraphSpec.Node node : byId.values()) {
            nodeConfigValidator.validateErrorPolicy(node, byId.keySet(), report);
        }
        resourceValidator.validatePageActionOutputReferences(byId, pageActionsByNodeId, report);
        graphValidator.validateUserInputFieldReferences(byId, report);
        graphValidator.validateLoopBodyDualOwnership(byId, report);
        graphValidator.validateImplicitDagFanOut(byId, edges, graph.getExitNodeIds(), report);

        graphValidator.validateBoundariesAndEdges(graph, byId, edges, report);
        try {
            com.enterprise.ai.runtime.execution.kernel.RuntimeSopPlan.validateRequiredPaths(graph);
        } catch (IllegalArgumentException invalid) {
            report.error("GRAPH_SOP_REQUIRED_PATH_INVALID", null, invalid.getMessage());
        }
    }

    private void validateCodeSandboxReadiness(RuntimeWorkflowDefinitionEntity workflow,
                                              GraphSpec.Node node,
                                              RuntimeWorkflowReleaseValidationResult.Builder report) {
        if (com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.isManagedCode(node.getConfig())) {
            var task = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.effectiveCodeConfig(node.getConfig());
            if (managedExecutions == null || workflow == null || !StringUtils.hasText(workflow.getProjectCode())) {
                report.error("GRAPH_MANAGED_DISABLED", node.getId(), "托管任务需要已授权的项目和执行器");
            } else if (com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.validManagedTask(task)) {
                try {
                    managedExecutions.checkWorkflowDelegation(workflow.getProjectCode(), (String) task.get("executorProvider"));
                } catch (com.enterprise.ai.runtime.managed.ManagedExecutionException refused) {
                    report.error("GRAPH_MANAGED_DISABLED", node.getId(), refused.getMessage());
                }
            }
            return;
        }
        if (!com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.isCodeSandboxMode(node.getConfig())) {
            return;
        }
        if (sandboxConsumerService == null) {
            return;
        }
        Map<String, Object> config = node.configOrEmpty();
        String runtime = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                .resolveCodeSandboxRuntime(config.get("language"));
        if (runtime == null) {
            return;
        }
        String envId = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                .normalizeEnvironmentId(config.get("environmentId"));
        String wfId = workflow == null ? null : workflow.getId();
        String source = StringUtils.hasText(wfId)
                ? "workflow/" + wfId.trim().replaceAll("[^a-zA-Z0-9._-]", "_")
                : "workflow/code";
        try {
            sandboxConsumerService.verifyCode(source, envId, runtime);
        } catch (com.enterprise.ai.runtime.sandbox.SandboxAdminException ex) {
            report.error("GRAPH_CODE_SANDBOX_INVALID", node.getId(), ex.getMessage());
        }
    }

    private void validateSkillBindingAndSandbox(RuntimeWorkflowDefinitionEntity workflow,
                                                GraphSpec.Node node,
                                                Map<String, Object> config,
                                                RuntimeWorkflowReleaseValidationResult.Builder report) {
        Long skillId = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.positiveLong(config.get("skillId"));
        Long skillVersionId = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                .positiveLong(config.get("skillVersionId"));
        String mode = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                .normalizeSkillMode(config.get("mode"));
        if (skillId == null || skillVersionId == null || mode == null
                || !com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.SKILL_MODES.contains(mode)) {
            return;
        }
        var snapshot = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.AttestedSkillSnapshot
                .fromMap(config.get(com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.ATTESTED_SNAPSHOT_KEY));
        if (snapshot != null && (!skillId.equals(snapshot.skillId()) || !skillVersionId.equals(snapshot.skillVersionId()))) {
            report.error("GRAPH_SKILL_SNAPSHOT_MISMATCH", node.getId(),
                    "Skill 节点配置的版本与已固定快照不一致，请重新保存草稿");
            return;
        }
        if (snapshot == null) {
            report.error("GRAPH_SKILL_SNAPSHOT_REQUIRED", node.getId(), "请在控制台重新保存并授权 Skill 版本");
            return;
        }
        if ("PROJECT".equalsIgnoreCase(snapshot.visibility())) {
            String wfProject = workflow == null ? null : workflow.getProjectCode();
            if (!StringUtils.hasText(wfProject) || !wfProject.trim().equals(snapshot.projectCode())) {
                report.error("GRAPH_SKILL_PROJECT_MISMATCH", node.getId(),
                        "项目级 Skill 只能用于同一项目的 Workflow：" + snapshot.identity());
                return;
            }
        }
        boolean requiresScriptAuth = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.SKILL_MODE_SCRIPT.equals(mode)
                || snapshot.hasScripts();
        if (requiresScriptAuth && !snapshot.scriptApproved()) {
            report.error("GRAPH_SKILL_SCRIPT_APPROVAL_REQUIRED", node.getId(),
                    "该 Skill 涉及沙箱脚本执行，需由具备 skill:script:approve 权限的人员保存授权");
        }
        com.enterprise.ai.runtime.sandbox.SandboxSkillContract contract;
        try {
            contract = com.enterprise.ai.runtime.sandbox.SandboxSkillContract.parse(snapshot.packageManifestJson());
        } catch (com.enterprise.ai.runtime.sandbox.SandboxAdminException badContract) {
            report.error("GRAPH_SKILL_CONTRACT_INVALID", node.getId(), badContract.getMessage());
            return;
        }
        Set<String> manifestPaths = extractManifestPaths(snapshot.packageManifestJson());
        String envId = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                .normalizeEnvironmentId(config.get("environmentId"));
        if (com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.SKILL_MODE_SCRIPT.equals(mode)) {
            String scriptPath = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                    .normalizeRelativeScriptPath(config.get("scriptPath"));
            if (scriptPath == null) {
                return;
            }
            if (!manifestPaths.isEmpty() && !manifestPaths.contains(scriptPath)) {
                report.error("GRAPH_SKILL_SCRIPT_UNLISTED", node.getId(),
                        "脚本未在 Skill 版本清单中登记：" + scriptPath);
                return;
            }
            com.enterprise.ai.runtime.sandbox.SandboxSkillContract.Entry matched = null;
            for (var entry : contract.entrypoints()) {
                if (scriptPath.equals(com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                        .normalizeRelativeScriptPath(entry.path()))) {
                    matched = entry;
                    break;
                }
            }
            if (!contract.entrypoints().isEmpty() && matched == null) {
                report.error("GRAPH_SKILL_ENTRYPOINT_UNDECLARED", node.getId(),
                        "脚本未在 reachai-sandbox.json entrypoints 中声明：" + scriptPath);
                return;
            }
            if (sandboxConsumerService != null) {
                List<String> steps = matched != null ? matched.steps() : List.of(scriptPath);
                for (String step : steps) {
                    String stepNorm = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                            .normalizeRelativeScriptPath(step);
                    String rt = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                            .resolveRuntimeForScriptPath(stepNorm);
                    if (rt == null) continue;
                    try {
                        sandboxConsumerService.verify(snapshot.identity(), envId, rt, contract.required());
                    } catch (com.enterprise.ai.runtime.sandbox.SandboxAdminException ex) {
                        report.error("GRAPH_SKILL_SANDBOX_INVALID", node.getId(), ex.getMessage());
                        break;
                    }
                }
            }
        } else if (sandboxConsumerService != null && snapshot.hasScripts()) {
            Set<String> runtimes = new java.util.LinkedHashSet<>();
            if (!contract.entrypoints().isEmpty()) {
                for (var entry : contract.entrypoints()) {
                    for (String step : entry.steps()) {
                        String rt = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                                .resolveRuntimeForScriptPath(step);
                        if (rt != null) runtimes.add(rt);
                    }
                }
            } else {
                for (String p : manifestPaths) {
                    String rt = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                            .resolveRuntimeForScriptPath(p);
                    if (rt != null) runtimes.add(rt);
                }
            }
            for (String rt : runtimes) {
                try {
                    sandboxConsumerService.verify(snapshot.identity(), envId, rt, contract.required());
                } catch (com.enterprise.ai.runtime.sandbox.SandboxAdminException ex) {
                    report.error("GRAPH_SKILL_SANDBOX_INVALID", node.getId(), ex.getMessage());
                    break;
                }
            }
        }
    }

    private Set<String> extractManifestPaths(String manifestJson) {
        if (!StringUtils.hasText(manifestJson)) {
            return Set.of();
        }
        try {
            var root = objectMapper.readTree(manifestJson);
            var files = root == null ? null : root.path("files");
            if (files == null || !files.isArray()) {
                return Set.of();
            }
            Set<String> paths = new java.util.LinkedHashSet<>();
            for (var item : files) {
                String p = com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract
                        .normalizeRelativeScriptPath(item.path("path").asText(null));
                if (p != null) {
                    paths.add(p);
                }
            }
            return Set.copyOf(paths);
        } catch (Exception ignored) {
            return Set.of();
        }
    }

}
