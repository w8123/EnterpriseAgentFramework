package com.enterprise.ai.control.mcp.application.usage;

import java.util.Locale;
import java.util.Set;

/** A filtered page and the unfiltered management totals share the same underlying population. */
public record UsageQuery(View view, String keyword, String channel, String sort, int page, int size) {
    public enum View { OVERVIEW, PEOPLE, OPERATIONS, SKILLS, PLATFORM_REPORT }

    public static boolean isPageView(String view) {
        return view != null && Set.of("overview", "people", "operations", "skills").contains(view);
    }

    public UsageQuery(String view, String keyword, String channel, String sort, int page, int size) {
        this(pageView(view), keyword, channel, sort, page, size);
    }

    private static View pageView(String view) {
        if (!isPageView(view)) throw new IllegalArgumentException("unknown usage view");
        return View.valueOf(view.toUpperCase(Locale.ROOT));
    }

    static UsageQuery platformReport() {
        return new UsageQuery(View.PLATFORM_REPORT, "", "", "activity", 1, 200);
    }

    public UsageQuery {
        keyword = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        channel = channel != null && AiUsageService.CHANNELS.contains(channel) ? channel : "";
        sort = sort == null ? "" : sort;
        page = Math.max(1, page);
        size = view == View.PLATFORM_REPORT ? 200 : Math.min(100, Math.max(1, size));
    }

    boolean platform() { return view == View.PLATFORM_REPORT; }
    boolean people() { return platform() || view == View.PEOPLE; }
    boolean operations() { return platform() || view == View.OPERATIONS; }
    boolean skills() { return platform() || view == View.SKILLS; }
    boolean matches(String text) { return text != null && text.toLowerCase(Locale.ROOT).contains(keyword); }

    int offset(int total) {
        return (int) Math.min((long) (page - 1) * size, (long) Math.max(0, total - 1) / size * size);
    }
}
