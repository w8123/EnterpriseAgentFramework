package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContext;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContextResolver;
import com.enterprise.ai.runtime.agent.RuntimeAgentIdentityQuery;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionEventSink;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorRequest;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorResult;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterprise.ai.runtime.execution.TrustedPersonalMemoryContext;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lightweight same-project Multi-Agent Handoff ({@code handoff_to_<agent>}).
 *
 * <p>Allows a Supervisor Agent to transfer sub-tasks or conversations directly to another
 * {@code ACTIVE} published specialist Agent within the <strong>exact same project</strong> without
 * A2A Hub network marshaling, while preserving verified {@code WorkflowExecutionIdentity},
 * {@code TrustedPersonalMemoryContext}, cooperative cancellation, cycle prevention, and bounded
 * depth ({@code MAX_HANDOFF_DEPTH = 3}). Cross-project delegation remains governed by A2A Hub.</p>
 */
@Service
public class SupervisorAgentHandoffService {

    private static final Logger log = LoggerFactory.getLogger(SupervisorAgentHandoffService.class);
    public static final int MAX_HANDOFF_DEPTH = 3;
    public static final int MAX_TOTAL_HANDOFFS_PER_TURN = 6;
    public static final String TOOL_PREFIX = "handoff_to_";
    public static final String HANDOFF_CHAIN_KEY = "__agentHandoffChain";
    static final String HANDOFF_COUNTER_KEY = "__agentHandoffTotalCounter";
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() { };

    private final RuntimeAgentIdentityQuery agentIdentityQuery;
    private final RuntimeAgentExecutionContextResolver contextResolver;
    private final ObjectMapper objectMapper;
    private final Map<SupervisorRunState, AtomicInteger> rootTurnHandoffCounters =
            Collections.synchronizedMap(new WeakHashMap<>());

    @Autowired
    public SupervisorAgentHandoffService(
            @Autowired(required = false) RuntimeAgentIdentityQuery agentIdentityQuery,
            @Autowired(required = false) RuntimeAgentExecutionContextResolver contextResolver,
            ObjectMapper objectMapper) {
        this.agentIdentityQuery = agentIdentityQuery;
        this.contextResolver = contextResolver;
        this.objectMapper = objectMapper;
    }

    public record HandoffTarget(
            String toolName,
            String targetRef,
            String agentId,
            String agentSlug,
            String agentName,
            String description) {
    }

    public List<HandoffTarget> resolveTargets(RuntimeAgentView callerAgent,
                                              RuntimeAgentConfigSnapshot config,
                                              Map<String, Object> requestInput) {
        if (callerAgent == null || config == null || !StringUtils.hasText(callerAgent.projectCode())
                || !StringUtils.hasText(config.getConfigJson())) {
            return List.of();
        }
        List<String> activeChain = extractHandoffChain(requestInput, callerAgent.id());
        if (activeChain.size() > MAX_HANDOFF_DEPTH) {
            return List.of();
        }
        if (requestInput != null
                && requestInput.get(HANDOFF_COUNTER_KEY) instanceof AtomicInteger sharedCounter
                && sharedCounter.get() >= MAX_TOTAL_HANDOFFS_PER_TURN) {
            return List.of();
        }
        List<RawHandoffDecl> declarations = parseDeclarations(config.getConfigJson());
        if (declarations.isEmpty()) {
            return List.of();
        }
        List<HandoffTarget> resolved = new ArrayList<>();
        Set<String> seenToolNames = new LinkedHashSet<>();
        for (RawHandoffDecl decl : declarations) {
            if (resolved.size() >= 16) break;
            RuntimeAgentView targetView = lookupSameProjectAgent(callerAgent, decl.targetRef());
            if (targetView == null) {
                continue;
            }
            if (activeChain.contains(targetView.id()) || Objects.equals(callerAgent.id(), targetView.id())) {
                // Prevent self-handoff and A -> B -> A cycles
                continue;
            }
            String cleanSlug = sanitizeToolSuffix(
                    StringUtils.hasText(targetView.sourceCode())
                            ? targetView.sourceCode()
                            : targetView.keySlug());
            String toolName = TOOL_PREFIX + cleanSlug;
            if (!seenToolNames.add(toolName)) {
                continue;
            }
            String desc = StringUtils.hasText(decl.description())
                    ? decl.description()
                    : (StringUtils.hasText(targetView.description())
                            ? targetView.description()
                            : "Transfer task to same-project specialist Agent " + targetView.name());
            resolved.add(new HandoffTarget(
                    toolName,
                    decl.targetRef(),
                    targetView.id(),
                    targetView.keySlug(),
                    targetView.name(),
                    desc));
        }
        return List.copyOf(resolved);
    }

    AgentTool buildHandoffTool(SupervisorRunState state, HandoffTarget target) {
        return new AgentTool() {
            @Override
            public String getName() {
                return target.toolName();
            }

            @Override
            public String getDescription() {
                return "Handoff to same-project specialist Agent '" + target.agentName() + "': " + target.description();
            }

            @Override
            public Map<String, Object> getParameters() {
                Map<String, Object> props = new LinkedHashMap<>();
                props.put("task", Map.of(
                        "type", "string",
                        "minLength", 1,
                        "maxLength", 16_000,
                        "description", "Clear task instruction and user goal to hand off to the specialist Agent"));
                props.put("contextSummary", Map.of(
                        "type", "string",
                        "maxLength", 8_000,
                        "description", "Optional concise summary of relevant facts gathered so far"));
                return Map.of(
                        "type", "object",
                        "properties", props,
                        "required", List.of("task"),
                        "additionalProperties", false);
            }

            @Override
            public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
                return executeHandoff(state, target, param.getInput());
            }
        };
    }

    private Mono<ToolResultBlock> executeHandoff(SupervisorRunState state,
                                                 HandoffTarget target,
                                                 Map<String, Object> rawArgs) {
        if (state.unconfirmedOutcomeCode != null) {
            return Mono.just(state.unconfirmedOutcomeError());
        }
        if (state.confirmationPending()) {
            return Mono.just(ToolResultBlock.error(
                    "An execution tool is waiting for user confirmation; do not call another tool"));
        }
        // Allow lightweight single-step handoff without requiring an extra model planning round,
        // while also honoring explicit multi-step plans when recorded.
        if (state.executionPlan.planCount() == 0) {
            ToolResultBlock autoPlan = state.recordPlan(Map.of(
                    "summary", "移交同项目专职智能体：" + target.agentName(),
                    "steps", List.of("调用 " + target.toolName()),
                    "workflowToolNames", List.of(target.toolName())));
            if (!SupervisorPromptSupport.isSuccessfulToolResult(autoPlan)) {
                return Mono.just(autoPlan);
            }
        } else if (state.executionPlan.failed()) {
            return Mono.just(ToolResultBlock.error(
                    "The previous execution tool failed; record a revised plan before continuing"));
        }
        String reserveErr = state.reservePlannedWorkflow(target.toolName());
        if (reserveErr != null) {
            return Mono.just(ToolResultBlock.error(reserveErr));
        }
        Map<String, Object> args = rawArgs == null ? Map.of() : new LinkedHashMap<>(rawArgs);
        return Mono.fromCallable(() -> runHandoffSync(state, target, args))
                .subscribeOn(Schedulers.boundedElastic())
                .transform(action -> SupervisorWorkflowExecutionScope.releaseBeforeResult(action,
                        () -> state.releasePlannedWorkflow(target.toolName())));
    }

    private ToolResultBlock runHandoffSync(SupervisorRunState state,
                                           HandoffTarget target,
                                           Map<String, Object> args) {
        state.request.cancellation().throwIfCancelled();
        SupervisorRequest callerReq = state.request;
        RuntimeAgentView callerAgent = callerReq.agent();
        List<String> chain = extractHandoffChain(callerReq.input(), callerAgent.id());
        if (chain.size() >= MAX_HANDOFF_DEPTH + 1) {
            state.executionPlan.fail(target.toolName());
            return ToolResultBlock.error("AGENT_HANDOFF_DEPTH_EXCEEDED: max handoff depth is " + MAX_HANDOFF_DEPTH);
        }
        if (chain.contains(target.agentId())) {
            state.executionPlan.fail(target.toolName());
            return ToolResultBlock.error("AGENT_HANDOFF_CYCLE_DETECTED");
        }
        if (contextResolver == null) {
            state.executionPlan.fail(target.toolName());
            return ToolResultBlock.error("AGENT_HANDOFF_RESOLVER_UNAVAILABLE");
        }

        String task = args.get("task") == null ? "" : String.valueOf(args.get("task")).trim();
        if (!StringUtils.hasText(task)) {
            task = state.userMessage();
        }

        RuntimeAgentExecutionContext specialistCtx = contextResolver.resolve(target.agentId()).orElse(null);
        if (specialistCtx == null || specialistCtx.agent() == null || specialistCtx.config() == null) {
            state.executionPlan.fail(target.toolName());
            return ToolResultBlock.error("AGENT_HANDOFF_TARGET_INACTIVE: specialist Agent has no ACTIVE published config");
        }
        RuntimeAgentView specialistView = specialistCtx.agentView();
        if (!Objects.equals(callerAgent.projectCode(), specialistView.projectCode())
                || (callerAgent.projectId() != null && specialistView.projectId() != null
                && !Objects.equals(callerAgent.projectId(), specialistView.projectId()))) {
            state.executionPlan.fail(target.toolName());
            return ToolResultBlock.error("AGENT_HANDOFF_CROSS_PROJECT_DENIED");
        }

        AtomicInteger turnHandoffCounter = resolveTurnHandoffCounter(state);
        if (!tryAcquireHandoffBudget(turnHandoffCounter)) {
            state.executionPlan.fail(target.toolName());
            return ToolResultBlock.error(
                    "AGENT_HANDOFF_BUDGET_EXCEEDED: max total handoffs per turn is " + MAX_TOTAL_HANDOFFS_PER_TURN);
        }

        if (state.beginPlannedCall(state.handoffCallCount) == 0) {
            turnHandoffCounter.decrementAndGet();
            state.executionPlan.fail(target.toolName());
            return ToolResultBlock.error("Supervisor planned tool call limit exceeded");
        }
        int depth = chain.size();
        Map<String, Object> handoffEvent = new LinkedHashMap<>();
        handoffEvent.put("fromAgentId", callerAgent.id());
        handoffEvent.put("fromAgentSlug", callerAgent.keySlug());
        handoffEvent.put("toAgentId", specialistView.id());
        handoffEvent.put("toAgentSlug", specialistView.keySlug());
        handoffEvent.put("toAgentName", specialistView.name());
        handoffEvent.put("depth", depth);
        callerReq.eventSink().emit("agent.handoff", handoffEvent);
        state.phases.emit("handoff-" + depth + "-" + specialistView.keySlug(),
                "agent_handoff", "started", "supervisor_handoff",
                "移交专职智能体：" + specialistView.name(), "正在协同处理子任务");

        List<String> nextChain = new ArrayList<>(chain);
        nextChain.add(specialistView.id());
        // A specialist never gains memory permissions. A generated summary or task can paraphrase
        // an injected preference. At a read boundary forward only the original, current user text.
        var grant = callerReq.memoryGrant().forChild(specialistCtx.config(), callerReq.identity());
        String specialistPrompt = task;
        if (!grant.read() && callerReq.memoryGrant().read()) {
            specialistPrompt = callerReq.memoryGrant().original();
        } else if (grant.read() && args.get("contextSummary") instanceof String summary && !summary.isBlank()) {
            specialistPrompt = task + "\n\n[Handoff Context from " + callerAgent.name() + "]\n" + summary.trim();
        }
        Map<String, Object> childInput = new LinkedHashMap<>();
        childInput.put("message", specialistPrompt);
        childInput.put("userInput", specialistPrompt);
        childInput.put("agentId", specialistView.id());
        // Preserve caller's public sessionId so suspended approvals/workflow interactions bind to the real user session,
        // while disabling persistent session memory on the transient specialist sub-turn to avoid turn-lease contention.
        if (StringUtils.hasText(state.sessionId())) {
            childInput.put("sessionId", state.sessionId());
        }
        childInput.put(HANDOFF_CHAIN_KEY, List.copyOf(nextChain));
        childInput.put(HANDOFF_COUNTER_KEY, turnHandoffCounter);

        var childBudget = specialistCtx.config().getTotalTimeoutMs();
        long remainingMs = state.deadline.remaining().toMillis();
        if (remainingMs < 1) throw new IllegalStateException("Supervisor turn deadline exceeded");
        RuntimeAgentConfigSnapshot childConfig = specialistCtx.config().toBuilder()
                .totalTimeoutMs((int) Math.min(remainingMs, childBudget == null ? Integer.MAX_VALUE : childBudget))
                .sessionMemoryEnabled(false)
                .personalMemoryRead(grant.read())
                .personalMemoryWrite("OFF")
                .build();

        // Relay non-delta events (tool progress, nested handoffs) while keeping final synthesis owned by caller
        RuntimeAgentExecutionEventSink childSink = (event, data) -> {
            if (!"message.delta".equals(event)) {
                callerReq.eventSink().emit(event, data);
            }
        };

        var specialistRemote = SupervisorRuntimeAdapter.remoteAgentSnapshots(specialistCtx);

        SupervisorRequest childRequest = new SupervisorRequest(
                specialistView,
                childConfig,
                specialistCtx.tools(),
                childInput,
                null,
                childSink,
                callerReq.cancellation(),
                callerReq.identity(),
                specialistCtx.resolvedTargets(),
                grant.read() ? callerReq.personalMemory() : TrustedPersonalMemoryContext.empty(),
                specialistCtx.skills(),
                specialistRemote,
                callerReq.evalContext(), null, null, grant);

        SupervisorResult childResult = state.adapter.execute(childRequest);
        if (grant.defaults()) state.collectAppliedDefaults(childResult.metadata());

        boolean supervisorApprovalWaiting = "SUPERVISOR_CONFIRMATION_REQUIRED".equals(childResult.code());
        boolean workflowInteractionWaiting = WorkflowInteractionCodes.WAITING.equals(childResult.code());
        if (supervisorApprovalWaiting || workflowInteractionWaiting) {
            Map<String, Object> childMeta = childResult.metadata() == null ? Map.of() : childResult.metadata();
            String childSessionId = childMeta.get("sessionId") == null
                    ? null : String.valueOf(childMeta.get("sessionId")).trim();
            if (StringUtils.hasText(state.sessionId())
                    && StringUtils.hasText(childSessionId)
                    && !Objects.equals(state.sessionId(), childSessionId)) {
                log.warn("Specialist handoff waiting session mismatch: expected={}, actual={}, specialist={}",
                        state.sessionId(), childSessionId, specialistView.id());
                state.executionPlan.fail(target.toolName());
                return ToolResultBlock.error("AGENT_HANDOFF_SESSION_MISMATCH: specialist waiting interaction session mismatch");
            }
            Object rawIntId = childMeta.get("interactionId");
            String childIntId = rawIntId != null && StringUtils.hasText(String.valueOf(rawIntId))
                    ? String.valueOf(rawIntId).trim()
                    : extractUiInteractionId(childResult.uiRequest());
            Object childUiRequest = childResult.uiRequest() != null
                    ? childResult.uiRequest()
                    : childMeta.get("uiRequest");
            if (StringUtils.hasText(childIntId)) {
                state.pendingInteractionId = childIntId;
                state.pendingInteractionKind = workflowInteractionWaiting
                        ? "WORKFLOW_INTERACTION"
                        : "SUPERVISOR_POLICY";
                state.pendingReason = StringUtils.hasText(childResult.answer())
                        ? childResult.answer()
                        : "专职智能体「" + specialistView.name() + "」等待用户确认或补充输入。";
                state.pendingUiRequest = childUiRequest;
            }
            state.phases.emit("handoff-" + depth + "-" + specialistView.keySlug(),
                    "agent_handoff", "waiting", "supervisor_handoff",
                    "专职智能体等待确认：" + specialistView.name(),
                    workflowInteractionWaiting ? "等待工作流人工确认或输入" : "等待高风险操作确认");
            Map<String, Object> waitingSummary = new LinkedHashMap<>();
            waitingSummary.put("handoffCompleted", false);
            waitingSummary.put("waitingForUser", true);
            waitingSummary.put("code", childResult.code());
            waitingSummary.put("specialistAgent", specialistView.keySlug());
            waitingSummary.put("specialistName", specialistView.name());
            if (StringUtils.hasText(childIntId)) {
                waitingSummary.put("interactionId", childIntId);
            }
            if (StringUtils.hasText(state.sessionId())) {
                waitingSummary.put("sessionId", state.sessionId());
            }
            waitingSummary.put("summary", StringUtils.hasText(childResult.answer())
                    ? childResult.answer()
                    : "Specialist Agent is waiting for user confirmation or input.");
            try {
                return ToolResultBlock.text(objectMapper.writeValueAsString(waitingSummary));
            } catch (Exception ex) {
                return ToolResultBlock.text("Specialist Agent is waiting for user confirmation or input.");
            }
        }

        if (!childResult.success()) {
            state.executionPlan.fail(target.toolName());
            state.phases.emit("handoff-" + depth + "-" + specialistView.keySlug(),
                    "agent_handoff", "failed", "supervisor_handoff",
                    "专职智能体执行失败：" + specialistView.name(), childResult.code());
            return ToolResultBlock.error("Specialist Agent failed (" + childResult.code() + "): " + childResult.answer());
        }

        state.completePlannedWorkflow(target.toolName());
        state.phases.emit("handoff-" + depth + "-" + specialistView.keySlug(),
                "agent_handoff", "completed", "supervisor_handoff",
                "专职智能体已完成：" + specialistView.name(), "结果已回传");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("handoffCompleted", true);
        payload.put("specialistAgent", specialistView.keySlug());
        payload.put("specialistName", specialistView.name());
        payload.put("answer", childResult.answer());
        try {
            return ToolResultBlock.text(objectMapper.writeValueAsString(payload));
        } catch (Exception ex) {
            return ToolResultBlock.text(String.valueOf(childResult.answer()));
        }
    }

    private RuntimeAgentView lookupSameProjectAgent(RuntimeAgentView caller, String targetRef) {
        if (agentIdentityQuery == null || !StringUtils.hasText(targetRef)) {
            return null;
        }
        return agentIdentityQuery.findSameProjectTarget(caller.projectCode(), caller.projectId(), targetRef.trim())
                .filter(candidate -> isEligibleSameProjectTarget(caller, candidate))
                .orElse(null);
    }

    private static boolean isEligibleSameProjectTarget(RuntimeAgentView caller, RuntimeAgentView candidate) {
        if (candidate == null || !Objects.equals(caller.projectCode(), candidate.projectCode())) {
            return false;
        }
        if (caller.projectId() != null && candidate.projectId() != null
                && !Objects.equals(caller.projectId(), candidate.projectId())) {
            return false;
        }
        return !Boolean.FALSE.equals(candidate.enabled());
    }

    private record RawHandoffDecl(String targetRef, String description) {
    }

    private List<RawHandoffDecl> parseDeclarations(String configJson) {
        try {
            Map<String, Object> root = objectMapper.readValue(configJson, MAP_TYPE);
            Object raw = root.get("handoffAgents");
            if (!(raw instanceof Collection<?> col) || col.isEmpty()) {
                return List.of();
            }
            List<RawHandoffDecl> list = new ArrayList<>();
            for (Object item : col) {
                if (item instanceof String s && StringUtils.hasText(s)) {
                    list.add(new RawHandoffDecl(s.trim(), null));
                } else if (item instanceof Map<?, ?> m) {
                    if (m.containsKey("agentId") || m.containsKey("keySlug")) continue;
                    if (m.get("agentCode") instanceof String code && StringUtils.hasText(code)) {
                        String desc = m.get("description") == null ? null : String.valueOf(m.get("description")).trim();
                        list.add(new RawHandoffDecl(code.trim(), desc));
                    }
                }
            }
            return list;
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private static List<String> extractHandoffChain(Map<String, Object> input, String currentAgentId) {
        List<String> chain = new ArrayList<>();
        if (input != null && input.get(HANDOFF_CHAIN_KEY) instanceof Collection<?> raw) {
            for (Object item : raw) {
                if (item != null && StringUtils.hasText(String.valueOf(item))) {
                    chain.add(String.valueOf(item).trim());
                }
            }
        }
        if (StringUtils.hasText(currentAgentId) && (chain.isEmpty() || !currentAgentId.equals(chain.get(chain.size() - 1)))) {
            chain.add(currentAgentId);
        }
        return chain;
    }

    private AtomicInteger resolveTurnHandoffCounter(SupervisorRunState state) {
        Map<String, Object> input = state.request.input();
        if (input != null && input.get(HANDOFF_COUNTER_KEY) instanceof AtomicInteger shared) {
            return shared;
        }
        synchronized (rootTurnHandoffCounters) {
            return rootTurnHandoffCounters.computeIfAbsent(state, ignored -> new AtomicInteger(0));
        }
    }

    private static boolean tryAcquireHandoffBudget(AtomicInteger counter) {
        while (true) {
            int current = counter.get();
            if (current >= MAX_TOTAL_HANDOFFS_PER_TURN) {
                return false;
            }
            if (counter.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    private static String extractUiInteractionId(Object uiRequest) {
        if (uiRequest instanceof Map<?, ?> map) {
            Object raw = map.get("interactionId");
            if (raw != null && StringUtils.hasText(String.valueOf(raw))) {
                return String.valueOf(raw).trim();
            }
        }
        return null;
    }

    private static String sanitizeToolSuffix(String raw) {
        if (!StringUtils.hasText(raw)) return "specialist";
        String cleaned = raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        if (cleaned.length() > 64) {
            cleaned = cleaned.substring(0, 64);
        }
        return cleaned.isEmpty() ? "specialist" : cleaned;
    }
}
