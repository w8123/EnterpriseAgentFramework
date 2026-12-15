package com.enterprise.ai.runtime.execution;

import java.util.Map;
import java.util.Set;

/**
 * Server-owned superstep checkpoint listener and dynamic breakpoint specification.
 *
 * <p>Attached exclusively by trusted Runtime execution services (never deserialized from public request JSON)
 * so every completed or breakpoint-paused superstep can persist an integrity-checked state snapshot.</p>
 */
public interface RuntimeStepExecutionObserver {

    record StepSnapshot(
            int stepIndex,
            String phase,
            String nodeId,
            String nodeType,
            String nextNodeId,
            String status,
            Map<String, Object> checkpointState,
            Object nodeOutput,
            boolean sideEffectCommitted) {
    }

    default int initialStepIndex() {
        return 0;
    }

    default Set<String> interruptBefore() {
        return Set.of();
    }

    default Set<String> interruptAfter() {
        return Set.of();
    }

    default boolean shouldInterruptBefore(String nodeId, int loopIndex) {
        return nodeId != null && interruptBefore().contains(nodeId);
    }

    default boolean shouldInterruptAfter(String nodeId, int loopIndex) {
        return nodeId != null && interruptAfter().contains(nodeId);
    }

    void onStepCheckpoint(StepSnapshot snapshot);
}
