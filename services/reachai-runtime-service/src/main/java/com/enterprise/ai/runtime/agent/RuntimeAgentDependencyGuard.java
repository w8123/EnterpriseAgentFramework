package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.runtime.client.ResourceUseClient;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Objects;

/** Rechecks the application's own grants. The editor's access does not travel with a release. */
@Component
public class RuntimeAgentDependencyGuard {
    private final ResourceUseClient access;

    public RuntimeAgentDependencyGuard(ResourceUseClient access) {
        this.access = access;
    }

    static boolean independent(String id, Long projectId, String projectCode) {
        return projectId == null && !StringUtils.hasText(projectCode)
                && StringUtils.hasText(id) && !"@document".equals(id);
    }

    void requireModel(RuntimeAgentEntity agent, String modelId) {
        if (independent(agent.getId(), agent.getProjectId(), agent.getProjectCode())) {
            require(agent.getId(), "MODEL", modelId);
        }
    }

    void requireBinding(RuntimeAgentEntity agent, RuntimeWorkflowToolCatalogQuery.Workflow workflow) {
        if (workflow == null) throw new IllegalArgumentException("Workflow definition unavailable");
        requireWorkflow(agent.getId(), agent.getProjectId(), agent.getProjectCode(),
                workflow.id(), workflow.projectId(), workflow.projectCode(), workflow.definitionAuthority());
    }

    public void requireExecution(RuntimeAgentExecutionContext context) {
        var agent = context.agent();
        if (independent(agent.id(), agent.projectId(), agent.projectCode())) {
            require(agent.id(), "MODEL", context.config().getModelInstanceId());
            for (var skill : context.skills()) {
                if ("INDEPENDENT".equalsIgnoreCase(skill.getVisibility())) {
                    require(agent.id(), "SKILL", Objects.toString(skill.getSkillId(), null));
                }
            }
        }
        if (context.tools().size() != context.resolvedTargets().size()) {
            throw new IllegalArgumentException("Incomplete Agent Workflow targets");
        }
        for (int i = 0; i < context.tools().size(); i++) {
            var tool = context.tools().get(i);
            var target = context.resolvedTargets().get(i);
            var workflow = target.workflow();
            if (workflow == null || !Objects.equals(tool.getWorkflowId(), workflow.getId())) {
                throw new IllegalArgumentException("Invalid Agent Workflow target");
            }
            requireWorkflow(agent.id(), agent.projectId(), agent.projectCode(), workflow.getId(),
                    workflow.getProjectId(), workflow.getProjectCode(), workflow.getDefinitionAuthority());
        }
    }

    private void requireWorkflow(String id, Long projectId, String projectCode, String workflowId,
                                 Long workflowProjectId, String workflowProjectCode, String authority) {
        boolean standalone = independent(id, projectId, projectCode);
        boolean independentTarget = workflowProjectId == null && !StringUtils.hasText(workflowProjectCode);
        if (standalone) {
            if (!independentTarget || "SDK".equalsIgnoreCase(authority)) {
                throw new IllegalArgumentException("Agent 与 Workflow 的授权范围不匹配");
            }
            require(id, "WORKFLOW", workflowId);
            return;
        }
        // A grant for individual business operations never delegates an entire project workflow.
        if (projectId == null || projectId <= 0 || !projectId.equals(workflowProjectId)
                || !StringUtils.hasText(projectCode) || !projectCode.equals(workflowProjectCode)) {
            throw new IllegalArgumentException("项目智能体只能绑定并运行同一业务系统的 Workflow");
        }
    }

    private void require(String agentId, String kind, String resourceId) {
        if (!StringUtils.hasText(resourceId)) throw new IllegalArgumentException("Missing Agent dependency: " + kind);
        access.require("AGENT", agentId, kind, resourceId);
    }
}
