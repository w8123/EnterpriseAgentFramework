package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;

import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/** A container must retain writes from earlier steps and from sibling workers, even when its last node is a read. */
final class RuntimeNodeEffects {
    static final String CHECKPOINT_KEY = "__sideEffectCommitted";

    private final AtomicBoolean committed = new AtomicBoolean();

    static boolean hasWrite(String type, RuntimeGraphSpecExecutionResult result) {
        return "KNOWLEDGE_WRITE".equals(type) || "PAGE_ACTION".equals(type)
                || Boolean.TRUE.equals(result.metadata().get("nonRecoverableWrite"))
                || Boolean.TRUE.equals(result.metadata().get("sideEffectCommitted"))
                || Boolean.TRUE.equals(result.resumeCheckpoint().get(CHECKPOINT_KEY));
    }

    void record(String type, RuntimeGraphSpecExecutionResult result) {
        if (hasWrite(type, result)) committed.set(true);
    }

    RuntimeGraphSpecExecutionResult finish(RuntimeGraphSpecExecutionResult result) {
        if (!committed.get()) return result;
        var metadata = new LinkedHashMap<>(result.metadata());
        metadata.put("sideEffectCommitted", true);
        if (!result.success() && !result.isWaitingUser()) metadata.put("nonRecoverableWrite", true);
        return result.withMetadata(metadata);
    }
}
