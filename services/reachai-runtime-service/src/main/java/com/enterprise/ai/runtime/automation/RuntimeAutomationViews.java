package com.enterprise.ai.runtime.automation;

import java.util.List;
import java.util.Map;

public final class RuntimeAutomationViews {

    public record UpsertCommand(
            String name,
            String description,
            String tenantId,
            Long projectId,
            String projectCode,
            Long expectedRevision,
            Boolean activate,
            TargetCommand target,
            ScheduleCommand schedule,
            ExecutionPolicyCommand executionPolicy,
            Map<String, Object> input,
            WebhookConfigCommand webhook,
            Boolean reauthorize,
            Long draftVersionId) {
        public UpsertCommand(String name, String description, String tenantId, Long projectId,
                             String projectCode, Long expectedRevision, Boolean activate,
                             TargetCommand target, ScheduleCommand schedule, ExecutionPolicyCommand executionPolicy,
                             Map<String, Object> input, WebhookConfigCommand webhook) {
            this(name, description, tenantId, projectId, projectCode, expectedRevision, activate,
                    target, schedule, executionPolicy, input, webhook, null, null);
        }
        public UpsertCommand(
                String name,
                String description,
                String tenantId,
                Long projectId,
                String projectCode,
                Long expectedRevision,
                Boolean activate,
                TargetCommand target,
                ScheduleCommand schedule,
                ExecutionPolicyCommand executionPolicy,
                Map<String, Object> input) {
            this(name, description, tenantId, projectId, projectCode, expectedRevision, activate,
                    target, schedule, executionPolicy, input, null);
        }
    }

    public record WebhookConfigCommand(
            String authMode,
            Map<String, String> payloadMapping,
            Boolean rotateSecret) {
    }

    public record WebhookConfigView(
            String endpointPath,
            String authMode,
            String secretHint,
            Map<String, String> payloadMapping) {
    }

    public record WebhookTriggerRequest(
            String rawBody,
            Map<String, String> headers,
            String deliveryId) {
    }

    public record TargetCommand(String type, String id, Long versionId) {
    }

    public record ScheduleCommand(
            String type,
            String cronExpression,
            String fireAt,
            String timeZone,
            String misfirePolicy,
            Integer misfireGraceSeconds,
            Integer maxCatchUp) {
    }

    public record ExecutionPolicyCommand(
            String concurrencyPolicy,
            Integer maxConcurrentRuns,
            Integer timeoutSeconds,
            Integer maxAttempts,
            Integer initialBackoffSeconds,
            Integer maxBackoffSeconds,
            Boolean requireEmployee) {
        public ExecutionPolicyCommand(String concurrencyPolicy, Integer maxConcurrentRuns,
                                      Integer timeoutSeconds, Integer maxAttempts,
                                      Integer initialBackoffSeconds, Integer maxBackoffSeconds) {
            this(concurrencyPolicy, maxConcurrentRuns, timeoutSeconds, maxAttempts,
                    initialBackoffSeconds, maxBackoffSeconds, null);
        }
    }

    public record AutomationSummaryView(
            String automationKey,
            String name,
            String description,
            String tenantId,
            Long projectId,
            String projectCode,
            String status,
            long revision,
            String targetType,
            String targetId,
            Long targetVersionId,
            String triggerType,
            String scheduleLabel,
            String timeZone,
            String nextFireAt,
            String lastFireAt,
            String updatedAt,
            String targetName, String targetVersion, String authorizedBy, boolean requireEmployee,
            Long draftVersionId, String lastStatus, String lastRunAt, String syncStatus,
            int pendingCount, int runningCount, int reviewCount, boolean needsAttention) {
    }

    public record Page<T>(List<T> items, long total, int page, int size) {
    }

    public record Preview(List<String> nextFireTimes, boolean engineReady, String actor,
                          String identityStatus, Map<String, Object> target) {
    }

    public record RunCommand(Long expectedRevision, String requestId) {
    }

    public record ReviewCommand(String note) {
    }

    public record AutomationDetailView(
            AutomationSummaryView automation,
            AutomationVersionView currentVersion,
            List<AutomationVersionView> versions,
            List<OccurrenceView> recentOccurrences,
            String issuedWebhookSecret,
            String draftName,
            String draftDescription,
            AutomationVersionView draftVersion) {
        public AutomationDetailView(
                AutomationSummaryView automation,
                AutomationVersionView currentVersion,
                List<AutomationVersionView> versions,
                List<OccurrenceView> recentOccurrences) {
            this(automation, currentVersion, versions, recentOccurrences, null, null, null, null);
        }
    }

    public record AutomationVersionView(
            Long id,
            int versionNo,
            String targetType,
            String targetId,
            Long targetVersionId,
            Map<String, Object> targetSnapshot,
            String triggerType,
            String cronExpression,
            String fireAt,
            String timeZone,
            String misfirePolicy,
            int misfireGraceSeconds,
            int maxCatchUp,
            String concurrencyPolicy,
            int maxConcurrentRuns,
            int timeoutSeconds,
            int maxAttempts,
            int initialBackoffSeconds,
            int maxBackoffSeconds,
            Map<String, Object> input,
            String principalType,
            String principalId,
            String fingerprintSha256,
            String createdBy,
            String createdAt,
            WebhookConfigView webhook,
            String authorizedBy, boolean requireEmployee) {
        public AutomationVersionView(
                Long id,
                int versionNo,
                String targetType,
                String targetId,
                Long targetVersionId,
                Map<String, Object> targetSnapshot,
                String triggerType,
                String cronExpression,
                String fireAt,
                String timeZone,
                String misfirePolicy,
                int misfireGraceSeconds,
                int maxCatchUp,
                String concurrencyPolicy,
                int maxConcurrentRuns,
                int timeoutSeconds,
                int maxAttempts,
                int initialBackoffSeconds,
                int maxBackoffSeconds,
                Map<String, Object> input,
                String principalType,
                String principalId,
                String fingerprintSha256,
                String createdBy,
                String createdAt) {
            this(id, versionNo, targetType, targetId, targetVersionId, targetSnapshot, triggerType,
                    cronExpression, fireAt, timeZone, misfirePolicy, misfireGraceSeconds, maxCatchUp,
                    concurrencyPolicy, maxConcurrentRuns, timeoutSeconds, maxAttempts, initialBackoffSeconds,
                    maxBackoffSeconds, input, principalType, principalId, fingerprintSha256, createdBy,
                    createdAt, null, createdBy, false);
        }
    }

    public record OccurrenceView(
            Long id,
            String occurrenceKey,
            String automationKey,
            Long automationVersionId,
            String sourceType,
            String scheduledAt,
            String availableAt,
            String status,
            int attemptCount,
            int maxAttempts,
            String traceId,
            String interactionId,
            String errorCode,
            String errorMessage,
            String startedAt,
            String completedAt,
            String createdAt,
            List<AttemptView> attempts, boolean retryAllowed, String reviewedBy, String reviewNote) {
    }

    public record AttemptView(
            Long id,
            int attemptNo,
            String status,
            String workerId,
            String traceId,
            String resultSummary,
            String errorCode,
            String errorMessage,
            String startedAt,
            String endedAt, String identityMode, String identityReason) {
    }

    public record ReadinessView(
            boolean enabled,
            String engine,
            String engineVersion,
            String clockOwnership,
            String executionOwnership,
            String timestampMode,
            String message) {
    }

    private RuntimeAutomationViews() {
    }
}
