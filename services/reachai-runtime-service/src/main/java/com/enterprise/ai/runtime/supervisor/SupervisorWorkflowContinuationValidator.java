package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.AgentExecutionPolicies;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContextResolver;
import com.enterprise.ai.runtime.execution.RuntimeInteractionResumeService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;
import java.util.Map;

/** Reject a stale or malformed plan before the suspended graph can perform another action. */
@Component
record SupervisorWorkflowContinuationValidator(RuntimeAgentExecutionContextResolver contexts,
                                                SupervisorRepeatableReadPolicy reads,
                                                ObjectMapper json) implements RuntimeInteractionResumeService.SupervisorPlanValidator {
    @Override
    public void validate(Map<String, Object> saved, String workflowId, Long workflowVersionId, String traceId) {
        SupervisorExecutionPlanState.Snapshot.requireCurrentSchema(saved);
        if (!(saved.get("agentId") instanceof String agentId) || !StringUtils.hasText(agentId)
                || !(saved.get("engine") instanceof String engine) || !StringUtils.hasText(engine)
                || !StringUtils.hasText(traceId) || !traceId.equals(saved.get("traceId"))
                || workflowId == null || !workflowId.equals(saved.get("workflowId"))
                || workflowVersionId == null || workflowVersionId != id(saved.get("workflowVersionId"))) {
            throw new IllegalArgumentException("Invalid Supervisor wait identity");
        }
        long configId = id(saved.get("agentConfigVersionId"));
        var context = contexts.resolvePinned(agentId, configId)
                .orElseThrow(() -> new IllegalArgumentException("Missing pinned Agent configuration"));
        var config = context.config();
        if (config == null || !agentId.equals(config.getAgentId()) || !Long.valueOf(configId).equals(config.getId())) {
            throw new IllegalArgumentException("Invalid pinned Agent configuration");
        }
        var policy = AgentExecutionPolicies.parse(json, config.getConfigJson());
        var tools = context.tools().stream().filter(tool -> policy.allows(tool.getWorkflowId())).toList();
        if (tools.stream().noneMatch(tool -> workflowId.equals(tool.getWorkflowId())
                && workflowVersionId.equals(tool.getWorkflowVersionId())
                && tool.getToolName() != null && tool.getToolName().equals(saved.get("waitingToolName")))) {
            throw new IllegalArgumentException("Waiting tool does not match the pinned Workflow");
        }
        var repeatable = new LinkedHashSet<String>();
        for (var target : context.resolvedTargets()) {
            if (policy.allows(target.tool().getWorkflowId()) && reads.isRepeatable(target.tool(), target)) {
                repeatable.add(target.tool().getToolName().trim());
            }
        }
        SupervisorWorkflowContinuation.parse(saved, tools, repeatable).validateLimits(config);
    }

    private static long id(Object value) {
        if (!(value instanceof Number number)) throw new IllegalArgumentException("Missing pinned version");
        return Long.parseLong(number.toString());
    }
}
