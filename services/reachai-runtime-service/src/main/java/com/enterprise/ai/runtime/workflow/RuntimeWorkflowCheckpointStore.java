package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Persistence store for superstep workflow checkpoints ({@code runtime_workflow_checkpoint})
 * with automatic bounded in-memory fallback for unit tests or pre-migration environments.
 */
@Component
public class RuntimeWorkflowCheckpointStore {

    private static final Logger log = LoggerFactory.getLogger(RuntimeWorkflowCheckpointStore.class);
    private static final int MAX_MEMORY_EXECUTIONS = 1_000;
    private static final int MAX_STEPS_PER_EXECUTION = 512;

    private final RuntimeWorkflowCheckpointMapper mapper;
    private final AtomicBoolean dbFallbackWarned = new AtomicBoolean(false);
    private final Map<String, List<RuntimeWorkflowCheckpointEntity>> memoryByExecution =
            Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<RuntimeWorkflowCheckpointEntity>> eldest) {
                    return size() > MAX_MEMORY_EXECUTIONS;
                }
            });

    @Autowired
    public RuntimeWorkflowCheckpointStore(@Autowired(required = false) RuntimeWorkflowCheckpointMapper mapper) {
        this.mapper = mapper;
    }

    public void save(RuntimeWorkflowCheckpointEntity entity) {
        if (entity == null || entity.getCheckpointId() == null || entity.getExecutionId() == null) {
            return;
        }
        if (entity.getCreatedAt() == null) {
            entity.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        }
        if (mapper != null) {
            try {
                mapper.insert(entity);
                rememberInMemory(entity);
                return;
            } catch (DataAccessException ex) {
                if (dbFallbackWarned.compareAndSet(false, true)) {
                    log.warn("runtime_workflow_checkpoint DB write unavailable ({}), falling back to in-memory store",
                            ex.getClass().getSimpleName());
                }
            }
        }
        rememberInMemory(entity);
    }

    public List<RuntimeWorkflowCheckpointEntity> listByExecution(String projectCode, String executionId) {
        if (projectCode == null || executionId == null) {
            return List.of();
        }
        if (mapper != null) {
            try {
                List<RuntimeWorkflowCheckpointEntity> rows = mapper.selectList(
                        Wrappers.<RuntimeWorkflowCheckpointEntity>lambdaQuery()
                                .eq(RuntimeWorkflowCheckpointEntity::getProjectCode, projectCode)
                                .eq(RuntimeWorkflowCheckpointEntity::getExecutionId, executionId)
                                .orderByAsc(RuntimeWorkflowCheckpointEntity::getStepIndex)
                                .orderByAsc(RuntimeWorkflowCheckpointEntity::getCreatedAt));
                if (rows != null && !rows.isEmpty()) {
                    return rows;
                }
            } catch (DataAccessException ex) {
                if (dbFallbackWarned.compareAndSet(false, true)) {
                    log.warn("runtime_workflow_checkpoint DB read unavailable ({}), falling back to in-memory store",
                            ex.getClass().getSimpleName());
                }
            }
        }
        List<RuntimeWorkflowCheckpointEntity> list = memoryByExecution.get(executionId);
        if (list == null) {
            return List.of();
        }
        synchronized (list) {
            return list.stream()
                    .filter(e -> Objects.equals(projectCode, e.getProjectCode()))
                    .sorted(Comparator.comparingInt((RuntimeWorkflowCheckpointEntity e) ->
                            e.getStepIndex() == null ? 0 : e.getStepIndex()))
                    .toList();
        }
    }

    public Optional<RuntimeWorkflowCheckpointEntity> findById(String projectCode,
                                                              String executionId,
                                                              String checkpointId) {
        if (projectCode == null || executionId == null || checkpointId == null) {
            return Optional.empty();
        }
        if (mapper != null) {
            try {
                RuntimeWorkflowCheckpointEntity found = mapper.selectById(checkpointId);
                if (found != null
                        && Objects.equals(projectCode, found.getProjectCode())
                        && Objects.equals(executionId, found.getExecutionId())) {
                    return Optional.of(found);
                }
            } catch (DataAccessException ignored) {
                // Fall back to memory.
            }
        }
        return listByExecution(projectCode, executionId).stream()
                .filter(e -> Objects.equals(checkpointId, e.getCheckpointId()))
                .findFirst();
    }

    public Optional<RuntimeWorkflowCheckpointEntity> findLatest(String projectCode, String executionId) {
        List<RuntimeWorkflowCheckpointEntity> all = listByExecution(projectCode, executionId);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.get(all.size() - 1));
    }

    private void rememberInMemory(RuntimeWorkflowCheckpointEntity entity) {
        List<RuntimeWorkflowCheckpointEntity> list = memoryByExecution.computeIfAbsent(
                entity.getExecutionId(), k -> Collections.synchronizedList(new ArrayList<>()));
        synchronized (list) {
            list.removeIf(existing -> Objects.equals(existing.getCheckpointId(), entity.getCheckpointId()));
            if (list.size() >= MAX_STEPS_PER_EXECUTION) {
                list.remove(0);
            }
            list.add(entity);
        }
    }
}
