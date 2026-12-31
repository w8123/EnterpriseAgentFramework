package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.BusinessReadBinding;
import com.enterprise.ai.runtime.execution.business.RuntimeBusinessReadService;
import com.enterprise.ai.runtime.execution.market.MarketBinding;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketExecution;
import com.enterprise.ai.common.resources.SdkResourceBinding;
import com.enterprise.ai.common.resources.SdkWorkflowResourceAccess;
import com.enterprise.ai.runtime.client.control.RuntimeSdkResourceGuard;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.agent.graph.GraphSpecToolContract;
import com.enterprise.ai.runtime.execution.WorkflowSopPolicy;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.prompt.RuntimePromptReferences;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeDocumentParseClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWorkflowFileClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWriteClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeStepExecutionObserver;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.execution.RuntimeHttpApiToolExecutionPort;
import com.enterprise.ai.runtime.execution.RuntimeSubWorkflowPort;
import com.enterprise.ai.runtime.execution.event.RuntimeExecutionEventBridgeSink;
import com.enterprise.ai.runtime.execution.kernel.RuntimeGraphEdgeRouter.NextNodeResolution;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.execution.policy.WorkflowSimulation;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.runtime.execution.kernel.RuntimeNodeObservability.withSteps;

import static com.enterprise.ai.runtime.execution.kernel.RuntimeNodeResults.cancelled;
import static com.enterprise.ai.runtime.execution.kernel.RuntimeNodeResults.failure;

/**
 * Workflow GraphSpec 线性执行器。
 * <p>
 * 取消语义为<strong>节点边界协作式取消</strong>：
 * <ul>
 *   <li>节点前后检查 cancellation；取消后停止后续节点，返回 {@code RUNTIME_GRAPH_CANCELLED}</li>
 *   <li>LLM / TOOL / PAGE_ACTION / 模型分类与参数抽取在同步 Feign 调用前后检查取消；
 *       调用返回后若已取消，丢弃成功结果且不发 public delta</li>
 *   <li>OpenFeign 同步 HTTP（{@code modelServiceClient.chat}、{@code capabilityClient.invokeTool}、
 *       {@code controlClient.executePageBridge}）在现有技术栈下<strong>无法硬中断</strong>进行中的 socket；
 *       8s heartbeat SLA 只描述「发现连接断开并设置取消信号」的时限，不承诺节点内 HTTP 在 8s 内停止</li>
 *   <li>已发生的外部副作用不回滚；取消不得伪装为 TIMEOUT</li>
 * </ul>
 */
public final class RuntimeGraphSpecExecutionEngine {

    private static final int DEFAULT_MAX_STEPS = 256;
    private static final int MAX_CONFIGURABLE_STEPS = 512;
    public static final int DEFAULT_LOOP_EDGE_MAX_TRAVERSALS = 5;
    public static final int HARD_MAX_LOOP_EDGE_TRAVERSALS = 32;
    static final String EDGE_TRAVERSAL_COUNTS_KEY = "__edgeTraversalCounts";
    private static final Set<String> EXECUTABLE_NODE_TYPES = Set.of(
            "USER_INPUT",
            "INTENT_CLASSIFIER",
            "IF_ELSE",
            "ANSWER",
            "LLM",
            "TOOL",
            "PAGE_ACTION",
            "INTERACTION",
            "PARAMETER_EXTRACT",
            "VARIABLE_ASSIGN",
            "TEMPLATE",
            "VARIABLE_AGGREGATOR",
            "KNOWLEDGE_RETRIEVAL",
            "HTTP_REQUEST",
            "LOOP",
            "PARALLEL",
            "CODE",
            "LIST_OPERATOR",
            "FILE_INPUT",
            "FILE_OUTPUT",
            "DOCUMENT_EXTRACT",
            "MCP_CALL",
            "SUB_WORKFLOW",
            "KNOWLEDGE_WRITE",
            "HUMAN_APPROVAL",
            "SKILL");

    private final ObjectMapper objectMapper;
    private RuntimeSdkResourceGuard sdkResourceGuard;
    private final RuntimeNodeValueResolver nodeValueResolver;
    private final RuntimeDeterministicNodeHandlers deterministicNodeHandlers;
    private final RuntimeIoNodeHandlers ioNodeHandlers;
    private final RuntimeMcpClientNodeHandler mcpNodeHandler;
    private final RuntimeModelNodeHandlers modelNodeHandlers;
    private final RuntimeModelUsageTap modelUsage;
    private final RuntimeActionNodeHandlers actionNodeHandlers;
    private final RuntimeLoopNodeHandler loopNodeHandler;
    private final RuntimeParallelNodeHandler parallelNodeHandler;
    private final RuntimeDagFanOutCoordinator dagFanOutCoordinator;
    private final RuntimeSubgraphRunner subgraphRunner;
    private final RuntimeConcurrentNodeRunner concurrentRunner;
    private final RuntimeComputeNodeHandlers computeNodeHandlers;
    private final RuntimeSkillNodeHandler skillNodeHandler;
    private final RuntimeIntegrationNodeHandlers integrationNodeHandlers;
    private final RuntimeNodePolicyExecutor nodePolicyExecutor;
    private final RuntimeNodeHandlerRegistry nodeHandlerRegistry;
    private final GraphSpecCompiler graphSpecCompiler;

    public RuntimeGraphSpecExecutionEngine(ObjectMapper objectMapper,
                                           RuntimeModelServiceClient modelServiceClient,
                                           RuntimeCapabilityCatalogClient capabilityClient,
                                           RuntimeControlCatalogClient controlClient) {
        this(objectMapper, modelServiceClient, capabilityClient, controlClient, null, null, null);
    }

    public RuntimeGraphSpecExecutionEngine(ObjectMapper objectMapper,
                                           RuntimeModelServiceClient modelServiceClient,
                                           RuntimeCapabilityCatalogClient capabilityClient,
                                           RuntimeControlCatalogClient controlClient,
                                           RuntimeKnowledgeRetrievalClient knowledgeClient,
                                           WorkflowHttpClient httpClient) {
        this(objectMapper, modelServiceClient, capabilityClient, controlClient,
                knowledgeClient, httpClient, null);
    }

    public RuntimeGraphSpecExecutionEngine(ObjectMapper objectMapper,
                                           RuntimeModelServiceClient modelServiceClient,
                                           RuntimeCapabilityCatalogClient capabilityClient,
                                           RuntimeControlCatalogClient controlClient,
                                           RuntimeKnowledgeRetrievalClient knowledgeClient,
                                           WorkflowHttpClient httpClient,
                                           RuntimeHttpApiToolExecutionPort httpApis) {
        this.objectMapper = objectMapper;
        this.nodeValueResolver = new RuntimeNodeValueResolver();
        this.deterministicNodeHandlers = new RuntimeDeterministicNodeHandlers(objectMapper, nodeValueResolver);
        this.ioNodeHandlers = new RuntimeIoNodeHandlers(objectMapper, knowledgeClient, httpClient, nodeValueResolver);
        this.mcpNodeHandler = new RuntimeMcpClientNodeHandler(objectMapper, httpClient, nodeValueResolver);
        this.modelUsage = new RuntimeModelUsageTap(modelServiceClient);
        this.ioNodeHandlers.setModelUsage(this.modelUsage);
        this.modelNodeHandlers = new RuntimeModelNodeHandlers(objectMapper, modelUsage, nodeValueResolver,
                new RuntimePromptReferences(controlClient));
        this.actionNodeHandlers = new RuntimeActionNodeHandlers(capabilityClient, controlClient, nodeValueResolver, httpApis);
        this.modelNodeHandlers.setToolExecutor(actionNodeHandlers::executeTool);
        this.concurrentRunner = new RuntimeConcurrentNodeRunner(scopeCarriers(capabilityClient, httpApis));
        this.nodePolicyExecutor = new RuntimeNodePolicyExecutor(
                objectMapper,
                new RuntimeNodeRetryPolicy(ioNodeHandlers),
                concurrentRunner,
                this::executeNode);
        this.subgraphRunner = new RuntimeSubgraphRunner(new RuntimeSubgraphRunner.StepDelegate() {
            @Override
            public RuntimeGraphSpecExecutionResult executeNodeWithPolicies(GraphSpec.Node node,
                                                                           Map<String, Object> context,
                                                                           GraphSpec graph,
                                                                           RuntimeGraphSpecExecutionEventSink eventSink,
                                                                           RuntimeGraphSpecExecutionCancellation cancel,
                                                                           Map<String, GraphSpec.Node> nodesById) {
                return nodePolicyExecutor.executeNodeWithPolicies(
                        node, context, graph, eventSink, cancel, nodesById);
            }

            @Override
            public void rememberNodeOutput(Map<String, Object> context,
                                           GraphSpec.Node node,
                                           RuntimeGraphSpecExecutionResult result) {
                RuntimeNodeOutputRecorder.rememberNodeOutput(context, node, result);
            }

            @Override
            public String forcedNextNodeId(RuntimeGraphSpecExecutionResult result) {
                return RuntimeGraphSpecExecutionEngine.this.forcedNextNodeId(result);
            }

            @Override
            public String resolveNextNodeId(GraphSpec graph, String nodeId, RuntimeGraphSpecExecutionResult result) {
                NextNodeResolution next = RuntimeGraphSpecExecutionEngine.this.resolveNextNode(graph, nodeId, result);
                return next == null ? null : next.nodeId();
            }
        });
        this.loopNodeHandler = new RuntimeLoopNodeHandler(
                nodeValueResolver, subgraphRunner::executeLoopBody, concurrentRunner, deterministicNodeHandlers);
        this.parallelNodeHandler = new RuntimeParallelNodeHandler(
                subgraphRunner::executeParallelBranch, concurrentRunner, nodeValueResolver);
        this.dagFanOutCoordinator = new RuntimeDagFanOutCoordinator(subgraphRunner, concurrentRunner);
        this.computeNodeHandlers = new RuntimeComputeNodeHandlers(objectMapper, nodeValueResolver, deterministicNodeHandlers);
        this.skillNodeHandler = new RuntimeSkillNodeHandler(objectMapper, nodeValueResolver, modelUsage);
        this.integrationNodeHandlers = new RuntimeIntegrationNodeHandlers(nodeValueResolver, objectMapper,
                (childGraph, childRequest, childEntryOverride, childCancel, childIdentity, childEval) ->
                        executeInternal(childGraph, childRequest, childEntryOverride,
                                RuntimeGraphSpecExecutionEventSink.NOOP, childCancel, childIdentity, childEval, false, null, null, null));
        this.graphSpecCompiler = new GraphSpecCompiler(objectMapper);
        this.nodeHandlerRegistry = buildNodeHandlerRegistry();
    }

    private RuntimeNodeHandlerRegistry buildNodeHandlerRegistry() {
        return RuntimeNodeHandlerRegistry.builder()
                .register("USER_INPUT", deterministicNodeHandlers::executeUserInput)
                .register("INTENT_CLASSIFIER", modelNodeHandlers::executeIntentClassifier)
                .register("IF_ELSE", deterministicNodeHandlers::executeCondition)
                .register("PARAMETER_EXTRACT", modelNodeHandlers::executeParameterExtract)
                .register("ANSWER", deterministicNodeHandlers::executeAnswer)
                .register("LLM", modelNodeHandlers::executeLlm)
                .register("TOOL", actionNodeHandlers::executeTool)
                .register("PAGE_ACTION", actionNodeHandlers::executePageAction)
                .register("INTERACTION", actionNodeHandlers::executeInteraction)
                .register("VARIABLE_ASSIGN", deterministicNodeHandlers::executeVariableAssign)
                .register("TEMPLATE", deterministicNodeHandlers::executeTemplate)
                .register("VARIABLE_AGGREGATOR", deterministicNodeHandlers::executeVariableAggregator)
                .register("KNOWLEDGE_RETRIEVAL", ioNodeHandlers::executeKnowledgeRetrieval)
                .register("HTTP_REQUEST", ioNodeHandlers::executeHttpRequest)
                .register("LOOP", loopNodeHandler::executeLoop)
                .register("PARALLEL", parallelNodeHandler::executeParallel)
                .register("CODE", computeNodeHandlers::executeCode)
                .register("LIST_OPERATOR", computeNodeHandlers::executeListOperator)
                .register("FILE_INPUT", computeNodeHandlers::executeFileInput)
                .register("FILE_OUTPUT", integrationNodeHandlers::executeFileOutput)
                .register("DOCUMENT_EXTRACT", computeNodeHandlers::executeDocumentExtract)
                .register("MCP_CALL", mcpNodeHandler::executeMcpCall)
                .register("SUB_WORKFLOW", integrationNodeHandlers::executeSubWorkflow)
                .register("KNOWLEDGE_WRITE", integrationNodeHandlers::executeKnowledgeWrite)
                .register("HUMAN_APPROVAL", actionNodeHandlers::executeHumanApproval)
                .register("SKILL", skillNodeHandler::executeSkill)
                .build(EXECUTABLE_NODE_TYPES);
    }

    private static List<RuntimeConcurrentNodeRunner.ScopeCarrier> scopeCarriers(
            RuntimeCapabilityCatalogClient capabilityClient,
            RuntimeHttpApiToolExecutionPort httpApis) {
        List<RuntimeConcurrentNodeRunner.ScopeCarrier> carriers = new ArrayList<>();
        if (capabilityClient != null) {
            carriers.add(new RuntimeConcurrentNodeRunner.ScopeCarrier() {
                @Override public Object capture() { return capabilityClient.captureThreadScope(); }
                @Override public void install(Object captured) { capabilityClient.installThreadScope(captured); }
                @Override public void clear() { capabilityClient.clearThreadScope(); }
            });
        }
        if (httpApis != null) {
            carriers.add(new RuntimeConcurrentNodeRunner.ScopeCarrier() {
                @Override public Object capture() { return httpApis.captureThreadScope(); }
                @Override public void install(Object captured) { httpApis.installThreadScope(captured); }
                @Override public void clear() { httpApis.clearThreadScope(); }
            });
        }
        return carriers;
    }

    /**
     * Immutable set of node types that currently have a real Runtime handler.
     * Product openness (Studio / publish / AI authoring) is decided by the node capability registry.
     */
    public static Set<String> handledNodeTypes() {
        return EXECUTABLE_NODE_TYPES;
    }

    public static final String TRUSTED_IDENTITY_CONTEXT_KEY = RuntimeTrustedExecutionContexts.IDENTITY_CONTEXT_KEY;

    public RuntimeGraphSpecExecutionResult execute(String graphSpecJson, Map<String, Object> request) {
        return execute(graphSpecJson, request, null,
                RuntimeGraphSpecExecutionEventSink.NOOP, RuntimeGraphSpecExecutionCancellation.none(),
                WorkflowExecutionIdentity.untrustedDebug(), RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult execute(String graphSpecJson,
                                                   Map<String, Object> request,
                                                   WorkflowExecutionIdentity identity) {
        return execute(graphSpecJson, request, null,
                RuntimeGraphSpecExecutionEventSink.NOOP, RuntimeGraphSpecExecutionCancellation.none(),
                identity, RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult execute(String graphSpecJson,
                                                   Map<String, Object> request,
                                                   RuntimeEvalExecutionContext evalContext) {
        return execute(graphSpecJson, request, null,
                RuntimeGraphSpecExecutionEventSink.NOOP, RuntimeGraphSpecExecutionCancellation.none(),
                WorkflowExecutionIdentity.untrustedDebug(), evalContext);
    }

    public RuntimeGraphSpecExecutionResult execute(String graphSpecJson,
                                                   Map<String, Object> request,
                                                   RuntimeGraphSpecExecutionEventSink sink,
                                                   RuntimeGraphSpecExecutionCancellation cancellation) {
        return execute(graphSpecJson, request, null, sink, cancellation,
                WorkflowExecutionIdentity.untrustedDebug(), RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult execute(String graphSpecJson,
                                                   Map<String, Object> request,
                                                   RuntimeGraphSpecExecutionEventSink sink,
                                                   RuntimeGraphSpecExecutionCancellation cancellation,
                                                   WorkflowExecutionIdentity identity) {
        return execute(graphSpecJson, request, null, sink, cancellation, identity,
                RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult execute(String graphSpecJson,
                                                   Map<String, Object> request,
                                                   RuntimeGraphSpecExecutionEventSink sink,
                                                   RuntimeGraphSpecExecutionCancellation cancellation,
                                                   WorkflowExecutionIdentity identity,
                                                   RuntimeEvalExecutionContext evalContext) {
        return execute(graphSpecJson, request, null, sink, cancellation, identity, evalContext, false, null);
    }

    public RuntimeGraphSpecExecutionResult execute(String graphSpecJson,
                                                   Map<String, Object> request,
                                                   RuntimeGraphSpecExecutionEventSink sink,
                                                   RuntimeGraphSpecExecutionCancellation cancellation,
                                                   WorkflowExecutionIdentity identity,
                                                   RuntimeEvalExecutionContext evalContext,
                                                   RuntimeStepExecutionObserver stepObserver) {
        return execute(graphSpecJson, request, null, sink, cancellation, identity, evalContext, false, stepObserver);
    }

    public RuntimeGraphSpecExecutionResult executeFromNode(String graphSpecJson,
                                                           Map<String, Object> request,
                                                           String entryNodeId) {
        return execute(graphSpecJson, request, entryNodeId,
                RuntimeGraphSpecExecutionEventSink.NOOP, RuntimeGraphSpecExecutionCancellation.none(),
                WorkflowExecutionIdentity.untrustedDebug(), RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult executeFromNode(String graphSpecJson,
                                                           Map<String, Object> request,
                                                           String entryNodeId,
                                                           RuntimeGraphSpecExecutionEventSink sink,
                                                           RuntimeGraphSpecExecutionCancellation cancellation) {
        return execute(graphSpecJson, request, entryNodeId, sink, cancellation,
                WorkflowExecutionIdentity.untrustedDebug(), RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult executeFromNode(String graphSpecJson,
                                                           Map<String, Object> request,
                                                           String entryNodeId,
                                                           RuntimeGraphSpecExecutionEventSink sink,
                                                           RuntimeGraphSpecExecutionCancellation cancellation,
                                                           RuntimeEvalExecutionContext evalContext) {
        return execute(graphSpecJson, request, entryNodeId, sink, cancellation,
                WorkflowExecutionIdentity.untrustedDebug(), evalContext);
    }

    public RuntimeGraphSpecExecutionResult executeFromNode(String graphSpecJson,
                                                           Map<String, Object> request,
                                                           String entryNodeId,
                                                           RuntimeGraphSpecExecutionEventSink sink,
                                                           RuntimeGraphSpecExecutionCancellation cancellation,
                                                           WorkflowExecutionIdentity identity) {
        return execute(graphSpecJson, request, entryNodeId, sink, cancellation, identity,
                RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult executeFromNode(String graphSpecJson,
                                                           Map<String, Object> request,
                                                           String entryNodeId,
                                                           RuntimeGraphSpecExecutionEventSink sink,
                                                           RuntimeGraphSpecExecutionCancellation cancellation,
                                                           WorkflowExecutionIdentity identity,
                                                           RuntimeEvalExecutionContext evalContext) {
        return execute(graphSpecJson, request, entryNodeId, sink, cancellation, identity, evalContext, false, null);
    }

    public RuntimeGraphSpecExecutionResult executeFromNode(String graphSpecJson,
                                                           Map<String, Object> request,
                                                           String entryNodeId,
                                                           RuntimeGraphSpecExecutionEventSink sink,
                                                           RuntimeGraphSpecExecutionCancellation cancellation,
                                                           WorkflowExecutionIdentity identity,
                                                           RuntimeEvalExecutionContext evalContext,
                                                           RuntimeStepExecutionObserver stepObserver) {
        return execute(graphSpecJson, request, entryNodeId, sink, cancellation, identity, evalContext, false, stepObserver);
    }

    /**
     * Studio "test this node": runs only {@code nodeId} with the given state and stops, instead of
     * continuing to every downstream node.
     */
    public RuntimeGraphSpecExecutionResult executeSingleNode(String graphSpecJson,
                                                             Map<String, Object> request,
                                                             String nodeId,
                                                             WorkflowExecutionIdentity identity,
                                                             RuntimeEvalExecutionContext evalContext) {
        return execute(graphSpecJson, request, nodeId, RuntimeGraphSpecExecutionEventSink.NOOP,
                RuntimeGraphSpecExecutionCancellation.none(), identity, evalContext, true, null);
    }

    private RuntimeGraphSpecExecutionResult execute(String graphSpecJson,
                                                    Map<String, Object> request,
                                                    String entryOverride,
                                                    RuntimeGraphSpecExecutionEventSink sink,
                                                    RuntimeGraphSpecExecutionCancellation cancellation,
                                                    WorkflowExecutionIdentity identity,
                                                    RuntimeEvalExecutionContext evalContext) {
        return execute(graphSpecJson, request, entryOverride, sink, cancellation, identity, evalContext, false, null);
    }

    private RuntimeGraphSpecExecutionResult execute(String graphSpecJson,
                                                    Map<String, Object> request,
                                                    String entryOverride,
                                                    RuntimeGraphSpecExecutionEventSink sink,
                                                    RuntimeGraphSpecExecutionCancellation cancellation,
                                                    WorkflowExecutionIdentity identity,
                                                    RuntimeEvalExecutionContext evalContext,
                                                    boolean singleNodeOnly,
                                                    RuntimeStepExecutionObserver stepObserver) {
        return execute(graphSpecJson, request, entryOverride, sink, cancellation, identity, evalContext,
                singleNodeOnly, stepObserver, null);
    }

    public RuntimeGraphSpecExecutionResult executeSop(String graphSpecJson, Map<String, Object> request,
                                                      RuntimeGraphSpecExecutionEventSink sink,
                                                      RuntimeGraphSpecExecutionCancellation cancellation,
                                                      WorkflowExecutionIdentity identity,
                                                      RuntimeEvalExecutionContext evalContext,
                                                      WorkflowSopPolicy policy) {
        return execute(graphSpecJson, request, null, sink, cancellation, identity, evalContext,
                false, null, policy == null ? null : new RuntimeSopSession(policy));
    }

    private RuntimeGraphSpecExecutionResult execute(String graphSpecJson, Map<String, Object> request,
                                                    String entryOverride, RuntimeGraphSpecExecutionEventSink sink,
                                                    RuntimeGraphSpecExecutionCancellation cancellation,
                                                    WorkflowExecutionIdentity identity,
                                                    RuntimeEvalExecutionContext evalContext, boolean singleNodeOnly,
                                                    RuntimeStepExecutionObserver stepObserver, RuntimeSopSession sop) {
        RuntimeExecutionEventBridgeSink eventBridge = new RuntimeExecutionEventBridgeSink(
                sink, request == null ? Map.of() : request);
        eventBridge.onRunStarted();
        try {
            RuntimeGraphSpecExecutionResult result = executeInternal(
                    graphSpecJson,
                    request,
                    entryOverride,
                    eventBridge,
                    cancellation,
                    identity,
                    evalContext,
                    singleNodeOnly,
                    stepObserver,
                    sop, null);
            if (sop != null) result = sop.finish(result);
            eventBridge.onRunTerminal(result);
            return result;
        } catch (RuntimeException ex) {
            eventBridge.onRunException(ex);
            throw ex;
        }
    }

    /** Same compiler, node outputs and edge router. The session has a separate, local-only dispatcher. */
    public WorkflowSimulation.Outcome executeSimulation(String graphSpecJson, Map<String, Object> request,
                                                         WorkflowExecutionIdentity identity,
                                                         RuntimeEvalExecutionContext evalContext,
                                                         WorkflowSimulation plan) {
        var simulation = new RuntimeWorkflowSimulation(plan, deterministicNodeHandlers,
                computeNodeHandlers::executeListOperator, actionNodeHandlers::buildToolInput);
        try {
            simulation.requireTarget(identity, evalContext, request);
            return simulation.finish(executeInternal(graphSpecJson, RuntimeContextCopies.copy(request), null,
                    RuntimeGraphSpecExecutionEventSink.NOOP, RuntimeGraphSpecExecutionCancellation.none(),
                    identity, evalContext, false, null, null, simulation));
        } catch (RuntimeWorkflowSimulation.Blocked blocked) {
            return simulation.blocked(blocked.getMessage());
        } catch (RuntimeException invalid) {
            // Compiler and renderer exceptions can include request values. Never expose them in an evaluation receipt.
            return simulation.blocked("模拟执行失败，请核对流程、参数和样本");
        }
    }

    private RuntimeGraphSpecExecutionResult executeInternal(String graphSpecJson,
                                                            Map<String, Object> request,
                                                            String entryOverride,
                                                            RuntimeGraphSpecExecutionEventSink sink,
                                                            RuntimeGraphSpecExecutionCancellation cancellation,
                                                            WorkflowExecutionIdentity identity,
                                                            RuntimeEvalExecutionContext evalContext,
                                                            boolean singleNodeOnly,
                                                            RuntimeStepExecutionObserver stepObserver,
                                                            RuntimeSopSession sop,
                                                            RuntimeWorkflowSimulation simulation) {
        RuntimeGraphSpecExecutionEventSink eventSink = sink == null
                ? RuntimeGraphSpecExecutionEventSink.NOOP : sink;
        RuntimeGraphSpecExecutionCancellation cancel = cancellation == null
                ? RuntimeGraphSpecExecutionCancellation.none() : cancellation;
        ExecutableGraph executableGraph;
        try {
            executableGraph = graphSpecCompiler.compile(graphSpecJson, entryOverride);
        } catch (GraphSpecCompilationException ex) {
            return failure(ex.code(), ex.getMessage(), ex.nodeId(), ex.nodeType());
        }
        if (simulation != null) simulation.validate(executableGraph, identity.projectCode());
        GraphSpec graph = executableGraph.graph();
        Map<String, GraphSpec.Node> nodesById = executableGraph.nodesById();
        Set<String> exitNodeIds = executableGraph.exitNodeIds();
        String entry = executableGraph.executionEntryNodeId();

        RuntimeExecutionContextSupport.PreparedContext prepared = RuntimeExecutionContextSupport.prepareInitialContext(
                request, graph, graphSpecJson, identity, evalContext, nodeValueResolver);
        if (prepared.failure() != null) {
            return prepared.failure();
        }
        Map<String, Object> context = prepared.context();
        if (sop != null && !cancel.isCancelled()) {
            if (identity == null || !identity.projectTrusted() && !identity.userTrusted()
                    || identity.source() != WorkflowExecutionIdentity.Source.AGENT
                    && identity.source() != WorkflowExecutionIdentity.Source.EMBED_SESSION) {
                return failure("RUNTIME_SOP_IDENTITY_REQUIRED", "智能执行需要已核验的 Agent 调用身份", null, null);
            }
            try {
                GraphSpecToolContract.requirePublishedPins(graphSpecJson, objectMapper);
                sop.start(new RuntimeSopPlan(executableGraph, actionNodeHandlers::verifiedSopRead), nodesById, context);
            } catch (IllegalArgumentException invalid) {
                return failure("RUNTIME_SOP_PLAN_INVALID", invalid.getMessage(), null, null);
            }
        }
        if (!StringUtils.hasText(entryOverride)) {
            context.remove(RuntimeIntegrationNodeHandlers.SUB_WORKFLOW_SUSPENDED_KEY);
            context.remove(EDGE_TRAVERSAL_COUNTS_KEY);
        }
        if (eventSink instanceof RuntimeExecutionEventBridgeSink bridge) {
            bridge.bindExecutionContext(context);
        }
        List<Map<String, Object>> steps = new ArrayList<>();
        List<Map<String, Object>> nodeTraces = new ArrayList<>();
        String currentNodeId = entry;
        RuntimeGraphSpecExecutionResult lastResult = null;
        boolean sideEffectCommitted = Boolean.TRUE.equals(context.get(RuntimeNodeEffects.CHECKPOINT_KEY));
        int baseStepIndex = stepObserver == null ? 0 : Math.max(0, stepObserver.initialStepIndex());
        int maxSteps = resolveMaxSteps(graph);
        for (int index = 0; index < maxSteps && StringUtils.hasText(currentNodeId); index++) {
            int stepSeq = baseStepIndex + index + 1;
            if (cancel.isCancelled()) {
                eventSink.onExecutionCancelled(Map.of("currentNodeId", currentNodeId));
                return RuntimeExecutionContextSupport.withLiveContext(
                        withSteps(failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled",
                        currentNodeId, null), steps, nodeTraces), context);
            }
            GraphSpec.Node node = nodesById.get(currentNodeId);
            if (node == null) {
                return RuntimeExecutionContextSupport.withLiveContext(
                        withSteps(failure("RUNTIME_GRAPH_NEXT_NODE_INVALID",
                        "GraphSpec next node does not exist: " + currentNodeId,
                        currentNodeId,
                        null), steps, nodeTraces), context);
            }
            String returnTo = null;
            if (sop != null) {
                var selection = sop.before(node, context);
                if (cancel.isCancelled()) {
                    eventSink.onExecutionCancelled(Map.of("currentNodeId", currentNodeId));
                    return RuntimeExecutionContextSupport.withLiveContext(
                            withSteps(cancelled(currentNodeId, node.getType()), steps, nodeTraces), context);
                }
                if (selection.skipTo() != null) {
                    currentNodeId = selection.skipTo();
                    index--; // No node was dispatched. The separate SOP decision budget still applies.
                    continue;
                }
                node = selection.node();
                returnTo = selection.returnTo();
            }
            String nodeType = node.getType();
            String nodeName = firstText(node.getName(), node.getId());
            if (!singleNodeOnly && stepObserver != null && stepObserver.shouldInterruptBefore(node.getId(), index)) {
                return pauseAtBreakpoint(stepObserver, stepSeq, "BEFORE_NODE", node.getId(), nodeType,
                        nodeName, node.getId(), null, sideEffectCommitted, context, steps, nodeTraces, eventSink);
            }
            long nodeStartedAt = System.currentTimeMillis();
            eventSink.onNodeInputSnapshot(node.getId(), context);
            eventSink.onNodeStarted(node.getId(), nodeType, nodeName, safeNodePayload(node, nodeType, null));
            RuntimeGraphSpecExecutionResult nodeResult = simulation == null
                    ? nodePolicyExecutor.executeNodeWithPolicies(node, context, graph, eventSink, cancel, nodesById)
                    : simulation.dispatch(node, new RuntimeNodeExecutionContext(graph, context, eventSink, cancel, 1));
            if (RuntimeNodeEffects.hasWrite(nodeType, nodeResult)) {
                sideEffectCommitted = true;
                context.put(RuntimeNodeEffects.CHECKPOINT_KEY, true);
            }
            long nodeEndedAt = System.currentTimeMillis();
            long elapsedMs = Math.max(0L, nodeEndedAt - nodeStartedAt);
            steps.addAll(nodeResult.steps());
            nodeTraces.add(RuntimeNodeObservability.buildInternalNodeTrace(node, nodeType, nodeResult, nodeStartedAt, nodeEndedAt, elapsedMs));
            appendNestedNodeTraces(nodeTraces, nodeResult);
            // Cooperative cancellation：停止后续节点与可取消资源；不回滚当前节点已发生的外部副作用。
            // 节点内同步调用返回后也会把取消映射为 RUNTIME_GRAPH_CANCELLED，禁止落入 onNodeFailed。
            if (cancel.isCancelled() || "RUNTIME_GRAPH_CANCELLED".equals(nodeResult.code())) {
                eventSink.onExecutionCancelled(Map.of(
                        "currentNodeId", node.getId(),
                        "code", "RUNTIME_GRAPH_CANCELLED"));
                return RuntimeExecutionContextSupport.withLiveContext(
                        withSteps(failure("RUNTIME_GRAPH_CANCELLED", "Workflow execution cancelled",
                        node.getId(), nodeType), steps, nodeTraces), context);
            }
            if (!nodeResult.success()) {
                if (nodeResult.isWaitingUser()
                        || WorkflowInteractionCodes.WAITING.equals(nodeResult.code())) {
                    Map<String, Object> waitingPayload = safeNodePayload(node, nodeType, elapsedMs);
                    waitingPayload.put("status", "WAITING");
                    if (nodeResult.interactionId() != null) {
                        waitingPayload.put("interactionId", nodeResult.interactionId());
                    }
                    if (nodeResult.uiRequest() != null) {
                        waitingPayload.put("uiRequest", nodeResult.uiRequest());
                    }
                    if (nodeResult.metadata() != null) {
                        Object validationErrors = nodeResult.metadata().get("validationErrors");
                        if (validationErrors != null) {
                            waitingPayload.put("validationErrors", validationErrors);
                        }
                        RuntimeNodeObservability.putAttemptObservability(waitingPayload, nodeResult);
                    }
                    eventSink.onNodeWaiting(node.getId(), nodeType, nodeName, waitingPayload);
                    notifyStepObserver(stepObserver, stepSeq, "WAITING", node.getId(), nodeType,
                            node.getId(), "WAITING_INPUT", context, null, sideEffectCommitted);
                } else {
                    Map<String, Object> failedPayload = safeNodePayload(node, nodeType, elapsedMs);
                    failedPayload.put("status", "FAILED");
                    failedPayload.put("code", nodeResult.code());
                    failedPayload.put("summary", safeSummary(nodeResult.answer()));
                    RuntimeNodeObservability.putAttemptObservability(failedPayload, nodeResult);
                    eventSink.onNodeFailed(node.getId(), nodeType, nodeName, failedPayload);
                    notifyStepObserver(stepObserver, stepSeq, "FAILED", node.getId(), nodeType,
                            node.getId(), "FAILED", context, null, sideEffectCommitted);
                }
                // Persist the live executor context (TOOL/PARAMETER_EXTRACT outputs, vars, pending ids).
                return RuntimeExecutionContextSupport.withLiveContext(
                        withSteps(nodeResult, steps, nodeTraces), context);
            }
            Map<String, Object> completedPayload = safeNodePayload(node, nodeType, elapsedMs);
            completedPayload.put("status", isBusinessTerminalResult(nodeResult)
                    ? "BUSINESS_TERMINAL"
                    : "SUCCESS");
            completedPayload.put("summary", safeSummary(nodeResult.answer()));
            RuntimeNodeObservability.putAttemptObservability(completedPayload, nodeResult);
            if (nodeResult.uiRequest() != null) {
                completedPayload.put("uiRequest", nodeResult.uiRequest());
            }
            if (nodeResult.metadata() != null && Boolean.TRUE.equals(nodeResult.metadata().get("pinned"))) {
                completedPayload.put("pinned", true);
            }
            String forcedNext = forcedNextNodeId(nodeResult);
            String nextPreview = null;
            NextNodeResolution next = null;
            boolean unsafeKnowledgeNoEvidenceTarget = false;
            if (StringUtils.hasText(forcedNext)) {
                next = NextNodeResolution.node(forcedNext);
                nextPreview = forcedNext;
            } else if (!"ANSWER".equals(nodeResult.nodeType()) || isContinuingAnswer(nodeResult)) {
                next = resolveNextNode(graph, node.getId(), nodeResult);
                // Strict business routes must never fall through an unconditional edge.
                boolean strictInteractionRoute = ("INTERACTION".equals(nodeResult.nodeType())
                        || "HUMAN_APPROVAL".equals(nodeResult.nodeType())
                        || "SUB_WORKFLOW".equals(nodeResult.nodeType()))
                        && isStrictInteractionRoute(resultRoute(nodeResult));
                if ((strictInteractionRoute || isStrictKnowledgeEvidenceRoute(nodeResult))
                        && !hasExactRouteEdge(graph, node.getId(), resultRoute(nodeResult))) {
                    next = NextNodeResolution.unmatched();
                }
                if (isStrictKnowledgeNoEvidenceRoute(nodeResult) && next != null && next.matched()) {
                    GraphSpec.Node noEvidenceTarget = nodesById.get(next.nodeId());
                    if (noEvidenceTarget == null || !"ANSWER".equals(noEvidenceTarget.getType())) {
                        unsafeKnowledgeNoEvidenceTarget = true;
                        next = NextNodeResolution.unmatched();
                    }
                }
                nextPreview = next.nodeId();
            }
            if (returnTo != null) nextPreview = returnTo;
            if (StringUtils.hasText(nextPreview)) {
                completedPayload.put("nextNodeId", nextPreview);
            }
            eventSink.onNodeCompleted(node.getId(), nodeType, nodeName, completedPayload);
            lastResult = withSteps(nodeResult, steps, nodeTraces);
            if (sop != null) {
                sop.succeeded(node, nodeResult, returnTo);
                if (returnTo != null) {
                    currentNodeId = returnTo;
                    continue;
                }
            }
            RuntimeNodeOutputRecorder.rememberNodeOutput(context, node, nodeResult);
            if (singleNodeOnly) {
                return RuntimeExecutionContextSupport.withLiveContext(lastResult, context);
            }
            if (nodeResult.uiRequest() != null
                    && nodeResult.metadata() != null
                    && Boolean.TRUE.equals(nodeResult.metadata().get("displayOnly"))) {
                context.put("__lastDisplayUiRequest", nodeResult.uiRequest());
            }
            if ("ANSWER".equals(nodeResult.nodeType())
                    && !isContinuingAnswer(nodeResult)
                    && !StringUtils.hasText(forcedNext)) {
                notifyStepObserver(stepObserver, stepSeq, "AFTER_NODE", node.getId(), nodeType,
                        null, "COMPLETED", context, context.get("nodeOutput." + node.getId()), sideEffectCommitted);
                return RuntimeExecutionContextSupport.withLiveContext(
                        RuntimeExecutionContextSupport.withDisplayUiRequest(lastResult, context), context);
            }
            if (!StringUtils.hasText(forcedNext) && exitNodeIds.contains(node.getId())
                    && !(next != null && next.matched() && next.edge() != null
                    && Boolean.TRUE.equals(next.edge().getAllowLoop()))) {
                notifyStepObserver(stepObserver, stepSeq, "AFTER_NODE", node.getId(), nodeType,
                        null, "COMPLETED", context, context.get("nodeOutput." + node.getId()), sideEffectCommitted);
                return RuntimeExecutionContextSupport.withLiveContext(
                        RuntimeExecutionContextSupport.withDisplayUiRequest(lastResult, context), context);
            }
            if (!StringUtils.hasText(forcedNext) && next != null && next.matched()
                    && next.edge() != null && Boolean.TRUE.equals(next.edge().getAllowLoop())) {
                RuntimeGraphSpecExecutionResult loopLimitFailure = checkAndRecordLoopEdgeTraversal(
                        context, node.getId(), nodeType, next);
                if (loopLimitFailure != null) {
                    return RuntimeExecutionContextSupport.withLiveContext(
                            withSteps(loopLimitFailure, steps, nodeTraces), context);
                }
            }
            String route = resultRoute(nodeResult);
            if (!StringUtils.hasText(forcedNext) && unsafeKnowledgeNoEvidenceTarget) {
                return RuntimeExecutionContextSupport.withLiveContext(withSteps(failure(
                        "RUNTIME_KNOWLEDGE_NO_EVIDENCE_TARGET_UNSAFE",
                        "REQUIRED KNOWLEDGE_RETRIEVAL route:no_evidence must target an ANSWER node",
                        node.getId(),
                        nodeResult.nodeType()), steps, nodeTraces), context);
            }
            if (!StringUtils.hasText(forcedNext) && StringUtils.hasText(route) && next != null && !next.matched()) {
                if (("SUB_WORKFLOW".equals(nodeResult.nodeType())
                        && ("rejected".equalsIgnoreCase(route) || "timeout".equalsIgnoreCase(route)))
                        || ("INTERACTION".equals(nodeResult.nodeType()) || "HUMAN_APPROVAL".equals(nodeResult.nodeType()))
                        && ("reject".equalsIgnoreCase(route) || "rejected".equalsIgnoreCase(route)
                        || "cancel".equalsIgnoreCase(route))) {
                    // A child refusal, expiry or cancellation cannot fall through an unconditional parent edge.
                    return RuntimeExecutionContextSupport.withLiveContext(lastResult, context);
                }
                return RuntimeExecutionContextSupport.withLiveContext(withSteps(failure(
                        "RUNTIME_GRAPH_ROUTE_UNRESOLVED",
                        nodeResult.nodeType() + " route has no matching outgoing edge: " + route,
                        node.getId(),
                        nodeResult.nodeType()), steps, nodeTraces), context);
            }
            if (simulation == null && !StringUtils.hasText(forcedNext) && !StringUtils.hasText(route)
                    && (!"ANSWER".equals(nodeResult.nodeType()) || isContinuingAnswer(nodeResult))) {
                RuntimeDagFanOutCoordinator.FanOutOutcome fanOut = dagFanOutCoordinator.tryExecuteFanOut(
                        graph, nodesById, node, context, eventSink, cancel);
                if (fanOut.handled()) {
                sideEffectCommitted |= Boolean.TRUE.equals(context.get(RuntimeNodeEffects.CHECKPOINT_KEY));
                    steps.addAll(fanOut.steps());
                    nodeTraces.addAll(fanOut.nestedTraces());
                    if (fanOut.failed()) {
                        return RuntimeExecutionContextSupport.withLiveContext(
                                withSteps(fanOut.result(), steps, nodeTraces), context);
                    }
                    lastResult = withSteps(fanOut.result(), steps, nodeTraces);
                    String joinNext = fanOut.nextJoinNodeId();
                    boolean pauseAfterFanOut = stepObserver != null
                            && stepObserver.shouldInterruptAfter(node.getId(), index)
                            && StringUtils.hasText(joinNext);
                    notifyStepObserver(stepObserver, stepSeq, "AFTER_NODE", node.getId(), nodeType,
                            joinNext, pauseAfterFanOut ? "BREAKPOINT_PAUSED" : "COMPLETED",
                            context, context.get("nodeOutput." + node.getId()), sideEffectCommitted);
                    if (pauseAfterFanOut) {
                        GraphSpec.Node targetNode = nodesById.get(joinNext);
                        return pauseAtBreakpoint(stepObserver, stepSeq, "AFTER_NODE", joinNext,
                                targetNode == null ? null : targetNode.getType(),
                                targetNode == null ? joinNext : firstText(targetNode.getName(), joinNext),
                                joinNext, node.getId(), sideEffectCommitted, context, steps, nodeTraces, eventSink);
                    }
                    if (StringUtils.hasText(joinNext)) {
                        currentNodeId = joinNext;
                        continue;
                    }
                    return RuntimeExecutionContextSupport.withLiveContext(
                            RuntimeExecutionContextSupport.withDisplayUiRequest(lastResult, context), context);
                }
            }
            String resolvedNextId = next == null ? null : next.nodeId();
            boolean pauseAfter = stepObserver != null
                    && stepObserver.shouldInterruptAfter(node.getId(), index)
                    && StringUtils.hasText(resolvedNextId);
            notifyStepObserver(stepObserver, stepSeq, "AFTER_NODE", node.getId(), nodeType,
                    resolvedNextId, pauseAfter ? "BREAKPOINT_PAUSED" : "COMPLETED",
                    context, context.get("nodeOutput." + node.getId()), sideEffectCommitted);
            if (pauseAfter) {
                GraphSpec.Node targetNode = nodesById.get(resolvedNextId);
                return pauseAtBreakpoint(stepObserver, stepSeq, "AFTER_NODE", resolvedNextId,
                        targetNode == null ? null : targetNode.getType(),
                        targetNode == null ? resolvedNextId : firstText(targetNode.getName(), resolvedNextId),
                        resolvedNextId, node.getId(), sideEffectCommitted, context, steps, nodeTraces, eventSink);
            }
            currentNodeId = resolvedNextId;
        }
        if (StringUtils.hasText(currentNodeId)) {
            return RuntimeExecutionContextSupport.withLiveContext(withSteps(failure("RUNTIME_GRAPH_STEP_LIMIT_EXCEEDED",
                    "Runtime GraphSpec execution exceeded step limit: " + maxSteps,
                    currentNodeId,
                    null), steps, nodeTraces), context);
        }
        return lastResult == null
                ? RuntimeExecutionContextSupport.withLiveContext(
                        withSteps(failure("RUNTIME_GRAPH_ENTRY_MISSING", "GraphSpec entry is required", null, null),
                        steps, nodeTraces), context)
                : RuntimeExecutionContextSupport.withLiveContext(
                        RuntimeExecutionContextSupport.withDisplayUiRequest(lastResult, context), context);
    }

    @SuppressWarnings("unchecked")
    private RuntimeGraphSpecExecutionResult checkAndRecordLoopEdgeTraversal(Map<String, Object> context,
                                                                            String fromNodeId,
                                                                            String nodeType,
                                                                            NextNodeResolution next) {
        GraphSpec.Edge edge = next.edge();
        int configured = edge.getMaxTraversals() == null
                ? DEFAULT_LOOP_EDGE_MAX_TRAVERSALS
                : edge.getMaxTraversals();
        int limit = Math.max(1, Math.min(HARD_MAX_LOOP_EDGE_TRAVERSALS, configured));
        String edgeKey = firstText(text(edge.getId()),
                fromNodeId + "->" + next.nodeId() + ":" + firstText(text(edge.getCondition()), "*"));
        Map<String, Object> counts = context.get(EDGE_TRAVERSAL_COUNTS_KEY) instanceof Map<?, ?> raw
                ? new LinkedHashMap<>((Map<String, Object>) raw)
                : new LinkedHashMap<>();
        int prev = counts.get(edgeKey) instanceof Number n ? n.intValue() : 0;
        int nextCount = prev + 1;
        if (nextCount > limit) {
            return failure("RUNTIME_GRAPH_EDGE_LOOP_LIMIT_EXCEEDED",
                    "Controlled loop edge exceeded maxTraversals (" + limit + "): "
                            + fromNodeId + " -> " + next.nodeId(),
                    fromNodeId,
                    nodeType);
        }
        counts.put(edgeKey, nextCount);
        context.put(EDGE_TRAVERSAL_COUNTS_KEY, counts);
        return null;
    }

    private void notifyStepObserver(RuntimeStepExecutionObserver observer,
                                    int stepSeq,
                                    String phase,
                                    String nodeId,
                                    String nodeType,
                                    String nextNodeId,
                                    String status,
                                    Map<String, Object> context,
                                    Object nodeOutput,
                                    boolean sideEffectCommitted) {
        if (observer == null) {
            return;
        }
        observer.onStepCheckpoint(new RuntimeStepExecutionObserver.StepSnapshot(
                stepSeq,
                phase,
                nodeId,
                nodeType,
                nextNodeId,
                status,
                RuntimeExecutionContextSupport.snapshotLiveContext(context),
                nodeOutput,
                sideEffectCommitted));
    }

    private RuntimeGraphSpecExecutionResult pauseAtBreakpoint(RuntimeStepExecutionObserver observer,
                                                              int stepSeq,
                                                              String phase,
                                                              String suspendedNodeId,
                                                              String suspendedNodeType,
                                                              String suspendedNodeName,
                                                              String nextNodeId,
                                                              String completedNodeId,
                                                              boolean sideEffectCommitted,
                                                              Map<String, Object> context,
                                                              List<Map<String, Object>> steps,
                                                              List<Map<String, Object>> nodeTraces,
                                                              RuntimeGraphSpecExecutionEventSink eventSink) {
        String interactionId = WorkflowInteractionCodes.ID_PREFIX
                + java.util.UUID.randomUUID().toString().replace("-", "");
        context.put(WorkflowInteractionCodes.PENDING_INTERACTION_ID_KEY, interactionId);
        context.put(WorkflowInteractionCodes.PENDING_INTERACTION_NODE_KEY, suspendedNodeId);
        if ("BEFORE_NODE".equals(phase)) {
            notifyStepObserver(observer, stepSeq, "BEFORE_NODE", suspendedNodeId, suspendedNodeType,
                    nextNodeId, "BREAKPOINT_PAUSED", context, null, sideEffectCommitted);
        }
        Map<String, Object> uiRequest = new LinkedHashMap<>();
        uiRequest.put("type", "BREAKPOINT");
        uiRequest.put("interactionId", interactionId);
        uiRequest.put("phase", phase);
        uiRequest.put("nodeId", suspendedNodeId);
        uiRequest.put("nextNodeId", nextNodeId);
        uiRequest.put("stepIndex", stepSeq);
        if (StringUtils.hasText(completedNodeId)) {
            uiRequest.put("completedNodeId", completedNodeId);
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("nodeId", suspendedNodeId);
        if (StringUtils.hasText(suspendedNodeType)) {
            metadata.put("nodeType", suspendedNodeType);
        }
        metadata.put("interactionId", interactionId);
        metadata.put("interactionType", "BREAKPOINT");
        metadata.put("breakpointPhase", phase);
        if (StringUtils.hasText(completedNodeId)) {
            metadata.put("breakpointCompletedNodeId", completedNodeId);
        }
        metadata.put("uiRequest", uiRequest);
        metadata.put("status", "WAITING_USER");
        Map<String, Object> waitingPayload = new LinkedHashMap<>();
        waitingPayload.put("nodeId", suspendedNodeId);
        waitingPayload.put("nodeType", suspendedNodeType);
        waitingPayload.put("nodeName", firstText(suspendedNodeName, suspendedNodeId));
        waitingPayload.put("status", "WAITING");
        waitingPayload.put("interactionId", interactionId);
        waitingPayload.put("uiRequest", uiRequest);
        eventSink.onNodeWaiting(suspendedNodeId, suspendedNodeType, firstText(suspendedNodeName, suspendedNodeId), waitingPayload);
        RuntimeGraphSpecExecutionResult paused = new RuntimeGraphSpecExecutionResult(
                false,
                WorkflowInteractionCodes.WAITING,
                "Execution paused at breakpoint (" + phase + ": "
                        + firstText(completedNodeId, suspendedNodeId) + ")",
                suspendedNodeId,
                suspendedNodeType,
                List.of(),
                metadata);
        return RuntimeExecutionContextSupport.withLiveContext(withSteps(paused, steps, nodeTraces), context);
    }

    private static int resolveMaxSteps(GraphSpec graph) {
        if (graph == null || graph.getEnv() == null) return DEFAULT_MAX_STEPS;
        Object raw = graph.getEnv().get("maxSteps");
        if (raw == null) return DEFAULT_MAX_STEPS;
        try {
            int parsed = raw instanceof Number num ? num.intValue() : Integer.parseInt(String.valueOf(raw).trim());
            return Math.max(1, Math.min(MAX_CONFIGURABLE_STEPS, parsed));
        } catch (Exception ignored) {
            return DEFAULT_MAX_STEPS;
        }
    }

    /** Convert a verified persisted checkpoint to the server-owned invocation scope. */
    public static Map<String, Object> restoreCheckpointScope(Map<String, Object> state) {
        return RuntimeExecutionContextSupport.restoreCheckpointScope(state);
    }

    private Map<String, Object> safeNodePayload(GraphSpec.Node node, String nodeType, Long elapsedMs) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("nodeId", node.getId());
        payload.put("nodeType", nodeType);
        payload.put("nodeName", firstText(node.getName(), node.getId()));
        if (elapsedMs != null) {
            payload.put("elapsedMs", elapsedMs);
        }
        return payload;
    }

    private String safeSummary(String answer) {
        if (!StringUtils.hasText(answer)) {
            return "";
        }
        String trimmed = answer.trim();
        return trimmed.length() <= 240 ? trimmed : trimmed.substring(0, 240);
    }

    private String forcedNextNodeId(RuntimeGraphSpecExecutionResult result) {
        if (result == null || result.metadata() == null) {
            return null;
        }
        return text(result.metadata().get("forceNextNodeId"));
    }

    private RuntimeGraphSpecExecutionResult executeNode(GraphSpec.Node node, RuntimeNodeExecutionContext execution) {
        var cancel = execution.cancellation();
        var context = execution.variables();
        String nodeType = AgentGraphNodeType.normalize(node.getType());
        if (cancel.isCancelled()) {
            return cancelled(node.getId(), nodeType);
        }
        if (RuntimeTrustedExecutionContexts.identity(context).independentWorkflow()
                && (java.util.Set.of("PAGE_ACTION", "KNOWLEDGE_WRITE").contains(nodeType)
                    || "TOOL".equals(nodeType) && !BusinessReadBinding.present(node)
                    || "HTTP_REQUEST".equals(nodeType) && !MarketBinding.present(node.getConfig())
                    || node.getConfig() != null && node.getConfig().containsKey(SdkWorkflowResourceAccess.FIELD))) {
            return failure("WORKFLOW_RESOURCE_DENIED", "独立工作流没有业务系统或网络出口授权", node.getId(), nodeType);
        }
        if (node.getConfig() != null && node.getConfig().containsKey(SdkWorkflowResourceAccess.FIELD)) {
            try {
                var check = objectMapper.convertValue(node.getConfig().get(SdkWorkflowResourceAccess.FIELD), SdkResourceBinding.Check.class);
                if (sdkResourceGuard == null) throw new IllegalStateException("SDK project resource authorization unavailable");
                sdkResourceGuard.require(check.projectId(), check.projectCode(), check.bindings());
            } catch (RuntimeException denied) {
                return failure("SDK_PROJECT_RESOURCE_ACCESS_DENIED", "项目资源授权失效或无法确认", node.getId(), nodeType);
            }
        }
        return nodeHandlerRegistry.find(nodeType)
                .map(handler -> handler.execute(node, execution))
                .orElseGet(() -> failure("RUNTIME_GRAPH_NODE_UNSUPPORTED",
                        "Runtime GraphSpec node type is not executable yet: " + nodeType,
                        node.getId(),
                        nodeType));
    }

    private void appendNestedNodeTraces(List<Map<String, Object>> nodeTraces,
                                        RuntimeGraphSpecExecutionResult nodeResult) {
        if (nodeResult == null || nodeResult.metadata() == null) {
            return;
        }
        for (String key : List.of("parallelBranchTraces", "loopBodyTraces", "subWorkflowTraces")) {
            if (!(nodeResult.metadata().get(key) instanceof List<?> traces)) {
                continue;
            }
            for (Object trace : traces) {
                if (trace instanceof Map<?, ?> map) {
                    Map<String, Object> copy = new LinkedHashMap<>();
                    map.forEach((k, value) -> copy.put(String.valueOf(k), value));
                    nodeTraces.add(copy);
                }
            }
        }
    }

    /** Optional: without it SUB_WORKFLOW fails closed. Set once while wiring the executor bean. */
    public void setResourceUseClient(com.enterprise.ai.runtime.client.ResourceUseClient client) {
        modelUsage.resourceUse = client;
        ioNodeHandlers.resourceUse = client;
        integrationNodeHandlers.resourceUse = client;
    }

    public void setBusinessReads(RuntimeBusinessReadService service) {
        actionNodeHandlers.businessReads = service;
    }

    public void setMarketExecution(RuntimeMarketExecution market) {
        ioNodeHandlers.market = market;
    }

    public void setSdkResourceGuard(RuntimeSdkResourceGuard guard) {
        this.sdkResourceGuard = guard;
    }

    public void setSubWorkflowPort(RuntimeSubWorkflowPort subWorkflowPort) {
        integrationNodeHandlers.setSubWorkflowPort(subWorkflowPort);
    }

    public void setMediaClient(com.enterprise.ai.runtime.client.model.RuntimeMediaClient media) {
        modelNodeHandlers.media.setClient(media);
    }

    public void setModelUsageRecorder(com.enterprise.ai.runtime.trace.usage.RuntimeModelUsageRecorder recorder) {
        modelUsage.setRecorder(recorder);
    }

    public void setModelStreamClient(
            com.enterprise.ai.runtime.client.model.RuntimeModelStreamHttpClient streamClient) {
        modelUsage.setStreamClient(streamClient);
    }

    private static boolean isContinuingAnswer(RuntimeGraphSpecExecutionResult result) {
        return result != null
                && "ANSWER".equals(result.nodeType())
                && result.metadata() != null
                && Boolean.TRUE.equals(result.metadata().get("continueAfterAnswer"));
    }

    public void setOfficeWorkspaceStore(com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore store) {
        integrationNodeHandlers.setOfficeWorkspaceStore(store);
        skillNodeHandler.setOfficeWorkspaceStore(store);
    }

    public void setWorkflowSkillMaterializer(
            com.enterprise.ai.runtime.execution.RuntimeWorkflowSkillMaterializerPort materializer) {
        skillNodeHandler.setSkillMaterializer(materializer);
    }

    public void setManagedAnalysisPort(
            com.enterprise.ai.runtime.execution.RuntimeManagedAnalysisPort port) {
        computeNodeHandlers.setManagedAnalysisPort(port);
    }

    public void setSandboxConsumerService(com.enterprise.ai.runtime.sandbox.SandboxConsumerService consumer) {
        computeNodeHandlers.setSandboxConsumerService(consumer);
        skillNodeHandler.setSandboxConsumerService(consumer);
    }

    public void setSandboxTaskCoordinator(com.enterprise.ai.runtime.sandbox.SandboxTaskCoordinator coordinator) {
        skillNodeHandler.setTaskCoordinator(coordinator);
    }

    public void setKnowledgeWriteClient(RuntimeKnowledgeWriteClient knowledgeWriteClient) {
        integrationNodeHandlers.setKnowledgeWriteClient(knowledgeWriteClient);
    }

    public void setKnowledgeDocumentParseClient(RuntimeKnowledgeDocumentParseClient parseClient) {
        computeNodeHandlers.setBinaryDocumentParser(
                RuntimeKnowledgeClientAdapters.toBinaryDocumentParser(parseClient));
    }

    public void setKnowledgeWorkflowFileClient(RuntimeKnowledgeWorkflowFileClient fileClient) {
        RuntimeWorkflowFileResolver resolver =
                RuntimeKnowledgeClientAdapters.toWorkflowFileResolver(fileClient);
        computeNodeHandlers.setWorkflowFileResolver(resolver);
        skillNodeHandler.setWorkflowFileResolver(resolver);
        modelNodeHandlers.setWorkflowFileResolver(resolver);
        ioNodeHandlers.setWorkflowFileResolver(resolver);
    }

    private RuntimeGraphEdgeRouter.NextNodeResolution resolveNextNode(
            GraphSpec graph, String nodeId, RuntimeGraphSpecExecutionResult nodeResult) {
        return RuntimeGraphEdgeRouter.resolveNextNode(graph, nodeId, nodeResult);
    }

    private String resultRoute(RuntimeGraphSpecExecutionResult nodeResult) {
        return RuntimeGraphEdgeRouter.resultRoute(nodeResult);
    }

    private static boolean isStrictInteractionRoute(String route) {
        return RuntimeGraphEdgeRouter.isStrictInteractionRoute(route);
    }

    private static boolean isStrictKnowledgeEvidenceRoute(RuntimeGraphSpecExecutionResult result) {
        return RuntimeGraphEdgeRouter.isStrictKnowledgeEvidenceRoute(result);
    }

    private static boolean isStrictKnowledgeNoEvidenceRoute(RuntimeGraphSpecExecutionResult result) {
        return RuntimeGraphEdgeRouter.isStrictKnowledgeNoEvidenceRoute(result);
    }

    private boolean hasExactRouteEdge(GraphSpec graph, String nodeId, String route) {
        return RuntimeGraphEdgeRouter.hasExactRouteEdge(graph, nodeId, route);
    }

    private boolean isBusinessTerminalResult(RuntimeGraphSpecExecutionResult result) {
        return RuntimeNodeObservability.isBusinessTerminalResult(result);
    }

    private String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value);
        return StringUtils.hasText(text) ? text.trim() : null;
    }

    private String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }

}
