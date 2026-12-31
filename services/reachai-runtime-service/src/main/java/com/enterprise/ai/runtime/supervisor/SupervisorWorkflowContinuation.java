package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot;
import org.springframework.util.StringUtils;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Workflow 等待点已消耗一次调用，恢复时只按原计划位置推进。 */
record SupervisorWorkflowContinuation(SupervisorExecutionPlanState.Snapshot plan,
                                      String waitingToolName,
                                      SupervisorExecutionCallCounts executionCallCounts) {
    static final int SCHEMA_VERSION = 4;

    static SupervisorWorkflowContinuation parse(
            Map<String, Object> continuation,
            List<RuntimeAgentWorkflowToolSnapshot> workflowTools) {
        return parse(continuation, workflowTools, Set.of());
    }

    static SupervisorWorkflowContinuation parse(
            Map<String, Object> continuation,
            List<RuntimeAgentWorkflowToolSnapshot> workflowTools,
            Set<String> repeatableToolNames) {
        var allowed = new LinkedHashMap<String, RuntimeAgentWorkflowToolSnapshot>();
        Set<String> repeatable = new LinkedHashSet<>(repeatableToolNames);
        if (workflowTools != null) {
            for (var tool : workflowTools) {
                if (tool == null || !StringUtils.hasText(tool.getToolName())) continue;
                if (!SupervisorBusinessMethodRiskGuard.knownRisk(tool.getRiskLevel())) continue;
                String name = tool.getToolName().trim();
                if (allowed.putIfAbsent(name, tool) != null) {
                    throw new IllegalArgumentException("Ambiguous published Workflow tool");
                }
                if (!Boolean.TRUE.equals(tool.getReadOnly())
                        || !"READ".equalsIgnoreCase(tool.getRiskLevel())) {
                    repeatable.remove(name);
                }
            }
        }
        var plan = SupervisorExecutionPlanState.Snapshot.read(continuation, allowed.keySet(), repeatable);
        String waiting = plan.plannedToolNames().get(plan.cursor());
        if (!waiting.equals(continuation.get("waitingToolName"))
                || continuation.containsKey("toolName") && !waiting.equals(continuation.get("toolName"))) {
            throw new IllegalArgumentException("Waiting Workflow tool does not match the saved plan cursor");
        }
        if (continuation.containsKey(SopPlan.KEY)) {
            validateSequence(continuation.get(SopPlan.KEY), plan.plannedToolNames(), allowed);
        }
        var counts = SupervisorExecutionCallCounts.parse(continuation.get("executionCallCounts"));
        if (counts.workflow() <= plan.completedCalls()) {
            throw new IllegalArgumentException("Saved Workflow call count does not cover the completed and waiting calls");
        }
        return new SupervisorWorkflowContinuation(plan, waiting, counts);
    }

    private static void validateSequence(Object raw, List<String> names, Map<String, RuntimeAgentWorkflowToolSnapshot> tools) {
        if (!(raw instanceof Map<?, ?> sequence) || !(sequence.get("steps") instanceof List<?> steps)
                || !(sequence.get("versions") instanceof List<?> versions)
                || steps.size() != names.size() || versions.size() != names.size()) {
            throw new IllegalArgumentException("Invalid saved SOP sequence");
        }
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            if (!(steps.get(i) instanceof Map<?, ?> step) || !name.equals(step.get("name"))
                    || !(versions.get(i) instanceof Number version)
                    || !Long.valueOf(version.toString()).equals(tools.get(name).getWorkflowVersionId())) {
                throw new IllegalArgumentException("Saved SOP step does not match the pinned plan");
            }
        }
    }

    void validateLimits(RuntimeAgentConfigSnapshot config) {
        plan.validateLimits(config.getMaxReplans(), config.getMaxPlanSteps(), config.getMaxWorkflowCalls());
        executionCallCounts.validateBudget(config.getMaxWorkflowCalls());
    }
}
