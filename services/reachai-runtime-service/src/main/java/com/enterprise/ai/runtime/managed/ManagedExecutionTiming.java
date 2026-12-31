package com.enterprise.ai.runtime.managed;

import com.enterprise.ai.common.agent.HumanInteractionDefaults;

import java.time.Duration;

/** Only an interactive Worker can stop the execution clock. The sandbox still has a finite lifetime. */
final class ManagedExecutionTiming {
    static final int DEFAULT_APPROVAL_SECONDS = Math.toIntExact(HumanInteractionDefaults.RESPONSE_WINDOW.toSeconds());
    static final int MAX_ACTIVE_SECONDS = 14_400;
    private static final int TOTAL_WAIT_SECONDS = Math.toIntExact(Duration.ofHours(2).toSeconds());

    private ManagedExecutionTiming() {}

    static int waitBudgetSeconds(String provider) {
        return "CODEX".equals(provider) ? TOTAL_WAIT_SECONDS : 0;
    }

    static int lifetimeSeconds(String provider, int activeSeconds, int graceSeconds) {
        if (activeSeconds < 1 || activeSeconds > MAX_ACTIVE_SECONDS) {
            throw new IllegalArgumentException("Invalid Managed Executor execution time");
        }
        return activeSeconds + waitBudgetSeconds(provider) + graceSeconds;
    }
}
