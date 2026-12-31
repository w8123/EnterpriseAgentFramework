package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.execution.business.RuntimeBusinessReadService;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketExecution;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.execution.policy.WorkflowSimulation;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.execution.checkpoint.WorkflowCheckpointCodec;
import com.enterprise.ai.runtime.execution.checkpoint.WorkflowCheckpointException;
import com.enterprise.ai.runtime.execution.kernel.RuntimeGraphSpecExecutionEngine;
import com.enterprise.ai.runtime.execution.trace.RuntimeExecutionTraceProjector;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Set;

/**
 * Stable GraphSpec Runtime facade.
 *
 * <p>Callers depend on this API while parsing, policies, handler dispatch, events and checkpoints
 * evolve inside {@link RuntimeGraphSpecExecutionEngine}. Keeping this boundary stable also allows
 * suspended executions to route by engine/checkpoint version without changing Agent, Studio or
 * Embed entry points.</p>
 */
@Service
public final class RuntimeGraphSpecExecutor {

    public static final String TRUSTED_IDENTITY_CONTEXT_KEY =
            RuntimeGraphSpecExecutionEngine.TRUSTED_IDENTITY_CONTEXT_KEY;

    private final RuntimeGraphSpecExecutionEngine engine;

    @Autowired
    public RuntimeGraphSpecExecutor(ObjectMapper objectMapper,
                                    RuntimeModelServiceClient modelServiceClient,
                                    RuntimeCapabilityCatalogClient capabilityClient,
                                    RuntimeControlCatalogClient controlClient,
                                    @Autowired(required = false) RuntimeKnowledgeRetrievalClient knowledgeClient,
                                    @Autowired(required = false) WorkflowHttpClient httpClient,
                                    @Autowired(required = false) RuntimeHttpApiToolExecutionPort httpApis) {
        this.engine = new RuntimeGraphSpecExecutionEngine(
                objectMapper,
                modelServiceClient,
                capabilityClient,
                controlClient,
                knowledgeClient,
                httpClient,
                httpApis);
    }

    @Autowired
    public void setBusinessReads(RuntimeBusinessReadService service) {
        engine.setBusinessReads(service);
    }

    @Autowired(required = false)
    public void setMarketExecution(RuntimeMarketExecution market) {
        engine.setMarketExecution(market);
    }

    @Autowired(required = false)
    public void setResourceUseClient(com.enterprise.ai.runtime.client.ResourceUseClient client) {
        engine.setResourceUseClient(client);
    }

    @Autowired(required = false)
    public void setSdkResourceGuard(com.enterprise.ai.runtime.client.control.RuntimeSdkResourceGuard guard) {
        engine.setSdkResourceGuard(guard);
    }

    @Autowired(required = false)
    public void setSubWorkflowPort(RuntimeSubWorkflowPort subWorkflowPort) {
        engine.setSubWorkflowPort(subWorkflowPort);
    }

    @Autowired(required = false)
    public void setMediaClient(com.enterprise.ai.runtime.client.model.RuntimeMediaClient media) {
        engine.setMediaClient(media);
    }

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public void setModelUsageRecorder(com.enterprise.ai.runtime.trace.usage.RuntimeModelUsageRecorder recorder) {
        engine.setModelUsageRecorder(recorder);
    }

    @Autowired(required = false)
    public void setModelStreamClient(
            com.enterprise.ai.runtime.client.model.RuntimeModelStreamHttpClient streamClient) {
        engine.setModelStreamClient(streamClient);
    }

    @Autowired(required = false)
    public void setOfficeWorkspaceStore(com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore store) {
        engine.setOfficeWorkspaceStore(store);
    }

    @Autowired(required = false)
    public void setWorkflowSkillMaterializer(RuntimeWorkflowSkillMaterializerPort materializer) {
        engine.setWorkflowSkillMaterializer(materializer);
    }

    @Autowired(required = false)
    public void setManagedAnalysisPort(RuntimeManagedAnalysisPort port) {
        engine.setManagedAnalysisPort(port);
    }

    @Autowired(required = false)
    public void setSandboxConsumerService(com.enterprise.ai.runtime.sandbox.SandboxConsumerService consumer) {
        engine.setSandboxConsumerService(consumer);
    }

    @Autowired(required = false)
    public void setSandboxTaskCoordinator(com.enterprise.ai.runtime.sandbox.SandboxTaskCoordinator coordinator) {
        engine.setSandboxTaskCoordinator(coordinator);
    }

    @Autowired(required = false)
    public void setKnowledgeWriteClient(
            com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWriteClient knowledgeWriteClient) {
        engine.setKnowledgeWriteClient(knowledgeWriteClient);
    }

    @Autowired(required = false)
    public void setKnowledgeDocumentParseClient(
            com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeDocumentParseClient parseClient) {
        engine.setKnowledgeDocumentParseClient(parseClient);
    }

    @Autowired(required = false)
    public void setKnowledgeWorkflowFileClient(
            com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeWorkflowFileClient fileClient) {
        engine.setKnowledgeWorkflowFileClient(fileClient);
    }

    public static Set<String> handledNodeTypes() {
        return RuntimeGraphSpecExecutionEngine.handledNodeTypes();
    }

    public RuntimeGraphSpecExecutionResult execute(String graphSpecJson, Map<String, Object> request) {
        return execute(graphSpecJson, request, RuntimeGraphSpecExecutionEventSink.NOOP,
                RuntimeGraphSpecExecutionCancellation.none(),
                WorkflowExecutionIdentity.untrustedDebug(), RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult execute(String graphSpecJson,
                                                   Map<String, Object> request,
                                                   WorkflowExecutionIdentity identity) {
        return execute(graphSpecJson, request, RuntimeGraphSpecExecutionEventSink.NOOP,
                RuntimeGraphSpecExecutionCancellation.none(), identity, RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult execute(String graphSpecJson,
                                                   Map<String, Object> request,
                                                   RuntimeEvalExecutionContext evalContext) {
        return execute(graphSpecJson, request, RuntimeGraphSpecExecutionEventSink.NOOP,
                RuntimeGraphSpecExecutionCancellation.none(),
                WorkflowExecutionIdentity.untrustedDebug(), evalContext);
    }

    public RuntimeGraphSpecExecutionResult execute(String graphSpecJson,
                                                   Map<String, Object> request,
                                                   RuntimeGraphSpecExecutionEventSink sink,
                                                   RuntimeGraphSpecExecutionCancellation cancellation) {
        return execute(graphSpecJson, request, sink, cancellation,
                WorkflowExecutionIdentity.untrustedDebug(), RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult execute(String graphSpecJson,
                                                   Map<String, Object> request,
                                                   RuntimeGraphSpecExecutionEventSink sink,
                                                   RuntimeGraphSpecExecutionCancellation cancellation,
                                                   WorkflowExecutionIdentity identity) {
        return execute(graphSpecJson, request, sink, cancellation, identity, RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult execute(String graphSpecJson,
                                                   Map<String, Object> request,
                                                   RuntimeGraphSpecExecutionEventSink sink,
                                                   RuntimeGraphSpecExecutionCancellation cancellation,
                                                   WorkflowExecutionIdentity identity,
                                                   RuntimeEvalExecutionContext evalContext) {
        return execute(graphSpecJson, request, sink, cancellation, identity, evalContext, null);
    }

    public RuntimeGraphSpecExecutionResult execute(String graphSpecJson,
                                                   Map<String, Object> request,
                                                   RuntimeGraphSpecExecutionEventSink sink,
                                                   RuntimeGraphSpecExecutionCancellation cancellation,
                                                   WorkflowExecutionIdentity identity,
                                                   RuntimeEvalExecutionContext evalContext,
                                                   RuntimeStepExecutionObserver stepObserver) {
        RuntimeExecutionTraceProjector projector = new RuntimeExecutionTraceProjector(sink);
        return projector.project(engine.execute(
                graphSpecJson, request, projector, cancellation, identity, evalContext, stepObserver));
    }

    /** Evaluation worker only. No simulation flags, plans or results enter the regular execution/reset paths. */
    public WorkflowSimulation.Outcome executeSimulation(String graphSpecJson, Map<String, Object> request,
                                                         WorkflowExecutionIdentity identity,
                                                         RuntimeEvalExecutionContext evalContext,
                                                         WorkflowSimulation plan) {
        return engine.executeSimulation(graphSpecJson, request, identity, evalContext, plan);
    }

    /** Only an explicit, fresh Agent call can install an adviser. It cannot be supplied by request or checkpoint. */
    public RuntimeGraphSpecExecutionResult executeSop(String graphSpecJson, Map<String, Object> request,
                                                      RuntimeGraphSpecExecutionEventSink sink,
                                                      RuntimeGraphSpecExecutionCancellation cancellation,
                                                      WorkflowExecutionIdentity identity,
                                                      RuntimeEvalExecutionContext evalContext,
                                                      WorkflowSopPolicy policy) {
        RuntimeExecutionTraceProjector projector = new RuntimeExecutionTraceProjector(sink);
        return projector.project(engine.executeSop(graphSpecJson, request, projector, cancellation,
                identity, evalContext, policy));
    }

    /** Runs only one node (Studio "test this node"); downstream nodes are not executed. */
    public RuntimeGraphSpecExecutionResult executeSingleNode(String graphSpecJson, Map<String, Object> request,
                                                             String nodeId, WorkflowExecutionIdentity identity) {
        return engine.executeSingleNode(graphSpecJson, request, nodeId, identity, RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult executeSingleNode(String graphSpecJson,
                                                             Map<String, Object> request,
                                                             String nodeId) {
        return engine.executeSingleNode(graphSpecJson, request, nodeId,
                WorkflowExecutionIdentity.untrustedDebug(), RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult executeFromNode(String graphSpecJson,
                                                           Map<String, Object> request,
                                                           String entryNodeId) {
        return executeFromNode(graphSpecJson, request, entryNodeId,
                RuntimeGraphSpecExecutionEventSink.NOOP, RuntimeGraphSpecExecutionCancellation.none(),
                WorkflowExecutionIdentity.untrustedDebug(), RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult executeFromNode(String graphSpecJson,
                                                           Map<String, Object> request,
                                                           String entryNodeId,
                                                           RuntimeGraphSpecExecutionEventSink sink,
                                                           RuntimeGraphSpecExecutionCancellation cancellation) {
        return executeFromNode(graphSpecJson, request, entryNodeId, sink, cancellation,
                WorkflowExecutionIdentity.untrustedDebug(), RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult executeFromNode(String graphSpecJson,
                                                           Map<String, Object> request,
                                                           String entryNodeId,
                                                           RuntimeGraphSpecExecutionEventSink sink,
                                                           RuntimeGraphSpecExecutionCancellation cancellation,
                                                           RuntimeEvalExecutionContext evalContext) {
        return executeFromNode(graphSpecJson, request, entryNodeId, sink, cancellation,
                WorkflowExecutionIdentity.untrustedDebug(), evalContext);
    }

    public RuntimeGraphSpecExecutionResult executeFromNode(String graphSpecJson,
                                                           Map<String, Object> request,
                                                           String entryNodeId,
                                                           RuntimeGraphSpecExecutionEventSink sink,
                                                           RuntimeGraphSpecExecutionCancellation cancellation,
                                                           WorkflowExecutionIdentity identity) {
        return executeFromNode(graphSpecJson, request, entryNodeId, sink, cancellation,
                identity, RuntimeEvalExecutionContext.none());
    }

    public RuntimeGraphSpecExecutionResult executeFromNode(String graphSpecJson,
                                                           Map<String, Object> request,
                                                           String entryNodeId,
                                                           RuntimeGraphSpecExecutionEventSink sink,
                                                           RuntimeGraphSpecExecutionCancellation cancellation,
                                                           WorkflowExecutionIdentity identity,
                                                           RuntimeEvalExecutionContext evalContext) {
        return executeFromNode(graphSpecJson, request, entryNodeId, sink, cancellation, identity, evalContext, null);
    }

    public RuntimeGraphSpecExecutionResult executeFromNode(String graphSpecJson,
                                                           Map<String, Object> request,
                                                           String entryNodeId,
                                                           RuntimeGraphSpecExecutionEventSink sink,
                                                           RuntimeGraphSpecExecutionCancellation cancellation,
                                                           WorkflowExecutionIdentity identity,
                                                           RuntimeEvalExecutionContext evalContext,
                                                           RuntimeStepExecutionObserver stepObserver) {
        RuntimeExecutionTraceProjector projector = new RuntimeExecutionTraceProjector(sink);
        return projector.project(engine.executeFromNode(
                graphSpecJson, request, entryNodeId, projector, cancellation, identity, evalContext, stepObserver));
    }

    /** Only validated Workflow checkpoints may resume execution. */
    public RuntimeGraphSpecExecutionResult executeFromCheckpoint(String graphSpecJson,
                                                                 Map<String, Object> state,
                                                                 String entryNodeId,
                                                                 int checkpointSchemaVersion,
                                                                 String executionEngineVersion,
                                                                 WorkflowExecutionIdentity identity) {
        return executeFromCheckpoint(graphSpecJson, state, entryNodeId, checkpointSchemaVersion,
                executionEngineVersion, identity, null);
    }

    public RuntimeGraphSpecExecutionResult executeFromCheckpoint(String graphSpecJson,
                                                                 Map<String, Object> state,
                                                                 String entryNodeId,
                                                                 int checkpointSchemaVersion,
                                                                 String executionEngineVersion,
                                                                 WorkflowExecutionIdentity identity,
                                                                 RuntimeStepExecutionObserver stepObserver) {
        return executeFromCheckpoint(graphSpecJson, state, entryNodeId, checkpointSchemaVersion, executionEngineVersion,
                identity, stepObserver, RuntimeGraphSpecExecutionCancellation.none());
    }

    public RuntimeGraphSpecExecutionResult executeFromCheckpoint(String graphSpecJson,
                                                                 Map<String, Object> state,
                                                                 String entryNodeId,
                                                                 int checkpointSchemaVersion,
                                                                 String executionEngineVersion,
                                                                 WorkflowExecutionIdentity identity,
                                                                 RuntimeStepExecutionObserver stepObserver,
                                                                 RuntimeGraphSpecExecutionCancellation cancellation) {
        boolean current = checkpointSchemaVersion == WorkflowCheckpointCodec.SCHEMA_VERSION
                && WorkflowCheckpointCodec.ENGINE_VERSION.equals(executionEngineVersion);
        if (!current) {
            return new RuntimeGraphSpecExecutionResult(
                    false,
                    "RUNTIME_CHECKPOINT_ENGINE_UNSUPPORTED",
                    "Checkpoint cannot be routed to a supported Runtime execution engine",
                    entryNodeId,
                    null,
                    java.util.List.of(),
                    Map.of("checkpointSchemaVersion", checkpointSchemaVersion,
                            "executionEngineVersion", executionEngineVersion == null ? "" : executionEngineVersion));
        }
        Map<String, Object> restored;
        try {
            restored = RuntimeGraphSpecExecutionEngine.restoreCheckpointScope(state);
        } catch (WorkflowCheckpointException invalid) {
            return new RuntimeGraphSpecExecutionResult(false, invalid.code(), invalid.getMessage(),
                    entryNodeId, null, java.util.List.of(), Map.of());
        }
        return executeFromNode(
                graphSpecJson, restored, entryNodeId,
                RuntimeGraphSpecExecutionEventSink.NOOP,
                cancellation,
                identity == null ? WorkflowExecutionIdentity.untrustedDebug() : identity,
                RuntimeEvalExecutionContext.none(),
                stepObserver);
    }
}
