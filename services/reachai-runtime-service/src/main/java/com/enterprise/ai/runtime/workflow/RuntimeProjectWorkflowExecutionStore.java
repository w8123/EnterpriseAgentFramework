package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionException;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService.ExecutionView;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Persistence and cross-instance idempotency store for project-driven workflow executions.
 * Runtime instances share claims, execution state and OTLP traces in runtime_project_workflow_execution.
 */
@Component
public class RuntimeProjectWorkflowExecutionStore {

    public static final String EXTERNAL_SCOPE_PREFIX = "wfapi:";

    public static String externalWorkflowScope(String workflowId) {
        String id = workflowId == null ? "" : workflowId.trim();
        String direct = EXTERNAL_SCOPE_PREFIX + id;
        if (direct.length() <= 96) {
            return direct;
        }
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return EXTERNAL_SCOPE_PREFIX + java.util.HexFormat.of().formatHex(digest).substring(0, 48);
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private final RuntimeProjectWorkflowExecutionMapper mapper;
    private final ObjectMapper objectMapper;

    public RuntimeProjectWorkflowExecutionStore(
            RuntimeProjectWorkflowExecutionMapper mapper,
            ObjectMapper objectMapper) {
        this.mapper = java.util.Objects.requireNonNull(mapper, "execution mapper");
        this.objectMapper = objectMapper;
    }

    public record ClaimOutcome(boolean claimed,
                               RuntimeProjectWorkflowExecutionService.ExecutionView existingView,
                               boolean conflict) {
        static ClaimOutcome claimedNew() {
            return new ClaimOutcome(true, null, false);
        }

        static ClaimOutcome deduplicated(RuntimeProjectWorkflowExecutionService.ExecutionView existing) {
            return new ClaimOutcome(false, existing, false);
        }

        static ClaimOutcome conflicted() {
            return new ClaimOutcome(false, null, true);
        }
    }

    /**
     * Atomically claims an idempotency key for {@code initialView} or resolves an existing record.
     */
    public ClaimOutcome claimIdempotent(Long projectId,
                                        String projectCode,
                                        String idempotencyKey,
                                        String fingerprint,
                                        RuntimeProjectWorkflowExecutionService.ExecutionView initialView) {
        try {
            RuntimeProjectWorkflowExecutionEntity entity = toEntity(projectId, projectCode, initialView, fingerprint, null);
            if (mapper.insert(entity) != 1) throw unavailable();
            return ClaimOutcome.claimedNew();
        } catch (DuplicateKeyException dup) {
            try {
                RuntimeProjectWorkflowExecutionEntity existing = findByIdempotencyKeyDb(projectCode, idempotencyKey);
                if (existing != null) {
                    if (!fingerprint.equals(existing.getRequestFingerprint())) {
                        return ClaimOutcome.conflicted();
                    }
                    return ClaimOutcome.deduplicated(toView(existing));
                }
            } catch (DataAccessException ex) {
                throw unavailable();
            }
            throw unavailable();
        } catch (DataAccessException ex) {
            throw unavailable();
        }
    }

    public void save(Long projectId,
                     String projectCode,
                     RuntimeProjectWorkflowExecutionService.ExecutionView view,
                     String fingerprint,
                     String otelTraceJson) {
        try {
            RuntimeProjectWorkflowExecutionEntity entity = toEntity(projectId, projectCode, view, fingerprint, otelTraceJson);
            RuntimeProjectWorkflowExecutionEntity existing = mapper.selectById(view.executionId());
            if (existing == null) {
                if (mapper.insert(entity) != 1) throw unavailable();
            } else {
                if (!StringUtils.hasText(entity.getRequestFingerprint())) {
                    entity.setRequestFingerprint(existing.getRequestFingerprint());
                }
                if (!StringUtils.hasText(entity.getIdempotencyKey())) {
                    entity.setIdempotencyKey(existing.getIdempotencyKey());
                }
                if (!StringUtils.hasText(entity.getBusinessKey())) {
                    entity.setBusinessKey(existing.getBusinessKey());
                }
                if (!StringUtils.hasText(entity.getOtelTraceJson())) {
                    entity.setOtelTraceJson(existing.getOtelTraceJson());
                }
                if (mapper.updateById(entity) != 1) throw unavailable();
            }
        } catch (DataAccessException ex) {
            throw unavailable();
        }
    }

    private static ExecutionException unavailable() {
        return new ExecutionException(503, "WORKFLOW_EXECUTION_STORE_UNAVAILABLE",
                "Cannot confirm shared execution state. Check the original execution before retrying.");
    }

    // Dispatch and ownership decisions must never consult a stale process-local fallback.
    private ExecutionView current(String scope, String id) {
        try {
            var entity = mapper.selectById(id);
            if (entity == null || !scope.equals(entity.getProjectCode())) throw unavailable();
            return toView(entity);
        } catch (DataAccessException ex) {
            throw unavailable();
        }
    }

    boolean stopBeforeDispatch(String scope, String id) {
        try {
            // Only read the state, not the trace and structured output, once per attempt.
            return mapper.selectCount(Wrappers.<RuntimeProjectWorkflowExecutionEntity>query()
                    .eq("execution_id", id).eq("project_code", scope).eq("status", "RUNNING")) != 1L;
        } catch (DataAccessException ex) {
            throw unavailable();
        }
    }

    private static ExecutionView cancellation(ExecutionView source, boolean pending) {
        return new ExecutionView(source.executionId(), source.traceId(), source.projectCode(),
                source.workflowId(), source.workflowCode(), source.versionId(), pending ? "CANCELLING" : "CANCELLED",
                false, false, pending ? "WORKFLOW_CANCELLATION_REQUESTED" : "RUNTIME_GRAPH_CANCELLED",
                null, null, source.nodeId(), source.nodeType(), null, null,
                pending ? "Awaiting worker cancellation" : "Workflow execution cancelled",
                source.startedAt(), Instant.now().toString(), source.idempotencyKey(), source.businessKey());
    }

    ExecutionView requestCancellation(Long projectId, String scope, ExecutionView source) {
        var next = cancellation(source, "RUNNING".equals(source.status()));
        return transition(projectId, scope, source.status(), next, null)
                ? next : current(scope, source.executionId());
    }

    ExecutionView finishRunning(Long projectId, String scope, ExecutionView result, String trace) {
        return finishRunning(projectId, scope, result, trace, null);
    }

    ExecutionView finishRunning(Long projectId, String scope, ExecutionView result, String trace,
                                RuntimeWorkflowInteractionSessionService sessions) {
        if (transition(projectId, scope, "RUNNING", result, trace)) return result;
        var latest = current(scope, result.executionId());
        // Cancellation may have arrived while this worker was registering a new durable wait.
        if (sessions != null && result.waiting() && StringUtils.hasText(result.interactionId())
                && !"WORKFLOW_BREAKPOINT_PAUSED".equals(result.code())) {
            sessions.cancelWaiting(new RuntimeWorkflowInteractionSessionService.Cancellation(
                    result.interactionId(), result.traceId(), "RUNTIME_GRAPH_CANCELLED",
                    "Workflow cancelled while registering interaction", "runtime", LocalDateTime.now()));
        }
        if (!"CANCELLING".equals(latest.status())) return latest;
        var cancelled = cancellation(result, false);
        return transition(projectId, scope, "CANCELLING", cancelled, null)
                ? cancelled : current(scope, result.executionId());
    }

    boolean transition(Long projectId, String scope, String expectedStatus, ExecutionView next, String trace) {
        try {
            var row = toEntity(projectId, scope, next, null, trace);
            // MyBatis leaves null fields unchanged. Never retain old suspended output on completion.
            var update = Wrappers.<RuntimeProjectWorkflowExecutionEntity>update()
                    .eq("execution_id", next.executionId()).eq("project_code", scope).eq("status", expectedStatus)
                    .set(row.getInteractionId() == null, "interaction_id", null)
                    .set(row.getUiRequestJson() == null, "ui_request_json", null)
                    .set(row.getAnswer() == null, "answer", null)
                    .set(row.getStructuredOutputJson() == null, "structured_output_json", null)
                    .set(row.getErrorMessage() == null, "error_message", null);
            if (mapper.update(row, update) != 1) return false;
            return true;
        } catch (DataAccessException ex) {
            throw unavailable();
        }
    }

    record FeedbackTarget(ExecutionView view, String traceJson) { }

    // Neither feedback ownership nor a trace read-modify-write may use a stale local snapshot.
    FeedbackTarget requireFeedbackTarget(String scope, String id) {
        try {
            var row = mapper.selectById(id);
            if (row != null && scope.equals(row.getProjectCode())) {
                return new FeedbackTarget(toView(row), row.getOtelTraceJson());
            }
        } catch (DataAccessException ex) {
            throw unavailable();
        }
        throw new ExecutionException(404, "WORKFLOW_EXECUTION_NOT_FOUND", "Workflow execution not found: " + id);
    }

    Optional<Map<String, Object>> traceForAppend(FeedbackTarget target) {
        if (!StringUtils.hasText(target.traceJson())) return Optional.empty();
        var trace = parseJsonMap(target.traceJson());
        if (trace == null) throw unavailable();
        return Optional.of(trace);
    }

    // Client spans can arrive long after the caller read an execution snapshot.
    // Updating the whole row here could resurrect a cancelled or completed execution.
    void updateTrace(String scope, String id, String trace) {
        if (!StringUtils.hasText(trace)) throw unavailable();
        try {
            int updated = mapper.update(null, Wrappers.<RuntimeProjectWorkflowExecutionEntity>update()
                    .eq("execution_id", id).eq("project_code", scope).set("otel_trace_json", trace));
            if (updated != 1) throw unavailable();
        } catch (DataAccessException ex) {
            throw unavailable();
        }
    }

    public Optional<RuntimeProjectWorkflowExecutionService.ExecutionView> findById(String projectCode, String executionId) {
        try {
            RuntimeProjectWorkflowExecutionEntity entity = mapper.selectById(executionId);
            if (entity != null) {
                if (!projectCode.equals(entity.getProjectCode())) {
                    return Optional.empty();
                }
                return Optional.of(toView(entity));
            }
        } catch (DataAccessException ex) {
            throw unavailable();
        }
        return Optional.empty();
    }

    public Optional<RuntimeProjectWorkflowExecutionService.ExecutionView> findByWorkflowId(
            String storageScope, String workflowId, String executionId) {
        try {
            RuntimeProjectWorkflowExecutionEntity entity = mapper.selectById(executionId);
            if (entity != null) {
                if (!storageScope.equals(entity.getProjectCode()) || !workflowId.equals(entity.getWorkflowId())) {
                    return Optional.empty();
                }
                return Optional.of(toView(entity));
            }
        } catch (DataAccessException ex) {
            throw unavailable();
        }
        return Optional.empty();
    }

    public List<RuntimeProjectWorkflowExecutionService.ExecutionView> listByBusinessKey(
            String projectCode, String businessKey, int limit) {
        int clamped = Math.max(1, Math.min(limit <= 0 ? 20 : limit, 100));
        try {
            List<RuntimeProjectWorkflowExecutionEntity> rows = mapper.selectList(
                    Wrappers.<RuntimeProjectWorkflowExecutionEntity>lambdaQuery()
                            .eq(RuntimeProjectWorkflowExecutionEntity::getProjectCode, projectCode)
                            .eq(RuntimeProjectWorkflowExecutionEntity::getBusinessKey, businessKey)
                            .orderByDesc(RuntimeProjectWorkflowExecutionEntity::getUpdatedAt)
                            .last("LIMIT " + clamped));
            if (rows == null) throw unavailable();
            return rows.stream().map(this::toView).toList();
        } catch (DataAccessException ex) {
            throw unavailable();
        }
    }

    public Optional<Map<String, Object>> findOtelTrace(String projectCode, String executionId) {
        try {
            RuntimeProjectWorkflowExecutionEntity entity = mapper.selectById(executionId);
            if (entity != null) {
                if (!projectCode.equals(entity.getProjectCode()) || !StringUtils.hasText(entity.getOtelTraceJson())) {
                    return Optional.empty();
                }
                return Optional.ofNullable(parseJsonMap(entity.getOtelTraceJson()));
            }
        } catch (DataAccessException ex) {
            throw unavailable();
        }
        return Optional.empty();
    }

    private RuntimeProjectWorkflowExecutionEntity findByIdempotencyKeyDb(String projectCode, String idempotencyKey) {
        return mapper.selectOne(Wrappers.<RuntimeProjectWorkflowExecutionEntity>lambdaQuery()
                .eq(RuntimeProjectWorkflowExecutionEntity::getProjectCode, projectCode)
                .eq(RuntimeProjectWorkflowExecutionEntity::getIdempotencyKey, idempotencyKey)
                .last("LIMIT 1"));
    }

    private RuntimeProjectWorkflowExecutionEntity toEntity(
            Long projectId,
            String storageScope,
            RuntimeProjectWorkflowExecutionService.ExecutionView view,
            String fingerprint,
            String otelTraceJson) {
        RuntimeProjectWorkflowExecutionEntity e = new RuntimeProjectWorkflowExecutionEntity();
        e.setExecutionId(view.executionId());
        e.setTraceId(view.traceId());
        e.setProjectId(projectId);
        e.setProjectCode(storageScope);
        e.setWorkflowId(view.workflowId());
        e.setWorkflowCode(view.workflowCode());
        e.setVersionId(view.versionId());
        e.setStatus(view.status());
        e.setSuccess(view.success());
        e.setWaiting(view.waiting());
        e.setCode(view.code());
        e.setAnswer(view.answer());
        e.setStructuredOutputJson(writeJson(view.structuredOutput()));
        e.setNodeId(view.nodeId());
        e.setNodeType(view.nodeType());
        e.setInteractionId(view.interactionId());
        e.setUiRequestJson(writeJson(view.uiRequest()));
        e.setErrorMessage(view.errorMessage());
        e.setIdempotencyKey(view.idempotencyKey());
        e.setRequestFingerprint(fingerprint);
        e.setBusinessKey(view.businessKey());
        e.setOtelTraceJson(otelTraceJson);
        e.setStartedAt(parseInstant(view.startedAt()));
        e.setUpdatedAt(parseInstant(view.updatedAt()));
        return e;
    }

    private RuntimeProjectWorkflowExecutionService.ExecutionView toView(RuntimeProjectWorkflowExecutionEntity e) {
        String publicProjectCode = e.getProjectCode() != null && e.getProjectCode().startsWith(EXTERNAL_SCOPE_PREFIX)
                ? null : e.getProjectCode();
        return new RuntimeProjectWorkflowExecutionService.ExecutionView(
                e.getExecutionId(),
                e.getTraceId(),
                publicProjectCode,
                e.getWorkflowId(),
                e.getWorkflowCode(),
                e.getVersionId(),
                e.getStatus(),
                Boolean.TRUE.equals(e.getSuccess()),
                Boolean.TRUE.equals(e.getWaiting()),
                e.getCode(),
                e.getAnswer(),
                parseJsonObject(e.getStructuredOutputJson()),
                e.getNodeId(),
                e.getNodeType(),
                e.getInteractionId(),
                parseJsonObject(e.getUiRequestJson()),
                e.getErrorMessage(),
                formatInstant(e.getStartedAt()),
                formatInstant(e.getUpdatedAt()),
                e.getIdempotencyKey(),
                e.getBusinessKey());
    }

    private String writeJson(Object value) {
        if (value == null) return null;
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ignored) {
            return null;
        }
    }

    private Object parseJsonObject(String json) {
        if (!StringUtils.hasText(json)) return null;
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (Exception ignored) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseJsonMap(String json) {
        if (!StringUtils.hasText(json)) return null;
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static LocalDateTime parseInstant(String iso) {
        if (!StringUtils.hasText(iso)) return LocalDateTime.now(ZoneOffset.UTC);
        try {
            return LocalDateTime.ofInstant(Instant.parse(iso), ZoneOffset.UTC);
        } catch (Exception ignored) {
            return LocalDateTime.now(ZoneOffset.UTC);
        }
    }

    private static String formatInstant(LocalDateTime ldt) {
        if (ldt == null) return null;
        return ldt.toInstant(ZoneOffset.UTC).toString();
    }
}
