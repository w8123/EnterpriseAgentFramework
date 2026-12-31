package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionException;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionView;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.requireExecutionId;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.requireProjectCode;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.text;

/**
 * Stores structured evaluation / end-user feedback ({@code runtime_execution_feedback}) and appends
 * custom SDK application OTLP child spans onto governed project Workflow executions.
 */
@Service
public class RuntimeExecutionFeedbackService {

    private static final int MAX_CLIENT_SPANS_PER_CALL = 64;
    private static final long NANOS_PER_MILLI = 1_000_000L;
    private static final Set<String> ALLOWED_SOURCES = Set.of("SDK", "END_USER", "CI_EVAL", "HUMAN_REVIEW");

    private final RuntimeExecutionFeedbackMapper mapper;
    private final RuntimeProjectWorkflowExecutionStore executionStore;
    private final RuntimeWorkflowOtelTraceExporter otelTraceExporter;
    private final ObjectMapper objectMapper;

    public RuntimeExecutionFeedbackService(
            RuntimeExecutionFeedbackMapper mapper,
            RuntimeProjectWorkflowExecutionStore executionStore,
            RuntimeWorkflowOtelTraceExporter otelTraceExporter,
            ObjectMapper objectMapper) {
        this.mapper = Objects.requireNonNull(mapper, "RuntimeExecutionFeedbackMapper is required");
        this.executionStore = executionStore;
        this.otelTraceExporter = otelTraceExporter;
        this.objectMapper = objectMapper;
    }

    public record SubmitFeedbackRequest(
            Long projectId,
            String projectCode,
            String key,
            Double score,
            String value,
            String comment,
            Map<String, Object> correction,
            String source,
            String actorId) {
    }

    public record FeedbackView(
            String feedbackId,
            String executionId,
            String traceId,
            String projectCode,
            String workflowId,
            String key,
            Double score,
            String value,
            String comment,
            Map<String, Object> correction,
            String source,
            String actorId,
            String createdAt) {
    }

    // SDK tracers also send durationMs. Derive it from the two timestamps below.
    @JsonIgnoreProperties("durationMs")
    public record ClientSpanInput(
            String spanId,
            String parentSpanId,
            String name,
            String kind,
            Long startTimeEpochMs,
            Long endTimeEpochMs,
            String status,
            Map<String, Object> attributes,
            String error) {
        @JsonAnySetter
        public void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("Unsupported client span field: " + field);
        }
    }

    public record AppendClientSpansRequest(
            Long projectId,
            String projectCode,
            List<ClientSpanInput> spans) {
    }

    public FeedbackView submitFeedback(String projectCode, String executionId, SubmitFeedbackRequest request) {
        String proj = requireProjectCode(projectCode);
        String execId = requireExecutionId(executionId);
        if (request == null) {
            throw new ExecutionException(400, "FEEDBACK_REQUEST_REQUIRED", "Feedback payload is required");
        }
        String key = text(request.key());
        if (key == null || !key.matches("[A-Za-z][A-Za-z0-9_.-]{0,63}")) {
            throw new ExecutionException(400, "FEEDBACK_KEY_INVALID",
                    "Feedback key is required and must match [A-Za-z][A-Za-z0-9_.-]{0,63}");
        }
        if (request.score() == null && !StringUtils.hasText(request.value())
                && !StringUtils.hasText(request.comment())
                && (request.correction() == null || request.correction().isEmpty())) {
            throw new ExecutionException(400, "FEEDBACK_EMPTY",
                    "At least one of score, value, comment, or correction must be provided");
        }
        if (request.score() != null && (!Double.isFinite(request.score())
                || request.score() < -1000.0 || request.score() > 1000.0)) {
            throw new ExecutionException(400, "FEEDBACK_SCORE_INVALID", "score must be a finite number in [-1000, 1000]");
        }
        String source = text(request.source());
        source = source == null ? "SDK" : source.toUpperCase(Locale.ROOT);
        if (!ALLOWED_SOURCES.contains(source)) {
            throw new ExecutionException(400, "FEEDBACK_SOURCE_INVALID",
                    "source must be one of SDK, END_USER, CI_EVAL, HUMAN_REVIEW");
        }

        ExecutionView exec = executionStore.requireFeedbackTarget(proj, execId).view();

        String feedbackId = "wffb_" + UUID.randomUUID().toString().replace("-", "");
        RuntimeExecutionFeedbackEntity entity = new RuntimeExecutionFeedbackEntity();
        entity.setFeedbackId(feedbackId);
        entity.setExecutionId(execId);
        entity.setTraceId(exec.traceId());
        entity.setProjectCode(proj);
        entity.setWorkflowId(exec.workflowId());
        entity.setFeedbackKey(key);
        entity.setScore(request.score());
        entity.setValueText(trimTo(request.value(), 256));
        entity.setComment(trimTo(request.comment(), 2000));
        entity.setCorrectionJson(request.correction() == null || request.correction().isEmpty()
                ? null : writeJson(request.correction()));
        entity.setSource(source);
        entity.setActorId(trimTo(request.actorId(), 128));
        entity.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));

        try {
            if (mapper.insert(entity) != 1) throw feedbackUnavailable();
        } catch (DataAccessException ex) {
            throw feedbackUnavailable();
        }
        return toView(entity);
    }

    public Map<String, Object> listFeedback(String projectCode, String executionId) {
        String proj = requireProjectCode(projectCode);
        String execId = requireExecutionId(executionId);
        executionStore.requireFeedbackTarget(proj, execId);
        List<FeedbackView> items = loadEntities(proj, execId).stream().map(this::toView).toList();
        Map<String, List<Double>> scoresByKey = new LinkedHashMap<>();
        for (FeedbackView item : items) {
            if (item.score() != null) {
                scoresByKey.computeIfAbsent(item.key(), k -> new ArrayList<>()).add(item.score());
            }
        }
        Map<String, Double> averageScores = new LinkedHashMap<>();
        scoresByKey.forEach((k, list) -> {
            double sum = 0.0;
            for (Double d : list) sum += d;
            averageScores.put(k, sum / list.size());
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("projectCode", proj);
        out.put("executionId", execId);
        out.put("count", items.size());
        out.put("averageScores", averageScores);
        out.put("items", items);
        return out;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> appendClientSpans(String projectCode,
                                                 Long projectId,
                                                 String executionId,
                                                 AppendClientSpansRequest request) {
        String proj = requireProjectCode(projectCode);
        String execId = requireExecutionId(executionId);
        if (request == null || request.spans() == null || request.spans().isEmpty()) {
            throw new ExecutionException(400, "CLIENT_SPANS_EMPTY", "spans array is required");
        }
        if (request.spans().size() > MAX_CLIENT_SPANS_PER_CALL) {
            throw new ExecutionException(400, "CLIENT_SPANS_LIMIT_EXCEEDED",
                    "At most " + MAX_CLIENT_SPANS_PER_CALL + " client spans may be appended per call");
        }
        for (ClientSpanInput span : request.spans()) {
            if (span == null || !StringUtils.hasText(span.name())) {
                throw new ExecutionException(400, "CLIENT_SPAN_NAME_REQUIRED", "Each span requires a name");
            }
            if (span.startTimeEpochMs() == null || span.startTimeEpochMs() <= 0
                    || span.endTimeEpochMs() == null || span.endTimeEpochMs() < span.startTimeEpochMs()
                    || span.endTimeEpochMs() > Long.MAX_VALUE / NANOS_PER_MILLI) {
                throw new ExecutionException(400, "CLIENT_SPAN_TIME_INVALID",
                        "Each span requires valid startTimeEpochMs and endTimeEpochMs in chronological order");
            }
        }
        var target = executionStore.requireFeedbackTarget(proj, execId);
        ExecutionView exec = target.view();

        Map<String, Object> otlp = new LinkedHashMap<>(executionStore.traceForAppend(target)
                .orElseGet(() -> otelTraceExporter.buildOtlpTrace(exec, null)));
        List<Map<String, Object>> clientSpans = otlp.get("clientSpans") instanceof List<?> existing
                ? new ArrayList<>((List<Map<String, Object>>) existing)
                : new ArrayList<>();

        int appended = 0;
        for (ClientSpanInput span : request.spans()) {
            if (clientSpans.size() >= 256) {
                break;
            }
            Map<String, Object> normalized = new LinkedHashMap<>();
            normalized.put("traceId", exec.traceId());
            normalized.put("spanId", StringUtils.hasText(span.spanId())
                    ? trimTo(span.spanId(), 64)
                    : UUID.randomUUID().toString().replace("-", "").substring(0, 16));
            if (StringUtils.hasText(span.parentSpanId())) {
                normalized.put("parentSpanId", trimTo(span.parentSpanId(), 64));
            }
            normalized.put("name", trimTo(span.name(), 128));
            normalized.put("kind", StringUtils.hasText(span.kind()) ? trimTo(span.kind(), 32) : "CLIENT");
            long startMs = span.startTimeEpochMs();
            long endMs = span.endTimeEpochMs();
            normalized.put("startTimeUnixNano", String.valueOf(startMs * NANOS_PER_MILLI));
            normalized.put("endTimeUnixNano", String.valueOf(endMs * NANOS_PER_MILLI));
            normalized.put("durationMs", endMs - startMs);
            normalized.put("status", StringUtils.hasText(span.status()) ? trimTo(span.status(), 32) : "OK");
            Map<String, Object> safeAttrs = new LinkedHashMap<>();
            if (span.attributes() != null && !span.attributes().isEmpty()) {
                span.attributes().forEach((k, v) -> {
                    if (k != null && safeAttrs.size() < 32) {
                        safeAttrs.put(trimTo(k, 64), v);
                    }
                });
            }
            if (StringUtils.hasText(span.error())
                    && !safeAttrs.containsKey("exception.message")
                    && safeAttrs.size() < 32) {
                safeAttrs.put("exception.message", trimTo(span.error(), 512));
            }
            if (!safeAttrs.isEmpty()) {
                normalized.put("attributes", safeAttrs);
            }
            clientSpans.add(normalized);
            appended++;
        }
        if (appended > 0) {
            otlp.put("clientSpans", clientSpans);
            executionStore.updateTrace(proj, execId, otelTraceExporter.serializeOtlpTrace(otlp));
        }
        return Map.of(
                "executionId", execId,
                "traceId", exec.traceId(),
                "appendedCount", appended,
                "totalClientSpans", clientSpans.size());
    }

    private static ExecutionException feedbackUnavailable() {
        return new ExecutionException(503, "WORKFLOW_FEEDBACK_STORE_UNAVAILABLE",
                "Cannot confirm stored feedback. Check the execution feedback before retrying.");
    }

    private List<RuntimeExecutionFeedbackEntity> loadEntities(String projectCode, String executionId) {
        try {
            var rows = mapper.selectList(Wrappers.<RuntimeExecutionFeedbackEntity>lambdaQuery()
                    .eq(RuntimeExecutionFeedbackEntity::getProjectCode, projectCode)
                    .eq(RuntimeExecutionFeedbackEntity::getExecutionId, executionId)
                    .orderByAsc(RuntimeExecutionFeedbackEntity::getCreatedAt));
            if (rows == null) throw feedbackUnavailable();
            return rows;
        } catch (DataAccessException ex) {
            throw feedbackUnavailable();
        }
    }

    private FeedbackView toView(RuntimeExecutionFeedbackEntity e) {
        return new FeedbackView(
                e.getFeedbackId(),
                e.getExecutionId(),
                e.getTraceId(),
                e.getProjectCode(),
                e.getWorkflowId(),
                e.getFeedbackKey(),
                e.getScore(),
                e.getValueText(),
                e.getComment(),
                readMap(e.getCorrectionJson()),
                e.getSource(),
                e.getActorId(),
                e.getCreatedAt() == null ? null : e.getCreatedAt().toInstant(ZoneOffset.UTC).toString());
    }

    private String writeJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            throw new ExecutionException(400, "FEEDBACK_JSON_INVALID", "Cannot serialize correction JSON");
        }
    }

    private Map<String, Object> readMap(String json) {
        if (!StringUtils.hasText(json)) return null;
        try {
            return objectMapper.readValue(json, new TypeReference<>() { });
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String trimTo(String raw, int max) {
        if (!StringUtils.hasText(raw)) return null;
        String trimmed = raw.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }
}
