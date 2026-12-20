package com.enterprise.ai.runtime.execution;

/**
 * Validates workflow-owned snapshot constraints before resuming a persisted interaction session.
 */
public interface RuntimeWorkflowResumeValidationPort {

    void requireSdkResourceBindings(String workflowId, String graphSpecJson);
}
