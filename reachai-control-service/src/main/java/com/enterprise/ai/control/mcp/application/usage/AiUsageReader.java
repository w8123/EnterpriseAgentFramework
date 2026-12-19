package com.enterprise.ai.control.mcp.application.usage;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** Aggregated, body-free reads behind 「AI 使用情况」. Every list is already grouped by the database. */
public interface AiUsageReader {

    /** Employee calls by connection, system, day, method and tool. Excludes status polling. */
    List<CallRow> employeeCalls(LocalDateTime since, LocalDateTime until, String projectCode);

    /** Write approvals created since {@code since}, grouped by employee, AI tool, system, tool and state. */
    List<ApprovalRow> approvals(LocalDateTime since, LocalDateTime until, String projectCode);

    List<ConnectionRow> connections(Collection<Long> connectionIds);

    long activeConnections(String projectCode);

    long capturedSkillCount(LocalDateTime since, LocalDateTime until, String projectCode);

    List<SkillRow> capturedSkills(LocalDateTime since, LocalDateTime until, String projectCode, int limit);

    /** Business-system accounts → ReachAI business user, so one person's chats and AI-tool calls line up. */
    List<AccountRow> accounts(Collection<AccountKey> keys);

    Map<Long, String> businessUserNames(Collection<Long> businessUserIds);

    record CallRow(Long connectionId, String projectCode, String toolName, long calls, long failed,
                   LocalDateTime lastAt, boolean assistant) {
        public CallRow(Long id, String project, String tool, long calls, long failed, LocalDateTime at) {
            this(id, project, tool, calls, failed, at, false);
        }
    }

    record ApprovalRow(Long connectionId, Long businessUserId, String appId, String externalUserId,
                       String userName, String toolKind, String projectCode, String systemName, String toolName,
                       String toolDescription, String state, long count, LocalDateTime lastAt) {
    }

    record ConnectionRow(Long id, Long businessUserId, String appId, String externalUserId, String userName,
                         String toolKind, String tenantId) {
        public ConnectionRow(Long id, Long person, String app, String account, String name, String kind) {
            this(id, person, app, account, name, kind, "default");
        }
    }

    record SkillRow(Long skillId, String standardName, String displayName, String version, String status,
                    String projectCode, String createdBy, LocalDateTime createdAt) {
    }

    record AccountKey(String tenantId, String appId, String externalUserId) {
        public AccountKey {
            if (tenantId == null || tenantId.isBlank()) tenantId = "default";
        }

        public AccountKey(String app, String account) {
            this("default", app, account);
        }

        // RuntimeRunLifecycleService.applyTrustedUser writes the external id to both fields.
        // Such a value is scoped to this tenant and app, never evidence of a cross-app identity.
        boolean hasDistinctGlobalId(String globalId) {
            return globalId != null && !globalId.isBlank() && !globalId.equals(externalUserId);
        }

        public String fallback(String globalId) {
            if (hasDistinctGlobalId(globalId)) return "g:" + encode(tenantId) + ":" + encode(globalId);
            String scope = "default".equals(tenantId) ? "a:" : "t:" + encode(tenantId) + ":";
            return scope + encode(appId) + ":" + encode(externalUserId);
        }

        private static String encode(String value) {
            return value == null ? "" : value.replace("%", "%25").replace(":", "%3A");
        }
    }

    record AccountRow(String appId, String externalUserId, Long businessUserId, String name,
                      String tenantId, String globalUserId, LocalDateTime boundAt) {
        public AccountRow(String app, String id, Long person, String name) {
            this(app, id, person, name, "default", null, null);
        }

        public AccountKey key() { return new AccountKey(tenantId, appId, externalUserId); }

        public static AccountRow resolve(Map<AccountKey, AccountRow> rows, AccountKey key, String globalId,
                                         LocalDateTime observedAt) {
            AccountRow bound = rows.get(key);
            if (bound == null || bound.businessUserId() == null) return null;
            if (key.hasDistinctGlobalId(globalId)) return globalId.equals(bound.globalUserId()) ? bound : null;
            if (observedAt != null && bound.boundAt() != null && observedAt.isBefore(bound.boundAt())) return null;
            return bound;
        }
    }

    List<UsageEvidence.Row> evidence(UsageEvidence.Query query);

}
