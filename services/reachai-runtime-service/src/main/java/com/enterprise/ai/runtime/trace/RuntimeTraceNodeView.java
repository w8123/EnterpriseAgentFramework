package com.enterprise.ai.runtime.trace;

import java.time.LocalDateTime;

public record RuntimeTraceNodeView(
        Long id,
        String source,
        String traceId,
        String agentName,
        String toolName,
        String spanType,
        String spanId,
        String parentSpanId,
        String nodeId,
        String runtimeType,
        String argsJson,
        String resultSummary,
        boolean success,
        String errorCode,
        Integer elapsedMs,
        Integer tokenCost,
        LocalDateTime createdAt) {
}
