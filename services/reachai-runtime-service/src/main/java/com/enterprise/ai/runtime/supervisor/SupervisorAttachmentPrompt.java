package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.interaction.a2ui.AgentSurface;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.ToolCallParam;
import reactor.core.publisher.Mono;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** An invitation to use the host's office picker. No file data, continuation or target arguments. */
final class SupervisorAttachmentPrompt {
    static final String NAME = "reachai_ui_attachment";

    private SupervisorAttachmentPrompt() {}

    static void register(SupervisorRunState state, Predicate<String> allowed,
                         Set<String> registered, Consumer<AgentTool> add) {
        if (state.request.ui() == null || !state.request.ui().typedInput() || SupervisorUiTools.resumed(state)
                || !allowed.test(NAME) || !allowed.test(AgentSurface.PRESENT) || registered.contains(NAME)
                || state.request.approvalGrant() != null || state.request.evalContext().isEvaluation()) return;
        var identity = SupervisorPromptSupport.resolveTrustedIdentity(state.request);
        if (identity == null || identity.source() != WorkflowExecutionIdentity.Source.EMBED_SESSION
                || !identity.canResolveUserAcl() || !(state.request.input().get("sessionId") instanceof String session)
                || session.isBlank()) return;
        add.accept(new AgentTool() {
            @Override public String getName() { return NAME; }
            @Override public String getDescription() {
                return "For a missing office file to analyze, show session upload availability. "
                        + "Do not use for existing business attachment references or IDs.";
            }
            @Override public Map<String, Object> getParameters() {
                return Map.of("type", "object", "properties", Map.of(), "additionalProperties", false);
            }
            @Override public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
                return Mono.fromCallable(() -> {
                    if (param.getInput() != null && !param.getInput().isEmpty())
                        return ToolResultBlock.error("Do not supply any file data or parameters.");
                    return show(state, registered);
                });
            }
        });
    }

    static String instructions(Set<String> tools) {
        if (!tools.contains(NAME)) return "";
        return """
                先区分已有业务附件引用和新文件。用户要求沿用已有附件并给出编号时，无需上传或分析文件，不要调用 reachai_ui_attachment。
                按业务契约保留用户给出的全部编号与顺序。只做预演时，若字段是无格式约束的字符串，可将多个编号以逗号分隔作为候选，说明编码尚待业务核实。
                不得将推测的编码用于真实提交。不要把编号当作读取权限，也不要用会话文件标识替换业务编号。
                If the user needs to provide a missing office attachment, call reachai_ui_attachment alone with {}.
                Follow its availability result. Never request a local path, URL, encoded data, or a file ID in a form.
                A new session upload is for analysis only. Do not claim an import or business submission. No automatic continuation.
                """;
    }

    private static ToolResultBlock show(SupervisorRunState state, Set<String> tools) {
        var lock = state.workflowExecutionLock.writeLock();
        lock.lock();
        try {
            state.request.cancellation().throwIfCancelled();
            state.deadline.remaining();
            if (state.confirmationPending() || state.unconfirmedOutcomeCode != null || state.pageActionPreconditionFailed
                    || state.displayUiRequest != null || state.hasUnfinishedPlannedWorkflows()
                    || state.publicReadRefusal != null || state.answerPhase.isPublicFinal() || state.uiIntent.required()
                    || state.a2aCallCount.get() + state.managedExecutorCallCount.get() + state.handoffCallCount.get() > 0
                    || state.skillScriptsUsed() || state.hasUnexecutedPageRequest() || state.hasUnexecutedEmbedMutation())
                return ToolResultBlock.error("Another operation is active. Keep its existing interaction.");
            // Script tool registration and sandbox setup finish after the UI tools are registered.
            boolean enabled = state.skillScripts != null && state.skillScripts.acceptsUploads(tools);
            state.displayUiRequest = notice(enabled);
            return ToolResultBlock.text(enabled
                    ? "Offer shown. The employee must select a file and send a new message. No business import is authorized."
                    : "This assistant cannot receive files for analysis. Explain the limitation; do not request an upload.");
        } finally {
            lock.unlock();
        }
    }

    static Map<String, Object> notice(boolean enabled) {
        var card = AgentSurface.notice("view_" + UUID.randomUUID().toString().replace("-", ""),
                enabled ? "补充办公附件" : "当前助手无法接收附件",
                enabled ? "选好文件后，保持文件面板打开并发送消息。关闭面板会清除选择。选择文件不会提交业务操作。"
                        : "此会话未开放附件分析。请勿粘贴本地路径、文件链接或文件内容。");
        if (!enabled) return card;
        var extension = new LinkedHashMap<String, Object>();
        ((Map<?, ?>) card.get("extension")).forEach((k,v) -> extension.put((String) k, v));
        extension.put("officeAttachment", "session-upload");
        var result = new LinkedHashMap<>(card);
        result.put("extension", Map.copyOf(extension));
        return Map.copyOf(result);
    }
}
