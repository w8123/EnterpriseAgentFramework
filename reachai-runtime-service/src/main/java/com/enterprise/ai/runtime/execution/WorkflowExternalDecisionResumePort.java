package com.enterprise.ai.runtime.execution;

/**
 * Port invoked after a durable WORKFLOW approval or timeout-route decision commits so project-scoped
 * {@code WAITING_INPUT} workflow executions can auto-resume without waiting for manual polling.
 */
public interface WorkflowExternalDecisionResumePort {

    void onExternalDecisionRecorded(String projectCode,
                                    String runId,
                                    String interactionId,
                                    String decisionSource);
}
