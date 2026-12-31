package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentMemoryPolicy;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.client.control.RuntimePersonalMemoryClient;
import com.enterprise.ai.runtime.execution.TrustedPersonalMemoryContext;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Resolves one interactive turn after the actual Agent version is pinned. Never trust body-supplied grants. */
@Component
@RequiredArgsConstructor
public final class RuntimeMemoryAccess {
    private final RuntimePersonalMemoryClient client;
    private final ObjectMapper mapper;

    private static final Pattern SKIP = Pattern.compile(
            "(?:不用|不使用|不要|不要用|别|关闭|跳过|忽略|禁止|不参考|不读|不加载|无需|停用|禁用|不再使用|停止使用).{0,10}(?:记忆|偏好|历史|习惯)"
            + "|(?:这次|本轮|本次)\\s*(?:请)?(?:不用|不要用|别用|不读(?:取)?|别读(?:取)?|跳过)(?:了)?(?=$|[，。！、；,.!;\\s])"
            + "|(?i)\\b(?:skip|ignore|disable|without|do not use|don't use)\\b.{0,24}\\b(?:memory|memories|preferences|history)\\b");
    private static final Pattern DISABLE_WRITE = Pattern.compile(
            "(?:不要|别|不再|不允许|禁止|停止|无需|不用|请勿).{0,8}(?:记住|记下|记录|保存|存储|写入)"
            + "|(?i)\\b(?:do not|don't|never|stop)\\s+(?:save|remember|saving|remembering|storing)\\b");
    private static final Pattern CLEAR_DEFAULTS = Pattern.compile(
            "(?:不要|别|不使用|不要用|不用|忽略|跳过|停用|取消).{0,10}默认|全部|不限|所有|清空.{0,6}(?:条件|筛选|过滤)|不设限"
            + "|(?i)\\b(?:all|everything|clear filters|without defaults|ignore defaults)\\b");
    private static final Set<String> HUMAN_ENTRIES = Set.of("", "EMBED", "GATEWAY", "CONSOLE", "DEBUG");

    /** Not part of the public request, trace, continuation or model input. Writes belong to the initiating Agent. */
    public record Grant(boolean read, boolean write, boolean defaults, String original, String turnId,
                        boolean defaultsUnavailable) {
        static final Grant NONE = new Grant(false, false, false, null, null);

        public Grant(boolean read, boolean write, boolean defaults, String original, String turnId) {
            this(read, write, defaults, original, turnId, false);
        }

        public Grant {
            if (defaultsUnavailable) {
                // A failed lookup can restrict a read. It never grants access or carries user text.
                read = write = defaults = false;
                original = null;
            }
        }

        Grant restrict(RuntimeAgentConfigSnapshot config, WorkflowExecutionIdentity identity, boolean excluded) {
            if (excluded || !interactive(identity) || config == null) return NONE;
            RuntimeAgentMemoryPolicy policy = RuntimeAgentMemoryPolicy.of(config);
            if (defaultsUnavailable) {
                return policy.personalMemoryRead() && identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION
                        && "ACTIVE".equalsIgnoreCase(config.getStatus()) && StringUtils.hasText(turnId) ? this : NONE;
            }
            boolean canRead = read && policy.personalMemoryRead();
            boolean canWrite = write && RuntimeAgentMemoryPolicy.WRITE_EXPLICIT.equals(policy.personalMemoryWrite());
            if (!canRead && !canWrite) return NONE;
            return new Grant(canRead, canWrite, canRead && defaults, original, turnId);
        }

        Grant forChild(RuntimeAgentConfigSnapshot child, WorkflowExecutionIdentity identity) {
            var limited = restrict(child, identity, false);
            if (limited.defaultsUnavailable) return limited;
            return limited.read ? new Grant(true, false, limited.defaults, limited.original, limited.turnId) : NONE;
        }

        @Override public String toString() {
            return "Grant[read=" + read + ", write=" + write + ", defaults=" + defaults + "]";
        }
    }

    record Turn(Grant grant, TrustedPersonalMemoryContext context, String status, Map<String,Object> receipt) {
        static Turn disabled(String status) {
            return new Turn(Grant.NONE, TrustedPersonalMemoryContext.empty(), status, Map.of());
        }

        static Turn unavailable(String guardedTurn) {
            if (!StringUtils.hasText(guardedTurn)) return disabled("UNAVAILABLE");
            return new Turn(new Grant(false, false, false, null, guardedTurn, true),
                    TrustedPersonalMemoryContext.empty(), "UNAVAILABLE", Map.of());
        }

        /** Only a successful signed settings response can complete a turn without inference. */
        String confirmedSettingsAnswer() {
            return "WRITING_DISABLED".equals(receipt.get("action"))
                    && receipt.get("message") instanceof String answer ? answer : null;
        }

        void report(Map<String,Object> metadata) {
            if (status != null) metadata.put("personalMemoryStatus", status);
            if (!receipt.isEmpty()) metadata.put("personalMemoryActions", List.of(receipt));
        }
    }

    static boolean interactive(WorkflowExecutionIdentity identity) {
        return identity != null && identity.canResolveUserAcl()
                && (identity.source() == WorkflowExecutionIdentity.Source.AGENT
                || identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION);
    }

    static String project(RuntimeAgentView agent, WorkflowExecutionIdentity identity) {
        String raw = identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION
                ? identity.projectCode() : agent.projectCode();
        if (raw == null || raw.isBlank()) return null;
        String code = raw.trim().toLowerCase(Locale.ROOT);
        if (!code.matches("[a-z0-9._:-]{1,96}")) throw new IllegalArgumentException("invalid project");
        return code;
    }

    Turn resolve(RuntimeAgentView agent, RuntimeAgentConfigSnapshot config, WorkflowExecutionIdentity identity,
                 Map<String,Object> input, boolean readOnlyPlanner) {
        if (!interactive(identity) || agent == null || config == null) return Turn.disabled(null);
        String entry = String.valueOf(input.getOrDefault("entryType", "")).trim().toUpperCase(Locale.ROOT);
        boolean debug = "DEBUG".equals(entry);
        if (!HUMAN_ENTRIES.contains(entry) || debug && !Boolean.TRUE.equals(input.get("usePersonalMemory"))
                || input.containsKey("replayOfTraceId") || input.containsKey("interactionId")
                || input.containsKey("__supervisorContinuation") || input.containsKey("__resumeExistingTrace")) {
            return Turn.disabled(null);
        }
        RuntimeAgentMemoryPolicy policy = RuntimeAgentMemoryPolicy.of(config);
        boolean read = policy.personalMemoryRead();
        boolean write = !readOnlyPlanner && RuntimeAgentMemoryPolicy.WRITE_EXPLICIT.equals(policy.personalMemoryWrite());
        if (!read && !write) return Turn.disabled(null);
        String message = original(input);
        if (!StringUtils.hasText(message)) return Turn.disabled("DISABLED");
        boolean skip = Boolean.TRUE.equals(input.get("skipMemory")) || SKIP.matcher(message).find();
        boolean suppressWrites = DISABLE_WRITE.matcher(message).find();
        boolean embed = identity.source() == WorkflowExecutionIdentity.Source.EMBED_SESSION;
        boolean defaults = embed && read && !skip && !debug && "ACTIVE".equalsIgnoreCase(config.getStatus())
                && !CLEAR_DEFAULTS.matcher(message).find();
        if (skip && !(write && suppressWrites)) return Turn.disabled("SKIPPED");
        if (readOnlyPlanner && !defaults) return Turn.disabled(null);
        String guardedTurn = null;
        try {
            String project = project(agent, identity);
            if (embed && (project == null || !project.equalsIgnoreCase(agent.projectCode()))) {
                return Turn.disabled("DISABLED");
            }
            String turn = input.get("__memoryTurnId") instanceof String id ? id : UUID.randomUUID().toString();
            String session = input.get("sessionId") instanceof String id ? id.trim() : null;
            if (!StringUtils.hasText(session)) {
                session = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
                input.put("sessionId", session);
            }
            String trace = input.get("traceId") instanceof String id ? id : null;
            if (defaults && StringUtils.hasText(agent.id())) guardedTurn = turn;
            var response = client.execute(new RuntimePersonalMemoryClient.ToolRequest(identity.source().name(),
                    identity.tenantId(), identity.userId(), project, agent.id(), agent.keySlug(), session, trace,
                    read, write, "CONTEXT", null, null, null, null, null, null,
                    readOnlyPlanner ? "permissions" : null, null, readOnlyPlanner ? null : message, turn, null, skip));
            if (response == null) return Turn.unavailable(guardedTurn);
            if (!response.success()) {
                return Boolean.FALSE.equals(response.allowRead()) || "MEMORY_READ_DISABLED".equals(response.errorCode())
                        ? Turn.disabled("DISABLED") : Turn.unavailable(guardedTurn);
            }
            if (write && suppressWrites && "WRITING_DISABLED".equals(response.action())) {
                String messageText = StringUtils.hasText(response.message())
                        ? response.message() : "已关闭个人记忆写入。";
                return new Turn(Grant.NONE, TrustedPersonalMemoryContext.empty(), "DISABLED",
                        Map.of("action", response.action(), "message", messageText));
            }
            if (guardedTurn != null && response.allowRead() == null) return Turn.unavailable(guardedTurn);
            boolean canRead = !skip && read && Boolean.TRUE.equals(response.allowRead());
            boolean canWrite = !skip && !suppressWrites && write && Boolean.TRUE.equals(response.allowWrite());
            var context = TrustedPersonalMemoryContext.empty();
            if (canRead && !readOnlyPlanner && response.context() != null && !response.context().isEmpty()) {
                context = mapper.convertValue(response.context(), TrustedPersonalMemoryContext.class).forProject(project);
            }
            var grant = canRead || canWrite ? new Grant(canRead, canWrite, canRead && defaults, message, turn) : Grant.NONE;
            String status = skip ? "SKIPPED" : !canRead && !canWrite ? "DISABLED"
                    : context.isEmpty() ? "EMPTY" : "AVAILABLE";
            return new Turn(grant, context, status, Map.of());
        } catch (RuntimeException unavailable) {
            // No optimistic fallback to the gateway's historical snapshot or to a broader project.
            return Turn.unavailable(guardedTurn);
        }
    }

    private static String original(Map<String,Object> input) {
        String original = null;
        for (String field : List.of("message", "userInput")) {
            if (input.get(field) == null) continue;
            if (!(input.get(field) instanceof String value)) return null;
            if (original != null && !original.trim().equals(value.trim())) return null;
            original = value;
        }
        return original != null && original.length() <= 65_536 ? original : null;
    }
}
