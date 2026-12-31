package com.enterprise.ai.runtime.execution;

/** Verify server-owned Agent bindings before claiming an interaction. */
public interface RuntimeAgentResumeValidationPort {
    default void requireEngine(String agentId, Long configId, String workflowId, Long workflowVersion,
                               String engine, String binding, String application) {
        throw new IllegalArgumentException("Agent engine binding cannot be verified");
    }
    void requireAllowed(String agentId, Long configVersionId, String workflowId, Long workflowVersionId);
}
