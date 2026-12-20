package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentMemoryPolicy;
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
 * admission for {@link AgentScopeSupervisorRuntimeAdapter}.
 */
final class SupervisorRunState {

    final AgentScopeSupervisorRuntimeAdapter adapter;
    final SupervisorRequest request;
    final SupervisorDeadline deadline;
    final TraceHandle trace;
    final SupervisorExecutionPlanState executionPlan;
    final AgentScopeAnswerPhase answerPhase = new AgentScopeAnswerPhase();
    final AtomicInteger workflowCallCount = new AtomicInteger();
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
    /** Null unless the turn carries an explicit, contract-valid workspace input. */
    final SupervisorWorkspaceToolbox.Session workspace;
    /** Populated when active Skills include SANDBOX_REVIEWED scripts and a Skill sandbox backend is enabled. */
    volatile SupervisorSkillScriptToolbox.Session skillScripts;
    volatile String pendingInteractionId;
    volatile String pendingInteractionKind;
    volatile String pendingReason;
    volatile Object pendingUiRequest;
    /** Latest non-blocking Workflow presentation to surface with the final Agent response. */
    volatile Object displayUiRequest;
    /** Safe normalized evidence from the latest completed Workflow, never raw business rows. */
    volatile Map<String, Object> lastWorkflowResultSummary = Map.of();
    volatile String knowledgeNoEvidenceCandidate;
    volatile String knowledgeUnavailableCandidate;
    /** Reply text of a direct flow (see SupervisorDirectFlowAnswer) waiting to be delivered as-is. */
    volatile String directFlowCandidate;
    /** True once a direct-flow tool was admitted without a model-written plan in this run. */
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

    SupervisorRunState(AgentScopeSupervisorRuntimeAdapter adapter, SupervisorRequest request, TraceHandle trace, List<RuntimeResolvedWorkflowTarget> resolvedTargets,
                     SupervisorExecutionCallCounts continuationCounts, SupervisorDeadline deadline) {
        this.deadline = deadline;
        this.adapter = adapter;
        this.request = request;
        this.phases = new SupervisorExecutionPhases(request.eventSink());
        this.trace = trace;
        WorkflowExecutionIdentity trustedIdentity = resolveTrustedIdentity(request);
        this.managedExecutorPolicy = adapter.managedExecutorDelegationService == null
                ? ManagedExecutorAgentDelegationService.DelegationPolicy.disabled()
                : request.evalContext().isEvaluation()
                        ? adapter.managedExecutorDelegationService.resolveEvaluationPolicy(
                                request.config(), request.agent().projectCode())
                        : adapter.managedExecutorDelegationService.resolvePolicy(request.config(), trustedIdentity);
        this.managedExecutorToolNames = adapter.managedExecutorDelegationService == null
                ? Set.of()
                : adapter.managedExecutorDelegationService.availableTools(
                        this.managedExecutorPolicy, request.input());
        this.handoffTargets = adapter.agentHandoffService == null
                ? List.of()
                : adapter.agentHandoffService.resolveTargets(request.agent(), request.config(), request.input());
        if (adapter.capabilityToolbox == null) {
            this.capabilities = null;
        } else if (request.evalContext().isEvaluation()) {
            this.capabilities = openEvaluationCapabilities(request, trustedIdentity);
        } else if (RuntimeAgentToolCatalogMode.projectCapabilities(request.config().getToolCatalogMode())) {
            SupervisorToolPolicyService.PolicyDecision capabilityAccess = adapter.policyService
                    .evaluateProjectCapabilityAccess(request.agent(), request.config(), request.input(),
                            trustedIdentity, trace);
            if (capabilityAccess.allowed()) {
                this.capabilities = adapter.capabilityToolbox.open(request.config(), trustedIdentity, false, capabilityHost());
            } else {
                this.guardDenyCount.incrementAndGet();
                this.capabilities = null;
            }
        } else {
            this.capabilities = null;
        }
        this.workspace = adapter.workspaceToolbox == null
                ? null
                : adapter.workspaceToolbox.open(request.input(), workspaceHost());
        this.memoryKey = request.evalContext().isEvaluation()
                ? adapter.sessionMemoryService.resolveTransient(
                        request.agent(), text(request.input().get("sessionId")), trustedIdentity)
                : adapter.sessionMemoryService.resolve(
                        request.agent(), text(request.input().get("sessionId")), trustedIdentity,
                        RuntimeAgentMemoryPolicy.of(request.config()));
        this.sessionId = memoryKey.publicSessionId();
        this.userId = memoryKey.persistent() ? memoryKey.trustedUserId() : "anonymous";
        this.turnId = firstText(text(request.input().get("__memoryTurnId")),
                text(request.input().get("interactionId")), UUID.randomUUID().toString());
        this.userMessage = firstText(naturalLanguageText(request.input().get("userInput")),
                naturalLanguageText(request.input().get("message")), "");
        if (capabilities != null && !capabilities.evaluationReadOnly()) {
            String agent = java.util.Objects.equals(request.agent().keySlug(), request.input().get("agentId"))
                    ? request.agent().keySlug() : request.agent().id();
            capabilities.bindPages(text(request.input().get("sessionId")), agent, trustedIdentity.roles(), userMessage, trace.traceId());
        }
        this.memoryUserMessage = firstText(
                naturalLanguageText(request.input().get("__memoryUserMessage")), userMessage);
        if (resolvedTargets != null && !resolvedTargets.isEmpty()) {
            targets.addAll(resolvedTargets);
        }
        this.executionPlan = new SupervisorExecutionPlanState(permittedExecutionToolNames(), adapter.repeatableToolNames(targets),
                request.config().getMaxReplans(), request.config().getMaxPlanSteps(), request.config().getMaxWorkflowCalls());
        seedContinuation(request.input());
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
                && managedExecutorCallCount.get() == 0 && !capabilitiesUsed() && !workspaceUsed() && identity != null
                && identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION && identity.canResolveUserAcl()
                && isConcreteEmbedMutation(userMessage);
    }

    boolean shouldPublishAnswerText() {
        return !WorkflowInteractionPresentationPolicy.isCardOnly(displayUiRequest);
    }

    @SuppressWarnings("unchecked")
    void seedContinuation(Map<String, Object> input) {
        executionPlan.restore(input);
        if (executionPlan.snapshot().recordedPlan() != null) decisionMode = "PLANNED";
        if (request.approvalGrant() != null
                && input.get("__supervisorContinuation") instanceof Map<?, ?> continuation
                && continuation.get("executionCallCounts") instanceof Map<?, ?> counts) {
            restoreCounts(SupervisorExecutionCallCounts.parse(counts));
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
        return executionPlan.approvalInput(request.input(), callCounts().snapshot());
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

    int sandboxTotalCallCount() {
        return skillScripts == null ? 0 : skillScripts.totalCallCount();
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

    /**
     * An evaluation of a business system's assistant uses that system's designated evaluation account,
     * read-only; without one the evaluation runs without business capabilities, as before.
     */
    SupervisorProjectCapabilityToolbox.Session openEvaluationCapabilities(
            SupervisorRequest request, WorkflowExecutionIdentity trustedIdentity) {
        String projectCode = request.agent() == null ? null : request.agent().projectCode();
        if (adapter.projectEvalSettings == null || !StringUtils.hasText(projectCode)) {
            return null;
        }
        return adapter.projectEvalSettings.evalAccount(projectCode)
                .map(account -> adapter.capabilityToolbox.openEvaluation(request.config(), projectCode,
                        firstText(account.tenantId(), trustedIdentity == null ? null : trustedIdentity.tenantId()),
                        account.userId(), capabilityHost()))
                .orElse(null);
    }

    SupervisorProjectCapabilityToolbox.Host capabilityHost() {
        return new SupervisorProjectCapabilityToolbox.Host() {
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
        SupervisorExecutionPlanState.PlanDecision decision = executionPlan.record(plan,
                callCounts().total());
        if (decision.error() != null) return ToolResultBlock.error(decision.error());
        int planNo = decision.planNo();
        Map<String, Object> normalized = decision.plan();
        decisionMode = planNo == 1 ? "PLANNED" : decisionMode;
        String stepId = (planNo == 1 ? "plan-" : "replan-") + planNo;
        String title = planNo == 1 ? "规划执行路径" : "重规划执行路径";
        String safeDetail = safePlanDetail(normalized.get("summary"));
        phases.emit(stepId, planNo == 1 ? "plan" : "replan", "completed", "agentscope_tool", title, safeDetail);
        // State admission is atomic; Trace and public phase I/O retain their existing failure semantics.
        adapter.traceService.plan(trace, request.agent(), request.config(), request.input(), planNo, normalized);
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
