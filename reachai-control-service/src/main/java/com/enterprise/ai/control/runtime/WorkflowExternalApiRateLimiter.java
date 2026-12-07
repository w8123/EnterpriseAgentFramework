package com.enterprise.ai.control.runtime;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-workflow sliding-window rate limiter for public {@code /api/v1/workflows/{workflowId}/*}
 * execution endpoints ({@code /run}, {@code /stream}, {@code /start}).
 */
@Component
public class WorkflowExternalApiRateLimiter {

    static final long WINDOW_MILLIS = 60_000L;

    private final int limitPerMinute;
    private final Clock clock;
    private final ConcurrentHashMap<String, Deque<Long>> windows = new ConcurrentHashMap<>();

    @Autowired
    public WorkflowExternalApiRateLimiter(
            @Value("${reachai.workflow.external-api.rate-limit-per-minute:60}") int limitPerMinute) {
        this(limitPerMinute, Clock.systemUTC());
    }

    public WorkflowExternalApiRateLimiter(int limitPerMinute, Clock clock) {
        this.limitPerMinute = limitPerMinute;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public static WorkflowExternalApiRateLimiter unlimited() {
        return new WorkflowExternalApiRateLimiter(0, Clock.systemUTC());
    }

    public Decision tryAcquire(String workflowId) {
        return tryAcquire(workflowId, null);
    }

    public Decision tryAcquire(String bucketKey, Integer overrideLimitPerMinute) {
        int effectiveLimit = overrideLimitPerMinute != null ? overrideLimitPerMinute : limitPerMinute;
        if (effectiveLimit <= 0 || !StringUtils.hasText(bucketKey)) {
            return new Decision(true, effectiveLimit, Integer.MAX_VALUE, 0L);
        }
        String key = bucketKey.trim();
        long now = clock.millis();
        long cutoff = now - WINDOW_MILLIS;
        Deque<Long> timestamps = windows.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= effectiveLimit) {
                long oldest = timestamps.peekFirst() == null ? now : timestamps.peekFirst();
                long retryMs = Math.max(1_000L, (oldest + WINDOW_MILLIS) - now);
                long retryAfterSeconds = Math.max(1L, (retryMs + 999L) / 1_000L);
                return new Decision(false, effectiveLimit, 0, retryAfterSeconds);
            }
            timestamps.addLast(now);
            int remaining = Math.max(0, effectiveLimit - timestamps.size());
            return new Decision(true, effectiveLimit, remaining, 0L);
        }
    }

    public record Decision(boolean allowed, int limit, int remaining, long retryAfterSeconds) {
    }
}
