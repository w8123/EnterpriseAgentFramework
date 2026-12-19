package com.enterprise.ai.runtime.trace.usage;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/** Exclusive cutoff shared with Control for stable reporting across requests. */
public record UsageWindow(LocalDateTime since, LocalDateTime until) {
    public static UsageWindow of(int days, Long asOf) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime end = asOf == null ? now : LocalDateTime.ofInstant(Instant.ofEpochMilli(asOf), ZoneId.systemDefault());
        if (end.isAfter(now) || end.isBefore(now.minusDays(1))) end = now;
        return new UsageWindow(end.toLocalDate().minusDays((days <= 0 ? 30 : Math.min(days, 90)) - 1L).atStartOfDay(), end);
    }
}
