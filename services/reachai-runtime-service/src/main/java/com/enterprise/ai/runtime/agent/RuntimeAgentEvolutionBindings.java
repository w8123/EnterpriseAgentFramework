package com.enterprise.ai.runtime.agent;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService.WorkflowToolAttachmentState;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Reads immutable Agent revisions in batches, including historical pins from sampled runs. */
final class RuntimeAgentEvolutionBindings {
    private static final int BATCH = 400;

    private RuntimeAgentEvolutionBindings() {}

    static List<WorkflowToolAttachmentState> read(Collection<Long> versions, RuntimeAgentWorkflowToolMapper tools,
                                                  RuntimeAgentConfigVersionMapper configs, ObjectMapper json) {
        if (versions == null || versions.isEmpty()) return List.of();
        var ids = versions.stream().filter(Objects::nonNull).distinct().toList();
        var rows = new ArrayList<WorkflowToolAttachmentState>();
        for (int index = 0; index < ids.size(); index += BATCH) {
            var batch = ids.subList(index, Math.min(ids.size(), index + BATCH));
            var bindings = tools.selectList(Wrappers.<RuntimeAgentWorkflowToolEntity>lambdaQuery()
                    .select(RuntimeAgentWorkflowToolEntity::getAgentId, RuntimeAgentWorkflowToolEntity::getAgentConfigVersionId,
                            RuntimeAgentWorkflowToolEntity::getWorkflowId, RuntimeAgentWorkflowToolEntity::getWorkflowVersionId,
                            RuntimeAgentWorkflowToolEntity::getEnabled)
                    .in(RuntimeAgentWorkflowToolEntity::getAgentConfigVersionId, batch));
            if (bindings.isEmpty()) continue;
            var noPolicies = new HashSet<Long>();
            for (var version : configs.selectList(Wrappers.<RuntimeAgentConfigVersionEntity>lambdaQuery()
                    .select(RuntimeAgentConfigVersionEntity::getId, RuntimeAgentConfigVersionEntity::getConfigJson)
                    .in(RuntimeAgentConfigVersionEntity::getId, batch))) {
                try {
                    if (AgentExecutionPolicies.parse(json, version.getConfigJson()).workflows().isEmpty()) {
                        noPolicies.add(version.getId());
                    }
                } catch (IllegalArgumentException invalidPolicy) {
                    // A missing or invalid policy cannot prove eligibility for direct execution.
                }
            }
            for (var tool : bindings) {
                if (!StringUtils.hasText(tool.getAgentId()) || !StringUtils.hasText(tool.getWorkflowId())) continue;
                rows.add(new WorkflowToolAttachmentState(tool.getAgentId(), tool.getWorkflowId(),
                        Boolean.TRUE.equals(tool.getEnabled()), tool.getWorkflowVersionId(),
                        !noPolicies.contains(tool.getAgentConfigVersionId()), tool.getAgentConfigVersionId()));
            }
        }
        return List.copyOf(rows);
    }
}
