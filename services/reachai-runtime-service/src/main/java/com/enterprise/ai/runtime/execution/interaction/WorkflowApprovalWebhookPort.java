package com.enterprise.ai.runtime.execution.interaction;

/**
 * Outbound approval notification webhook port used by the execution module without depending on workflow services.
 */
public interface WorkflowApprovalWebhookPort {

    record CallbackConfig(String url, String secret, String format, String projectCode) {
        public CallbackConfig(String url, String secret, String format) {
            this(url, secret, format, null);
        }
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
