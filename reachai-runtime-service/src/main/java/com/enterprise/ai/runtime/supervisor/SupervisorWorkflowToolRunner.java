package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeResolvedWorkflowTarget;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowApprovalService;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.workflow.RuntimePublishedWorkflowSnapshot;
import io.agentscope.core.message.ToolResultBlock;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.Lock;

import static com.enterprise.ai.runtime.supervisor.SupervisorPromptSupport.*;

/**
 * Policy evaluation, input sanitization, GraphSpec execution, interaction suspension persistence,
 * and structured result summary extraction for Supervisor Workflow tool calls.
 */
final class SupervisorWorkflowToolRunner {

    private SupervisorWorkflowToolRunner() {
    }

    static Mono<ToolResultBlock> executeWorkflow(SupervisorRunState state, RuntimeAgentWorkflowToolSnapshot tool,
                                                  RuntimeResolvedWorkflowTarget target,
                                                  Map<String, Object> args) {
        if (state.unconfirmedOutcomeCode != null) return Mono.just(state.unconfirmedOutcomeError());
        if (state.confirmationPending()) {
            return Mono.just(ToolResultBlock.error(
                    "A Workflow tool is waiting for user confirmation; do not call another tool"));
        }
        String toolName = tool == null ? null : tool.getToolName();
        if (StringUtils.hasText(toolName) && state.executionPlan.isBlocked(toolName)
                && !state.executionPlan.isCompleted(toolName)) {
            return Mono.just(ToolResultBlock.error(
                    "Workflow tool is non-retryable after an ambiguous side-effect failure: " + toolName));
        }
        if (StringUtils.hasText(toolName) && state.executionPlan.isCompleted(toolName)
                && (state.executionPlan.isBlocked(toolName) || state.adapter.repeatableReadPolicy == null
                    || !state.adapter.repeatableReadPolicy.isRepeatable(tool, target))) {
            return Mono.just(ToolResultBlock.error(
                    "Workflow tool already completed in this run; do not re-execute: " + toolName));
        }
        if (state.executionPlan.planCount() == 0) {
            ToolResultBlock admitted = state.admitDirectFlow(toolName);
            if (admitted != null) return Mono.just(admitted);
        }
        if (state.executionPlan.failed()) {
            return Mono.just(ToolResultBlock.error("The previous Workflow failed; record a revised plan before continuing"));
        }
        Map<String, Object> safeArgs = args == null ? Map.of() : new LinkedHashMap<>(args);
        try {
            if (state.adapter.businessMethodRiskGuard == null) throw new IllegalArgumentException("BUSINESS_METHOD_WORKFLOW_RISK_UNVERIFIED");
            state.adapter.businessMethodRiskGuard.requireCompatible(tool, target);
        } catch (IllegalArgumentException denied) {
            state.guardDenyCount.incrementAndGet();
            return Mono.just(ToolResultBlock.error("业务方法风险无法验证或与只读配置不符，请管理员校验并重新发布 Workflow 和 Agent。"));
        }
        var approvalGrant = state.approvalConsumed ? null : state.request.approvalGrant();
        boolean hadDraftApproval = approvalGrant != null && approvalGrant.approvedPagePin() != null
                && !approvalGrant.approvedPagePin().isEmpty();
        // A marked published graph must not bypass its policy merely because the
        // Agent binding was misconfigured or mislabeled as READ.
        var assessment = state.adapter.pageDraftRouter.assess(target, safeArgs, state.userMessage(), resolveTrustedIdentity(state.request));
        var draftPin = assessment.pin();
        // A confirmation must describe the next stable step, never a later step while its
        // predecessors are still running. Trusted page drafts also always require approval.
        if (draftPin.isPresent() || hadDraftApproval || state.adapter.policyService.requiresWorkflowConfirmation(state.request.config(), tool)) {
            String orderError = state.executionPlan.approvedStepError(toolName);
            if (orderError != null) return Mono.just(ToolResultBlock.error(orderError));
        }
        SupervisorToolPolicyService.PolicyDecision decision = assessment.reviewed() || hadDraftApproval
                ? state.adapter.policyService.evaluateTrustedPageDraft(state.trace, state.request.agent(), state.request.config(), tool,
                        state.approvalInput(), safeArgs, approvalGrant, resolveTrustedIdentity(state.request), state.request.evalContext(),
                        draftPin.orElse(null))
                : state.adapter.policyService.evaluate(state.trace, state.request.agent(), state.request.config(), tool, state.approvalInput(), safeArgs,
                        approvalGrant, resolveTrustedIdentity(state.request), state.request.evalContext());
        if (!decision.allowed()) {
            if (decision.confirmationRequired()) {
                state.approvalCount.incrementAndGet();
            } else {
                state.guardDenyCount.incrementAndGet();
            }
            Map<String, Object> policyDetail = new LinkedHashMap<>();
            policyDetail.put("toolName", tool.getToolName());
            policyDetail.put("decision", decision.decision());
            String reason = decision.reason();
            if (StringUtils.hasText(reason) && reason.length() <= 120) {
                policyDetail.put("reason", reason);
            }
            if (decision.interactionId() != null) {
                policyDetail.put("interactionId", decision.interactionId());
            }
            String policyState = decision.confirmationRequired() ? "waiting" : "failed";
            state.phases.emit("policy-" + tool.getToolName(), "policy", policyState, "runtime_lifecycle",
                    decision.confirmationRequired() ? "等待人工确认" : "策略拒绝",
                    StringUtils.hasText(reason) && reason.length() <= 120 ? reason : decision.decision(),
                    Map.of("toolName", tool.getToolName(), "decision", decision.decision()));
            if (decision.confirmationRequired()) {
                state.pendingInteractionId = decision.interactionId();
                state.pendingInteractionKind = "APPROVAL";
                state.pendingReason = decision.reason();
                state.pendingUiRequest = decision.uiRequest();
                return Mono.just(ToolResultBlock.error(
                        "Workflow policy is waiting for user confirmation. Stop and return the confirmation state.request."));
            }
            // A denied planned path is a recoverable Workflow failure. Mark the current plan as
            // failed so the Supervisor can replace it with another permitted Workflow (for
            // example, fall back from a page action to a read-only API query). Without this,
            // recordPlan rejects the replan while every alternative tool is also rejected as
            // being outside the still-active plan, leaving the run to exhaust max iterations.
            state.executionPlan.fail(null);
            return Mono.just(ToolResultBlock.error(
                    "Workflow policy denied: " + decision.reason()
                            + ". Record a revised plan before calling another Workflow tool."));
        }
        String reservationError = state.reservePlannedWorkflow(toolName);
        if (reservationError != null) {
            return Mono.just(ToolResultBlock.error(reservationError));
        }
        int callNo = state.workflowCallCount.incrementAndGet();
        if (callNo + state.a2aCallCount.get() + state.managedExecutorCallCount.get() > state.request.config().getMaxWorkflowCalls()) {
            state.workflowCallCount.decrementAndGet();
            state.releasePlannedWorkflow(toolName);
            return Mono.just(ToolResultBlock.error("Supervisor planned tool call limit exceeded"));
        }
        state.phases.emit("policy-" + toolName, "policy", "completed", "runtime_lifecycle",
                "策略通过", decision.decision(), Map.of("toolName", toolName, "decision", decision.decision()));
        SupervisorWorkflowExecutionScope scope = new SupervisorWorkflowExecutionScope(
                state.request.cancellation(), () -> state.releasePlannedWorkflow(toolName));
        Map<String, Object> acceptedDraftPin = draftPin.orElse(null);
        Lock lock = Boolean.TRUE.equals(tool.getReadOnly())
                ? state.workflowExecutionLock.readLock()
                : state.workflowExecutionLock.writeLock();
        return scope.execute(lock, Duration.ofMillis(state.request.config().getWorkflowTimeoutMs()),
                () -> runWorkflow(state, callNo, tool, target, safeArgs, scope, acceptedDraftPin), ex -> {
                    if (isCancellation(ex) || state.request.cancellation().isCancelled()) {
                        return Mono.error(toCancellationSignal(ex));
                    }
                    return Mono.just(failedWorkflow(state, callNo, tool, target, safeArgs,
                            "SUPERVISOR_WORKFLOW_TIMEOUT", rootMessage(ex),
                            state.request.config().getWorkflowTimeoutMs()));
                });
    }

    private static ToolResultBlock runWorkflow(SupervisorRunState state, int callNo,
                                        RuntimeAgentWorkflowToolSnapshot tool,
                                        RuntimeResolvedWorkflowTarget target,
                                        Map<String, Object> args,
                                        SupervisorWorkflowExecutionScope scope,
                                        Map<String, Object> acceptedDraftPin) {
        if (state.unconfirmedOutcomeCode != null) return state.unconfirmedOutcomeError();
        RuntimeGraphSpecExecutionCancellation workflowCancel = scope.cancellation();
        state.activeWorkflowCancellations.add(workflowCancel);
        try {
            // 避免「先 cancel、后加入集合」竞态：加入后再检查一次
            if (state.request.cancellation().isCancelled()) {
                workflowCancel.cancel();
            }
            scope.throwIfCancelled();
            long started = System.nanoTime();
            WorkflowExecutionIdentity identity = resolveTrustedIdentity(state.request);
            Map<String, Object> workflowInput = workflowSafeInput(state.request.input());
            Map<String, Object> safeArgs = sanitizeModelArgs(args);
            workflowInput.remove(com.enterprise.ai.runtime.execution.context.TrustedPageDraftExecution.CONTEXT_KEY);
            workflowInput.remove(com.enterprise.ai.runtime.execution.context.TrustedPageDraftExecution.CHECKPOINT_KEY);
            if (acceptedDraftPin != null) workflowInput.keySet().removeIf(key -> key.startsWith("params."));
            workflowInput.putAll(safeArgs);
            // Contract for Supervisor -> Workflow calls:
            // - userInput/message: immutable natural-language state.request for USER_INPUT/LLM nodes;
            // - params: structured tool arguments;
            // - input: legacy compatibility (structured when params are present, otherwise text).
            // This keeps old GraphSpecs using input.orderNo working while preventing an empty
            // object from masking the user's actual message.
            String userInput = firstText(
                    naturalLanguageText(state.request.input().get("userInput")),
                    naturalLanguageText(state.request.input().get("message")),
                    state.userMessage());
            if (StringUtils.hasText(userInput)) {
                workflowInput.put("userInput", userInput);
                workflowInput.put("message", userInput);
            }
            if (!safeArgs.isEmpty()) {
                workflowInput.put("input", safeArgs);
            } else if (StringUtils.hasText(userInput)) {
                workflowInput.put("input", userInput);
            }
            // Re-assert trusted session fields; model args must never control credential/ACL identity.
            if (identity.projectId() != null) {
                workflowInput.put("projectId", identity.projectId());
            } else {
                workflowInput.remove("projectId");
            }
            if (StringUtils.hasText(identity.projectCode())) {
                workflowInput.put("projectCode", identity.projectCode());
            } else {
                workflowInput.remove("projectCode");
            }
            if (identity.canResolveUserAcl()) {
                workflowInput.put("userId", identity.userId());
                workflowInput.put("externalUserId", identity.userId());
            } else {
                workflowInput.remove("userId");
                workflowInput.remove("externalUserId");
            }
            workflowInput.put("params", safeArgs);
            workflowInput.put("supervisorTraceId", state.trace.traceId());
            workflowInput.put("agentConfigVersionId", state.request.config().getId());
            workflowInput.put("pageBridgeTimeoutMs", state.request.config().getPageBridgeTimeoutMs());
            RuntimePublishedWorkflowSnapshot published = RuntimePublishedWorkflowSnapshot.read(target.version());
            workflowInput = published.executionInput(workflowInput);
            workflowInput.remove(com.enterprise.ai.runtime.execution.context.TrustedSupervisorTrace.CONTEXT_KEY);
            var trustedTrace = com.enterprise.ai.runtime.execution.context.TrustedSupervisorTrace.fromRuntime(state.trace.traceId());
            if (trustedTrace != null) {
                workflowInput.put(com.enterprise.ai.runtime.execution.context.TrustedSupervisorTrace.CONTEXT_KEY, trustedTrace);
            }
            if (acceptedDraftPin != null) {
                var draft = com.enterprise.ai.runtime.execution.context.TrustedPageDraftExecution.fromRuntime(acceptedDraftPin, safeArgs,
                        TrustedPageDraftIntent.unhandledItemLabels(state.userMessage(), safeArgs, acceptedDraftPin));
                if (draft == null) throw new IllegalArgumentException("RUNTIME_PAGE_DRAFT_PIN_INVALID");
                workflowInput.put(com.enterprise.ai.runtime.execution.context.TrustedPageDraftExecution.CONTEXT_KEY, draft);
            }
            scope.throwIfCancelled();
            // Agent/Embed 不公开 Workflow 内部 node delta；使用 NOOP sink。
            // Cooperative cancellation：停止后续节点；不回滚当前节点已发生的外部副作用。
            String workflowStepId = "workflow-" + callNo;
            state.decisionMode = "WORKFLOW";
            state.phases.emit(workflowStepId, "workflow", "started", "workflow_runtime",
                    "调用 Workflow", "正在执行：" + tool.getToolName(), Map.of("toolName", tool.getToolName()));
            RuntimeGraphSpecExecutionResult result = state.adapter.graphSpecExecutor.execute(
                    published.graphSpecJson(),
                    workflowInput,
                    RuntimeGraphSpecExecutionEventSink.NOOP,
                    workflowCancel,
                    identity,
                    state.request.evalContext());
            if ("HTTP_API_WORKFLOW_RESULT_UNCONFIRMED".equals(result.code())
                    || "PAGE_BRIDGE_RESULT_UNCONFIRMED".equals(result.code())) {
                state.unconfirmedOutcomeCode = result.code();
            }
            scope.throwIfCancelled();
            if ("RUNTIME_GRAPH_CANCELLED".equals(result.code()) || workflowCancel.isCancelled()) {
                state.phases.emit(workflowStepId, "workflow", "cancelled", "workflow_runtime",
                        "调用 Workflow", "Workflow 已取消", Map.of("toolName", tool.getToolName()));
                throw new RuntimeAgentExecutionCancellation.CancellationSignal();
            }
            long elapsed = (System.nanoTime() - started) / 1_000_000L;
            if (result.isWaitingUser()) {
                RuntimeWorkflowInteractionSessionService.WaitingSession session = persistWorkflowInteractionWait(state, tool, target, workflowInput, result);
                state.pendingInteractionId = session.interactionId();
                state.pendingInteractionKind = "WORKFLOW_INTERACTION";
                state.pendingReason = firstText(result.answer(), "Workflow is waiting for user input");
                state.pendingUiRequest = state.adapter.interactionSessionService.readMap(session.uiRequestJson());
                Map<String, Object> payload = workflowPayload(state, callNo, tool, target, args, result);
                state.rememberWorkflowResultSummary(schemaFromObject(payload.get("resultSummary")));
                payload.put("waiting", true);
                payload.put("interactionId", session.interactionId());
                payload.put("uiRequest", state.pendingUiRequest);
                state.adapter.traceService.workflow(state.trace, state.request.agent(), state.request.config(), state.request.input(), tool.getToolName(),
                        target.workflow().getId(), target.version().getId(), target.version().getVersion(), args,
                        false, result.code(), result.answer(), elapsed, payload, identity);
                state.phases.emit(workflowStepId, "workflow", "waiting", "workflow_runtime",
                        "等待用户交互", "等待交互：" + tool.getToolName(), Map.of("toolName", tool.getToolName()));
                // 不将计划标记为失败，避免 Supervisor 把等待当成 Workflow 失败并重规划
                return ToolResultBlock.text(
                        "Workflow is waiting for user interaction. Stop and return the uiRequest. interactionId="
                                + session.interactionId());
            }
            if (result.success() && result.uiRequest() != null) {
                // PRESENT_OUTPUT is non-blocking, so it must survive the Supervisor's final-answer
                // round instead of being treated like a pending interaction or dropped in tool metadata.
                state.displayUiRequest = result.uiRequest();
            }
            Map<String, Object> payload = workflowPayload(state, callNo, tool, target, args, result);
            state.rememberWorkflowResultSummary(schemaFromObject(payload.get("resultSummary")));
            if (callNo == 1) {
                state.knowledgeNoEvidenceCandidate = SupervisorKnowledgeTerminalAnswer.from(result, Boolean.TRUE.equals(tool.getReadOnly()),
                        published.graphSpecJson(), state.adapter.objectMapper);
                state.knowledgeUnavailableCandidate = SupervisorKnowledgeTerminalAnswer.unavailableFrom(result,
                        Boolean.TRUE.equals(tool.getReadOnly()));
                state.directFlowCandidate = state.directFlow && state.directFlowToolNames().contains(tool.getToolName().trim())
                        ? SupervisorDirectFlowAnswer.from(result, published.graphSpecJson(), state.adapter.objectMapper) : null;
            }
            state.adapter.traceService.workflow(state.trace, state.request.agent(), state.request.config(), state.request.input(), tool.getToolName(),
                    target.workflow().getId(), target.version().getId(), target.version().getVersion(), args,
                    result.success(), result.code(), result.answer(), elapsed, payload, identity);
            // 公开阶段事件仅安全摘要，禁止塞入 args/answer/workflowSteps
            state.phases.emit(workflowStepId, "workflow",
                    result.success() ? "completed" : "failed",
                    "workflow_runtime",
                    "调用 Workflow",
                    result.success()
                            ? ("已完成：" + tool.getToolName())
                            : ("失败：" + firstText(result.code(), tool.getToolName())), Map.of("toolName", tool.getToolName()));
            if (state.canDeliverReadRefusal(result, tool)) {
                state.completePlannedWorkflow(tool.getToolName());
                state.publicReadRefusal = result.answer();
            } else if (!result.success()) {
                if ("PAGE_BRIDGE_PRECONDITION_FAILED".equals(result.code())) {
                    state.pageActionPreconditionFailed = true;
                }
                state.executionPlan.fail(Boolean.TRUE.equals(tool.getReadOnly()) ? null : tool.getToolName());
            } else if (StringUtils.hasText(tool.getToolName())) {
                state.completePlannedWorkflow(tool.getToolName());
            }
            // The server-owned result states the exact requested field subset and the
            // non-submission boundary. Deliver it directly once the plan is complete;
            // another model round must not claim unsupported fields were saved.
            if (acceptedDraftPin != null && result.success() && !state.hasUnfinishedPlannedWorkflows()
                    && StringUtils.hasText(result.answer())) {
                scope.throwIfCancelled();
                if (!state.answerPhase.enterPublicFinal()) throw new IllegalStateException("Cannot deliver page draft result");
                state.deterministicKnowledgeAnswer = result.answer();
                state.forcedFinalAnswer = true;
                state.phases.emit("final-answer", "final_answer", "started", "workflow_runtime",
                        "生成最终回答", "正在交付页面操作结果");
            }
            // Stop before another model round can add an invented answer to persistent
            // conversation state. The pause hook will end the agent after this tool result.
            String directAnswer = state.singleKnowledgeNoEvidenceAnswer();
            if (directAnswer != null) {
                scope.throwIfCancelled();
                if (!state.answerPhase.enterPublicFinal()) {
                    scope.throwIfCancelled();
                    throw new IllegalStateException("Cannot deliver knowledge answer from phase "
                            + state.answerPhase.get().name());
                }
                state.deterministicKnowledgeAnswer = directAnswer;
                state.forcedFinalAnswer = true;
                state.phases.emit("final-answer", "final_answer", "started", "workflow_runtime",
                        "生成最终回答", state.directFlow ? "正在整理业务查询结果" : "正在交付知识检索结果");
            }
            return result.success()
                    ? ToolResultBlock.text(json(state.adapter.objectMapper, payload))
                    : ToolResultBlock.error(json(state.adapter.objectMapper, payload));
        } finally {
            state.activeWorkflowCancellations.remove(workflowCancel);
        }
    }

    private static RuntimeWorkflowInteractionSessionService.WaitingSession persistWorkflowInteractionWait(SupervisorRunState state,
            RuntimeAgentWorkflowToolSnapshot tool,
            RuntimeResolvedWorkflowTarget target,
            Map<String, Object> workflowInput,
            RuntimeGraphSpecExecutionResult result) {
        WorkflowExecutionIdentity ownerIdentity = resolveTrustedIdentity(state.request);
        String appId = firstText(state.request.agent().projectCode());
        String tenantId = ownerIdentity.tenantId();
        String ownerSessionId = state.sessionId();
        String ownerUserId = ownerIdentity.canResolveUserAcl() ? ownerIdentity.userId() : null;
        if (!StringUtils.hasText(appId) || !StringUtils.hasText(ownerSessionId) || !StringUtils.hasText(ownerUserId)) {
            throw new IllegalStateException(
                    "Workflow interaction session requires an Agent project, session and trusted user before WAITING_USER");
        }
        String interactionId = firstText(result.interactionId(),
                WorkflowInteractionCodes.ID_PREFIX + UUID.randomUUID().toString().replace("-", ""));
        Object uiRequest = result.uiRequest();
        Integer ttl = 3600;
        if (uiRequest instanceof Map<?, ?> map && map.get("ttlSeconds") instanceof Number number) {
            ttl = number.intValue();
        }
        Map<String, Object> continuation = new LinkedHashMap<>();
        continuation.put("agentId", state.request.agent().id());
        continuation.put("agentConfigVersionId", state.request.config().getId());
        continuation.put("toolName", tool.getToolName());
        continuation.put("waitingToolName", tool.getToolName());
        continuation.put("workflowId", target.workflow().getId());
        continuation.put("workflowVersionId", target.version().getId());
        continuation.put("originalInput", continuitySafeInput(state.request.input()));
        continuation.put("runId", firstText(text(workflowInput.get("runId")), state.trace.traceId()));
        continuation.put("traceId", state.trace.traceId());
        continuation.put("executionCallCounts", new SupervisorExecutionCallCounts(
                state.workflowCallCount.get(), state.a2aCallCount.get(), state.managedExecutorCallCount.get()).snapshot());
        SupervisorExecutionPlanState.Snapshot planSnapshot = state.executionPlan.snapshot();
        Set<String> repeatable = state.adapter.repeatableToolNames(state.targets);
        boolean positional = new LinkedHashSet<>(planSnapshot.plannedToolNames()).size()
                != planSnapshot.plannedToolNames().size()
                || planSnapshot.completedToolNames().stream().anyMatch(name -> repeatable.contains(name)
                        && planSnapshot.plannedToolNames().contains(name));
        continuation.put("continuationSchemaVersion", positional
                ? SupervisorWorkflowContinuation.POSITION_SCHEMA_VERSION : SupervisorWorkflowContinuation.SCHEMA_VERSION);
        if (positional) {
            continuation.put("completedPlanPositions", planSnapshot.completedPlanPositions());
            continuation.put("blockedWorkflowToolNames", planSnapshot.blockedToolNames());
        }
        continuation.put("planNo", planSnapshot.planCount());
        continuation.put("completedWorkflowToolNames", planSnapshot.completedToolNames());
        continuation.put("plannedWorkflowToolNames", planSnapshot.plannedToolNames());
        continuation.put("plannedWorkflowCursor", planSnapshot.cursor());
        if (planSnapshot.recordedPlan() != null) {
            continuation.put("recordedPlan", planSnapshot.recordedPlan());
        }
        continuation.put("appId", appId);
        continuation.put("tenantId", tenantId);
        continuation.put("sessionId", ownerSessionId);
        continuation.put("userId", ownerUserId);
        // Prefer executor live context; never persist only workflowInput + metadata.
        Map<String, Object> checkpointState = new LinkedHashMap<>(
                result.resumeCheckpoint() == null || result.resumeCheckpoint().isEmpty()
                        ? workflowInput
                        : result.resumeCheckpoint());
        if (result.metadata() != null) {
            // Keep interaction metadata keys without overwriting nodeOutput / lastOutput.
            for (Map.Entry<String, Object> entry : result.metadata().entrySet()) {
                if ("uiRequest".equals(entry.getKey())
                        || "interactionId".equals(entry.getKey())
                        || "interactionType".equals(entry.getKey())
                        || "validationErrors".equals(entry.getKey())
                        || "nodeId".equals(entry.getKey())
                        || "nodeType".equals(entry.getKey())) {
                    checkpointState.putIfAbsent(entry.getKey(), entry.getValue());
                }
            }
        }
        checkpointState.put(WorkflowInteractionCodes.PENDING_INTERACTION_ID_KEY, interactionId);
        checkpointState.put(WorkflowInteractionCodes.PENDING_INTERACTION_NODE_KEY, result.nodeId());
        checkpointState.remove("submittedPayload");
        checkpointState.remove(WorkflowInteractionCodes.RESUME_CONTEXT_KEY);
        Map<String, Object> runner = new LinkedHashMap<>();
        runner.put("userId", ownerUserId);
        runner.put("userName", state.request.input() == null ? null : text(state.request.input().get("userName")));
        runner.put("source", ownerIdentity.source().name());
        Map<String, Object> labels = new LinkedHashMap<>();
        labels.put("workflowName", target.workflow().getName());
        labels.put("agentName", state.request.agent().name());
        return state.adapter.interactionSessionService.createWaitingSession(RuntimeWorkflowApprovalService.assign(
                new RuntimeWorkflowInteractionSessionService.CreateRequest(
                        interactionId,
                        "WORKFLOW",
                        firstText(text(workflowInput.get("runId")), state.trace.traceId()),
                        state.trace.traceId(),
                        target.workflow().getId(),
                        target.version().getId(),
                        target.version().getGraphSpecSnapshotJson(),
                        result.nodeId(),
                        result.metadata() == null ? "COLLECT_INPUT"
                                : firstText(text(result.metadata().get("interactionType")), "COLLECT_INPUT"),
                        checkpointState,
                        uiRequest,
                        continuation,
                        appId,
                        tenantId,
                        ownerSessionId,
                        ownerUserId,
                        ttl), result.metadata(), runner, labels));
    }

    private static boolean isCancellation(Throwable ex) {
        Throwable current = ex;
        while (current != null) {
            if (current instanceof RuntimeAgentExecutionCancellation.CancellationSignal) {
                return true;
            }
            if ("SUPERVISOR_CANCELLED".equals(current.getMessage())
                    || "RUNTIME_GRAPH_CANCELLED".equals(current.getMessage())) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static RuntimeAgentExecutionCancellation.CancellationSignal toCancellationSignal(Throwable ex) {
        if (ex instanceof RuntimeAgentExecutionCancellation.CancellationSignal signal) {
            return signal;
        }
        Throwable current = ex;
        while (current != null) {
            if (current instanceof RuntimeAgentExecutionCancellation.CancellationSignal signal) {
                return signal;
            }
            current = current.getCause();
        }
        return new RuntimeAgentExecutionCancellation.CancellationSignal();
    }

    private static ToolResultBlock failedWorkflow(SupervisorRunState state, int callNo,
                                           RuntimeAgentWorkflowToolSnapshot tool,
                                           RuntimeResolvedWorkflowTarget target,
                                           Map<String, Object> args,
                                           String code,
                                           String message,
                                           long elapsed) {
        RuntimeGraphSpecExecutionResult result = new RuntimeGraphSpecExecutionResult(
                false, code, message, null, null, List.of(), Map.of());
        Map<String, Object> payload = workflowPayload(state, callNo, tool, target, args, result);
        state.adapter.traceService.workflow(state.trace, state.request.agent(), state.request.config(), state.request.input(), tool.getToolName(),
                target.workflow().getId(), target.version().getId(), target.version().getVersion(), args,
                false, code, message, elapsed, payload, resolveTrustedIdentity(state.request));
        state.phases.emit("workflow-" + callNo, "workflow", "failed", "workflow_runtime",
                "调用 Workflow", "失败：" + firstText(code, tool.getToolName()), Map.of("toolName", tool.getToolName()));
        state.executionPlan.fail(Boolean.TRUE.equals(tool.getReadOnly()) ? null : tool.getToolName());
        return ToolResultBlock.error(json(state.adapter.objectMapper, payload));
    }

    private static Map<String, Object> workflowPayload(SupervisorRunState state, int callNo,
                                                RuntimeAgentWorkflowToolSnapshot tool,
                                                RuntimeResolvedWorkflowTarget target,
                                                Map<String, Object> args,
                                                RuntimeGraphSpecExecutionResult result) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("callNo", callNo);
        payload.put("toolName", tool.getToolName());
        payload.put("workflowId", target.workflow().getId());
        payload.put("workflowKey", target.workflow().getKeySlug());
        payload.put("workflowVersionId", target.version().getId());
        payload.put("workflowVersion", target.version().getVersion());
        payload.put("args", state.adapter.workflowInputProtection == null ? args
                : state.adapter.workflowInputProtection.protectGraph(target.version().getGraphSpecSnapshotJson(), args));
        payload.put("success", result.success());
        payload.put("code", result.code());
        payload.put("answer", result.answer());
        payload.put("workflowSteps", result.steps());
        Map<String, Object> resultSummary = workflowResultSummary(result);
        if (!resultSummary.isEmpty()) {
            payload.put("resultSummary", resultSummary);
        }
        Map<String, Object> metadata = result.metadata() == null
                ? Map.of()
                : new LinkedHashMap<>(result.metadata());
        payload.put("metadata", metadata);
        copyIfPresentValue(payload, "outcomeClass", metadata.get("outcomeClass"));
        copyIfPresentValue(payload, "businessOutcome", metadata.get("businessOutcome"));
        Object nodeTraces = metadata.get("workflowNodeTraces");
        if (nodeTraces != null) {
            payload.put("workflowNodeTraces", nodeTraces);
        }
        return payload;
    }

    private static Map<String, Object> workflowResultSummary(RuntimeGraphSpecExecutionResult result) {
        if (result == null || result.resumeCheckpoint() == null || result.resumeCheckpoint().isEmpty()) {
            return Map.of();
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        Map<String, Object> pageAction = latestPageActionSummary(result.resumeCheckpoint().get("pageActionResults"));
        if (!pageAction.isEmpty()) {
            summary.put("pageAction", pageAction);
            Object total = pageAction.get("total");
            if (exactCount(total) != null) {
                summary.put("total", total);
            }
            if (Boolean.TRUE.equals(pageAction.get("empty"))) {
                summary.put("empty", true);
            }
            String message = text(pageAction.get("message"));
            if (StringUtils.hasText(message)) {
                summary.put("message", message);
            }
        }
        collectWorkflowResultSummary(result.resumeCheckpoint().get("previousOutput"), summary, 0);
        if (!summary.containsKey("total")) {
            collectWorkflowResultSummary(result.resumeCheckpoint().get("lastOutput"), summary, 0);
        }
        return summary.isEmpty() ? Map.of() : Map.copyOf(summary);
    }

    private static Map<String, Object> latestPageActionSummary(Object raw) {
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            return Map.of();
        }
        for (int index = list.size() - 1; index >= 0; index--) {
            Map<String, Object> candidate = schemaFromObject(list.get(index));
            if (!candidate.isEmpty()) {
                return Map.copyOf(candidate);
            }
        }
        return Map.of();
    }

    private static void collectWorkflowResultSummary(Object value,
                                              Map<String, Object> summary,
                                              int depth) {
        if (value == null || depth > 4 || summary.containsKey("total") && summary.containsKey("message")) {
            return;
        }
        if (value instanceof Map<?, ?> map) {
            Object message = map.get("message");
            if (!summary.containsKey("message") && message instanceof String text && StringUtils.hasText(text)) {
                summary.put("message", text.trim());
            }
            Object total = map.get("total");
            if (total == null) {
                total = map.get("totalCount");
            }
            if (total == null) {
                total = map.get("rowCount");
            }
            if (total == null) {
                total = map.get("count");
            }
            if (!summary.containsKey("total")
                    && (total instanceof Number
                    || total instanceof String text && text.matches("[+-]?\\d+"))) {
                summary.put("total", total);
                if ("0".equals(exactCount(total))) {
                    summary.put("empty", true);
                }
            }
            for (Object nested : map.values()) {
                collectWorkflowResultSummary(nested, summary, depth + 1);
            }
        }
    }
}
