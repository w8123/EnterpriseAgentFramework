package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.a2a.RuntimeA2aDelegationService;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeResolvedWorkflowTarget;
import com.enterprise.ai.runtime.client.control.RuntimeA2aControlClient;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.RemoteAgentBinding;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.Lock;

import static com.enterprise.ai.runtime.supervisor.SupervisorPromptSupport.*;

/**
 * Built-in control tools ({@code record_supervisor_plan}, {@code begin_final_answer}), Workflow
 * AgentTool wrapper, and A2A / Managed Executor delegation runners.
 */
final class SupervisorToolFactoryAndDelegationRunner {

    private SupervisorToolFactoryAndDelegationRunner() {
    }

    static AgentTool planTool(SupervisorRunState state) {
        return new AgentTool() {
            @Override public String getName() { return PLAN_TOOL; }
            @Override public String getDescription() {
                return "Plan Workflow, A2A, Managed Executor or handoff calls (except an eligible single direct flow), "
                        + "then plan dependent reads after a completed lookup. Revise an unfinished plan only after a failed call "
                        + "or at a declared SMART review point. After a failure, use an empty "
                        + "workflowToolNames list only when no permitted execution tool can safely continue.";
            }
            @Override public Map<String, Object> getParameters() {
                var properties = new LinkedHashMap<String,Object>(Map.of(
                                "summary", Map.of("type", "string", "description", "Concise intent and strategy"),
                                "steps", Map.of("type", "array", "items", Map.of("type", "string"),
                                        "description", "Ordered executable plan steps"),
                                "workflowToolNames", Map.of("type", "array", "items", Map.of("type", "string"),
                                        "description", "Exact ordered permitted Workflow, A2A, Managed Executor or handoff names. Exclude all other tools. "
                                                + "A verified read-only Workflow may appear more than once for distinct queries; never repeat a write. "
                                                + "May be empty only in a revised plan that abandons a failed planned path"),
                                "reason", Map.of("type", "string", "description", "Why this plan or replan is needed")));
                if (SopPlan.offered(state, state.targets)) {
                    properties.put("sopSteps", Map.of("type", "array", "description", SopPlan.CONTRACT,
                            "items", Map.of("type", "object", "required", List.of("name", "values"), "properties", Map.of(
                                    "name", Map.of("type", "string"), "values", Map.of("type", "object"),
                                    "bindings", Map.of("type", "object"), "reviewAfter", Map.of("type", "boolean")))));
                    properties.put("replaceRemaining", Map.of("type", "boolean",
                            "description", "At a review point, replace only the unexecuted read-only SMART suffix."));
                }
                return Map.of("type", "object", "properties", properties,
                        "required", List.of("summary", "steps", "workflowToolNames"),
                        "additionalProperties", false);
            }
            @Override public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
                return Mono.fromCallable(() -> state.recordPlan(param.getInput()));
            }
        };
    }

    static AgentTool finalAnswerTool(SupervisorRunState state) {
        return new AgentTool() {
            @Override public String getName() { return FINAL_ANSWER_TOOL; }
            @Override public String getDescription() {
                return "Call once after completing tool work, never for a plain reply without tools. "
                        + "After this tool returns, reply with plain text only; tools are disabled.";
            }
            @Override public Map<String, Object> getParameters() {
                return Map.of(
                        "type", "object",
                        "properties", Map.of(),
                        "additionalProperties", false);
            }
            @Override public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
                return Mono.fromCallable(() -> {
                    if (state.hasUnexecutedPageRequest() || state.hasUnexecutedEmbedMutation()) {
                        return ToolResultBlock.error("No tool has executed this requested page operation. "
                                + "Do not claim it started or completed; call an authorized tool or ask for missing information.");
                    }
                    String blockReason = state.finalAnswerBlockReason();
                    if (blockReason != null) {
                        return ToolResultBlock.error(blockReason);
                    }
                    if (state.employeeCapabilityTurn() && state.workflowCallCount.get() == 0
                            && state.displayUiRequest == null && !state.confirmationPending()
                            && state.capabilities.reviewFirstEmptySearch()) {
                        return ToolResultBlock.error("首次关键词检索没有命中。若用户要查制度原文，换用用户提到的制度主题短词再检索一次，"
                                + "不要用细项、完整标题或猜测的分类。保持用户条件和授权范围。"
                                + "指定的精确词、无合适替代词或无需再查时，直接再次调用 begin_final_answer 说明未查到。");
                    }
                    String deterministic = state.singleKnowledgeNoEvidenceAnswer();
                    if (deterministic != null) {
                        state.deterministicKnowledgeAnswer = deterministic;
                        state.answerPhase.enterPublicFinal();
                        state.phases.emit("final-answer", "final_answer", "started", "workflow_runtime",
                                "生成最终回答", "正在交付知识检索结果");
                        return ToolResultBlock.text("The verified no-evidence result will be delivered directly.");
                    }
                    state.answerPhase.enterPublicFinal();
                    state.phases.emit("final-answer", "final_answer", "started", "agentscope_tool",
                            "生成最终回答", "正在生成安全的用户可见答案");
                    String resultHint = state.userFacingResultHint();
                    return ToolResultBlock.text(
                            "PUBLIC_FINAL started. Reply with the complete user-facing answer only. Do not call tools."
                                    + (StringUtils.hasText(resultHint) ? "\nVerified result guidance: " + resultHint : ""));
                });
            }
        };
    }

    static AgentTool workflowTool(SupervisorRunState state,
                                  RuntimeAgentWorkflowToolSnapshot tool,
                                  RuntimeResolvedWorkflowTarget target) {
        return new AgentTool() {
            @Override public String getName() { return tool.getToolName(); }
            @Override public String getDescription() {
                return firstText(tool.getDescriptionOverride(), target.workflow().getDescription(),
                        "Execute the published Workflow " + target.workflow().getName());
            }
            @Override public Map<String, Object> getParameters() {
                if (state.sopPlan != null && state.sopPlan.names().contains(tool.getToolName()))
                    return Map.of("type", "object", "properties", Map.of(), "additionalProperties", false);
                return effectiveInputSchema(state.adapter.objectMapper, tool, target);
            }
            @Override public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
                return SupervisorWorkflowToolRunner.executeWorkflow(state, tool, target, param.getInput());
            }
        };
    }

    static Mono<ToolResultBlock> executeManagedExecutor(SupervisorRunState state, String toolName, Map<String, Object> args) {
        if (state.unconfirmedOutcomeCode != null) return Mono.just(state.unconfirmedOutcomeError());
        if (state.confirmationPending()) {
            return Mono.just(ToolResultBlock.error(
                    "An execution tool is waiting for user confirmation; do not call another tool"));
        }
        if (state.adapter.managedExecutorDelegationService == null
                || !state.managedExecutorToolNames.contains(toolName)) {
            return Mono.just(ToolResultBlock.error("Managed Executor tool is not enabled for this run"));
        }
        if (state.executionPlan.isCompleted(toolName)) {
            return Mono.just(ToolResultBlock.error(
                    "Managed Executor tool already completed in this run: " + toolName));
        }
        if (state.executionPlan.isBlocked(toolName)) {
            return Mono.just(ToolResultBlock.error(
                    "Managed Executor tool is non-retryable after failure in this run: " + toolName));
        }
        if (state.executionPlan.planCount() == 0) {
            return Mono.just(state.rejectUnplannedTool("Managed Executor"));
        }
        if (state.executionPlan.failed()) {
            return Mono.just(ToolResultBlock.error(
                    "The previous execution tool failed; record a revised plan before continuing"));
        }
        String reservationError = state.reservePlannedWorkflow(toolName);
        if (reservationError != null) return Mono.just(ToolResultBlock.error(reservationError));
        int callNo = state.beginPlannedCall(state.managedExecutorCallCount);
        if (callNo == 0) {
            state.releasePlannedWorkflow(toolName);
            return Mono.just(ToolResultBlock.error("Supervisor planned tool call limit exceeded"));
        }
        boolean readOnly = !ManagedExecutorAgentDelegationService.START_TOOL.equals(toolName);
        Lock lock = readOnly ? state.workflowExecutionLock.readLock() : state.workflowExecutionLock.writeLock();
        Map<String, Object> exactArgs = args == null ? Map.of() : new LinkedHashMap<>(args);
        return Mono.fromCallable(() -> {
                    state.request.cancellation().throwIfCancelled();
                    lock.lock();
                    try {
                        state.request.cancellation().throwIfCancelled();
                        return runManagedExecutor(state, callNo, toolName, exactArgs);
                    } finally {
                        lock.unlock();
                    }
                })
                .subscribeOn(Schedulers.boundedElastic())
                .transform(action -> SupervisorWorkflowExecutionScope.releaseBeforeResult(action,
                        () -> state.releasePlannedWorkflow(toolName)));
    }

    private static ToolResultBlock runManagedExecutor(SupervisorRunState state, int callNo, String toolName, Map<String, Object> args) {
        if (state.unconfirmedOutcomeCode != null) return state.unconfirmedOutcomeError();
        long started = System.nanoTime();
        String stepId = "managed-executor-" + callNo;
        String title = ManagedExecutorAgentDelegationService.START_TOOL.equals(toolName)
                ? "创建托管执行" : "读取托管执行";
        state.phases.emit(stepId, "managed_executor", "started", "managed_executor_runtime",
                title, "正在调用：" + toolName);
        try {
            Map<String, Object> payload = state.request.evalContext().isEvaluation()
                    ? state.adapter.managedExecutorDelegationService.simulate(
                            toolName,
                            state.managedExecutorPolicy,
                            state.request.config(),
                            state.request.agent().projectCode(),
                            state.request.input(),
                            args,
                            state.trace.traceId())
                    : state.adapter.managedExecutorDelegationService.invoke(
                            toolName,
                            state.managedExecutorPolicy,
                            state.request.config(),
                            resolveTrustedIdentity(state.request),
                            state.request.input(),
                            args,
                            state.trace.traceId());
            state.request.cancellation().throwIfCancelled();
            state.completePlannedWorkflow(toolName);
            state.decisionMode = "MANAGED_EXECUTOR";
            long elapsed = Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
            state.adapter.traceService.managedExecutor(
                    state.trace, state.request.agent(), state.request.config(), state.request.input(), toolName,
                    args, payload, true, "MANAGED_EXECUTOR_TOOL_COMPLETED", elapsed);
            state.phases.emit(stepId, "managed_executor", "completed", "managed_executor_runtime",
                    title, safeManagedExecutorDetail(payload));
            return ToolResultBlock.text(json(state.adapter.objectMapper, payload));
        } catch (RuntimeAgentExecutionCancellation.CancellationSignal cancelled) {
            throw cancelled;
        } catch (Exception failure) {
            String code = managedExecutorFailureCode(failure);
            state.executionPlan.fail(toolName);
            long elapsed = Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
            state.adapter.traceService.managedExecutor(
                    state.trace, state.request.agent(), state.request.config(), state.request.input(), toolName,
                    args, Map.of(), false, code, elapsed);
            state.phases.emit(stepId, "managed_executor", "failed", "managed_executor_runtime",
                    title, "失败：" + code);
            return ToolResultBlock.error(json(state.adapter.objectMapper, Map.of(
                    "success", false,
                    "code", code,
                    "retryable", false)));
        }
    }

    private static String safeManagedExecutorDetail(Map<String, Object> payload) {
        String status = textObj(payload == null ? null : payload.get("status"));
        return StringUtils.hasText(status) ? "托管执行状态：" + status : "托管执行引用已返回";
    }

    private static String managedExecutorFailureCode(Exception failure) {
        if (failure instanceof ManagedExecutorAgentDelegationService.DelegationException denied) {
            return denied.code();
        }
        if (failure instanceof com.enterprise.ai.runtime.managed.ManagedExecutionException managed
                && StringUtils.hasText(managed.code())
                && managed.code().matches("[A-Z0-9_]{1,128}")) {
            return managed.code();
        }
        return "MANAGED_EXECUTOR_TOOL_FAILED";
    }

    static Mono<ToolResultBlock> executeRemoteAgent(SupervisorRunState state, RemoteAgentBinding binding, Map<String, Object> args) {
        if (state.unconfirmedOutcomeCode != null) return Mono.just(state.unconfirmedOutcomeError());
        if (state.confirmationPending()) {
            return Mono.just(ToolResultBlock.error(
                    "An execution tool is waiting for user confirmation; do not call another tool"));
        }
        String toolName = binding == null ? null : binding.getToolName();
        if (!StringUtils.hasText(toolName) || state.adapter.a2aDelegationService == null) {
            return Mono.just(ToolResultBlock.error("A2A delegation runtime is unavailable"));
        }
        if (state.executionPlan.isBlocked(toolName)) {
            return Mono.just(ToolResultBlock.error(
                    "A2A message:send is non-retryable after failure or uncertain delivery: " + toolName));
        }
        if (state.executionPlan.isCompleted(toolName)) {
            return Mono.just(ToolResultBlock.error(
                    "A2A remote-Agent tool already completed in this run: " + toolName));
        }
        if (state.executionPlan.planCount() == 0) {
            return Mono.just(state.rejectUnplannedTool("A2A remote-Agent"));
        }
        if (state.executionPlan.failed()) {
            return Mono.just(ToolResultBlock.error(
                    "The previous execution tool failed; record a revised plan before continuing"));
        }
        Map<String, Object> exactArgs = args == null ? Map.of() : new LinkedHashMap<>(args);
        if (!"READ".equalsIgnoreCase(binding.getRiskLevel())) {
            String orderError = state.executionPlan.approvedStepError(toolName);
            if (orderError != null) return Mono.just(ToolResultBlock.error(orderError));
        }
        SupervisorToolPolicyService.PolicyDecision decision = state.adapter.policyService.evaluateA2a(
                state.trace, state.request.agent(), state.request.config(), binding, state.approvalInput(), exactArgs,
                state.approvalConsumed ? null : state.request.approvalGrant(), resolveTrustedIdentity(state.request), state.request.evalContext());
        if (!decision.allowed()) {
            if (decision.confirmationRequired()) {
                state.approvalCount.incrementAndGet();
                state.pendingInteractionId = decision.interactionId();
                state.pendingInteractionKind = "APPROVAL";
                state.pendingReason = decision.reason();
                state.pendingUiRequest = decision.uiRequest();
                state.phases.emit("policy-" + toolName, "policy", "waiting", "runtime_lifecycle",
                        "等待人工确认", firstText(decision.reason(), decision.decision()),
                        Map.of("toolName", toolName, "decision", decision.decision()));
                return Mono.just(ToolResultBlock.error(
                        "A2A delegation policy is waiting for user confirmation. Stop and return the confirmation request."));
            }
            state.guardDenyCount.incrementAndGet();
            state.executionPlan.fail(toolName);
            state.phases.emit("policy-" + toolName, "policy", "failed", "runtime_lifecycle",
                    "策略拒绝", firstText(decision.reason(), decision.decision()),
                    Map.of("toolName", toolName, "decision", decision.decision()));
            return Mono.just(ToolResultBlock.error(
                    "A2A delegation policy denied: " + decision.reason()
                            + ". Record a revised plan before calling another execution tool."));
        }
        String reservationError = state.reservePlannedWorkflow(toolName);
        if (reservationError != null) return Mono.just(ToolResultBlock.error(reservationError));
        int callNo = state.beginPlannedCall(state.a2aCallCount);
        if (callNo == 0) {
            state.releasePlannedWorkflow(toolName);
            return Mono.just(ToolResultBlock.error("Supervisor planned tool call limit exceeded"));
        }
        Lock lock = "READ".equalsIgnoreCase(binding.getRiskLevel())
                ? state.workflowExecutionLock.readLock() : state.workflowExecutionLock.writeLock();
        return Mono.fromCallable(() -> {
                    state.request.cancellation().throwIfCancelled();
                    lock.lock();
                    try {
                        state.request.cancellation().throwIfCancelled();
                        return runRemoteAgent(state, callNo, binding, exactArgs);
                    } finally {
                        lock.unlock();
                    }
                })
                .subscribeOn(Schedulers.boundedElastic())
                .transform(action -> SupervisorWorkflowExecutionScope.releaseBeforeResult(action,
                        () -> state.releasePlannedWorkflow(toolName)));
    }

    private static ToolResultBlock runRemoteAgent(SupervisorRunState state, int callNo, RemoteAgentBinding binding, Map<String, Object> args) {
        if (state.unconfirmedOutcomeCode != null) return state.unconfirmedOutcomeError();
        String toolName = binding.getToolName();
        long started = System.nanoTime();
        String stepId = "a2a-" + callNo;
        state.phases.emit(stepId, "a2a_delegation", "started", "a2a_runtime",
                "委派远程 Agent", "正在调用：" + toolName);
        RuntimeA2aControlClient.SendResponse response = null;
        String code = "A2A_DELEGATION_CALL_FAILED";
        try {
            String text = textObj(args.get("text"));
            String protocolSkillId = textObj(args.get("protocolSkillId"));
            List<String> outputs = stringList(args.get("acceptedOutputModes"));
            response = state.adapter.a2aDelegationService.send(
                    state.request.agent().id(), state.request.config().getId(), binding.getId(),
                    new RuntimeA2aDelegationService.DelegationRequest(
                            state.sessionId(), textObj(args.get("contextId")),
                            textObj(args.get("taskId")), null, text, protocolSkillId,
                            outboundClassification(state), outputs, 0, state.trace.traceId()));
            boolean accepted = !Set.of(
                    "TASK_STATE_FAILED", "TASK_STATE_REJECTED", "TASK_STATE_CANCELED")
                    .contains(response.state());
            code = accepted ? "A2A_DELEGATION_ACCEPTED"
                    : firstText(response.errorCode(), "A2A_REMOTE_TASK_TERMINAL_FAILURE");
            long elapsed = (System.nanoTime() - started) / 1_000_000L;
            state.adapter.traceService.a2aDelegation(state.trace, state.request.agent(), state.request.config(), state.request.input(),
                    binding, args, response, accepted, code, elapsed);
            state.phases.emit(stepId, "a2a_delegation", accepted ? "completed" : "failed",
                    "a2a_runtime", "委派远程 Agent",
                    accepted ? ("远程 Task：" + response.state()) : ("失败：" + code));
            if (accepted) {
                state.completePlannedWorkflow(toolName);
            } else {
                state.executionPlan.fail(toolName);
            }
            Map<String, Object> payload = a2aToolPayload(response, code, accepted);
            return accepted ? ToolResultBlock.text(json(state.adapter.objectMapper, payload)) : ToolResultBlock.error(json(state.adapter.objectMapper, payload));
        } catch (RuntimeAgentExecutionCancellation.CancellationSignal cancelled) {
            throw cancelled;
        } catch (Exception failure) {
            if (failure instanceof RuntimeA2aControlClient.CallException callFailure) {
                code = callFailure.code();
            }
            long elapsed = (System.nanoTime() - started) / 1_000_000L;
            state.adapter.traceService.a2aDelegation(state.trace, state.request.agent(), state.request.config(), state.request.input(),
                    binding, args, response, false, code, elapsed);
            state.executionPlan.fail(toolName);
            state.phases.emit(stepId, "a2a_delegation", "failed", "a2a_runtime",
                    "委派远程 Agent", "失败：" + code);
            return ToolResultBlock.error(json(state.adapter.objectMapper, Map.of(
                    "success", false,
                    "code", code,
                    "remoteAgentKey", binding.getRemoteAgentKeySnapshot(),
                    "retryable", false,
                    "deliveryOutcome", code.contains("UNCERTAIN") ? "UNCERTAIN" : "FAILED")));
        }
    }

    private static String outboundClassification(SupervisorRunState state) {
        String value = firstText(textObj(state.request.input().get("contentClassification")),
                textObj(schemaFromObject(state.request.input().get("metadata"))
                        .get("contentClassification")), "INTERNAL");
        String normalized = value.toUpperCase(Locale.ROOT);
        return normalized.matches("[A-Z][A-Z0-9_-]{1,31}") ? normalized : "INTERNAL";
    }

    private static Map<String, Object> a2aToolPayload(
            RuntimeA2aControlClient.SendResponse response,
            String code,
            boolean accepted) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("success", accepted);
        payload.put("code", code);
        payload.put("taskId", response.taskId());
        payload.put("contextId", response.contextId());
        payload.put("remoteTaskId", response.remoteTaskId());
        payload.put("remoteContextId", response.remoteContextId());
        payload.put("state", response.state());
        payload.put("safeSummary", response.safeSummary());
        payload.put("errorCode", response.errorCode());
        payload.put("idempotentReplay", response.idempotentReplay());
        payload.put("agentMessages", boundedA2aContents(response.agentMessages()));
        payload.put("artifacts", boundedA2aContents(response.artifacts()));
        payload.put("retryable", false);
        return payload;
    }

    private static List<String> boundedA2aContents(List<String> values) {
        if (values == null || values.isEmpty()) return List.of();
        List<String> bounded = new ArrayList<>();
        int total = 0;
        for (String value : values) {
            if (bounded.size() >= 8 || total >= 256_000) break;
            String text = value == null ? "" : value;
            int max = Math.min(text.length(), Math.min(64_000, 256_000 - total));
            bounded.add(text.substring(0, max));
            total += max;
        }
        return List.copyOf(bounded);
    }
}
