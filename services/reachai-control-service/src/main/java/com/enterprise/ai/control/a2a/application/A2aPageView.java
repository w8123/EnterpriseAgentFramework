package com.enterprise.ai.control.a2a.application;

import java.util.List;

public record A2aPageView<T>(
        String schema,
        List<T> items,
        long total,
        int limit,
        int offset) {

    public static int limit(Integer requested) {
        return requested == null ? 20 : Math.max(1, Math.min(requested, 200));
    }

    public static int offset(Integer requested) {
        return requested == null ? 0 : Math.max(0, requested);
    }

    public A2aPageView {
        items = items == null ? List.of() : List.copyOf(items);
    }

    public static <T> A2aPageView<T> of(String schema, List<T> items, long total, int limit, int offset) {
        return new A2aPageView<>(schema, items, total, limit, offset);
    }
}
