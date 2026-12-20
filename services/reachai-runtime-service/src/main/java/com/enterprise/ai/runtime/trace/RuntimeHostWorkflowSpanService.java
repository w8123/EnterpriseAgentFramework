package com.enterprise.ai.runtime.trace;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/** Trace-owned span persistence for host-reported JVM workflow observations. */
@Service
@RequiredArgsConstructor
public class RuntimeHostWorkflowSpanService {

    private final RuntimeTraceSpanMapper spans;

    public record HostSpan(Long id, String status, LocalDateTime startedAt, String metadataJson) { }

    public HostSpan selectForUpdate(String traceId, String spanId) {
        var entity = spans.selectByIdentityForUpdate(traceId, spanId);
        if (entity == null) return null;
        return new HostSpan(entity.getId(), entity.getStatus(), entity.getStartedAt(), entity.getMetadataJson());
    }

    public void insertHostSpan(String traceId, String spanId, String parentSpanId, String nodeId,
                               String spanType, String runtimeType, String projectCode,
                               LocalDateTime startedAt, String metadataJson, LocalDateTime createdAt) {
        var span = new RuntimeTraceSpanEntity();
        span.setTraceId(traceId);
        span.setSpanId(spanId);
        span.setParentSpanId(parentSpanId);
        span.setNodeId(nodeId);
        span.setSpanType(spanType);
        span.setRuntimeType(runtimeType);
        span.setProjectCode(projectCode);
        span.setStatus("RUNNING");
        span.setStartedAt(startedAt);
        span.setMetadataJson(metadataJson);
        span.setCreatedAt(createdAt);
        spans.insert(span);
    }

    public void completeHostSpan(Long id, String status, LocalDateTime endedAt, int latencyMs, String metadataJson) {
        var update = new RuntimeTraceSpanEntity();
        update.setId(id);
        update.setMetadataJson(metadataJson);
        update.setEndedAt(endedAt);
        update.setStatus(status);
        update.setLatencyMs(latencyMs);
        spans.updateById(update);
    }
}
