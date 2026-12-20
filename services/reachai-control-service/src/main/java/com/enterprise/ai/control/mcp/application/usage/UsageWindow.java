package com.enterprise.ai.control.mcp.application.usage;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/** All reporting queries use calendar days and a common exclusive upper bound. */
public record UsageWindow(int days, String project, long asOf, LocalDateTime since, LocalDateTime until) {
    public static UsageWindow of(Integer days, String project, Long asOf) {
        int length = days == null || days <= 0 ? 30 : Math.min(days, 90);
        long now = System.currentTimeMillis();
        long end = asOf == null || asOf > now || asOf < now - 86_400_000L ? now : asOf;
        LocalDateTime until = LocalDateTime.ofInstant(Instant.ofEpochMilli(end), ZoneId.systemDefault());
        return new UsageWindow(length, project == null || project.isBlank() ? null : project.trim(), end,
                until.toLocalDate().minusDays(length - 1L).atStartOfDay(), until);
    }
}
