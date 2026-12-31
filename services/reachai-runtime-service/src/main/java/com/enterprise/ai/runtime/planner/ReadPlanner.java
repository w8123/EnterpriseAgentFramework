package com.enterprise.ai.runtime.planner;

import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import java.time.Duration;
import java.util.Map;

/**
 * Provider extension point for negotiated read-only turns. Only platform code supplies
 * the model context and configuration. Never pass business rows or credentials to decide().
 */
@FunctionalInterface
public interface ReadPlanner {
    record Context(String traceId, String projectCode, String modelInstanceId) {}

    enum Step { DISCOVERY, SELECTION, PRESENTATION, CORRECTION }
    record Budget(Step step, long remainingOutput) {}
    record Reply(String message, long inputTokens, long outputTokens, long cachedInputTokens,
                 Long reasoningTokens, boolean cacheReported) {
        public Reply(String message, long inputTokens, long outputTokens) {
            this(message, inputTokens, outputTokens, 0, null, false);
        }
        public Reply(String message, long inputTokens, long outputTokens, long cachedInputTokens) {
            this(message, inputTokens, outputTokens, cachedInputTokens, null, true);
        }

        public Reply {
            if (inputTokens < 0 || outputTokens < 0 || cachedInputTokens < 0 || cachedInputTokens > inputTokens
                    || reasoningTokens != null && (reasoningTokens < 0 || reasoningTokens > outputTokens))
                throw new IllegalArgumentException("Invalid planner usage");
        }
    }

    /** One active phase only. Closing a form or waiting for user input always releases the session. */
    interface Session extends AutoCloseable {
        Reply decide(String prompt, Duration timeout, RuntimeAgentExecutionCancellation cancellation);
        default Reply decide(String prompt, Duration timeout, RuntimeAgentExecutionCancellation cancellation, Budget budget) {
            return decide(prompt, timeout, cancellation);
        }
        default boolean incremental() { return false; }
        default int processStarts() { return 0; }
        @Override default void close() {}
    }

    /** Only an explicitly classified transport interruption can reopen the same provider. */
    final class InterruptedTransport extends IllegalStateException {
        public InterruptedTransport(String code) { super(code); }
    }

    /** A rejected provider reply can still carry a billable usage receipt. */
    enum Issue {
        ISOLATION, FORBIDDEN_EVENT, FRAME, FRAME_JSON, FRAME_SIZE, FRAME_IO, HANDSHAKE_ORDER,
        TURN_ORDER, THREAD_MISMATCH, TURN_MISMATCH, EVENT_UNSUPPORTED, MESSAGE_SHAPE,
        PROVIDER, USAGE_MISSING, USAGE_CONFLICT,
        DECISION, OUTPUT_LIMIT, TRANSPORT, TIMEOUT, BUSY, CANCELLED
    }

    final class RejectedResponse extends IllegalStateException {
        private final Issue issue;
        public Issue issue() { return issue; }
        private final Reply receipt;
        public Reply receipt() { return receipt; }
        public RejectedResponse(String code, Reply receipt) {
            this(code, receipt, Issue.PROVIDER);
        }
        public RejectedResponse(String code, Reply receipt, Issue issue) {
            super(code);
            this.receipt = receipt;
            this.issue = issue;
        }
    }

    final class Busy extends IllegalStateException {
        public Busy(String code) { super(code); }
    }
    final class Timeout extends IllegalStateException {
        public Timeout(String code) { super(code); }
    }

    interface Provider extends PlannerCapacity.Provider {
        ReadPlanner create(Map<String, String> options);
    }

    Session open(Context context);
}
