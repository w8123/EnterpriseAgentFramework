package com.enterprise.ai.control.mcp.application.usage;

import java.util.Locale;
import java.util.Set;

/** A filtered page and the unfiltered management totals share the same underlying population. */
public record UsageQuery(String view, String keyword, String channel, String sort, int page, int size) {
    public UsageQuery {
        if (view == null || !Set.of("legacy", "overview", "people", "operations", "skills").contains(view)) view = "overview";
        keyword = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        channel = channel != null && AiUsageService.CHANNELS.contains(channel) ? channel : "";
        sort = sort == null ? "" : sort;
        page = Math.max(1, page);
        size = "legacy".equals(view) ? 200 : Math.min(100, Math.max(1, size));
    }

    boolean legacy() { return "legacy".equals(view); }
    boolean people() { return legacy() || "people".equals(view); }
    boolean operations() { return legacy() || "operations".equals(view); }
    boolean skills() { return legacy() || "skills".equals(view); }
    boolean matches(String text) { return text != null && text.toLowerCase(Locale.ROOT).contains(keyword); }

    int offset(int total) {
        return (int) Math.min((long) (page - 1) * size, (long) Math.max(0, total - 1) / size * size);
    }
}
