package com.enterprise.ai.runtime.workflow;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
public class RuntimeWorkflowEvalTargetReader implements RuntimeWorkflowEvalTargetQuery {

    private final RuntimeWorkflowDefinitionMapper workflowMapper;
    private final RuntimeWorkflowVersionMapper versionMapper;
    private final RuntimeCapabilityContractPins contractPins;

    @Override
    @Transactional(readOnly = true)
    public java.util.Map<String,RuntimeWorkflowRehearsal.Contract> reviewContracts(String pinnedGraph) {
        return contractPins.reviewContracts(pinnedGraph);
    }

    @Override
    @Transactional
    public String pinDraft(String workflowId, String expectedRevision) {
        var workflow = workflowMapper.selectById(workflowId);
        if (workflow == null || workflow.getUpdatedAt() == null
                || !workflow.getUpdatedAt().toString().equals(expectedRevision)) {
            throw new IllegalArgumentException("评测草稿已改变，请重新核对修订");
        }
        return contractPins.pin(workflow.getGraphSpecJson(), workflow);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<RuntimeWorkflowExecutionView> findWorkflow(String workflowId) {
        if (!StringUtils.hasText(workflowId)) {
            return Optional.empty();
        }
        return Optional.ofNullable(RuntimeWorkflowExecutionView.fromEntity(workflowMapper.selectById(workflowId.trim())));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<RuntimeWorkflowPublishedVersionView> findVersion(Long versionId) {
        if (versionId == null || versionId <= 0) {
            return Optional.empty();
        }
        return Optional.ofNullable(RuntimeWorkflowPublishedVersionView.fromEntity(versionMapper.selectById(versionId)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<RuntimeWorkflowPublishedVersionView> listActiveVersions(String workflowId) {
        if (!StringUtils.hasText(workflowId)) {
            return List.of();
        }
        List<RuntimeWorkflowVersionEntity> active = versionMapper.listActive(workflowId.trim());
        if (active == null || active.isEmpty()) {
            return List.of();
        }
        return active.stream().map(RuntimeWorkflowPublishedVersionView::fromEntity).toList();
    }
}
