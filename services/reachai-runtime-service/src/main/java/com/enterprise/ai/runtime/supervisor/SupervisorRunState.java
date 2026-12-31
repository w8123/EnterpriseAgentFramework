package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentMemoryPolicy;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.InputDefaults;
import com.enterprise.ai.runtime.agent.RuntimeAgentToolCatalogMode;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeResolvedWorkflowTarget;
import com.enterprise.ai.runtime.agentscope.AgentScopeAnswerPhase;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionPresentationPolicy;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryKey;
import com.enterprise.ai.runtime.supervisor.SupervisorExecutionTraceService.TraceHandle;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.RemoteAgentBinding;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorRequest;
import io.agentscope.core.message.ToolResultBlock;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import static com.enterprise.ai.runtime.supervisor.SupervisorPromptSupport.*;

/**
 * Per-turn mutable execution state, plan tracking, capability session binding, and direct-flow
 * admission for {@link SupervisorPlatform}.
 */
final class SupervisorRunState {

    final SupervisorPlatform adapter;
    final com.enterprise.ai.runtime.agent.AgentExecutionPolicies policies;
    final java.util.List<Map<String, Object>> sopRuns = new java.util.concurrent.CopyOnWriteArrayList<>();
    Map<String,Object> priorUsage = Map.of();
    volatile WorkflowDelivery delivery;
    volatile SopPlan sopPlan;
    volatile com.enterprise.ai.runtime.decision.DecisionEngines.Session decisionSession;
    volatile java.util.function.Predicate<String> allowedTool = name -> false;
    final AtomicInteger extraReads = new AtomicInteger();
    volatile boolean policyTerminal;

    boolean requiredRoute() { return policies.required() != null; }
    boolean usesPolicies() { return !policies.workflows().isEmpty(); }
    boolean externalEngine() { return policies.engineProfile() != null; }

    String policyHint(RuntimeResolvedWorkflowTarget target) {
        var choice = policies.workflows().get(target.tool().getWorkflowId());
        if (choice == null) return "";
        String route = switch (choice.routing()) {
            case REQUIRED -> " This is the only permitted workflow for this task. Never bypass it.";
            case PREFER -> " Prefer this workflow when applicable.";
            case AUTO -> "";
        };
        return "; " + choice.mode() + route + (choice.mode() == com.enterprise.ai.runtime.agent.AgentExecutionPolicies.Mode.SMART
                ? " Use the published SOP. Runtime checks each adjustment." : " Must be the final planned step. Runtime delivers its answer.");
    }
    final String runtimeType;
    final SupervisorRequest request;
    final SupervisorDeadline deadline;
    final TraceHandle trace;
    final SupervisorExecutionPlanState executionPlan;
    final AgentScopeAnswerPhase answerPhase = new AgentScopeAnswerPhase();
    final AtomicInteger workflowCallCount = new AtomicInteger();
    final AtomicInteger marketCallCount = new AtomicInteger();
    final List<Map<String, Object>> marketReceipts = new java.util.concurrent.CopyOnWriteArrayList<>();
    final List<Map<String, Object>> appliedDefaults = new java.util.concurrent.CopyOnWriteArrayList<>();
    final AtomicInteger a2aCallCount = new AtomicInteger();
    final AtomicInteger managedExecutorCallCount = new AtomicInteger();
    final AtomicInteger handoffCallCount = new AtomicInteger();
    final AtomicInteger unplannedToolAttemptCount = new AtomicInteger();
    final AtomicInteger guardDenyCount = new AtomicInteger();
    final AtomicInteger approvalCount = new AtomicInteger();
    SupervisorPluginExtensions plugins;
    final SupervisorExecutionPhases phases;
    final List<RuntimeResolvedWorkflowTarget> targets = new ArrayList<>();
    final ReentrantReadWriteLock workflowExecutionLock = new ReentrantReadWriteLock(true);
    /**
     * parallelReadOnly 下可能同时有多个活动 Workflow；请求取消时必须全部 cancel。
     * Cooperative cancellation：停止后续节点与可取消资源，不回滚已发生的外部副作用。
     */
    final Set<RuntimeGraphSpecExecutionCancellation> activeWorkflowCancellations =
            ConcurrentHashMap.newKeySet();
    final String sessionId;
    final String userId;
    final RuntimeSessionMemoryKey memoryKey;
    final String turnId;
    final String userMessage;
    final String memoryUserMessage;
    final ManagedExecutorAgentDelegationService.DelegationPolicy managedExecutorPolicy;
    final Set<String> managedExecutorToolNames;
    final List<SupervisorAgentHandoffService.HandoffTarget> handoffTargets;
    /** Null unless this configuration and this verified employee may use the project's capabilities. */
    final SupervisorProjectCapabilityToolbox.Session capabilities;
    final boolean maySuggestWriteDraft;
    /** Null unless the turn carries an explicit, contract-valid workspace input. */
    final SupervisorWorkspaceToolbox.Session workspace;
    /** Null unless this verified interactive user turn enables personal memory read or explicit write tools. */
    final SupervisorPersonalMemoryToolbox.Session personalMemory;
    /** Populated when active Skills include SANDBOX_REVIEWED scripts and a Skill sandbox backend is enabled. */
    volatile SupervisorSkillScriptToolbox.Session skillScripts;
    volatile String pendingInteractionId;
    volatile String pendingInteractionKind;
    volatile String pendingReason;
    volatile Object pendingUiRequest;
    /** Latest non-blocking Workflow presentation to surface with the final Agent response. */
    volatile Object displayUiRequest;
    // Set only by the authorized presentation tool on a resumed read, never by a workflow hint.
    volatile String verifiedReadAnswer;
    volatile com.enterprise.ai.runtime.interaction.a2ui.PresentationLimit presentationLimit;
    volatile String uiDiagnostic;
    volatile int uiColumn = -1;
    InteractiveIntent uiIntent = InteractiveIntent.NONE;

    boolean missingRequestedUi() {
        return displayUiRequest == null && !confirmationPending() && publicReadRefusal == null
                && uiIntent.requiresCard(userMessage(), SupervisorUiTools.resumed(this))
                && uiIntent.applicable(request.ui().projections(), request.ui().typedInput());
    }
    /** Safe normalized evidence from the latest completed Workflow, never raw business rows. */
    volatile Map<String, Object> lastWorkflowResultSummary = Map.of();
    volatile String knowledgeNoEvidenceCandidate;
    volatile String knowledgeUnavailableCandidate;
    /** Reply text of a direct flow (see SupervisorDirectFlowAnswer) waiting to be delivered as-is. */
    volatile String directFlowCandidate;
    /** True once a direct-flow tool was admitted without a model-written plan in this run. */
    volatile boolean workflowBusinessData;
    volatile boolean directFlow;
    volatile String directFlowToolName;
    volatile Set<String> directFlowToolNames;
    volatile String deterministicKnowledgeAnswer;
    volatile String publicReadRefusal;
    volatile String unconfirmedOutcomeCode;
    volatile boolean pageActionPreconditionFailed;
    String approvalResultHint;
    boolean approvalConsumed;
    /** DIRECT | PLANNED | WORKFLOW — 不得把 implicit audit 算作主动规划。 */
    volatile String decisionMode = "DIRECT";
    volatile boolean implicitDirectDecision = false;
    /** true = Runtime forced PUBLIC_FINAL，而非模型主动 begin_final_answer。 */
    volatile boolean forcedFinalAnswer = false;
    volatile long traceBeginMs;
    volatile String turnLeaseOwner;
    volatile boolean agentStateContainsTurn;

    SupervisorRunState(SupervisorPlatform adapter, SupervisorRequest request, TraceHandle trace, List<RuntimeResolvedWorkflowTarget> resolvedTargets,
                     SupervisorExecutionCallCounts continuationCounts, SupervisorDeadline deadline) {
        this(adapter, request, trace, resolvedTargets, continuationCounts, deadline, adapter.interactiveEngine());
    }

    SupervisorRunState(SupervisorPlatform adapter, SupervisorRequest request, TraceHandle trace,
                       List<RuntimeResolvedWorkflowTarget> resolvedTargets, SupervisorExecutionCallCounts continuationCounts,
                       SupervisorDeadline deadline, String runtimeType) {
        this.runtimeType = runtimeType;
        policies = com.enterprise.ai.runtime.agent.AgentExecutionPolicies.parse(adapter.objectMapper, request.config().getConfigJson());
        boolean readOnlyPlanner = externalEngine() || requiredRoute() || runtimeType != null && !runtimeType.equals(adapter.interactiveEngine());
        this.deadline = deadline;
        this.adapter = adapter;
        this.request = request;
        this.phases = new SupervisorExecutionPhases(request.eventSink());
        this.trace = trace;
        WorkflowExecutionIdentity trustedIdentity = resolveTrustedIdentity(request);
        this.managedExecutorPolicy = readOnlyPlanner || adapter.managedExecutorDelegationService == null
                ? ManagedExecutorAgentDelegationService.DelegationPolicy.disabled()
                : request.evalContext().isEvaluation()
                        ? adapter.managedExecutorDelegationService.resolveEvaluationPolicy(
                                request.config(), request.agent().projectCode())
                        : adapter.managedExecutorDelegationService.resolvePolicy(request.config(), trustedIdentity);
        this.managedExecutorToolNames = readOnlyPlanner || adapter.managedExecutorDelegationService == null
                ? Set.of()
                : adapter.managedExecutorDelegationService.availableTools(
                        this.managedExecutorPolicy, request.input());
        this.handoffTargets = readOnlyPlanner || adapter.agentHandoffService == null
                ? List.of()
                : adapter.agentHandoffService.resolveTargets(request.agent(), request.config(), request.input());
        boolean suggestDraft = false;
        if (adapter.capabilityToolbox == null || request.evalContext().isEvaluation()) {
            this.capabilities = null;
        } else if (RuntimeAgentToolCatalogMode.projectCapabilities(request.config().getToolCatalogMode())) {
            SupervisorToolPolicyService.PolicyDecision capabilityAccess = adapter.policyService
                    .evaluateProjectCapabilityAccess(request.agent(), request.config(), request.input(),
                            trustedIdentity, trace);
            if (capabilityAccess.allowed()) {
                // Write-only applications deliberately have no read toolbox. Reuse the same employee policy check.
                suggestDraft = !readOnlyPlanner && continuationCounts == null
                        && SupervisorPromptSupport.maySuggestWriteDraft(request, trustedIdentity);
                this.capabilities = readOnlyPlanner
                        ? adapter.capabilityToolbox.openReadOnly(request.config(), trustedIdentity, capabilityHost())
                        : adapter.capabilityToolbox.open(request.config(), trustedIdentity, capabilityHost());
            } else {
                this.guardDenyCount.incrementAndGet();
                this.capabilities = null;
            }
        } else {
            this.capabilities = null;
        }
        this.maySuggestWriteDraft = suggestDraft;
        this.workspace = readOnlyPlanner
                ? null
                : adapter.workspaceToolbox.open(request.input(), workspaceHost());
        this.memoryKey = request.evalContext().isEvaluation() || trustedIdentity.isPersonal()
                ? adapter.sessionMemoryService.resolveTransient(
                        request.agent(), text(request.input().get("sessionId")), trustedIdentity)
                : adapter.sessionMemoryService.resolve(
                        request.agent(), text(request.input().get("sessionId")), trustedIdentity,
                        RuntimeAgentMemoryPolicy.of(request.config()));
        this.sessionId = memoryKey.publicSessionId();
        this.userId = memoryKey.persistent() ? memoryKey.trustedUserId() : "anonymous";
        this.personalMemory = trustedIdentity.isPersonal() || readOnlyPlanner || adapter.personalMemoryToolbox == null
                ? null
                : adapter.personalMemoryToolbox.open(
                        request.agent(),
                        RuntimeAgentMemoryPolicy.of(request.config()),
                        trustedIdentity,
                        this.sessionId,
                        trace.traceId(),
                        request.evalContext().isEvaluation(),
                        this::toolBlockedReason,
                        this.phases,
                        request.memoryGrant(), request.personalMemory());
        this.turnId = firstText(text(request.input().get("__memoryTurnId")),
                text(request.input().get("interactionId")), UUID.randomUUID().toString());
        this.userMessage = firstText(naturalLanguageText(request.input().get("userInput")),
                naturalLanguageText(request.input().get("message")), "");
        if (capabilities != null) {
            String agent = java.util.Objects.equals(request.agent().keySlug(), request.input().get("agentId"))
                    ? request.agent().keySlug() : request.agent().id();
            capabilities.bindPages(text(request.input().get("sessionId")), agent, trustedIdentity.roles(), userMessage, trace.traceId());
        }
        this.memoryUserMessage = firstText(
                naturalLanguageText(request.input().get("__memoryUserMessage")), userMessage);
        if (resolvedTargets != null && !resolvedTargets.isEmpty()) {
            resolvedTargets.stream().filter(t -> policies.allows(t.tool().getWorkflowId())).forEach(targets::add);
        }
        this.executionPlan = new SupervisorExecutionPlanState(permittedExecutionToolNames(), adapter.repeatableToolNames(targets),
                request.config().getMaxReplans(), request.config().getMaxPlanSteps(), request.config().getMaxWorkflowCalls());
        seedContinuation(request.input());
        if ((continuationCounts != null || request.approvalGrant() != null)
                && request.input().get("__supervisorContinuation") instanceof Map<?,?> saved)
            WorkflowTurnEvidence.restore(this, saved);
        // Only the owner-validated continuation path supplies these counts, never request input.
        if (continuationCounts != null) {
            restoreCounts(continuationCounts);
        }
        // 每个 RunState 只注册一次：请求取消时扇出到所有活动 Workflow
        request.cancellation().onCancel(() -> {
            for (RuntimeGraphSpecExecutionCancellation workflowCancel : activeWorkflowCancellations) {
                workflowCancel.cancel();
            }
        });
    }

    RuntimeSessionMemoryKey memoryKey() {
        return memoryKey;
    }

    String turnId() {
        return turnId;
    }

    boolean hasUnexecutedPageRequest() {
        return !confirmationPending() && workflowCallCount.get() == 0 && a2aCallCount.get() == 0
                && managedExecutorCallCount.get() == 0 && (capabilities == null || !capabilities.pageExecuted())
                && !workspaceUsed() && isConcretePageRequest(userMessage);
    }

    boolean hasUnexecutedEmbedMutation() {
        WorkflowExecutionIdentity identity = resolveTrustedIdentity(request);
        return !confirmationPending() && workflowCallCount.get() == 0 && a2aCallCount.get() == 0
                && managedExecutorCallCount.get() == 0 && !capabilitiesUsed() && !workspaceUsed()
                && !personalMemoryMutated() && identity != null
                && identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION && identity.canResolveUserAcl()
                && isConcreteEmbedMutation(userMessage);
    }

    boolean personalMemoryMutated() {
        return personalMemory != null && personalMemory.mutationExecuted();
    }

    boolean employeeCapabilityTurn() {
        if (capabilities == null || request.evalContext().isEvaluation()) return false;
        var identity = resolveTrustedIdentity(request);
        return identity != null && identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION
                && identity.canResolveUserAcl();
    }

    int personalMemoryCallCount() {
        return personalMemory == null ? 0 : personalMemory.totalCalls();
    }

    private String toolBlockedReason() {
        if (request.cancellation().isCancelled() || deadline.expired()) return "当前轮次已取消或超时";
        if (policyTerminal) return "当前工作流已返回结果";
        if (confirmationPending()) return "当前轮次正在等待人工确认，暂停其他工具调用";
        if (unconfirmedOutcomeCode != null) return "前序写入结果未确认，暂停其他工具调用";
        return null;
    }

    boolean shouldPublishAnswerText() {
        return presentationLimit == null && !WorkflowInteractionPresentationPolicy.isCardOnly(displayUiRequest);
    }

    @SuppressWarnings("unchecked")
    void seedContinuation(Map<String, Object> input) {
        executionPlan.restore(input);
        if (executionPlan.snapshot().recordedPlan() != null) decisionMode = "PLANNED";
        if (request.approvalGrant() != null
                && input.get("__supervisorContinuation") instanceof Map<?, ?> continuation) {
            restoreCounts(SupervisorExecutionCallCounts.parse(continuation.get("executionCallCounts")));
        }
    }

    private void restoreCounts(SupervisorExecutionCallCounts counts) {
        counts.validateBudget(request.config().getMaxWorkflowCalls());
        workflowCallCount.set(counts.workflow());
        a2aCallCount.set(counts.a2a());
        managedExecutorCallCount.set(counts.managed());
        handoffCallCount.set(counts.handoff());
    }

    synchronized SupervisorExecutionCallCounts callCounts() {
        return new SupervisorExecutionCallCounts(workflowCallCount.get(), a2aCallCount.get(),
                managedExecutorCallCount.get(), handoffCallCount.get());
    }

    synchronized int beginPlannedCall(AtomicInteger counter) {
        deadline.remaining();
        if (callCounts().total() >= request.config().getMaxWorkflowCalls()) return 0;
        return counter.incrementAndGet();
    }

    Map<String, Object> approvalInput() {
        var input = executionPlan.approvalInput(request.input(), callCounts().snapshot());
        if (externalEngine() || usesPolicies()) {
            var checkpoint = schemaFromObject(input.get("__supervisorContinuation"));
            WorkflowTurnEvidence.save(this, checkpoint);
            input.put("__supervisorContinuation", checkpoint);
        }
        return input;
    }

    String invocationMessage() {
        return approvalResultHint == null ? userMessage() : userMessage() + "\n\n" + approvalResultHint;
    }

    List<RuntimeResolvedWorkflowTarget> targets() { return List.copyOf(targets); }

    Set<String> managedExecutorToolNames() {
        return managedExecutorToolNames;
    }

    boolean capabilitiesUsed() {
        return capabilities != null && capabilities.used();
    }

    int capabilityCallCount() {
        return capabilities == null ? 0 : capabilities.callCount();
    }

    boolean skillScriptsUsed() {
        return skillScripts != null && skillScripts.used();
    }

    int skillScriptCallCount() {
        return skillScripts == null ? 0 : skillScripts.callCount();
    }

    int sandboxCodeCallCount() {
        return skillScripts == null ? 0 : skillScripts.codeCallCount();
    }

    boolean workspaceUsed() {
        return workspace != null && workspace.used();
    }

    int workspaceCallCount() {
        return workspace == null ? 0 : workspace.callCount();
    }

    SupervisorWorkspaceToolbox.Host workspaceHost() {
        return new SupervisorWorkspaceToolbox.Host() {
            @Override public String blockedReason() {
                if (unconfirmedOutcomeCode != null) {
                    return "An operation outcome is unconfirmed; do not execute more tools in this run";
                }
                return confirmationPending()
                        ? "An execution tool is waiting for user confirmation; do not call another tool" : null;
            }

            @Override public void throwIfCancelled() {
                request.cancellation().throwIfCancelled();
            }

            @Override public void phase(String stepId, String toolName, String state, String title, String detail) {
                phases.emit(stepId, "workspace_tool", state, "workspace_toolbox", title, detail);
            }
        };
    }

    SupervisorSkillScriptToolbox.Host skillScriptHost() {
        return new SupervisorSkillScriptToolbox.Host() {
            @Override public String blockedReason() {
                if (unconfirmedOutcomeCode != null) {
                    return "An operation outcome is unconfirmed; do not execute more tools in this run";
                }
                return confirmationPending()
                        ? "An execution tool is waiting for user confirmation; do not call another tool" : null;
            }

            @Override public void throwIfCancelled() {
                request.cancellation().throwIfCancelled();
            }

            @Override public void phase(String stepId, String state, String title, String detail) {
                phases.emit(stepId, "skill_script", state, "skill_sandbox", title, detail);
            }

            @Override public void codePhase(String stepId, String state, String title, String detail) {
                phases.emit(stepId, "sandbox_code", state, "skill_sandbox", title, detail);
            }

            @Override public void trace(com.enterprise.ai.runtime.agent.RuntimeAgentSkillBindingSnapshot binding,
                                        String scriptPath,
                                        int argCount,
                                        com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ExecutionResult result,
                                        long elapsedMs) {
                adapter.traceService.skillScriptExecution(trace, request.agent(), request.config(), request.input(),
                        binding, scriptPath, argCount, result, elapsedMs);
            }

            @Override public void traceCode(String source,
                                            String environmentId,
                                            String runtime,
                                            int codeBytes,
                                            int stdinLength,
                                            int artifactCount,
                                            com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ExecutionResult result,
                                            long elapsedMs) {
                adapter.traceService.sandboxCodeExecution(trace, request.agent(), request.config(), request.input(),
                        source, environmentId, runtime, codeBytes, stdinLength, artifactCount, result, elapsedMs);
            }
        };
    }

    void collectAppliedDefaults(Map<String,Object> metadata) {
        if (metadata == null || !(metadata.get("personalMemoryActions") instanceof List<?> receipts)) return;
        for (Object item : receipts) {
            if (!(item instanceof Map<?,?> entry) || !(entry.get("appliedDefaults") instanceof List<?> fields)) continue;
            boolean success = "APPLIED".equals(entry.get("action"));
            if (success || "APPLIED_FAILED".equals(entry.get("action"))) {
                recordDefaults(fields.stream().filter(String.class::isInstance).map(String.class::cast).toList(), success);
            }
        }
    }

    private void recordDefaults(List<String> fields, boolean success) {
        List<String> names = fields.stream().filter(StringUtils::hasText)
                .filter(name -> name.length() <= 128).distinct().limit(32).toList();
        if (names.isEmpty()) return;
        appliedDefaults.add(Map.of("action", success ? "APPLIED" : "APPLIED_FAILED", "appliedDefaults", names,
                "message", (success ? "本次查询采用了默认条件：" : "请求使用了默认条件，但查询失败：") + String.join("、", names)));
    }

    SupervisorProjectCapabilityToolbox.Host capabilityHost() {
        var calendarMonth = BusinessMetricChecks.currentMonth(request.input(), java.time.Instant.now());
        return new SupervisorProjectCapabilityToolbox.Host() {
            @Override public String ownerProjectCode() { return request.agent().projectCode(); }
            @Override public String question() { return userMessage(); }
            @Override public java.time.YearMonth currentMonth() { return calendarMonth; }

            @Override public InputDefaults inputDefaults() {
                var grant = request.memoryGrant();
                if ((!grant.defaults() && !grant.defaultsUnavailable()) || request.identity() == null
                        || request.identity().source() != WorkflowExecutionIdentity.Source.EMBED_SESSION
                        || !StringUtils.hasText(grant.turnId()) || !StringUtils.hasText(sessionId)) return null;
                return new InputDefaults(grant.defaultsUnavailable() ? 2 : 1, "EMBED_SESSION", grant.defaults(),
                        request.agent().id(), sessionId, grant.turnId());
            }

            @Override public void appliedDefaults(List<String> fields, boolean success) {
                recordDefaults(fields, success);
            }

            @Override public List<Map<String, Object>> readOutput(Object output) {
                if (request.ui() == null) return List.of();
                // Decode only complete SDK success envelopes, never JSON embedded in prose.
                if (request.ui().typedInput() && output instanceof Map<?,?> row && row.get("data") instanceof String)
                    output = BusinessArgumentDependencies.evidence(row);
                request.ui().received(adapter.objectMapper, output);
                return request.ui().projections();
            }

            @Override public void pageFailed(String code) {
                if ("PAGE_BRIDGE_PRECONDITION_FAILED".equals(code)) pageActionPreconditionFailed = true;
                unconfirmedOutcomeCode = code;
            }

            @Override public String blockedReason() {
                if (unconfirmedOutcomeCode != null) {
                    return "An operation outcome is unconfirmed; do not execute more tools in this run";
                }
                return confirmationPending()
                        ? "An execution tool is waiting for user confirmation; do not call another tool" : null;
            }

            @Override public void throwIfCancelled() {
                request.cancellation().throwIfCancelled();
                deadline.remaining();
            }

            @Override public void phase(String stepId, String name, String state, String title, String detail) {
                phases.emit(stepId, name, state, "capability_toolbox", title, detail);
            }

            @Override public void trace(String toolName, Map<String, Object> input, Map<String, Object> outcome,
                                        boolean success, String code, long elapsedMs) {
                adapter.traceService.capability(trace, request.agent(), request.config(), request.input(), toolName,
                        input, outcome, success, code, elapsedMs);
            }
        };
    }

    ManagedExecutorAgentDelegationService.DelegationPolicy managedExecutorPolicy() {
        return managedExecutorPolicy;
    }

    String sessionId() {
        return sessionId;
    }

    String userId() {
        return userId;
    }

    String userMessage() {
        return userMessage;
    }

    String memoryUserMessage() {
        return memoryUserMessage;
    }

    void rememberWorkflowResultSummary(Map<String, Object> summary) {
        if (summary != null && !summary.isEmpty()) {
            lastWorkflowResultSummary = Map.copyOf(summary);
        }
    }

    String singleKnowledgeNoEvidenceAnswer() {
        var plan = executionPlan.snapshot();
        String candidate = knowledgeNoEvidenceCandidate != null ? knowledgeNoEvidenceCandidate : directFlowCandidate;
        return candidate != null && workflowCallCount.get() == 1
                && a2aCallCount.get() == 0 && managedExecutorCallCount.get() == 0
                && !capabilitiesUsed() && !skillScriptsUsed() && !workspaceUsed()
                && plan.planCount() == 1 && plan.plannedToolNames().size() == 1 && plan.cursor() == 1
                && !confirmationPending() && displayUiRequest == null && request.approvalGrant() == null
                ? candidate : null;
    }

    boolean soleReadRequest() {
        var plan = executionPlan.snapshot();
        return !confirmationPending() && displayUiRequest == null && unconfirmedOutcomeCode == null
                && request.approvalGrant() == null && workflowCallCount.get() == 1
                && !capabilitiesUsed() && !skillScriptsUsed() && !workspaceUsed()
                && managedExecutorCallCount.get() == 0 && a2aCallCount.get() == 0
                && plan.planCount() == 1 && plan.plannedToolNames().size() == 1;
    }

    /** A refused first read can settle a single query. Any earlier operation, retry plan or
     * outstanding interaction retains its normal partial-failure and confirmation semantics. */
    boolean canDeliverReadRefusal(RuntimeGraphSpecExecutionResult result, RuntimeAgentWorkflowToolSnapshot tool) {
        if (!Boolean.TRUE.equals(tool.getReadOnly()) || result.singleReadRefusal() == null || !soleReadRequest()) return false;
        var plan = executionPlan.snapshot();
        return List.of(tool.getToolName()).equals(plan.plannedToolNames()) && plan.cursor() == 0;
    }

    String userFacingResultHint() {
        if (approvalResultHint != null) return approvalResultHint;
        if (employeeCapabilityTurn() && capabilities.callCount() > 0 && workflowCallCount.get() == 0
                && workspace == null && !capabilities.pageExecuted() && capabilities.approvalPendingCount() == 0) {
            return "直接回答本轮员工问题。要求列表格时用 Markdown 表格并包含名称列。计算式用普通文字，不用 LaTeX。"
                    + BusinessAnswerCoverage.periodGuidance(capabilities.verifiedPeriod())
                    + "只列匹配项，省略被排除记录的单号、数字和举例。"
                    + "制度只引用原文明确规定的内容，不要补充未经证实的操作入口、按钮名称、系统行为或代办承诺。"
                    + SupervisorPromptSupport.estimateGuidance(userMessage());
        }
        Map<String, Object> pageAction = schemaFromObject(lastWorkflowResultSummary.get("pageAction"));
        String total = firstText(exactCount(pageAction.get("total")),
                exactCount(lastWorkflowResultSummary.get("total")));
        boolean empty = Boolean.TRUE.equals(pageAction.get("empty"))
                || Boolean.TRUE.equals(lastWorkflowResultSummary.get("empty"))
                || "0".equals(total);
        String pageHint = null;
        if (empty) {
            pageHint = "The verified page query completed with no matching records. State this explicitly and do not claim records are displayed.";
        } else if (StringUtils.hasText(total)) {
            pageHint = "The verified page query completed with total=" + total
                    + ". State this count accurately and do not invent rows.";
        }
        if (workspace == null) {
            return pageHint;
        }
        String wsHint = workspace.resultHint();
        return pageHint == null ? wsHint : pageHint + " " + wsHint;
    }

    boolean confirmationPending() {
        return StringUtils.hasText(pendingInteractionId);
    }

    Set<String> permittedExecutionToolNames() {
        Set<String> permitted = new LinkedHashSet<>();
        for (RuntimeResolvedWorkflowTarget target : targets) {
            if (target != null && target.tool() != null && StringUtils.hasText(target.tool().getToolName())) {
                permitted.add(target.tool().getToolName().trim());
            }
        }
        if (requiredRoute()) return permitted;
        for (RemoteAgentBinding binding : request.remoteAgents()) {
            if (binding != null && Boolean.TRUE.equals(binding.getEnabled()) && StringUtils.hasText(binding.getToolName())) {
                permitted.add(binding.getToolName().trim());
            }
        }
        permitted.addAll(managedExecutorToolNames);
        if (handoffTargets != null) {
            for (SupervisorAgentHandoffService.HandoffTarget ht : handoffTargets) {
                if (ht != null && StringUtils.hasText(ht.toolName())) {
                    permitted.add(ht.toolName().trim());
                }
            }
        }
        return permitted;
    }

    ToolResultBlock recordPlan(Map<String, Object> plan) {
        if (plan != null && plan.containsKey("sopSteps")) {
            if (!(plan.get("sopSteps") instanceof List<?> steps)) return ToolResultBlock.error("Invalid SOP steps");
            if (!steps.stream().map(step -> schemaFromObject(step).get("name")).toList()
                    .equals(plan.get("workflowToolNames"))) return ToolResultBlock.error("SOP steps must match the tool order");
            return recordSop(steps, Boolean.TRUE.equals(plan.get("replaceRemaining")));
        }
        if (sopPlan != null) return ToolResultBlock.error("Continue the current SOP sequence");
        return recordPlan(plan, null, false);
    }

    ToolResultBlock recordSop(List<?> steps, boolean replace) {
        SopPlan sequence;
        try {
            sequence = SopPlan.propose(this, steps, replace);
        } catch (IllegalArgumentException invalid) {
            return ToolResultBlock.error("Invalid SMART steps, input references or remaining workflow order");
        }
        var names = sequence.names();
        return recordPlan(Map.of("summary", "协同执行智能流程", "steps", names, "workflowToolNames", names), sequence, replace);
    }

    private ToolResultBlock recordPlan(Map<String, Object> plan, SopPlan sequence, boolean replace) {
        if (usesPolicies() && plan != null && plan.get("workflowToolNames") instanceof List<?> names) {
            if (requiredRoute() && (names.size() != 1 || targets.size() != 1
                    || !targets.get(0).tool().getToolName().equals(names.get(0))))
                return ToolResultBlock.error("This task requires its assigned workflow.");
            for (var target : targets) {
                var policy = policies.workflows().get(target.tool().getWorkflowId());
                int index = names.indexOf(target.tool().getToolName());
                if (policy != null && index >= 0 && index != names.size() - 1
                        && policy.mode() != com.enterprise.ai.runtime.agent.AgentExecutionPolicies.Mode.SMART)
                    return ToolResultBlock.error("This workflow must be the final step.");
            }
        }
        SupervisorExecutionPlanState.PlanDecision decision = executionPlan.record(plan, callCounts().total(), replace);
        if (decision.error() != null) return ToolResultBlock.error(decision.error());
        sopPlan = sequence;
        int planNo = decision.planNo();
        Map<String, Object> normalized = decision.plan();
        decisionMode = planNo == 1 ? "PLANNED" : decisionMode;
        String stepId = (planNo == 1 ? "plan-" : "replan-") + planNo;
        String title = planNo == 1 ? "规划执行路径" : "重规划执行路径";
        String safeDetail = safePlanDetail(normalized.get("summary"));
        phases.emit(stepId, planNo == 1 ? "plan" : "replan", "completed",
                "AGENTSCOPE".equals(runtimeType) ? "agentscope_tool" : "runtime_lifecycle", title, safeDetail);
        // State admission is atomic; Trace and public phase I/O retain their existing failure semantics.
        if (request.identity() == null || !request.identity().isPersonal()) {
            adapter.traceService.plan(trace, request.agent(), request.config(), request.input(), planNo, normalized);
        }
        if (decision.abandonedFailedPath() && knowledgeUnavailableCandidate != null
                && workflowCallCount.get() == 1 && a2aCallCount.get() == 0
                && managedExecutorCallCount.get() == 0 && !capabilitiesUsed() && !confirmationPending()
                && displayUiRequest == null && request.approvalGrant() == null) {
            request.cancellation().throwIfCancelled();
            if (!answerPhase.enterPublicFinal()) {
                request.cancellation().throwIfCancelled();
                throw new IllegalStateException("Cannot deliver knowledge error from phase " + answerPhase.get().name());
            }
            deterministicKnowledgeAnswer = knowledgeUnavailableCandidate;
            forcedFinalAnswer = true;
            phases.emit("final-answer", "final_answer", "started", "workflow_runtime",
                    "生成最终回答", "正在交付知识检索状态");
        }
        return ToolResultBlock.text(decision.abandonedFailedPath()
                ? "Failed Workflow path abandoned. Call begin_final_answer and explain the outcome without retrying the denied tool."
                : "Plan recorded. Continue with the permitted Workflow tools or answer directly.");
    }

    boolean hasUnfinishedPlannedWorkflows() { return executionPlan.hasUnfinished(); }
    boolean unresolvedUnplannedToolAttempts() {
        return executionPlan.planCount() == 0 && unplannedToolAttemptCount.get() > 0;
    }
    boolean unplannedToolAttemptLimitReached() {
        return executionPlan.planCount() == 0
                && unplannedToolAttemptCount.get() >= MAX_UNPLANNED_TOOL_ATTEMPTS;
    }
    /** Direct-flow tools of this run: verified repeatable reads whose published graph declares direct delivery. */
    Set<String> directFlowToolNames() {
        if (usesPolicies()) return Set.of();
        Set<String> names = directFlowToolNames;
        if (names == null) {
            names = new LinkedHashSet<>();
            if (request.approvalGrant() == null && targets() != null) {
                for (RuntimeResolvedWorkflowTarget target : targets()) {
                    if (target == null || target.tool() == null || target.version() == null
                            || !StringUtils.hasText(target.tool().getToolName())
                            || adapter.repeatableReadPolicy == null
                            || !adapter.repeatableReadPolicy.isRepeatable(target.tool(), target)
                            || !SupervisorDirectFlowAnswer.declared(
                                    target.version().getGraphSpecSnapshotJson(), adapter.objectMapper)) continue;
                    names.add(target.tool().getToolName().trim());
                }
            }
            directFlowToolNames = names;
        }
        return names;
    }

    /**
     * A direct-flow tool may be the first action of a run without a model-written plan: the runtime
     * records the one-step plan itself. Returns null when admitted, otherwise the rejection.
     */
    synchronized ToolResultBlock admitDirectFlow(String toolName) {
        if (executionPlan.planCount() > 0) return null;
        if (!StringUtils.hasText(toolName) || !directFlowToolNames().contains(toolName.trim())) {
            return rejectUnplannedTool("Workflow");
        }
        ToolResultBlock plan = recordPlan(Map.of(
                "summary", "直达流程",
                "steps", List.of("执行已验证的只读流程"),
                "workflowToolNames", List.of(toolName.trim())));
        if (!isSuccessfulToolResult(plan)) return plan;
        directFlow = true;
        directFlowToolName = toolName.trim();
        return null;
    }

    ToolResultBlock rejectUnplannedTool(String kind) {
        unplannedToolAttemptCount.incrementAndGet();
        return ToolResultBlock.error("Call record_supervisor_plan before any " + kind + " tool");
    }
    String finalAnswerBlockReason() {
        if (missingRequestedUi()) return uiIntent.instructions(request.ui().typedInput());
        return unresolvedUnplannedToolAttempts()
                ? "An execution tool was requested before a plan was recorded"
                : executionPlan.finalAnswerBlockReason();
    }
    String reservePlannedWorkflow(String toolName) {
        if (unconfirmedOutcomeCode != null) return "An operation outcome is unconfirmed; do not execute more tools in this run";
        return executionPlan.reserve(toolName);
    }
    ToolResultBlock unconfirmedOutcomeError() {
        return ToolResultBlock.error("An operation outcome is unconfirmed; do not execute more tools in this run");
    }
    void releasePlannedWorkflow(String toolName) { executionPlan.release(toolName); }
    void completePlannedWorkflow(String toolName) { executionPlan.complete(toolName); }

    /** 审计用 DIRECT 决策：不发 supervisor.step，不计入 planCount。 */
    void markDirectDecision() {
        implicitDirectDecision = true;
        if (workflowCallCount.get() == 0 && a2aCallCount.get() == 0
                && managedExecutorCallCount.get() == 0 && executionPlan.planCount() == 0
                && !capabilitiesUsed() && !skillScriptsUsed()) {
            decisionMode = "DIRECT";
        }
    }

    String decisionMode() {
        int selectedModes = (workflowCallCount.get() > 0 ? 1 : 0)
                + (a2aCallCount.get() > 0 ? 1 : 0)
                + (managedExecutorCallCount.get() > 0 ? 1 : 0)
                + (handoffCallCount.get() > 0 ? 1 : 0)
                + (capabilityCallCount() > 0 ? 1 : 0)
                + (skillScriptCallCount() > 0 ? 1 : 0)
                + (sandboxCodeCallCount() > 0 ? 1 : 0);
        if (selectedModes > 1) {
            return "HYBRID";
        }
        if (handoffCallCount.get() > 0) {
            return "HANDOFF";
        }
        if (sandboxCodeCallCount() > 0) {
            return "SANDBOX_CODE";
        }
        if (skillScriptCallCount() > 0) {
            return "SKILL_SCRIPT";
        }
        if (capabilityCallCount() > 0) {
            // The model chose and ordered the capabilities itself: reasoning, not a fixed Workflow.
            return "CAPABILITY";
        }
        if (managedExecutorCallCount.get() > 0) {
            return "MANAGED_EXECUTOR";
        }
        if (a2aCallCount.get() > 0) {
            return "A2A";
        }
        if (workflowCallCount.get() > 0) {
            return "WORKFLOW";
        }
        if (executionPlan.planCount() > 0) {
            return "PLANNED";
        }
        return implicitDirectDecision ? "DIRECT" : decisionMode;
    }

    String safePlanDetail(Object summary) {
        if (!(summary instanceof String text)) {
            return "已记录执行规划";
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty() || trimmed.length() > 120) {
            return "已记录执行规划";
        }
        return trimmed;
    }
}
