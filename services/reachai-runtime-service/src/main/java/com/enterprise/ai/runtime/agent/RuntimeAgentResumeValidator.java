package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.runtime.execution.RuntimeAgentResumeValidationPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Objects;

@Component
@RequiredArgsConstructor
public class RuntimeAgentResumeValidator implements RuntimeAgentResumeValidationPort {
    private final RuntimeAgentExecutionContextResolver contexts;
    private final RuntimeAgentDependencyGuard dependencies;

    private final com.enterprise.ai.runtime.decision.DecisionEngines engines;
    private final com.fasterxml.jackson.databind.ObjectMapper json;

    @Override
    public void requireEngine(String agentId, Long configId, String workflowId, Long workflowVersion,
                              String engine, String binding, String application) {
        var context = contexts.resolvePinned(agentId, configId).orElseThrow();
        var agent = context.agent();
        var policies = AgentExecutionPolicies.parse(json, context.config().getConfigJson());
        if (!agentId.equals(agent.id()) || !Boolean.TRUE.equals(agent.enabled()) || !policies.allows(workflowId)
                || !Objects.equals(agent.projectCode() == null ? "AGENT:" + agentId : agent.projectCode(), application)
                || !Objects.equals(policies.binding(), binding)
                || context.tools().stream().noneMatch(tool -> workflowId.equals(tool.getWorkflowId())
                        && workflowVersion.equals(tool.getWorkflowVersionId())))
            throw new IllegalArgumentException("Agent workflow binding changed");
        if (policies.engineProfile() != null) {
            var option = engines.require(policies.engineProfile(), agent.projectCode(), agent.keySlug());
            if (!option.binding().equals(binding) || !option.engine().equals(engine))
                throw new IllegalArgumentException("Agent engine binding changed");
        } else if (!"AGENTSCOPE".equals(engine)) throw new IllegalArgumentException("Agent engine changed");
        dependencies.requireExecution(context);
    }

    @Override
    public void requireAllowed(String agentId, Long configVersionId, String workflowId, Long workflowVersionId) {
        var context = contexts.resolvePinned(agentId, configVersionId).orElseThrow();
        var agent = context.agent();
        if (!agentId.equals(agent.id()) || !Boolean.TRUE.equals(agent.enabled())
                || !RuntimeAgentDependencyGuard.independent(agent.id(), agent.projectId(), agent.projectCode())
                || context.config() == null || workflowId == null || workflowVersionId == null
                || context.resolvedTargets().stream().noneMatch(target -> target.workflow() != null
                        && workflowId.equals(target.workflow().getId()) && target.version() != null
                        && Objects.equals(workflowVersionId, target.version().getId()))) {
            throw new IllegalArgumentException("Invalid Agent workflow continuation");
        }
        if (!RuntimeAgentBusinessSystems.permitted(context, null))
            throw new IllegalArgumentException("个人应用查询需重新发起");
        dependencies.requireExecution(context);
    }
}
