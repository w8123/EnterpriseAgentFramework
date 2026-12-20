package com.enterprise.ai.runtime.runops;

import com.enterprise.ai.runtime.trace.RuntimeHostWorkflowSpanService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Project-reported JVM observations. This path has no reference to any execution or approval service. */
@Service
@RequiredArgsConstructor
public class RuntimeHostWorkflowEventService {
    private static final String HOST = "JVM_HOST";
    private static final Set<String> FIELDS = Set.of("runId", "workflowCode", "sourceRevision", "stepId", "state", "timestampMs");
    private final RuntimeHostWorkflowSourcePort workflows;
    private final RuntimeRunMapper runs;
    private final RuntimeHostWorkflowSpanService spans;
    private final ObjectMapper json;

    public record Receipt(String traceId) { }
    private enum State { STARTED, COMPLETED, FAILED }
    private record Event(UUID runId, String workflowCode, Long sourceRevision, String stepId, State state, Long timestampMs) { }

    @Transactional
    public Receipt record(String projectCode, JsonNode body) {
        if (body == null || !body.isObject()) throw invalid();
        body.fieldNames().forEachRemaining(key -> { if (!FIELDS.contains(key)) throw invalid(); });
        if (!body.path("runId").isTextual() || !body.path("workflowCode").isTextual() || !body.path("state").isTextual()
                || body.hasNonNull("stepId") && !body.get("stepId").isTextual()
                || !isLong(body.path("timestampMs")) || !isLong(body.path("sourceRevision"))) throw invalid();
        Event event = json.convertValue(body, Event.class);
        if (event.runId() == null || !event.runId().toString().equalsIgnoreCase(body.path("runId").textValue())
                || !event.workflowCode().matches("[A-Za-z0-9_.-]{1,128}")
                || event.sourceRevision() == null || event.sourceRevision() <= 0 || event.state() == null
                || event.stepId() != null && (event.stepId().isBlank() || event.stepId().length() > 128)
                || event.timestampMs() == null || event.timestampMs() <= 0 || event.timestampMs() > System.currentTimeMillis() + 300_000) throw invalid();
        String traceId = "jvm-" + hash(projectCode + "/" + event.workflowCode() + "/" + event.runId()).substring(0, 60);
        LocalDateTime at = LocalDateTime.ofInstant(Instant.ofEpochMilli(event.timestampMs()), ZoneId.systemDefault());
        boolean start = event.stepId() == null && event.state() == State.STARTED;
        // New starts take the source lock first. Duplicate starts share that lock and see the committed root.
        var source = start ? workflows.lockHostSource(projectCode, event.workflowCode()) : null;
        var run = runs.selectManagedProjectionForUpdate(traceId);
        if (run == null) {
            if (!start || !event.sourceRevision().equals(source.revision()) || source.stepIds().isEmpty()) throw conflict();
            run = begin(traceId, projectCode, event, source, at);
            insertSpan(run, null, at, event.timestampMs());
        } else {
            if (!HOST.equals(run.getEntryType()) || !HOST.equals(run.getRuntimeType()) || !projectCode.equals(run.getProjectCode())
                    || snapshot(run).path("sourceRevision").asLong() != event.sourceRevision()
                    || !workflows.workflowKeySlug(projectCode, event.workflowCode()).equals(run.getWorkflowKeySlug())) throw conflict();
            if (event.stepId() != null && !registeredStep(run, event.stepId())) throw conflict();
            if (!start) update(run, event, at);
        }
        return new Receipt(traceId);
    }

    private static boolean isLong(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong();
    }

    private RuntimeRunEntity begin(String traceId, String project, Event event, RuntimeHostWorkflowSourcePort.HostSource source,
                                   LocalDateTime at) {
        var row = new RuntimeRunEntity();
        row.setTraceId(traceId); row.setRunType("WORKFLOW"); row.setRuntimeType(HOST); row.setEntryType(HOST);
        row.setStatus("RUNNING"); row.setRootSpanId("root"); row.setProjectCode(project); row.setProjectId(source.projectId());
        row.setWorkflowId(source.workflowId()); row.setWorkflowKeySlug(source.slug()); row.setWorkflowName(source.name());
        // A host source revision is not an approved platform workflow version.
        row.setSnapshotJson(json.valueToTree(Map.of("stepIds", source.stepIds(), "sourceRevision", event.sourceRevision())).toString());
        row.setStartedAt(at.truncatedTo(ChronoUnit.SECONDS)); row.setCreatedAt(LocalDateTime.now()); row.setUpdatedAt(row.getCreatedAt());
        runs.insert(row);
        return row;
    }

    private JsonNode snapshot(RuntimeRunEntity row) {
        try { return json.readTree(row.getSnapshotJson()); }
        catch (java.io.IOException e) { throw new IllegalStateException("Invalid JVM host run snapshot", e); }
    }

    private boolean registeredStep(RuntimeRunEntity row, String stepId) {
        for (JsonNode id : snapshot(row).path("stepIds")) if (stepId.equals(id.asText())) return true;
        return false;
    }

    private void update(RuntimeRunEntity run, Event event, LocalDateTime at) {
        String stepId = event.stepId();
        String spanId = stepId == null ? "root" : hash(stepId);
        var span = spans.selectForUpdate(run.getTraceId(), spanId);
        if (event.state() == State.STARTED) {
            if (span != null) return;
            if (!"RUNNING".equals(run.getStatus())
                    || event.timestampMs() < metadataTime(spans.selectForUpdate(run.getTraceId(), "root"), "hostStartedAtMs")) throw conflict();
            insertSpan(run, stepId, at, event.timestampMs());
            return;
        }
        String status = event.state() == State.COMPLETED ? "SUCCESS" : "FAILED";
        if (span == null) throw conflict();
        if (status.equals(span.status())) return;
        if (!"RUNNING".equals(span.status()) || !"RUNNING".equals(run.getStatus()) || at.isBefore(span.startedAt())) throw conflict();
        long startMs = metadataTime(span, "hostStartedAtMs");
        long durationMs = event.timestampMs() - startMs;
        if (durationMs < 0) throw conflict();
        int duration = (int) Math.min(Integer.MAX_VALUE, durationMs);
        if (stepId == null && event.state() == State.COMPLETED) {
            for (JsonNode step : snapshot(run).path("stepIds")) {
                var child = spans.selectForUpdate(run.getTraceId(), hash(step.asText()));
                if (child == null || !"SUCCESS".equals(child.status())
                        || metadataTime(child, "hostEndedAtMs") > event.timestampMs()) throw conflict();
            }
        }
        String metadata = json.valueToTree(Map.of("hostStartedAtMs", startMs, "hostEndedAtMs", event.timestampMs())).toString();
        spans.completeHostSpan(span.id(), status, at, duration, metadata);
        if (stepId == null) {
            run.setEndedAt(at); run.setUpdatedAt(LocalDateTime.now()); run.setLatencyMs(duration); run.setStatus(event.state().name());
            runs.updateById(run);
        }
    }

    private void insertSpan(RuntimeRunEntity run, String stepId, LocalDateTime at, long epochMs) {
        spans.insertHostSpan(
                run.getTraceId(),
                stepId == null ? "root" : hash(stepId),
                stepId == null ? null : "root",
                stepId,
                stepId == null ? "WORKFLOW" : "GRAPH_NODE",
                HOST,
                run.getProjectCode(),
                at.truncatedTo(ChronoUnit.SECONDS),
                json.valueToTree(Map.of("hostStartedAtMs", epochMs)).toString(),
                LocalDateTime.now());
    }

    private long metadataTime(RuntimeHostWorkflowSpanService.HostSpan span, String field) {
        try { return json.readTree(span.metadataJson()).required(field).longValue(); }
        catch (java.io.IOException e) { throw new IllegalStateException("Invalid JVM span metadata", e); }
    }

    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid JVM Workflow event"); }
    private static IllegalArgumentException conflict() { return new IllegalArgumentException("JVM Workflow source or event sequence mismatch"); }
}
