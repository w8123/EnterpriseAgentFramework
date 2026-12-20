package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Persistence and cross-instance idempotency store for project-driven workflow executions.
 *
 * <p>Uses {@code runtime_project_workflow_execution} when MyBatis mapper is wired so multiple
 * Runtime instances share execution state, {@code businessKey} lookups, OTLP traces, and atomic
 * unique-key idempotency deduplication. Falls back seamlessly to bounded in-memory maps in unit
 * tests where no database mapper is provided.</p>
 */
@Component
public class RuntimeProjectWorkflowExecutionStore {

    public static final String EXTERNAL_SCOPE_PREFIX = "wfapi:";
    private static final Logger log = LoggerFactory.getLogger(RuntimeProjectWorkflowExecutionStore.class);
    private static final int MAX_MEMORY_ENTRIES = 2_000;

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

    private final ConcurrentHashMap<String, MemoryEntry> memory = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, IdempotencyEntry> memoryIdem = new ConcurrentHashMap<>();
    private final AtomicBoolean dbFallbackWarned = new AtomicBoolean(false);

    @Autowired
    public RuntimeProjectWorkflowExecutionStore(
            @Autowired(required = false) RuntimeProjectWorkflowExecutionMapper mapper,
            ObjectMapper objectMapper) {
        this.mapper = mapper;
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
        if (mapper != null) {
            try {
                RuntimeProjectWorkflowExecutionEntity entity = toEntity(projectId, projectCode, initialView, fingerprint, null);
                mapper.insert(entity);
                rememberInMemory(projectCode, initialView, fingerprint, null);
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
                    logDbFallbackOnce("claimIdempotent.selectExisting", ex);
                }
            } catch (DataAccessException ex) {
                // If table has not been migrated yet in an older environment, degrade cleanly to local cache.
                logDbFallbackOnce("claimIdempotent", ex);
            }
        }
        String key = projectCode + ":" + idempotencyKey;
        if (memoryIdem.size() >= MAX_MEMORY_ENTRIES) {
            memoryIdem.entrySet().removeIf(e -> !memory.containsKey(e.getValue().executionId()));
        }
        IdempotencyEntry existing = memoryIdem.putIfAbsent(key, new IdempotencyEntry(initialView.executionId(), fingerprint));
        if (existing == null) {
            rememberInMemory(projectCode, initialView, fingerprint, null);
            return ClaimOutcome.claimedNew();
        }
        if (!fingerprint.equals(existing.fingerprint())) {
            return ClaimOutcome.conflicted();
        }
        MemoryEntry mem = memory.get(existing.executionId());
        if (mem != null && projectCode.equals(mem.projectCode())) {
            return ClaimOutcome.deduplicated(mem.view());
        }
        memoryIdem.replace(key, existing, new IdempotencyEntry(initialView.executionId(), fingerprint));
        rememberInMemory(projectCode, initialView, fingerprint, null);
        return ClaimOutcome.claimedNew();
    }

    public void save(Long projectId,
                     String projectCode,
                     RuntimeProjectWorkflowExecutionService.ExecutionView view,
                     String fingerprint,
                     String otelTraceJson) {
        rememberInMemory(projectCode, view, fingerprint, otelTraceJson);
        if (mapper == null) return;
        try {
            RuntimeProjectWorkflowExecutionEntity entity = toEntity(projectId, projectCode, view, fingerprint, otelTraceJson);
            RuntimeProjectWorkflowExecutionEntity existing = mapper.selectById(view.executionId());
            if (existing == null) {
                mapper.insert(entity);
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
                mapper.updateById(entity);
            }
        } catch (DataAccessException ex) {
            // Preserve runtime availability even if the optional upgrade SQL has not been applied yet.
            logDbFallbackOnce("save", ex);
        }
    }

    public Optional<RuntimeProjectWorkflowExecutionService.ExecutionView> findById(String projectCode, String executionId) {
        if (mapper != null) {
            try {
                RuntimeProjectWorkflowExecutionEntity entity = mapper.selectById(executionId);
                if (entity != null) {
                    if (!projectCode.equals(entity.getProjectCode())) {
                        return Optional.empty();
                    }
                    return Optional.of(toView(entity));
                }
            } catch (DataAccessException ex) {
                logDbFallbackOnce("findById", ex);
            }
        }
        MemoryEntry entry = memory.get(executionId);
        if (entry != null && projectCode.equals(entry.projectCode())) {
            return Optional.of(entry.view());
        }
        return Optional.empty();
    }

    public Optional<RuntimeProjectWorkflowExecutionService.ExecutionView> findByWorkflowId(
            String storageScope, String workflowId, String executionId) {
        if (mapper != null) {
            try {
                RuntimeProjectWorkflowExecutionEntity entity = mapper.selectById(executionId);
                if (entity != null) {
                    if (!storageScope.equals(entity.getProjectCode()) || !workflowId.equals(entity.getWorkflowId())) {
                        return Optional.empty();
                    }
                    return Optional.of(toView(entity));
                }
            } catch (DataAccessException ex) {
                logDbFallbackOnce("findByWorkflowId", ex);
            }
        }
        MemoryEntry entry = memory.get(executionId);
        if (entry != null && storageScope.equals(entry.projectCode())
                && workflowId.equals(entry.view().workflowId())) {
            return Optional.of(entry.view());
        }
        return Optional.empty();
    }

    public List<RuntimeProjectWorkflowExecutionService.ExecutionView> listByBusinessKey(
            String projectCode, String businessKey, int limit) {
        int clamped = Math.max(1, Math.min(limit <= 0 ? 20 : limit, 100));
        if (mapper != null) {
            try {
                List<RuntimeProjectWorkflowExecutionEntity> rows = mapper.selectList(
                        Wrappers.<RuntimeProjectWorkflowExecutionEntity>lambdaQuery()
                                .eq(RuntimeProjectWorkflowExecutionEntity::getProjectCode, projectCode)
                                .eq(RuntimeProjectWorkflowExecutionEntity::getBusinessKey, businessKey)
                                .orderByDesc(RuntimeProjectWorkflowExecutionEntity::getUpdatedAt)
                                .last("LIMIT " + clamped));
                if (rows != null) {
                    return rows.stream().map(this::toView).toList();
                }
            } catch (DataAccessException ex) {
                logDbFallbackOnce("listByBusinessKey", ex);
            }
        }
        return memory.values().stream()
                .filter(e -> projectCode.equals(e.projectCode()) && businessKey.equals(e.view().businessKey()))
                .map(MemoryEntry::view)
                .sorted(Comparator.comparing(
                        (RuntimeProjectWorkflowExecutionService.ExecutionView v) -> v.updatedAt() == null ? "" : v.updatedAt())
                        .reversed())
                .limit(clamped)
                .toList();
    }

    public Optional<Map<String, Object>> findOtelTrace(String projectCode, String executionId) {
        if (mapper != null) {
            try {
                RuntimeProjectWorkflowExecutionEntity entity = mapper.selectById(executionId);
                if (entity != null) {
                    if (!projectCode.equals(entity.getProjectCode()) || !StringUtils.hasText(entity.getOtelTraceJson())) {
                        return Optional.empty();
                    }
                    return Optional.ofNullable(parseJsonMap(entity.getOtelTraceJson()));
                }
            } catch (DataAccessException ex) {
                logDbFallbackOnce("findOtelTrace", ex);
            }
        }
        MemoryEntry entry = memory.get(executionId);
        if (entry != null && projectCode.equals(entry.projectCode()) && StringUtils.hasText(entry.otelTraceJson())) {
            return Optional.ofNullable(parseJsonMap(entry.otelTraceJson()));
        }
        return Optional.empty();
    }

    boolean hasLoggedDbFallbackWarning() {
        return dbFallbackWarned.get();
    }

    private void logDbFallbackOnce(String operation, DataAccessException ex) {
        if (dbFallbackWarned.compareAndSet(false, true)) {
            log.warn("runtime_project_workflow_execution unavailable during {}; falling back to single-instance in-memory execution store (apply sql/upgrade-20261206-project-workflow-executions.sql per sql/README.md): {}: {}",
                    operation,
                    ex == null ? "DataAccessException" : ex.getClass().getSimpleName(),
                    ex == null ? "" : ex.getMessage());
        }
    }

    private RuntimeProjectWorkflowExecutionEntity findByIdempotencyKeyDb(String projectCode, String idempotencyKey) {
        return mapper.selectOne(Wrappers.<RuntimeProjectWorkflowExecutionEntity>lambdaQuery()
                .eq(RuntimeProjectWorkflowExecutionEntity::getProjectCode, projectCode)
                .eq(RuntimeProjectWorkflowExecutionEntity::getIdempotencyKey, idempotencyKey)
                .last("LIMIT 1"));
    }

    private void rememberInMemory(String projectCode,
                                  RuntimeProjectWorkflowExecutionService.ExecutionView view,
                                  String fingerprint,
                                  String otelTraceJson) {
        if (memory.size() >= MAX_MEMORY_ENTRIES) {
            memory.entrySet().removeIf(e -> {
                String status = e.getValue().view().status();
                return "COMPLETED".equals(status) || "FAILED".equals(status) || "CANCELLED".equals(status);
            });
        }
        MemoryEntry prev = memory.get(view.executionId());
        String effectiveTrace = StringUtils.hasText(otelTraceJson)
                ? otelTraceJson
                : (prev == null ? null : prev.otelTraceJson());
        String effectiveFp = StringUtils.hasText(fingerprint)
                ? fingerprint
                : (prev == null ? null : prev.fingerprint());
        memory.put(view.executionId(), new MemoryEntry(projectCode, view, effectiveFp, effectiveTrace));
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

    private record MemoryEntry(String projectCode,
                               RuntimeProjectWorkflowExecutionService.ExecutionView view,
                               String fingerprint,
                               String otelTraceJson) {
    }

    private record IdempotencyEntry(String executionId, String fingerprint) {
    }
}
