package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Recovery and replay checks must see the same persisted history on every worker. */
@Component
public class RuntimeWorkflowCheckpointStore {

    private final RuntimeWorkflowCheckpointMapper mapper;

    public RuntimeWorkflowCheckpointStore(RuntimeWorkflowCheckpointMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "checkpoint mapper");
    }

    public void save(RuntimeWorkflowCheckpointEntity entity) {
        Assert.notNull(entity, "Checkpoint is required");
        Assert.hasText(entity.getCheckpointId(), "Checkpoint ID is required");
        Assert.hasText(entity.getProjectCode(), "Checkpoint project code is required");
        Assert.hasText(entity.getExecutionId(), "Checkpoint execution ID is required");
        if (entity.getCreatedAt() == null) {
            entity.setCreatedAt(LocalDateTime.now(ZoneOffset.UTC));
        }
        if (mapper.insert(entity) != 1) {
            throw new IllegalStateException("Expected exactly one workflow checkpoint to be saved");
        }
    }

    public List<RuntimeWorkflowCheckpointEntity> listByExecution(String projectCode, String executionId) {
        if (projectCode == null || executionId == null) {
            return List.of();
        }
        return mapper.selectList(Wrappers.<RuntimeWorkflowCheckpointEntity>lambdaQuery()
                .eq(RuntimeWorkflowCheckpointEntity::getProjectCode, projectCode)
                .eq(RuntimeWorkflowCheckpointEntity::getExecutionId, executionId)
                .orderByAsc(RuntimeWorkflowCheckpointEntity::getStepIndex)
                .orderByAsc(RuntimeWorkflowCheckpointEntity::getCreatedAt));
    }

    public Optional<RuntimeWorkflowCheckpointEntity> findById(String projectCode,
                                                              String executionId,
                                                              String checkpointId) {
        if (projectCode == null || executionId == null || checkpointId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(mapper.selectById(checkpointId))
                .filter(row -> projectCode.equals(row.getProjectCode()) && executionId.equals(row.getExecutionId()));
    }

    public Optional<RuntimeWorkflowCheckpointEntity> findLatest(String projectCode, String executionId) {
        List<RuntimeWorkflowCheckpointEntity> all = listByExecution(projectCode, executionId);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.get(all.size() - 1));
    }
}
