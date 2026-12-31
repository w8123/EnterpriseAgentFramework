package com.enterprise.ai.control.mcp.application.usage;

import java.time.LocalDateTime;
import java.util.List;

/** Per-person counts of chats in the business system's embedded AI panel (owned by Runtime). */
public interface EmbedUsageSource {

    List<EmbedUserRow> embedUsers(String projectCode, int days, long asOf);

    record EmbedUserRow(String appId, String projectCode, String externalUserId, long runs, long sessions,
                        long failed, LocalDateTime lastAt, String tenantId, String globalUserId,
                        long completed, long timedOut, long cancelled, long suspended) {
        public AiUsageReader.AccountKey key() {
            return new AiUsageReader.AccountKey(tenantId, appId == null ? projectCode : appId, externalUserId);
        }
    }

    List<UsageEvidence.Row> runs(UsageEvidence.Query query, String tenantId, String appId, String userId, String globalId);

}
