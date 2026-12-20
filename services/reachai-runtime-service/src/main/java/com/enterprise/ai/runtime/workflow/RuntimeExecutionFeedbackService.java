package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionException;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionView;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.requireExecutionId;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.requireProjectCode;
import static com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionSupport.text;

/**
 * Stores structured evaluation / end-user feedback ({@code runtime_execution_feedback}) and appends
 * custom SDK application OTLP child spans onto governed project Workflow executions.
 */
@Service
public class RuntimeExecutionFeedbackService {

    private static final Logger log = LoggerFactory.getLogger(RuntimeExecutionFeedbackService.class);
    private static final int MAX_MEMORY_EXECUTIONS = 1_000;
    private static final int MAX_FEEDBACK_PER_EXECUTION = 128;
    private static final int MAX_CLIENT_SPANS_PER_CALL = 64;
    private static final Set<String> ALLOWED_SOURCES = Set.of("SDK", "END_USER", "CI_EVAL", "HUMAN_REVIEW");

    private final RuntimeExecutionFeedbackMapper mapper;
    private final RuntimeProjectWorkflowExecutionStore executionStore;
    private final RuntimeWorkflowOtelTraceExporter otelTraceExporter;
    private final ObjectMapper objectMapper;
    private final AtomicBoolean dbFallbackWarned = new AtomicBoolean(false);

    private final Map<String, List<RuntimeExecutionFeedbackEntity>> memoryByExecution =
            Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<RuntimeExecutionFeedbackEntity>> eldest) {
                    return size() > MAX_MEMORY_EXECUTIONS;
                }
            });

    @Autowired
    public RuntimeExecutionFeedbackService(
            @Autowired(required = false) RuntimeExecutionFeedbackMapper mapper,
            RuntimeProjectWorkflowExecutionStore executionStore,
            RuntimeWorkflowOtelTraceExporter otelTraceExporter,
            ObjectMapper objectMapper) {
        this.mapper = mapper;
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

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ClientSpanInput(
            String spanId,
            String parentSpanId,
            String name,
            String kind,
            @JsonAlias({"startEpochMs"}) Long startTimeEpochMs,
            @JsonAlias({"endEpochMs"}) Long endTimeEpochMs,
            String status,
            Map<String, Object> attributes,
            @JsonAlias({"error", "errorMessage"}) String error) {
        public ClientSpanInput(String spanId,
                               String parentSpanId,
                               String name,
                               String kind,
                               Long startTimeEpochMs,
                               Long endTimeEpochMs,
                               String status,
                               Map<String, Object> attributes) {
            this(spanId, parentSpanId, name, kind, startTimeEpochMs, endTimeEpochMs, status, attributes, null);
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

        ExecutionView exec = executionStore.findById(proj, execId)
                .orElseThrow(() -> new ExecutionException(404, "WORKFLOW_EXECUTION_NOT_FOUND",
                        "Workflow execution not found: " + execId));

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

        saveEntity(entity);
        return toView(entity);
    }

    public Map<String, Object> listFeedback(String projectCode, String executionId) {
        String proj = requireProjectCode(projectCode);
        String execId = requireExecutionId(executionId);
        executionStore.findById(proj, execId)
                .orElseThrow(() -> new ExecutionException(404, "WORKFLOW_EXECUTION_NOT_FOUND",
                        "Workflow execution not found: " + execId));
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
        ExecutionView exec = executionStore.findById(proj, execId)
                .orElseThrow(() -> new ExecutionException(404, "WORKFLOW_EXECUTION_NOT_FOUND",
                        "Workflow execution not found: " + execId));

        Map<String, Object> otlp = new LinkedHashMap<>(executionStore.findOtelTrace(proj, execId)
                .orElseGet(() -> otelTraceExporter.buildOtlpTrace(exec, null)));
        List<Map<String, Object>> clientSpans = otlp.get("clientSpans") instanceof List<?> existing
                ? new ArrayList<>((List<Map<String, Object>>) existing)
                : new ArrayList<>();

        int appended = 0;
        for (ClientSpanInput span : request.spans()) {
            if (span == null || !StringUtils.hasText(span.name())) {
                continue;
            }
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
            long nowMs = System.currentTimeMillis();
            long startMs = span.startTimeEpochMs() != null && span.startTimeEpochMs() > 0 ? span.startTimeEpochMs() : nowMs;
            long endMs = span.endTimeEpochMs() != null && span.endTimeEpochMs() >= startMs ? span.endTimeEpochMs() : startMs;
            normalized.put("startTimeUnixNano", String.valueOf(startMs * 1_000_000L));
            normalized.put("endTimeUnixNano", String.valueOf(endMs * 1_000_000L));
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
        otlp.put("clientSpans", clientSpans);
        executionStore.save(projectId, proj, exec, null, otelTraceExporter.serializeOtlpTrace(otlp));
        return Map.of(
                "executionId", execId,
                "traceId", exec.traceId(),
                "appendedCount", appended,
                "totalClientSpans", clientSpans.size());
    }

    private void saveEntity(RuntimeExecutionFeedbackEntity entity) {
        if (mapper != null) {
            try {
                mapper.insert(entity);
                rememberInMemory(entity);
                return;
            } catch (DataAccessException ex) {
                if (dbFallbackWarned.compareAndSet(false, true)) {
                    log.warn("runtime_execution_feedback DB write unavailable ({}), falling back to in-memory store",
                            ex.getClass().getSimpleName());
                }
            }
        }
        rememberInMemory(entity);
    }

    private List<RuntimeExecutionFeedbackEntity> loadEntities(String projectCode, String executionId) {
        if (mapper != null) {
            try {
                List<RuntimeExecutionFeedbackEntity> rows = mapper.selectList(
                        Wrappers.<RuntimeExecutionFeedbackEntity>lambdaQuery()
                                .eq(RuntimeExecutionFeedbackEntity::getProjectCode, projectCode)
                                .eq(RuntimeExecutionFeedbackEntity::getExecutionId, executionId)
                                .orderByAsc(RuntimeExecutionFeedbackEntity::getCreatedAt));
                if (rows != null && !rows.isEmpty()) {
                    return rows;
                }
            } catch (DataAccessException ex) {
                if (dbFallbackWarned.compareAndSet(false, true)) {
                    log.warn("runtime_execution_feedback DB read unavailable ({}), falling back to in-memory store",
                            ex.getClass().getSimpleName());
                }
            }
        }
        List<RuntimeExecutionFeedbackEntity> list = memoryByExecution.get(executionId);
        if (list == null) return List.of();
        synchronized (list) {
            return list.stream()
                    .filter(e -> Objects.equals(projectCode, e.getProjectCode()))
                    .sorted(Comparator.comparing(RuntimeExecutionFeedbackEntity::getCreatedAt))
                    .toList();
        }
    }

    private void rememberInMemory(RuntimeExecutionFeedbackEntity entity) {
        List<RuntimeExecutionFeedbackEntity> list = memoryByExecution.computeIfAbsent(
                entity.getExecutionId(), k -> Collections.synchronizedList(new ArrayList<>()));
        synchronized (list) {
            if (list.size() >= MAX_FEEDBACK_PER_EXECUTION) {
                list.remove(0);
            }
            list.add(entity);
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
