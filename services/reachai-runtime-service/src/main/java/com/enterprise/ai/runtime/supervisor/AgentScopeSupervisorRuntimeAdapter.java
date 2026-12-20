package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.a2a.RuntimeA2aDelegationService;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentMemoryPolicy;
import com.enterprise.ai.runtime.agent.RuntimeAgentSkillRepositoryFactory;
import com.enterprise.ai.runtime.agent.RuntimeAgentSkillRepositoryFactory.PreparedSkills;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeResolvedWorkflowTarget;
import com.enterprise.ai.runtime.agentscope.AgentScopeAnswerPhase;
import com.enterprise.ai.runtime.agentscope.ModelStreamFailure;
import com.enterprise.ai.runtime.agentscope.ReachAiAgentScopeChatModel;
import com.enterprise.ai.runtime.prompt.RuntimePromptReferences;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.sandbox.PluginToolExecutionPort;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelStreamHttpClient;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.memory.RuntimeSessionBusyException;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryService;
import com.enterprise.ai.runtime.memory.RuntimeSessionOwnershipException;
import com.enterprise.ai.runtime.supervisor.SupervisorExecutionTraceService.TraceHandle;
import com.enterprise.ai.runtime.trace.usage.RuntimeModelUsageRecorder;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowInputProtectionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.hook.Hook;
import io.agentscope.core.message.Msg;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.tool.ToolkitConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static com.enterprise.ai.runtime.supervisor.SupervisorPromptSupport.*;

@Component
public class AgentScopeSupervisorRuntimeAdapter implements SupervisorRuntimeAdapter {

    private static final Logger log = LoggerFactory.getLogger(AgentScopeSupervisorRuntimeAdapter.class);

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
    private PluginToolExecutionPort pluginTools;

    @Autowired
    void setPluginTools(PluginToolExecutionPort pluginTools) {
        this.pluginTools = pluginTools;
    }
    final ObjectMapper objectMapper;
    private final RuntimePromptReferences promptReferences;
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
    SupervisorWorkspaceToolbox workspaceToolbox;
    SupervisorDirectFlowRouteMemory directFlowRouteMemory;
    SupervisorProjectEvalSettings projectEvalSettings;
    SupervisorMiddlewarePipeline middlewarePipeline;
    @Autowired
    private SupervisorBusinessContext businessContext;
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
    void setWorkspaceToolbox(SupervisorWorkspaceToolbox toolbox) {
        if (toolbox != null) {
            this.workspaceToolbox = toolbox;
        }
    }

    @Autowired(required = false)
    void setProjectEvalSettings(SupervisorProjectEvalSettings settings) {
        this.projectEvalSettings = settings;
    }

    @Autowired(required = false)
    void setMiddlewarePipeline(SupervisorMiddlewarePipeline pipeline) {
        this.middlewarePipeline = pipeline;
    }

    @Autowired(required = false)
    void setAgentHandoffService(SupervisorAgentHandoffService service) {
        this.agentHandoffService = service;
    }

    @Autowired
    public AgentScopeSupervisorRuntimeAdapter(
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
            RuntimeAgentSkillRepositoryFactory skillRepositoryFactory) {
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
        this.middlewarePipeline = new SupervisorMiddlewarePipeline(objectMapper, null);
        this.workspaceToolbox = new SupervisorWorkspaceToolbox(objectMapper);
    }

    @Override
    public SupervisorResult execute(SupervisorRequest request) {
        return executeWithContinuation(request, null);
    }

    SupervisorResult executeWithContinuation(SupervisorRequest request, SupervisorExecutionCallCounts continuationCounts) {
        RuntimeAgentView agent = request.agent();
        RuntimeAgentConfigSnapshot config = request.config();
        Map<String, Object> input = request.input() == null ? Map.of() : request.input();
        RuntimeAgentExecutionCancellation cancellation = request.cancellation();
        SupervisorDeadline deadline = new SupervisorDeadline(config.getTotalTimeoutMs());
        long traceBeginStart = System.nanoTime();
        TraceHandle trace = traceService.beginOrResume(agent, config, request.workflowTools(), input,
                resolveTrustedIdentity(request));
        traceService.skillBindings(trace, request.skills());
        long traceBeginMs = Math.max(0L, (System.nanoTime() - traceBeginStart) / 1_000_000L);
        List<RuntimeResolvedWorkflowTarget> resolvedTargets = resolveTargetsOnce(request);
        SupervisorRunState state = new SupervisorRunState(this, request, trace, resolvedTargets, continuationCounts, deadline);
        state.traceBeginMs = traceBeginMs;
        try {
            deadline.remaining();
            state.turnLeaseOwner = sessionMemoryService.acquireTurn(state.memoryKey(), agent, config.getId());
            cancellation.throwIfCancelled();
            if (request.approvalGrant() != null) {
                SupervisorResult resumed = SupervisorTurnFinalizer.resumeApprovedAction(this, state);
                if (resumed != null) return resumed;
            }
            SupervisorMiddlewarePipeline effectiveMw = middlewarePipeline != null
                    ? middlewarePipeline : new SupervisorMiddlewarePipeline(objectMapper, null);
            SupervisorMiddlewarePipeline.MiddlewareSpec mwSpec = effectiveMw.parse(config);
            SupervisorMiddlewarePipeline.BeforeModelOutcome beforeMw = effectiveMw.applyBeforeModel(
                    mwSpec, "", state.userMessage(), input, resolveTrustedIdentity(request),
                    agent.projectCode(), request.evalContext().isEvaluation());
            if (beforeMw.blocked()) {
                return SupervisorTurnFinalizer.finish(this, state, false, "SUPERVISOR_GUARDRAIL_BLOCKED",
                        beforeMw.blockReason(), Map.of("guardrailPhase", "BEFORE_MODEL", "contentStreamed", false));
            }
            boolean holdStreamForAfterGuard = mwSpec.configured()
                    && (!mwSpec.redactPiiTypes().isEmpty() || !mwSpec.redactRegexes().isEmpty()
                    || !mwSpec.blockedKeywords().isEmpty() || !mwSpec.blockedRegexes().isEmpty()
                    || StringUtils.hasText(mwSpec.afterModelCapability()));

            Toolkit toolkit = new Toolkit(ToolkitConfig.builder()
                    .parallel(Boolean.TRUE.equals(config.getParallelReadOnly()))
                    .build());
            Set<String> registered = new LinkedHashSet<>();
            Consumer<AgentTool> register = tool -> {
                toolkit.registerAgentTool(tool);
                registered.add(tool.getName());
            };
            register.accept(SupervisorToolFactoryAndDelegationRunner.planTool(state));
            register.accept(SupervisorToolFactoryAndDelegationRunner.finalAnswerTool(state));
            for (RuntimeResolvedWorkflowTarget target : state.targets()) {
                if (beforeMw.allowsTool(target.tool().getToolName())) {
                    register.accept(SupervisorToolFactoryAndDelegationRunner.workflowTool(state, target.tool(), target));
                }
            }
            for (RemoteAgentBinding binding : request.remoteAgents()) {
                if (beforeMw.allowsTool(binding.getToolName())) {
                    register.accept(SupervisorDelegationTools.remoteAgent(
                            binding, objectMapper, args -> SupervisorToolFactoryAndDelegationRunner.executeRemoteAgent(state, binding, args)));
                }
            }
            for (String toolName : state.managedExecutorToolNames()) {
                if (beforeMw.allowsTool(toolName)) {
                    register.accept(SupervisorDelegationTools.managedExecutor(
                            toolName, args -> SupervisorToolFactoryAndDelegationRunner.executeManagedExecutor(state, toolName, args)));
                }
            }
            if (agentHandoffService != null && state.handoffTargets != null) {
                for (SupervisorAgentHandoffService.HandoffTarget ht : state.handoffTargets) {
                    if (beforeMw.allowsTool(ht.toolName())) {
                        register.accept(agentHandoffService.buildHandoffTool(state, ht));
                    }
                }
            }
            if (state.capabilities != null) {
                state.capabilities.prepare(beforeMw::allowsTool);
                state.capabilities.tools().stream()
                        .filter(t -> beforeMw.allowsTool(t.getName()))
                        .forEach(register);
            }
            if (state.workspace != null) {
                state.workspace.tools().stream()
                        .filter(t -> beforeMw.allowsTool(t.getName()))
                        .forEach(register);
            }

            state.plugins = SupervisorPluginExtensions.open(state, pluginCatalog, pluginTools);
            if (state.plugins != null) {
                state.plugins.onMessage("message.received", state.userMessage());
                state.plugins.register(beforeMw::allowsTool, registered, register);
            }

            // The shortcut paths record plans too. They must see the same effective grants as the model.
            state.executionPlan.restrictToRegistered(registered);
            if (request.approvalGrant() == null && !(input.get("officeFileIds") instanceof List<?> files && !files.isEmpty())) {
                SupervisorResult shortcut = SupervisorTurnFinalizer.tryRuleFirstPageQuery(this, state);
                if (shortcut == null) shortcut = SupervisorTurnFinalizer.tryRememberedDirectFlow(this, state);
                if (shortcut != null) return shortcut;
            }

            AgentScopeAnswerPhase answerPhase = state.answerPhase;
            ReachAiAgentScopeChatModel model = new ReachAiAgentScopeChatModel(
                    config.getModelInstanceId(),
                    modelClient,
                    modelStreamClient,
                    objectMapper,
                    text -> {
                        if (!holdStreamForAfterGuard
                                && StringUtils.hasText(text)
                                && !cancellation.isCancelled()
                                && state.shouldPublishAnswerText()) {
                            request.eventSink().emit("message.delta", Map.of("text", text));
                        }
                    },
                    answerPhase, businessContext == null ? "" : businessContext.forTurn(request));
            model.bindProject(agent.projectCode());
            var recorder = usageRecorder;
            if (recorder != null) {
                String usageTraceId = trace.traceId();
                model.onUsage((modelId, inTokens, outTokens) -> recorder.record(
                        usageTraceId, com.enterprise.ai.runtime.trace.usage.RuntimeModelUsageRecorder.SOURCE_AGENT, modelId, inTokens, outTokens));
            }
            RuntimeContextEngineeringService.Invocation contextEngineering =
                    contextEngineeringService == null
                            ? RuntimeContextEngineeringService.Invocation.disabled()
                            : contextEngineeringService.beginTurn(
                                    config.getModelInstanceId(),
                                    state.memoryKey(),
                                    trace.traceId(),
                                    state.turnLeaseOwner);
            cancellation.onCancel(() -> {
                answerPhase.markCancelled();
                model.cancelActiveStream();
                contextEngineering.cancel();
            });
            GenerateOptions options = GenerateOptions.builder()
                    .temperature(0.1D)
                    .parallelToolCalls(Boolean.TRUE.equals(config.getParallelReadOnly()))
                    .build();
            Hook publicFinalHook = SupervisorFinalAnswerGenerator.publicFinalHook(answerPhase);
            try (PreparedSkills preparedSkills = skillRepositoryFactory == null
                    ? new PreparedSkills(List.of(), List.of(), "")
                    : skillRepositoryFactory.prepare(request.skills(), agent.projectCode())) {
                var skillTrustedIdentity = resolveTrustedIdentity(request);
                SupervisorSandboxConfig sandboxConfig = SupervisorSandboxConfig.parse(
                        objectMapper, config.getConfigJson());
                String officeAgentId = java.util.Objects.equals(agent.keySlug(), input.get("agentId"))
                        && agent.keySlug() != null
                        ? agent.keySlug() : agent.id();
                String sandboxSource = SupervisorSandboxConfig.agentSource(agent.keySlug(), agent.id());
                state.skillScripts = skillScriptToolbox == null
                        ? null
                        : skillScriptToolbox.open(
                                preparedSkills,
                                sandboxConfig,
                                sandboxSource,
                                request.evalContext().isEvaluation(),
                                skillTrustedIdentity,
                                state.skillScriptHost());
                if (skillScriptToolbox != null
                        && (input.containsKey("officeFileIds") || input.containsKey("officeEpoch"))) {
                    skillScriptToolbox.bindOffice(state.skillScripts, input, skillTrustedIdentity,
                            officeAgentId, trace.traceId());
                }
                if (state.skillScripts != null) {
                    if (sandboxConfig.enabled() && sandboxConfig.readFiles() && input.containsKey("officeFileIds") && config.getConfigJson()!=null
                            && objectMapper.readTree(config.getConfigJson()).path("sandbox").path("visionEnabled").asBoolean(false)) {
                        model.bindTurnImages(state.skillScripts.selectedPngImages());
                    }
                    state.skillScripts.tools().stream()
                            .filter(t -> beforeMw.allowsTool(t.getName()))
                            .forEach(register);
                    if (state.workspace != null) {
                        state.workspace.bindOfficeBridge(state.skillScripts.officeArtifactBridge());
                    }
                }
                Set<String> visibleTools = Set.copyOf(registered);
                boolean skillScriptEnabled = visibleTools.contains(SupervisorSkillScriptToolbox.TOOL_NAME);
                traceService.skillActivation(trace, agent, config, input,
                        preparedSkills.activeBindings(), preparedSkills.skippedSkills(),
                        skillScriptEnabled,
                        skillScriptEnabled ? state.skillScripts.backendName() : null);
                String instructions = promptReferences.agent(agent.projectId(), config.getSystemPrompt());
                String boundSkillPrompt = SupervisorPromptSupport.systemPrompt(
                        objectMapper, request, state, instructions, visibleTools);
                if (StringUtils.hasText(beforeMw.enrichedSystemPrompt())) {
                    boundSkillPrompt = boundSkillPrompt + beforeMw.enrichedSystemPrompt();
                }
                if (StringUtils.hasText(preparedSkills.alwaysInstructions())) {
                    boundSkillPrompt = boundSkillPrompt + "\n\n"
                            + "The following reviewed Agent Skills are configured as ALWAYS for this exact Agent "
                            + "configuration version. Follow their instructions within the existing Tool ACL and "
                            + "approval policy. Skill metadata never grants additional tools or permissions.\n"
                            + preparedSkills.alwaysInstructions();
                }
                var fencedStateStore = sessionMemoryService.stateStoreForTurn(state.memoryKey(), state.turnLeaseOwner);
                SupervisorAgentStateStore agentStateStore = fencedStateStore == null ? null
                        : new SupervisorAgentStateStore(fencedStateStore, state.memoryKey());
                ReActAgent.Builder agentBuilder = ReActAgent.builder()
                    .name(agent.keySlug())
                    .description(agent.description())
                    .sysPrompt(boundSkillPrompt)
                    .model(model)
                    .toolkit(toolkit)
                    .maxIters(Math.max(6, config.getMaxWorkflowCalls() + config.getMaxReplans()
                            + request.remoteAgents().size() + 4
                            + (state.capabilities == null ? 0
                                    : SupervisorProjectCapabilityToolbox.MAX_SEARCHES
                                            + SupervisorProjectCapabilityToolbox.MAX_CALLS)
                            + (state.skillScripts == null ? 0 : state.skillScripts.maxCalls())
                            + (state.workspace == null ? 0 : SupervisorWorkspaceToolbox.MAX_CALLS)))
                    .generateOptions(options)
                    .hook(publicFinalHook)
                    .hook(new SupervisorInteractionPauseHook(() -> state.confirmationPending()
                            || state.unplannedToolAttemptLimitReached()
                            || state.pageActionPreconditionFailed
                            || state.publicReadRefusal != null
                            || state.deterministicKnowledgeAnswer != null))
                    .defaultSessionId(agentStateStore == null ? state.sessionId() : agentStateStore.defaultSessionId())
                    .stateStore(agentStateStore);
                if (preparedSkills.enabled()) {
                    agentBuilder.skillRepositories(preparedSkills.repositories())
                            .dynamicSkillsEnabled(true)
                            // Never expose AgentScope's raw host ShellCommandTool; SANDBOX_REVIEWED scripts run via execute_skill_script.
                            .skillCodeExecutionEnabled(false);
                }
                contextEngineering.configure(toolkit, agentBuilder);
                try (ReActAgent reactAgent = agentBuilder.build()) {
                if (agentStateStore != null) agentStateStore.bind(reactAgent);
                String agentScopeSessionId = state.memoryKey().persistent()
                        ? state.memoryKey().stateSessionKey()
                        : state.sessionId();
                RuntimeContext.Builder contextBuilder = RuntimeContext.builder()
                        .sessionId(agentScopeSessionId)
                        .put("traceId", trace.traceId())
                        .put("publicSessionId", state.sessionId())
                        .put("agentConfigVersionId", config.getId())
                        .put("request", input == null ? Map.of() : input);
                if (state.memoryKey().persistent()) {
                    contextBuilder.userId(state.memoryKey().stateUserKey());
                }
                RuntimeContext context = contextBuilder.build();
                cancellation.throwIfCancelled();
                Msg response = contextEngineering.call(
                                reactAgent, messages(state.invocationMessage()), context, model)
                        .block(deadline.remaining());
                deadline.remaining();
                state.agentStateContainsTurn = state.memoryKey().persistent();
                cancellation.throwIfCancelled();
                if (state.pageActionPreconditionFailed) {
                    state.answerPhase.markFailed();
                    state.phases.terminateActive("failed", "页面操作条件不满足");
                    return SupervisorTurnFinalizer.finish(this, state, false, "PAGE_BRIDGE_PRECONDITION_FAILED",
                            "页面操作条件不满足，本次未完成，请检查输入后重试。", Map.of("contentStreamed", false));
                }
                if (state.publicReadRefusal != null) return SupervisorTurnFinalizer.finishReadRefusal(this, state);
                String answer = response == null ? null : response.getTextContent();
                boolean directTerminal = isDirectTerminalResponse(state, answer, model);
                boolean incompletePlan = !state.confirmationPending()
                        && state.finalAnswerBlockReason() != null;
                if (!state.confirmationPending() && !incompletePlan && state.deterministicKnowledgeAnswer == null
                        && !model.didStreamContent()) {
                    String deterministic = state.singleKnowledgeNoEvidenceAnswer();
                    if (deterministic != null) {
                        state.deterministicKnowledgeAnswer = deterministic;
                        if (!state.answerPhase.enterPublicFinal()) {
                            cancellation.throwIfCancelled();
                            throw new IllegalStateException("Cannot deliver knowledge answer from phase "
                                    + state.answerPhase.get().name());
                        }
                        state.forcedFinalAnswer = true;
                        state.phases.emit("final-answer", "final_answer", "started", "workflow_runtime",
                                "生成最终回答", "正在交付知识检索结果");
                    }
                }
                if (state.confirmationPending()) {
                    // interaction waiting：不强制最终回答阶段
                } else if (incompletePlan) {
                    state.answerPhase.markFailed();
                    state.phases.terminateActive("failed", "执行计划尚未完成");
                } else if (state.deterministicKnowledgeAnswer != null) {
                    // The fixed no-evidence ANSWER is the public result, not another model draft.
                    answer = state.deterministicKnowledgeAnswer;
                    model.publishBufferedDirect(answer);
                } else if (directTerminal) {
                    // 无 Workflow / 无 Plan 的 terminal 正文：一次模型请求即可，禁止 forcePublicFinalPass
                    if (state.hasUnexecutedPageRequest() && !isSafePageClarification(answer)
                            || state.hasUnexecutedEmbedMutation() && claimsOperationStarted(answer)) {
                        state.answerPhase.markFailed();
                        return SupervisorTurnFinalizer.finish(this, state, false, "SUPERVISOR_PAGE_ACTION_NOT_EXECUTED",
                                "本轮没有执行请求的操作，请确认所需信息后重试。", Map.of("contentStreamed", false));
                    }
                    answer = acceptDirectTerminalAnswer(model, state, answer);
                } else if (!model.didStreamContent()) {
                    // 模型未进入 PUBLIC_FINAL：不得公开 INTERNAL 文本；确定性补救一次 no-tool final pass
                    answer = forcePublicFinalPass(
                            model,
                            state,
                            answer,
                            cancellation,
                            contextEngineering,
                            reactAgent,
                            context);
                    if (!StringUtils.hasText(answer)) {
                        state.phases.terminateActive("failed", "未能生成最终回答");
                        return SupervisorTurnFinalizer.finish(this, state, false, "SUPERVISOR_FINAL_ANSWER_REQUIRED",
                                "Supervisor did not enter PUBLIC_FINAL and forced final pass produced no answer",
                                Map.of("answerPhase", answerPhase.get().name(), "contentStreamed", false));
                    }
                }
                cancellation.throwIfCancelled();
                if (!state.confirmationPending() && !incompletePlan
                        && !StringUtils.hasText(answer) && !model.didStreamContent()) {
                    return SupervisorTurnFinalizer.finish(this, state, false, "SUPERVISOR_EMPTY_RESPONSE",
                            "智能体这次没有给出回答，请重试一次。", null);
                }
                Map<String, Object> responseMeta = new LinkedHashMap<>();
                if (response != null && response.getMetadata() != null) {
                    responseMeta.putAll(response.getMetadata());
                }
                responseMeta.putAll(model.safeStreamMetadata());
                responseMeta.putAll(model.safeRoundDiagnostics());
                responseMeta.put("contentStreamed", model.didStreamContent());
                responseMeta.put("answerPhase", answerPhase.get().name());
                responseMeta.put("modelRoundCount", model.modelRoundCount());
                responseMeta.put("skillBindingCount", request.skills().size());
                responseMeta.put("a2aRemoteAgentBindingCount", request.remoteAgents().size());
                responseMeta.put("a2aDelegationCount", state.a2aCallCount.get());
                responseMeta.put("managedExecutorToolCount", state.managedExecutorToolNames().size());
                responseMeta.put("managedExecutorCallCount", state.managedExecutorCallCount.get());
                responseMeta.put("handoffCallCount", state.handoffCallCount.get());
                responseMeta.put("capabilityToolboxEnabled", state.capabilities != null);
                boolean skillScriptEnabledMeta = state.skillScripts != null && state.skillScripts.hasSkillTool();
                boolean sandboxCodeEnabledMeta = state.skillScripts != null && state.skillScripts.hasCodeTool();
                responseMeta.put("skillScriptExecutionEnabled", skillScriptEnabledMeta);
                responseMeta.put("skillScriptCallCount", state.skillScriptCallCount());
                responseMeta.put("sandboxCodeExecutionEnabled", sandboxCodeEnabledMeta);
                responseMeta.put("sandboxCodeCallCount", state.sandboxCodeCallCount());
                if (state.skillScripts != null) {
                    responseMeta.put("skillSandboxBackend", state.skillScripts.backendName());
                }
                if (state.workspace != null) {
                    responseMeta.put("workspaceEnabled", true);
                    responseMeta.put("workspaceToolCallCount", state.workspaceCallCount());
                }
                responseMeta.put("activeSkillCount", preparedSkills.activeBindings().size());
                responseMeta.put("skippedSkillCount", preparedSkills.skippedSkills().size());
                responseMeta.put("activeSkillVersions", preparedSkills.activeBindings().stream()
                        .map(skill -> skill.getPublisher() + "/" + skill.getStandardName() + "@"
                                + skill.getVersion() + "#" + skill.getSourceSha256())
                        .toList());
                responseMeta.put("skippedSkillVersions", preparedSkills.skippedSkills().stream()
                        .map(skill -> skill.identity() + "@" + skill.version() + ":" + skill.reason())
                        .toList());
                responseMeta.putAll(contextEngineering.safeMetadata());
                if (state.confirmationPending()) {
                    return SupervisorTurnFinalizer.finish(this, state, false, "SUPERVISOR_CONFIRMATION_REQUIRED", state.pendingReason, responseMeta);
                }
                if (incompletePlan) {
                    if (state.unresolvedUnplannedToolAttempts()) {
                        return SupervisorTurnFinalizer.finish(this, state, false, "SUPERVISOR_PLAN_REQUIRED",
                                "未能完成执行规划，本次没有执行业务操作，请重试。", responseMeta);
                    }
                    return SupervisorTurnFinalizer.finish(this, state, false, PLAN_INCOMPLETE_CODE, PLAN_INCOMPLETE_MESSAGE, responseMeta);
                }
                if (directTerminal) {
                    responseMeta.put("decisionMode", "DIRECT");
                    // DIRECT: no supervisor.step / forced final_answer phase event
                } else {
                    state.phases.complete("final-answer", "final_answer",
                            state.forcedFinalAnswer || model.usedSyncFallback()
                                    ? "runtime_fallback"
                                    : "agentscope_tool",
                            "生成最终回答", "最终回答已生成");
                }
                answerPhase.markCompleted();
                SupervisorMiddlewarePipeline.AfterModelOutcome afterMw = effectiveMw.applyAfterModel(
                        mwSpec, firstText(answer, ""), state.userMessage(), resolveTrustedIdentity(request),
                        agent.projectCode(), request.evalContext().isEvaluation());
                if (afterMw.blocked()) {
                    responseMeta.put("guardrailPhase", "AFTER_MODEL");
                    return SupervisorTurnFinalizer.finish(this, state, false, "SUPERVISOR_GUARDRAIL_BLOCKED",
                            afterMw.blockReason(), responseMeta);
                }
                String finalDelivered = afterMw.finalAnswer();
                if (afterMw.piiRedacted()) {
                    responseMeta.put("piiRedacted", true);
                }
                if (holdStreamForAfterGuard && StringUtils.hasText(finalDelivered)
                        && !cancellation.isCancelled() && state.shouldPublishAnswerText()) {
                    request.eventSink().emit("message.delta", Map.of("text", finalDelivered));
                }
                return SupervisorTurnFinalizer.finish(this, state, true, "SUPERVISOR_COMPLETED",
                        finalDelivered, responseMeta);
                }
            }
        } catch (RuntimeSessionBusyException busy) {
            state.phases.terminateActive("failed", busy.getMessage());
            return SupervisorTurnFinalizer.finishWithoutMemory(this, state, false, "RUNTIME_SESSION_BUSY", busy.getMessage(), Map.of());
        } catch (RuntimeSessionOwnershipException ownership) {
            state.phases.terminateActive("failed", ownership.getMessage());
            return SupervisorTurnFinalizer.finishWithoutMemory(this, state, false, "RUNTIME_SESSION_OWNERSHIP_CONFLICT", ownership.getMessage(), Map.of());
        } catch (RuntimeAgentExecutionCancellation.CancellationSignal cancelled) {
            state.answerPhase.markCancelled();
            state.phases.terminateActive("cancelled", "执行已取消");
            return SupervisorTurnFinalizer.finish(this, state, false, "SUPERVISOR_CANCELLED", "本次运行已取消。",
                    Map.of("answerPhase", state.answerPhase.get().name(), "cancelled", true));
        } catch (Exception ex) {
            if (cancellation.isCancelled()
                    || state.answerPhase.get() == AgentScopeAnswerPhase.Phase.CANCELLED) {
                state.answerPhase.markCancelled();
                state.phases.terminateActive("cancelled", "执行已取消");
                return SupervisorTurnFinalizer.finish(this, state, false, "SUPERVISOR_CANCELLED", "本次运行已取消。",
                        Map.of("answerPhase", state.answerPhase.get().name(), "cancelled", true));
            }
            if (deadline.expired()) {
                state.phases.terminateActive("failed", "已达到总超时");
                return SupervisorTurnFinalizer.finishWithoutMemory(this, state, false, "SUPERVISOR_TOTAL_TIMEOUT",
                        "本轮执行已达到总超时。", Map.of("totalTimeoutMs", config.getTotalTimeoutMs()));
            }
            ModelStreamFailure streamFailure = ModelStreamFailure.findIn(ex);
            if (streamFailure != null) {
                log.error("Supervisor model stream failed: agentId={}, sessionId={}, modelInstanceId={}, code={}, finishReason={}",
                        agent == null ? null : agent.id(),
                        request == null || request.input() == null ? null : request.input().get("sessionId"),
                        config == null ? null : config.getModelInstanceId(),
                        streamFailure.code(),
                        streamFailure.finishReason(),
                        ex);
                state.phases.terminateActive("failed", streamFailure.safeMessage());
                return SupervisorTurnFinalizer.finish(this, state, false, streamFailure.code(), streamFailure.safeMessage(),
                        streamFailure.toSafeMetadata());
            }
            String message = rootMessage(ex);
            log.error("Supervisor execution failed: agentId={}, sessionId={}, modelInstanceId={}",
                    agent == null ? null : agent.id(),
                    request == null || request.input() == null ? null : request.input().get("sessionId"),
                    config == null ? null : config.getModelInstanceId(),
                    ex);
            state.phases.terminateActive("failed", message);
            return SupervisorTurnFinalizer.finish(this, state, false, "SUPERVISOR_EXECUTION_FAILED", message, Map.of("exception", message));
        } finally {
            sessionMemoryService.releaseTurn(state.memoryKey(), state.turnLeaseOwner);
        }
    }

    @Override
    public SupervisorResult continueAfterWorkflowInteraction(Map<String, Object> continuation,
                                                             Map<String, Object> workflowResult,
                                                             SupervisorRequest request) {
        return SupervisorTurnFinalizer.continueAfterWorkflowInteraction(this, continuation, workflowResult, request);
    }

    static String personalMemoryInstruction(RuntimeAgentMemoryPolicy policy) {
        return SupervisorPromptSupport.personalMemoryInstruction(policy);
    }

    /**
     * Generic DIRECT terminal: assistant text with no Workflow tool use, no recorded plan,
     * and no waiting interaction. Must not rely on keyword lists.
     */
    private boolean isDirectTerminalResponse(SupervisorRunState state,
                                             String answer,
                                             ReachAiAgentScopeChatModel model) {
        if (state.confirmationPending() || state.forcedFinalAnswer) {
            return false;
        }
        if (state.executionPlan.planCount() != 0 || state.workflowCallCount.get() != 0
                || state.a2aCallCount.get() != 0 || state.managedExecutorCallCount.get() != 0
                || state.handoffCallCount.get() != 0
                || state.capabilitiesUsed() || state.skillScriptsUsed() || state.workspaceUsed()) {
            return false;
        }
        if (state.answerPhase.isPublicFinal()
                || state.answerPhase.get() == AgentScopeAnswerPhase.Phase.COMPLETED
                || state.answerPhase.get() == AgentScopeAnswerPhase.Phase.CANCELLED) {
            return false;
        }
        if (model.didStreamContent()) {
            // PUBLIC_FINAL already streamed tokens — not a buffered DIRECT path
            return false;
        }
        return StringUtils.hasText(answer);
    }

    private String acceptDirectTerminalAnswer(ReachAiAgentScopeChatModel model,
                                              SupervisorRunState state,
                                              String answer) {
        state.markDirectDecision();
        String text = answer == null ? "" : answer.trim();
        if (StringUtils.hasText(text) && !state.request.cancellation().isCancelled()) {
            // contentDeltaSink already maps to message.delta; do not emit twice
            model.publishBufferedDirect(text);
        }
        return text;
    }

    /**
     * 模型未按约定进入 PUBLIC_FINAL 时的确定性补救：强制一次 no-tool 最终流式调用。
     * 不得公开 INTERNAL 文本，不得退回批量 flush。
     * CANCELLED 时 enterPublicFinal 失败则立即停止，绝不启动第二次模型请求。
     * 若首个 no-tool 请求在公开任何正文前发生上下文超限，只共享一次压缩恢复预算。
     * DIRECT terminal 路径禁止调用本方法。
     */
    private String forcePublicFinalPass(ReachAiAgentScopeChatModel model,
                                        SupervisorRunState state,
                                        String internalAnswerHint,
                                        RuntimeAgentExecutionCancellation cancellation,
                                        RuntimeContextEngineeringService.Invocation contextEngineering,
                                        ReActAgent reactAgent,
                                        RuntimeContext runtimeContext) {
        cancellation.throwIfCancelled();
        if (!state.answerPhase.enterPublicFinal()) {
            // CANCELLED / 终态：绝不启动第二次模型请求（含 ToolChoice.None final pass）
            if (cancellation.isCancelled()
                    || state.answerPhase.get() == AgentScopeAnswerPhase.Phase.CANCELLED) {
                throw new RuntimeAgentExecutionCancellation.CancellationSignal();
            }
            throw new IllegalStateException("Cannot enter PUBLIC_FINAL from phase "
                    + state.answerPhase.get().name());
        }
        // forced 路径必须与 explicit begin_final_answer 一致：先发阶段事件再公开 token
        state.forcedFinalAnswer = true;
        state.phases.emit("final-answer", "final_answer", "started", "runtime_fallback",
                "生成最终回答", "正在整理最终回答");
        cancellation.throwIfCancelled();
        SupervisorFinalAnswerGenerator generator = new SupervisorFinalAnswerGenerator(
                model, cancellation, state.request.eventSink(), state.deadline);
        SupervisorFinalAnswerGenerator.Prompt prompt = new SupervisorFinalAnswerGenerator.Prompt(
                state.userMessage(), internalAnswerHint, state.userFacingResultHint(),
                sessionMemoryService.history(state.memoryKey()));
        return generator.generate(prompt, contextEngineering, reactAgent, runtimeContext);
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
