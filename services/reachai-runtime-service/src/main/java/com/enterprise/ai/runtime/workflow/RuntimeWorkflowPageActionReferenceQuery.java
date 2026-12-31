package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService.BindingView;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Scans draft and active published Workflow GraphSpecs for PAGE_ACTION node references. */
@Service
@RequiredArgsConstructor
public class RuntimeWorkflowPageActionReferenceQuery {
    private final RuntimeWorkflowDefinitionMapper workflowMapper;
    private final RuntimeWorkflowVersionMapper versionMapper;
    private final RuntimeWorkflowResourceBindingService bindingService;
    private final ObjectMapper json;

    public List<ActionNodeHit> list(String projectCode, String pageKey, String actionKey) {
        if (!StringUtils.hasText(projectCode) || !StringUtils.hasText(pageKey) || !StringUtils.hasText(actionKey)) {
            return List.of();
        }
        String project = projectCode.trim();
        String page = pageKey.trim();
        String action = actionKey.trim();

        Map<String, RuntimeWorkflowDefinitionEntity> candidates = new LinkedHashMap<>();
        List<RuntimeWorkflowDefinitionEntity> projectWorkflows = workflowMapper.selectList(
                Wrappers.<RuntimeWorkflowDefinitionEntity>lambdaQuery()
                        .eq(RuntimeWorkflowDefinitionEntity::getProjectCode, project)
                        .orderByDesc(RuntimeWorkflowDefinitionEntity::getUpdatedAt));
        if (projectWorkflows != null) {
            for (RuntimeWorkflowDefinitionEntity workflow : projectWorkflows) {
                if (workflow != null && StringUtils.hasText(workflow.getId())) {
                    candidates.put(workflow.getId(), workflow);
                }
            }
        }
        for (BindingView binding : bindingService.find(project, RuntimeWorkflowResourceBindingService.RESOURCE_PAGE, page)) {
            if (binding != null && StringUtils.hasText(binding.workflowId()) && !candidates.containsKey(binding.workflowId())) {
                RuntimeWorkflowDefinitionEntity workflow = workflowMapper.selectById(binding.workflowId());
                if (workflow != null && StringUtils.hasText(workflow.getId())) {
                    candidates.put(workflow.getId(), workflow);
                }
            }
        }
        if (candidates.isEmpty()) {
            return List.of();
        }

        Map<String, List<RuntimeWorkflowVersionEntity>> versionsByWorkflow = new LinkedHashMap<>();
        List<RuntimeWorkflowVersionEntity> versions = versionMapper.selectList(
                Wrappers.<RuntimeWorkflowVersionEntity>lambdaQuery()
                        .in(RuntimeWorkflowVersionEntity::getWorkflowId, candidates.keySet())
                        .eq(RuntimeWorkflowVersionEntity::getStatus, "ACTIVE")
                        .orderByDesc(RuntimeWorkflowVersionEntity::getId));
        if (versions != null) {
            for (RuntimeWorkflowVersionEntity version : versions) {
                if (version != null && StringUtils.hasText(version.getWorkflowId())) {
                    versionsByWorkflow.computeIfAbsent(version.getWorkflowId(), ignored -> new ArrayList<>()).add(version);
                }
            }
        }

        List<ActionNodeHit> hits = new ArrayList<>();
        for (RuntimeWorkflowDefinitionEntity workflow : candidates.values()) {
            for (RuntimeWorkflowVersionEntity version : versionsByWorkflow.getOrDefault(workflow.getId(), List.of())) {
                collectHits(hits, workflow, version.getGraphSpecSnapshotJson(), "PUBLISHED", version.getId(), version.getVersion(),
                        project, page, action);
            }
            collectHits(hits, workflow, workflow.getGraphSpecJson(), "DRAFT", null, null, project, page, action);
        }
        return List.copyOf(hits);
    }

    private void collectHits(List<ActionNodeHit> hits,
                             RuntimeWorkflowDefinitionEntity workflow,
                             String graphJson,
                             String graphSource,
                             Long versionId,
                             String version,
                             String project,
                             String page,
                             String action) {
        if (!StringUtils.hasText(graphJson)) {
            if ("PUBLISHED".equals(graphSource)) throw new IllegalStateException("发布图缺失，无法确认页面动作引用");
            return;
        }
        GraphSpec graph;
        try {
            graph = json.readValue(graphJson, GraphSpec.class);
        } catch (Exception invalid) {
            throw new IllegalStateException("无法解析工作流页面动作引用", invalid);
        }
        if (graph == null || graph.getNodes() == null) {
            throw new IllegalStateException("工作流节点缺失，无法确认页面动作引用");
        }
        for (GraphSpec.Node node : graph.getNodes()) {
            if (node == null || !"PAGE_ACTION".equals(AgentGraphNodeType.normalize(node.getType()))) {
                continue;
            }
            Map<String, Object> config = node.getConfig() == null ? Map.of() : node.getConfig();
            String nodePageKey = text(config.get("pageKey"));
            String nodeActionKey = text(config.get("actionKey"));
            String configuredProject = text(config.get("projectCode"));
            String effectiveProject = StringUtils.hasText(configuredProject) ? configuredProject : text(workflow.getProjectCode());
            if (!project.equals(effectiveProject) || !page.equals(nodePageKey) || !action.equals(nodeActionKey)) {
                continue;
            }
            hits.add(new ActionNodeHit(
                    workflow.getId(),
                    workflow.getKeySlug(),
                    workflow.getName(),
                    workflow.getProjectCode(),
                    workflow.getStatus(),
                    versionId,
                    version,
                    graphSource,
                    node.getId(),
                    node.getName(),
                    project,
                    page,
                    action));
        }
    }

    private static String text(Object value) {
        if (value instanceof String str && StringUtils.hasText(str)) {
            return str.trim();
        }
        return null;
    }

    public record ActionNodeHit(
            String workflowId,
            String workflowKeySlug,
            String workflowName,
            String workflowProjectCode,
            String workflowStatus,
            Long workflowVersionId,
            String workflowVersion,
            String graphSource,
            String nodeId,
            String nodeName,
            String projectCode,
            String pageKey,
            String actionKey) {
    }
}
