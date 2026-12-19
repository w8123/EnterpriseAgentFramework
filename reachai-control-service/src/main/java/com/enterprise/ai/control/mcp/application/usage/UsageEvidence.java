package com.enterprise.ai.control.mcp.application.usage;

import java.time.LocalDateTime;
import java.util.List;

/** Metadata only. Raw payloads, arguments and conversation text require their original permission checks. */
public final class UsageEvidence {
    private UsageEvidence() {}

    public enum Kind { CHAT, CALL, ASSISTANT, APPROVAL }

    public record Query(UsageWindow window, Kind kind, boolean failures, String tool, Long connectionId,
                        Long businessUserId, boolean unassigned, int offset) {
        public Query {
            offset = Math.max(offset, 0);
        }
    }

    public record Row(Long id, LocalDateTime at, String projectCode, String account, String label,
                      String status, String errorCode, String traceId) {}

    public record Page(List<Row> rows, boolean hasMore, int offset) {
        public static final int SIZE = 20;
        public static Page from(List<Row> rows, int offset) {
            return new Page(rows.stream().limit(SIZE).toList(), rows.size() > SIZE, offset);
        }
    }
}
