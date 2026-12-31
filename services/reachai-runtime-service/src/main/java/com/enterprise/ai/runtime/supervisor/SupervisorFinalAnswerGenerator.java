package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agentscope.AgentScopeAnswerPhase;
import com.enterprise.ai.runtime.agentscope.ModelStreamFailure;
import com.enterprise.ai.runtime.agentscope.ReachAiAgentScopeChatModel;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.hook.Hook;
import io.agentscope.core.hook.HookEvent;
import io.agentscope.core.hook.PreReasoningEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolChoice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Generates an eligible public answer without execution tools or a separate recovery budget. */
final class SupervisorFinalAnswerGenerator {
    private static final Logger log = LoggerFactory.getLogger(SupervisorFinalAnswerGenerator.class);
    private static final String FINAL_PASS_INSTRUCTION =
            "Final answer phase is active. Produce the complete user-facing answer in plain text only. "
                    + "Do not call any tool. Do not reveal internal planning, tool arguments, or reasoning.";

    private final ReachAiAgentScopeChatModel model;
    private final RuntimeAgentExecutionCancellation cancellation;
    private final SupervisorDeadline deadline;

    SupervisorFinalAnswerGenerator(ReachAiAgentScopeChatModel model,
                                   RuntimeAgentExecutionCancellation cancellation,
                                   SupervisorDeadline deadline) {
        this.model = model;
        this.cancellation = cancellation;
        this.deadline = deadline;
    }

    static boolean isDirectTerminalResponse(SupervisorRunState state,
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

    static String acceptDirectTerminalAnswer(ReachAiAgentScopeChatModel model,
                                              SupervisorRunState state,
                                              String answer) {
        state.markDirectDecision();
        String text = answer == null ? "" : answer.trim();
        if (state.employeeCapabilityTurn() && !state.personalMemoryMutated()
                && state.capabilities.exposesCatalogInRefusal(text)) {
            text = "当前助手暂未找到可以核实这项请求的查询方式。";
        }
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
    static String forcePublicFinalPass(ReachAiAgentScopeChatModel model,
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
                model, cancellation, state.deadline);
        SupervisorFinalAnswerGenerator.Prompt prompt = new SupervisorFinalAnswerGenerator.Prompt(
                state.userMessage(), internalAnswerHint, state.userFacingResultHint(),
                state.adapter.sessionMemoryService.history(state.memoryKey()));
        return generator.generate(prompt, contextEngineering, reactAgent, runtimeContext);
    }

    record Prompt(String userMessage, String internalDraft, String resultGuidance, List<Msg> history) {}

    static Hook publicFinalHook(AgentScopeAnswerPhase answerPhase) {
        return new Hook() {
            @Override
            public <T extends HookEvent> Mono<T> onEvent(T event) {
                if (event instanceof PreReasoningEvent pre && answerPhase.isPublicFinal()) {
                    GenerateOptions forced = noToolsOptions();
                    GenerateOptions current = pre.getGenerateOptions();
                    pre.setGenerateOptions(current == null
                            ? forced
                            : GenerateOptions.mergeOptions(current, forced));
                }
                return Mono.just(event);
            }
        };
    }

    String generate(Prompt prompt,
                    RuntimeContextEngineeringService.Invocation contextEngineering,
                    ReActAgent reactAgent,
                    RuntimeContext runtimeContext) {
        String answer;
        try {
            answer = stream(messages(prompt, prompt.history()));
        } catch (RuntimeAgentExecutionCancellation.CancellationSignal cancelled) {
            throw cancelled;
        } catch (Exception ex) {
            cancellation.throwIfCancelled();
            deadline.remaining();
            ModelStreamFailure streamFailure = ModelStreamFailure.findIn(ex);
            if (streamFailure != null
                    && streamFailure.isContextLengthExceeded()
                    && !model.didStreamContent()) {
                try {
                    Optional<List<Msg>> compacted = contextEngineering
                            .compactForFinalOverflow(reactAgent, runtimeContext)
                            .block(deadline.remaining());
                    if (compacted != null && compacted.isPresent()) {
                        return stream(messages(prompt, compacted.get()));
                    }
                } catch (RuntimeAgentExecutionCancellation.CancellationSignal cancelled) {
                    throw cancelled;
                } catch (Exception recoveryFailure) {
                    cancellation.throwIfCancelled();
                    ModelStreamFailure retryFailure = ModelStreamFailure.findIn(recoveryFailure);
                    if (retryFailure != null) throw retryFailure;
                    log.warn("Forced PUBLIC_FINAL context recovery failed; original overflow retained: {}",
                            recoveryFailure.getClass().getSimpleName());
                }
            }
            // Once public deltas exist, propagate the failure without another model call or replay.
            if (streamFailure != null) throw streamFailure;
            throw new IllegalStateException("Forced PUBLIC_FINAL pass failed: " + rootMessage(ex), ex);
        }
        return answer;
    }

    static GenerateOptions noToolsOptions() {
        return GenerateOptions.builder()
                .toolChoice(new ToolChoice.None())
                .temperature(0.1D)
                .build();
    }

    private List<Msg> messages(Prompt prompt, List<Msg> baseMessages) {
        List<Msg> finalMessages = baseMessages == null
                ? new ArrayList<>()
                : new ArrayList<>(baseMessages);
        if (finalMessages.isEmpty()) {
            finalMessages.add(Msg.builder()
                    .name("user")
                    .role(MsgRole.USER)
                    .textContent(prompt.userMessage())
                    .build());
        }
        if (StringUtils.hasText(prompt.internalDraft())) {
            finalMessages.add(Msg.builder()
                    .name("system")
                    .role(MsgRole.SYSTEM)
                    .textContent("Internal draft context (do not quote as planning): "
                            + prompt.internalDraft().trim())
                    .build());
        }
        if (StringUtils.hasText(prompt.resultGuidance())) {
            finalMessages.add(Msg.builder()
                    .name("system")
                    .role(MsgRole.SYSTEM)
                    .textContent("Verified workflow result guidance (follow it exactly): " + prompt.resultGuidance())
                    .build());
        }
        finalMessages.add(Msg.builder()
                .name("user")
                .role(MsgRole.USER)
                .textContent(FINAL_PASS_INSTRUCTION)
                .build());
        return finalMessages;
    }

    private String stream(List<Msg> finalMessages) {
        deadline.remaining();
        cancellation.throwIfCancelled();
        ChatResponse response = model.stream(finalMessages, List.of(), noToolsOptions())
                .singleOrEmpty()
                .block(deadline.remaining());
        cancellation.throwIfCancelled();
        if (response == null || response.getContent() == null) return null;
        StringBuilder answer = new StringBuilder();
        for (var block : response.getContent()) {
            if (block instanceof TextBlock text && text.getText() != null) answer.append(text.getText());
        }
        return StringUtils.hasText(answer) ? answer.toString() : null;
    }

    private String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) current = current.getCause();
        if (StringUtils.hasText(current.getMessage())) return current.getMessage().trim();
        if (StringUtils.hasText(error.getMessage())) return error.getMessage().trim();
        return error.getClass().getSimpleName();
    }
}
