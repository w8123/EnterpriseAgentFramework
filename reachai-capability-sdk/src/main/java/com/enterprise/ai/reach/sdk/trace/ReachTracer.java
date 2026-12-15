package com.enterprise.ai.reach.sdk.trace;

import com.enterprise.ai.reach.sdk.client.ReachWorkflowClient;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;

/**
 * Lightweight Java 8 thread-local span recorder analogous to LangSmith {@code traceable} / OTEL spans.
 *
 * <p>Records timing, status, and safe attributes around host business operations and optionally flushes
 * the collected spans onto a ReachAI workflow execution via {@link ReachWorkflowClient#appendClientSpans}.</p>
 */
public final class ReachTracer {

    private final List<Map<String, Object>> spans = Collections.synchronizedList(new ArrayList<Map<String, Object>>());
    private final ThreadLocal<Deque<String>> activeSpanStack = new ThreadLocal<Deque<String>>() {
        @Override
        protected Deque<String> initialValue() {
            return new ArrayDeque<String>();
        }
    };

    public <T> T trace(String name, Map<String, Object> attributes, Callable<T> action) throws Exception {
        Objects.requireNonNull(action, "action");
        String spanName = (name == null || name.trim().isEmpty()) ? "client.span" : name.trim();
        Deque<String> stack = activeSpanStack.get();
        String spanId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String parentSpanId = stack.peek();
        long started = System.currentTimeMillis();
        stack.push(spanId);
        String status = "OK";
        String errorMessage = null;
        try {
            return action.call();
        } catch (Exception ex) {
            status = "ERROR";
            errorMessage = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            throw ex;
        } finally {
            stack.pop();
            long ended = System.currentTimeMillis();
            Map<String, Object> record = new LinkedHashMap<String, Object>();
            record.put("spanId", spanId);
            if (parentSpanId != null) {
                record.put("parentSpanId", parentSpanId);
            }
            record.put("name", spanName);
            record.put("status", status);
            record.put("startTimeEpochMs", Long.valueOf(started));
            record.put("endTimeEpochMs", Long.valueOf(ended));
            record.put("durationMs", Long.valueOf(Math.max(0L, ended - started)));
            Map<String, Object> attrs = (attributes != null && !attributes.isEmpty())
                    ? new LinkedHashMap<String, Object>(attributes)
                    : null;
            if (errorMessage != null) {
                record.put("error", errorMessage);
                if (attrs == null) {
                    attrs = new LinkedHashMap<String, Object>();
                }
                attrs.put("exception.message", errorMessage);
            }
            if (attrs != null && !attrs.isEmpty()) {
                record.put("attributes", attrs);
            }
            spans.add(record);
        }
    }

    public List<Map<String, Object>> snapshotSpans() {
        synchronized (spans) {
            return Collections.unmodifiableList(new ArrayList<Map<String, Object>>(spans));
        }
    }

    public void clear() {
        spans.clear();
    }

    /** Flushes recorded spans (up to 64 per request) to the platform execution trace and clears local buffer. */
    public void flushToExecution(ReachWorkflowClient workflows, String executionId) {
        Objects.requireNonNull(workflows, "workflows");
        List<Map<String, Object>> copy;
        synchronized (spans) {
            if (spans.isEmpty()) {
                return;
            }
            copy = new ArrayList<Map<String, Object>>(spans);
            spans.clear();
        }
        int limit = 64;
        for (int i = 0; i < copy.size(); i += limit) {
            int end = Math.min(copy.size(), i + limit);
            workflows.appendClientSpans(executionId, copy.subList(i, end));
        }
    }
}
