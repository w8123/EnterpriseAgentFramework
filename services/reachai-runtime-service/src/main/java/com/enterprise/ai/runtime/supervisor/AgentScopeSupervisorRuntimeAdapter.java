package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentMemoryPolicy;
import com.enterprise.ai.runtime.agent.RuntimeAgentSkillRepositoryFactory;
import com.enterprise.ai.runtime.agent.RuntimeAgentSkillRepositoryFactory.PreparedSkills;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.agent.RuntimeResolvedWorkflowTarget;
import com.enterprise.ai.runtime.agentscope.AgentScopeAnswerPhase;
import com.enterprise.ai.runtime.agentscope.ModelStreamFailure;
import com.enterprise.ai.runtime.agentscope.ReachAiAgentScopeChatModel;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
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
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static com.enterprise.ai.runtime.supervisor.SupervisorPromptSupport.*;

@org.springframework.stereotype.Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
        name = "eaf.agent.agentscope.enabled", havingValue = "true", matchIfMissing = true)
public class AgentScopeSupervisorRuntimeAdapter extends SupervisorPlatform {

    private static final Logger log = LoggerFactory.getLogger(AgentScopeSupervisorRuntimeAdapter.class);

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
            RuntimeAgentSkillRepositoryFactory skillRepositoryFactory,
            SupervisorMiddlewarePipeline middlewarePipeline,
            SupervisorWorkspaceToolbox workspaceToolbox) {
        super(modelClient, modelStreamClient, controlCatalogClient, workflowQuery, graphSpecExecutor,
                interactionSessionService, sessionMemoryService, policyService, traceService, objectMapper,
                contextEngineeringService, skillRepositoryFactory, middlewarePipeline, workspaceToolbox);
    }


    @Override
    public String interactiveEngine() { return "AGENTSCOPE"; }

    @Override
    SupervisorResult executeNative(SupervisorRequest request, SupervisorExecutionCallCounts continuationCounts) {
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
            var fencedStateStore = sessionMemoryService.stateStoreForTurn(state.memoryKey(), state.turnLeaseOwner);
            if (state.capabilities != null && !state.capabilities.readOnlySession()) {
                state.capabilities.filters.begin(fencedStateStore, state.memoryKey(), config.getId());
            }
            SupervisorMiddlewarePipeline.MiddlewareSpec mwSpec = middlewarePipeline.parse(config);
            SupervisorMiddlewarePipeline.BeforeModelOutcome beforeMw = middlewarePipeline.applyBeforeModel(
                    mwSpec, "", state.userMessage(), input, resolveTrustedIdentity(request),
                    agent.projectCode(), request.evalContext().isEvaluation());
            if (beforeMw.blocked()) {
                return SupervisorTurnFinalizer.finish(this, state, false, "SUPERVISOR_GUARDRAIL_BLOCKED",
                        beforeMw.blockReason(), Map.of("guardrailPhase", "BEFORE_MODEL", "contentStreamed", false));
            }
            state.allowedTool = beforeMw::allowsTool;
            if (request.approvalGrant() != null) {
                if (!state.allowedTool.test(request.approvalGrant().toolName()))
                    return SupervisorTurnFinalizer.finish(this, state, false, "SUPERVISOR_GUARDRAIL_BLOCKED",
                            "当前策略不再允许办理该操作。", Map.of());
                SupervisorResult resumed = SupervisorTurnFinalizer.resumeApprovedAction(this, state);
                if (resumed != null) return resumed;
            }
            boolean outputGuard = mwSpec.configured()
                    && (!mwSpec.redactPiiTypes().isEmpty() || !mwSpec.redactRegexes().isEmpty()
                    || !mwSpec.blockedKeywords().isEmpty() || !mwSpec.blockedRegexes().isEmpty()
                    || StringUtils.hasText(mwSpec.afterModelCapability()));

            boolean holdStreamForAfterGuard = state.usesPolicies() || outputGuard;
            boolean resumedUi = SupervisorUiTools.resumed(state);
            if (resumedUi) {
                state.workflowCallCount.set(request.ui().query().calls());
                if (state.capabilities != null) state.capabilities.prepare(beforeMw::allowsTool);
                boolean read = SupervisorUiTools.dispatch(state, beforeMw::allowsTool);
                if (state.policyTerminal) return WorkflowDelivery.finish(state);
                if (!read) {
                    return SupervisorTurnFinalizer.finish(this, state, false, "AGENT_INPUT_QUERY_FAILED",
                            "无法继续该查询，请核对输入、权限和当前版本后重新提问。", Map.of());
                }
            }

            // The UI can project only the last completed read. Keep tool calls ordered for those turns.
            boolean uiEnabled = !outputGuard && !state.requiredRoute() && SupervisorUiTools.enabled(state, beforeMw::allowsTool);
            boolean parallelReads = !state.usesPolicies() && !uiEnabled && Boolean.TRUE.equals(config.getParallelReadOnly());
            Toolkit toolkit = new Toolkit(ToolkitConfig.builder()
                    .parallel(parallelReads)
                    .build());
            Set<String> registered = new LinkedHashSet<>();
            Consumer<AgentTool> registerPlanTool = tool -> {
                toolkit.registerAgentTool(tool);
                registered.add(tool.getName());
            };
            Consumer<AgentTool> register = tool -> {
                if (!state.requiredRoute()) registerPlanTool.accept(tool);
            };
            if (!resumedUi) registerPlanTool.accept(SupervisorToolFactoryAndDelegationRunner.planTool(state));
            register.accept(SupervisorToolFactoryAndDelegationRunner.finalAnswerTool(state));
            if (!resumedUi) {
                for (RuntimeResolvedWorkflowTarget target : state.targets()) {
                    if (beforeMw.allowsTool(target.tool().getToolName())) {
                        registerPlanTool.accept(SupervisorToolFactoryAndDelegationRunner.workflowTool(state, target.tool(), target));
                    }
                }
            }
            if (!resumedUi && !state.requiredRoute()) {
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
                if (state.personalMemory != null) {
                    state.personalMemory.tools().stream()
                            .filter(t -> beforeMw.allowsTool(t.getName()))
                            .forEach(register);
                }

                SupervisorMarketTools.register(state, market, beforeMw::allowsTool, registered, register);
                state.plugins = SupervisorPluginExtensions.open(state, pluginCatalog, pluginTools);
                if (state.plugins != null) {
                    state.plugins.onMessage("message.received", state.userMessage());
                    state.plugins.register(beforeMw::allowsTool, registered, register);
                }
            }
            if (uiEnabled) SupervisorUiTools.register(state, beforeMw::allowsTool, registered, register);

            // The shortcut paths record plans too. They must see the same effective grants as the model.
            state.executionPlan.restrictToRegistered(registered);
            if (!state.usesPolicies() && !resumedUi && request.approvalGrant() == null && !(input.get("officeFileIds") instanceof List<?> files && !files.isEmpty())) {
                SupervisorResult shortcut = SupervisorTurnFinalizer.tryRuleFirstPageQuery(this, state);
                if (shortcut == null) shortcut = SupervisorTurnFinalizer.tryRememberedDirectFlow(this, state);
                if (shortcut != null) return shortcut;
            }

            AgentScopeAnswerPhase answerPhase = state.answerPhase;
            var coverage = new BusinessAnswerCoverage(state);
            ReachAiAgentScopeChatModel model = new ReachAiAgentScopeChatModel(
                    config.getModelInstanceId(),
                    modelClient,
                    modelStreamClient,
                    objectMapper,
                    text -> {
                        if (!holdStreamForAfterGuard && !coverage.buffering()
                                && (state.capabilities == null || state.capabilities.collectionNotice() == null)
                                && text != null && !text.isEmpty()
                                && !cancellation.isCancelled()
                                && state.shouldPublishAnswerText()) {
                            request.eventSink().emit("message.delta", Map.of("text", text));
                        }
                    },
                    answerPhase, businessContext == null ? () -> "" : businessContext.forRounds(request,
                            () -> state.capabilities != null && state.capabilities.initialPageInvalidated()));
            model.bindProject(agent.modelBillingScope());
            boolean pinnedModel = com.enterprise.ai.runtime.model.AgentModelSelection.read(config.getConfigJson()).isPresent();
            if (pinnedModel) model.pinModel();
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
                                    state.turnLeaseOwner,
                                    RuntimeAgentMemoryPolicy.of(config), agent.modelBillingScope(), pinnedModel);
            cancellation.onCancel(() -> {
                answerPhase.markCancelled();
                model.cancelActiveStream();
                contextEngineering.cancel();
            });
            GenerateOptions options = GenerateOptions.builder()
                    .temperature(0.1D)
                    .parallelToolCalls(parallelReads)
                    .build();
            Hook publicFinalHook = SupervisorFinalAnswerGenerator.publicFinalHook(answerPhase);
            try (PreparedSkills preparedSkills = resumedUi || skillRepositoryFactory == null
                    ? new PreparedSkills(List.of(), List.of(), "")
                    : request.skills() != null && request.skills().stream().anyMatch(skill -> skill != null
                            && "INDEPENDENT".equalsIgnoreCase(skill.getVisibility()))
                        ? skillRepositoryFactory.prepareForApplication(request.skills(), agent.projectCode(),
                                "AGENT", agent.projectId() == null ? agent.id() : null)
                        : skillRepositoryFactory.prepare(request.skills(), agent.projectCode())) {
                var skillTrustedIdentity = resolveTrustedIdentity(request);
                SupervisorSandboxConfig sandboxConfig = SupervisorSandboxConfig.parse(
                        objectMapper, config.getConfigJson());
                String officeAgentId = java.util.Objects.equals(agent.keySlug(), input.get("agentId"))
                        && agent.keySlug() != null
                        ? agent.keySlug() : agent.id();
                String sandboxSource = SupervisorSandboxConfig.agentSource(agent.keySlug(), agent.id());
                state.skillScripts = state.requiredRoute() || resumedUi || skillScriptToolbox == null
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
                    if (sandboxConfig.enabled() && sandboxConfig.readFiles() && sandboxConfig.visionEnabled()
                            && input.containsKey("officeFileIds")) {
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
                String instructions = promptReferences.agent(agent.projectId(),
                        agent.projectCode() == null ? agent.id() : null, config.getSystemPrompt());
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
                            + (state.workspace == null ? 0 : SupervisorWorkspaceToolbox.MAX_CALLS)
                            + (state.personalMemory == null ? 0 : state.personalMemory.maxCalls())))
                    .generateOptions(options)
                    .hook(publicFinalHook)
                    .hook(coverage.hook(model))
                    .hook(new SupervisorInteractionPauseHook(() -> state.policyTerminal || state.confirmationPending()
                            || state.unplannedToolAttemptLimitReached()
                            || state.pageActionPreconditionFailed
                            || state.publicReadRefusal != null
                            || state.verifiedReadAnswer != null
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
                if (state.policyTerminal) return WorkflowDelivery.finish(state);
                if (state.requiredRoute() && !state.confirmationPending()) {
                    return SupervisorTurnFinalizer.finish(this, state, false, "AGENT_WORKFLOW_REQUIRED",
                            "必须通过指定流程办理，本次未完成。请核对流程所需信息。", Map.of());
                }
                if (state.pageActionPreconditionFailed) {
                    state.answerPhase.markFailed();
                    state.phases.terminateActive("failed", "页面操作条件不满足");
                    return SupervisorTurnFinalizer.finish(this, state, false, "PAGE_BRIDGE_PRECONDITION_FAILED",
                            "页面操作条件不满足，本次未完成，请检查输入后重试。", Map.of("contentStreamed", false));
                }
                if (state.publicReadRefusal != null) return SupervisorTurnFinalizer.finishReadRefusal(this, state);
                String answer = response == null ? null : response.getTextContent();
                boolean directTerminal = SupervisorFinalAnswerGenerator.isDirectTerminalResponse(state, answer, model);
                boolean incompletePlan = !state.confirmationPending()
                        && state.finalAnswerBlockReason() != null;
                if (!state.confirmationPending() && !incompletePlan && state.deterministicKnowledgeAnswer == null
                        && state.verifiedReadAnswer == null && !model.didStreamContent()) {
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
                } else if (state.verifiedReadAnswer != null && !model.didStreamContent()) {
                    cancellation.throwIfCancelled();
                    if (!answerPhase.enterPublicFinal()) {
                        throw new IllegalStateException("Cannot deliver a verified display after termination");
                    }
                    state.forcedFinalAnswer = true;
                    state.phases.emit("final-answer", "final_answer", "started", "runtime_fallback",
                            "生成最终回答", "正在交付已核实的查询结果");
                    answer = state.verifiedReadAnswer;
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
                    answer = SupervisorFinalAnswerGenerator.acceptDirectTerminalAnswer(model, state, answer);
                } else if (!model.didStreamContent()) {
                    // 模型未进入 PUBLIC_FINAL：不得公开 INTERNAL 文本；确定性补救一次 no-tool final pass
                    answer = SupervisorFinalAnswerGenerator.forcePublicFinalPass(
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
                // A forced final pass does not go through AgentScope's reasoning hooks.
                if (state.forcedFinalAnswer && coverage.buffering() && !state.confirmationPending() && !incompletePlan) {
                    answer = coverage.check(model, answer).block(deadline.remaining());
                    cancellation.throwIfCancelled();
                }
                responseMeta.putAll(model.safeStreamMetadata());
                responseMeta.putAll(model.safeRoundDiagnostics());
                coverage.diagnose(responseMeta);
                responseMeta.put("contentStreamed", model.didStreamContent() && state.presentationLimit == null);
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
                    if (state.missingRequestedUi()) {
                        return SupervisorTurnFinalizer.finish(this, state, false, "INTERACTIVE_PRESENTATION_INCOMPLETE",
                                "未能按要求生成可验证的交互内容，请调整查询条件。", responseMeta);
                    }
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
                if (state.presentationLimit != null) answer = state.presentationLimit.notice();
                String readNotice = state.capabilities == null ? null : state.capabilities.collectionNotice();
                if (readNotice != null) answer = StringUtils.hasText(answer) ? readNotice + "\n\n" + answer : readNotice;
                SupervisorMiddlewarePipeline.AfterModelOutcome afterMw = middlewarePipeline.applyAfterModel(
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
                if ((holdStreamForAfterGuard || readNotice != null || coverage.buffering()) && StringUtils.hasText(finalDelivered)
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
            String message = "本次运行遇到异常，请核对运行记录。涉及写入时，请先确认办理结果。";
            log.error("Supervisor execution failed: traceId={}, agentId={}, sessionId={}, modelInstanceId={}",
                    trace.traceId(),
                    agent == null ? null : agent.id(),
                    request == null || request.input() == null ? null : request.input().get("sessionId"),
                    config == null ? null : config.getModelInstanceId(),
                    ex);
            state.phases.terminateActive("failed", message);
            return SupervisorTurnFinalizer.finish(this, state, false, "SUPERVISOR_EXECUTION_FAILED", message, Map.of());
        } finally {
            sessionMemoryService.releaseTurn(state.memoryKey(), state.turnLeaseOwner);
        }
    }


}
