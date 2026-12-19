package com.enterprise.ai.runtime.agent;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.AgentConfigVersionView;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.RemoteAgentBindingView;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.SkillBindingView;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigViews.WorkflowToolView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;

import static java.util.stream.Collectors.groupingBy;

/** Reads all bindings in batches, independent of the number of versions in a page. */
record RuntimeAgentVersionReader(RuntimeAgentConfigVersionMapper configMapper,
                                 RuntimeAgentWorkflowToolMapper toolMapper,
                                 RuntimeAgentSkillBindingMapper skillBindingMapper,
                                 RuntimeAgentRemoteBindingMapper remoteAgentBindingMapper,
                                 RuntimeWorkflowToolCatalogQuery workflowCatalog,
                                 ObjectMapper objectMapper) {
    List<AgentConfigVersionView> load(String agentId, String page) {
        var versions = configMapper.selectList(Wrappers.<RuntimeAgentConfigVersionEntity>lambdaQuery()
                .eq(RuntimeAgentConfigVersionEntity::getAgentId, agentId)
                .orderByDesc(RuntimeAgentConfigVersionEntity::getVersionNo).last(!page.isBlank(), page));
        if (versions.isEmpty()) return List.of();
        var ids = versions.stream().map(RuntimeAgentConfigVersionEntity::getId).toList();
        var tools = RuntimeAgentConfigViewMapper.toToolViews(workflowCatalog, toolMapper.selectList(
                Wrappers.<RuntimeAgentWorkflowToolEntity>lambdaQuery()
                        .eq(RuntimeAgentWorkflowToolEntity::getAgentId, agentId)
                        .in(RuntimeAgentWorkflowToolEntity::getAgentConfigVersionId, ids)
                        .orderByAsc(RuntimeAgentWorkflowToolEntity::getPriority)
                        .orderByAsc(RuntimeAgentWorkflowToolEntity::getId)))
                .stream().collect(groupingBy(WorkflowToolView::agentConfigVersionId));
        var skills = skillBindingMapper.selectList(Wrappers.<RuntimeAgentSkillBindingEntity>lambdaQuery()
                .eq(RuntimeAgentSkillBindingEntity::getAgentId, agentId)
                .in(RuntimeAgentSkillBindingEntity::getAgentConfigVersionId, ids)
                .orderByAsc(RuntimeAgentSkillBindingEntity::getPriority)
                .orderByAsc(RuntimeAgentSkillBindingEntity::getId)).stream()
                .map(RuntimeAgentConfigViewMapper::toView)
                .collect(groupingBy(SkillBindingView::agentConfigVersionId));
        var remote = remoteAgentBindingMapper.selectList(Wrappers.<RuntimeAgentRemoteBindingEntity>lambdaQuery()
                .eq(RuntimeAgentRemoteBindingEntity::getAgentId, agentId)
                .in(RuntimeAgentRemoteBindingEntity::getAgentConfigVersionId, ids)
                .orderByAsc(RuntimeAgentRemoteBindingEntity::getPriority)
                .orderByAsc(RuntimeAgentRemoteBindingEntity::getId)).stream()
                .map(row -> RuntimeAgentConfigViewMapper.toView(objectMapper, row))
                .collect(groupingBy(RemoteAgentBindingView::agentConfigVersionId));
        return versions.stream().map(v -> RuntimeAgentConfigViewMapper.toView(v,
                tools.getOrDefault(v.getId(), List.of()), skills.getOrDefault(v.getId(), List.of()),
                remote.getOrDefault(v.getId(), List.of()))).toList();
    }
}
