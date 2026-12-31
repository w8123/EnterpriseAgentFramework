package com.enterprise.ai.common.agent;

import java.time.Duration;

/** Time for a person to leave and resume a pending interaction. Not a network timeout or an execution grant. */
public final class HumanInteractionDefaults {
    public static final Duration RESPONSE_WINDOW = Duration.ofMinutes(30);

    private HumanInteractionDefaults() {}
}
