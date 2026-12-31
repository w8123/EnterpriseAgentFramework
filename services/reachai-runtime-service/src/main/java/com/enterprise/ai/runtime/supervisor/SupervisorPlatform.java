package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.a2a.RuntimeA2aDelegationService;
import com.enterprise.ai.runtime.agent.RuntimeAgentSkillRepositoryFactory;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeResolvedWorkflowTarget;
import com.enterprise.ai.runtime.prompt.RuntimePromptReferences;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.sandbox.PluginToolExecutionPort;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelStreamHttpClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryService;
import com.enterprise.ai.runtime.trace.usage.RuntimeModelUsageRecorder;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowInputProtectionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.runtime.supervisor.SupervisorPromptSupport.*;

/** Common host for the guarded tool lifecycle, independent of a native agent loop. */
public class SupervisorPlatform implements SupervisorRuntimeAdapter, SupervisorReadTurn.Host {
    @Autowired(required = false)
    com.enterprise.ai.runtime.decision.DecisionEngines engines;

    @Autowired
    @org.springframework.context.annotation.Lazy
    SopExperienceStore sopExperience;

    final RuntimeModelServiceClient modelClient;
    final RuntimeModelStreamHttpClient modelStreamClient;
    final SupervisorPageQueryRouter pageQueryRouter;
    final TrustedPageDraftRouter pageDraftRouter;
    final RuntimeWorkflowExecutionQuery workflowQuery;
    final RuntimeGraphSpecExecutor graphSpecExecutor;
    final RuntimeWorkflowInteractionSessionService interactionSessionService;
    final RuntimeSessionMemoryService sessionMemoryService;
    final SupervisorToolPolicyService policyService;
    final SupervisorExecutionTraceService traceService;
    final RuntimeControlCatalogClient pluginCatalog;
    PluginToolExecutionPort pluginTools;

    @Autowired
    void setPluginTools(PluginToolExecutionPort pluginTools) {
        this.pluginTools = pluginTools;
    }
    final ObjectMapper objectMapper;
    final RuntimePromptReferences promptReferences;
    final RuntimeContextEngineeringService contextEngineeringService;
    final RuntimeAgentSkillRepositoryFactory skillRepositoryFactory;
    volatile RuntimeModelUsageRecorder usageRecorder;
    RuntimeA2aDelegationService a2aDelegationService;
    ManagedExecutorAgentDelegationService managedExecutorDelegationService;
    RuntimeWorkflowInputProtectionService workflowInputProtection;
    SupervisorBusinessMethodRiskGuard businessMethodRiskGuard;
    SupervisorRepeatableReadPolicy repeatableReadPolicy;
    SupervisorProjectCapabilityToolbox capabilityToolbox;
    SupervisorSkillScriptToolbox skillScriptToolbox;
    final SupervisorWorkspaceToolbox workspaceToolbox;
    SupervisorPersonalMemoryToolbox personalMemoryToolbox;
    @Autowired(required = false)
    com.enterprise.ai.runtime.execution.market.RuntimeMarketExecution market;
    SupervisorDirectFlowRouteMemory directFlowRouteMemory;
    final SupervisorMiddlewarePipeline middlewarePipeline;
    @Autowired
    SupervisorBusinessContext businessContext;
    SupervisorAgentHandoffService agentHandoffService;

    @Autowired(required = false)
    public void setModelUsageRecorder(RuntimeModelUsageRecorder usageRecorder) {
        this.usageRecorder = usageRecorder;
    }

    @Autowired
    public void setRepeatableReadPolicy(SupervisorRepeatableReadPolicy policy) {
        this.repeatableReadPolicy = policy;
    }

    Set<String> repeatableToolNames(List<RuntimeResolvedWorkflowTarget> targets) {
        Set<String> names = new LinkedHashSet<>();
        if (repeatableReadPolicy != null && targets != null) {
            for (RuntimeResolvedWorkflowTarget target : targets) {
                if (target != null && target.tool() != null && StringUtils.hasText(target.tool().getToolName())
                        && repeatableReadPolicy.isRepeatable(target.tool(), target)) {
                    names.add(target.tool().getToolName().trim());
                }
            }
        }
        return names;
    }

    @Autowired
    public void setBusinessMethodRiskGuard(SupervisorBusinessMethodRiskGuard guard) {
        this.businessMethodRiskGuard = guard;
    }

    @Autowired
    public void setWorkflowInputProtection(RuntimeWorkflowInputProtectionService service) {
        this.workflowInputProtection = service;
    }

    @Autowired(required = false)
    void setA2aDelegationService(RuntimeA2aDelegationService service) {
        this.a2aDelegationService = service;
    }

    @Autowired(required = false)
    void setManagedExecutorDelegationService(ManagedExecutorAgentDelegationService service) {
        this.managedExecutorDelegationService = service;
    }

    @Autowired(required = false)
    void setDirectFlowRouteMemory(SupervisorDirectFlowRouteMemory memory) {
        this.directFlowRouteMemory = memory;
    }

    @Autowired(required = false)
    void setCapabilityToolbox(SupervisorProjectCapabilityToolbox toolbox) {
        this.capabilityToolbox = toolbox;
    }

    @Autowired(required = false)
    void setSkillScriptToolbox(SupervisorSkillScriptToolbox toolbox) {
        this.skillScriptToolbox = toolbox;
    }

    @Autowired(required = false)
    void setPersonalMemoryToolbox(SupervisorPersonalMemoryToolbox toolbox) {
        this.personalMemoryToolbox = toolbox;
    }

    @Autowired(required = false)
    void setAgentHandoffService(SupervisorAgentHandoffService service) {
        this.agentHandoffService = service;
    }

    @Autowired
    public SupervisorPlatform(
            RuntimeModelServiceClient modelClient,
            RuntimeModelStreamHttpClient modelStreamClient,
            RuntimeControlCatalogClient controlCatalogClient,
            RuntimeWorkflowExecutionQuery workflowQuery,
            RuntimeGraphSpecExecutor graphSpecExecutor,
            RuntimeWorkflowInteractionSessionService interactionSessionService,
            RuntimeSessionMemoryService sessionMemoryService,
            SupervisorToolPolicyService policyService,
            SupervisorExecutionTraceService traceService,
            ObjectMapper objectMapper,
            RuntimeContextEngineeringService contextEngineeringService,
            RuntimeAgentSkillRepositoryFactory skillRepositoryFactory,
            SupervisorMiddlewarePipeline middlewarePipeline,
            SupervisorWorkspaceToolbox workspaceToolbox) {
        this.promptReferences = new RuntimePromptReferences(controlCatalogClient);
        this.pluginCatalog = controlCatalogClient;
        this.modelClient = modelClient;
        this.modelStreamClient = modelStreamClient;
        this.pageQueryRouter = new SupervisorPageQueryRouter(controlCatalogClient, objectMapper);
        this.pageDraftRouter = new TrustedPageDraftRouter(controlCatalogClient, objectMapper);
        this.workflowQuery = workflowQuery;
        this.graphSpecExecutor = graphSpecExecutor;
        this.interactionSessionService = interactionSessionService;
        this.sessionMemoryService = sessionMemoryService;
        this.policyService = policyService;
        this.traceService = traceService;
        this.objectMapper = objectMapper;
        this.contextEngineeringService = contextEngineeringService;
        this.skillRepositoryFactory = skillRepositoryFactory;
        this.middlewarePipeline = java.util.Objects.requireNonNull(middlewarePipeline);
        this.workspaceToolbox = java.util.Objects.requireNonNull(workspaceToolbox);
    }

    @Override
    public SupervisorRuntimeAdapter forInteractiveProfile(com.enterprise.ai.runtime.agent.RuntimeAgentView agent,
            com.enterprise.ai.runtime.agent.AgentExecutionPolicies policy) {
        try {
            var option = engines.require(policy.engineProfile(), agent.projectCode(), agent.keySlug());
            if (option.binding().equals(policy.binding()))
                return new BoundProfile(this, option.engine(), option.binding());
        } catch (IllegalArgumentException denied) {
            // No profile is eligible for a saved query. A fresh execution also rechecks the grant.
        }
        return new BoundProfile(this, null, null);
    }

    private record BoundProfile(SupervisorPlatform platform, String interactiveEngine, String interactiveBinding)
            implements SupervisorRuntimeAdapter {
        @Override public SupervisorResult execute(SupervisorRequest request) { return platform.execute(request); }
    }

    @Override
    public SupervisorReadTurn readTurn() {
        return new SupervisorReadTurn(this, promptReferences);
    }

    @Override
    public SupervisorResult execute(SupervisorRequest request) {
        return executeWithContinuation(request, null);
    }

    final SupervisorResult executeWithContinuation(SupervisorRequest request, SupervisorExecutionCallCounts counts) {
        var policies = com.enterprise.ai.runtime.agent.AgentExecutionPolicies.parse(objectMapper, request.config().getConfigJson());
        if (policies.engineProfile() != null) return new DecisionTurn(this, request, policies, counts).run();
        return executeNative(request, counts);
    }

    SupervisorResult executeNative(SupervisorRequest request, SupervisorExecutionCallCounts counts) {
        return new SupervisorResult(false, "AGENT_ENGINE_UNAVAILABLE", "当前智能体没有可用的决策引擎。",
                null, List.of(), Map.of(), null);
    }

    @Override
    public SupervisorResult continueAfterWorkflowInteraction(Map<String, Object> continuation,
                                                             Map<String, Object> workflowResult,
                                                             SupervisorRequest request) {
        return SupervisorTurnFinalizer.continueAfterWorkflowInteraction(this, continuation, workflowResult, request);
    }

    /**
     * Prefer request-scoped pre-resolved targets from {@link com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContextResolver}.
     * Direct Supervisor requests resolve their pinned workflow targets in one batch.
     */
    List<RuntimeResolvedWorkflowTarget> resolveTargetsOnce(SupervisorRequest request) {
        List<RuntimeResolvedWorkflowTarget> preResolved = request.resolvedTargets();
        if (preResolved != null && !preResolved.isEmpty()) {
            return List.copyOf(preResolved);
        }
        List<RuntimeAgentWorkflowToolSnapshot> tools = request.workflowTools();
        if (tools == null || tools.isEmpty()) {
            return List.of();
        }
        var resolved = workflowQuery.resolve(tools.stream().map(tool ->
                new RuntimeWorkflowExecutionQuery.Reference(tool.getWorkflowId(), tool.getWorkflowVersionId())).toList());
        List<RuntimeResolvedWorkflowTarget> targets = new ArrayList<>();
        for (int index = 0; index < tools.size(); index++) {
            var target = resolved.get(index);
            targets.add(new RuntimeResolvedWorkflowTarget(tools.get(index), target.workflow(), target.version()));
        }
        return List.copyOf(targets);
    }
}
