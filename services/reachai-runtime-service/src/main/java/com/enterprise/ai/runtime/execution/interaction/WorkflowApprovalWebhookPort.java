package com.enterprise.ai.runtime.execution.interaction;

/**
 * Outbound approval notification webhook port used by the execution module without depending on workflow services.
 */
public interface WorkflowApprovalWebhookPort {

    record CallbackConfig(String url, String secret, String format, String projectCode) {
    }

    record ApprovalNotification(
            String interactionId,
            String title,
            String message,
            String workflowId,
            String workflowName,
            String projectCode,
            String runnerName,
            String assignees,
            String expiresAt,
            String callbackPath) {
    }

    void dispatchApprovalNotificationAsync(CallbackConfig config, ApprovalNotification notification);
}
