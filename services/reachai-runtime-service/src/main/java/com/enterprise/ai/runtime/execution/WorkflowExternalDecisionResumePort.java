package com.enterprise.ai.runtime.execution;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

/**
 * Port invoked after a durable WORKFLOW approval or timeout-route decision commits so project-scoped
 * {@code WAITING_INPUT} workflow executions can auto-resume without waiting for manual polling.
 */
public interface WorkflowExternalDecisionResumePort {

    void onExternalDecisionRecorded(String projectCode,
                                    String runId,
                                    String interactionId,
                                    String decisionSource);

    static void notifyAfterCommit(ObjectProvider<WorkflowExternalDecisionResumePort> provider,
                                  RuntimeInteractionSessionEntity row, String decisionSource) {
        var port = provider == null ? null : provider.getIfAvailable();
        if (port == null || row == null || !"WORKFLOW".equals(row.getSourceType())
                || !StringUtils.hasText(row.getAppId()) || !StringUtils.hasText(row.getRunId())) {
            return;
        }
        String projectCode = row.getAppId().trim();
        String runId = row.getRunId().trim();
        String interactionId = row.getId();
        Runnable task = () -> port.onExternalDecisionRecorded(projectCode, runId, interactionId, decisionSource);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }
}
