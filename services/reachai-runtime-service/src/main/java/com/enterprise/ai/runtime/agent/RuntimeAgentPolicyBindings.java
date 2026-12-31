package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.runtime.decision.DecisionEngines;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionQuery;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;

/** Resolves server-owned profiles and checks each workflow against the version about to be saved or published. */
record RuntimeAgentPolicyBindings(ObjectMapper objectMapper, ObjectProvider<AgentPlannerProfiles> plannerProfiles,
                                  DecisionEngines engines, RuntimeWorkflowExecutionQuery policyWorkflows,
                                  Function<String, RuntimeAgentEntity> owner,
                                  BiFunction<String, Long, List<RuntimeAgentWorkflowToolEntity>> tools) {
    List<AgentPlannerProfiles.Option> plannerChoices(RuntimeAgentEntity agent) {
        var profiles = plannerProfiles == null ? null : plannerProfiles.getIfAvailable();
        if (profiles == null || !StringUtils.hasText(agent.getProjectCode()) || !StringUtils.hasText(agent.getKeySlug())) {
            return List.of();
        }
        return List.copyOf(profiles.choices(agent.getProjectCode(), agent.getKeySlug()));
    }

    List<AgentPlannerProfiles.Option> engineChoices(RuntimeAgentEntity agent) {
        if (engines == null || !StringUtils.hasText(agent.getProjectCode()) || !StringUtils.hasText(agent.getKeySlug())) return List.of();
        return engines.choices(agent.getProjectCode(), agent.getKeySlug()).stream().map(option ->
                new AgentPlannerProfiles.Option(option.id(), option.label(), option.engine(), false, option.maxRequests(),
                        option.maxInputTokens(), option.maxOutputTokens(), option.timeoutMs())).toList();
    }

    void checkEngine(RuntimeAgentConfigVersionEntity target, RuntimeAgentEntity agent, boolean saving) {
        var policies = AgentExecutionPolicies.parse(objectMapper, target.getConfigJson());
        String binding = null;
        if (policies.engineProfile() != null) {
            var owner = agent == null ? this.owner.apply(target.getAgentId()) : agent;
            if (engines == null) throw new IllegalArgumentException("AGENT_ENGINE_UNAVAILABLE");
            binding = engines.require(policies.engineProfile(), owner.getProjectCode(), owner.getKeySlug()).binding();
        }
        if (Objects.equals(binding, policies.binding())) return;
        if (!saving) throw new IllegalArgumentException("AGENT_ENGINE_BINDING_CHANGED");
        try {
            var config = (com.fasterxml.jackson.databind.node.ObjectNode) objectMapper.readTree(target.getConfigJson());
            if (binding == null) config.remove("engineBinding");
            else config.put("engineBinding", binding);
            target.setConfigJson(objectMapper.writeValueAsString(config));
        } catch (java.io.IOException ex) {
            throw new IllegalArgumentException("AGENT_ENGINE_INVALID");
        }
    }

    void verifyWorkflowPolicies(RuntimeAgentConfigVersionEntity target, boolean publishing) {
        var policies = AgentExecutionPolicies.parse(objectMapper, target.getConfigJson());
        if (policies.workflows().isEmpty()) return;
        var rows = tools.apply(target.getAgentId(), target.getId());
        for (var entry : policies.workflows().entrySet()) {
            var matches = rows.stream().filter(row -> entry.getKey().equals(row.getWorkflowId())).toList();
            if (matches.size() != 1 || (entry.getKey().equals(policies.required()) && !Boolean.TRUE.equals(matches.get(0).getEnabled())))
                throw new IllegalArgumentException("AGENT_WORKFLOW_POLICY_BINDING_INVALID");
            var row = matches.get(0);
            if (publishing && Boolean.TRUE.equals(row.getEnabled()) && entry.getValue().mode() == AgentExecutionPolicies.Mode.SMART) {
                var version = policyWorkflows.resolveOne(row.getWorkflowId(), row.getWorkflowVersionId()).version();
                com.enterprise.ai.runtime.execution.WorkflowSopPolicy.validate(version.getGraphSpecSnapshotJson());
            }
        }
    }

    void verifyPlanner(RuntimeAgentConfigVersionEntity target, RuntimeAgentEntity agent, boolean saving) {
        checkEngine(target, agent, saving);
        String id = AgentPlannerProfiles.selected(objectMapper, target.getConfigJson());
        if (id == null) return;
        var options = plannerChoices(agent == null ? owner.apply(target.getAgentId()) : agent);
        if (options.stream().filter(option -> id.equals(option.id())).count() != 1) {
            throw new IllegalArgumentException("AGENT_PLANNER_UNAVAILABLE");
        }
    }
}
