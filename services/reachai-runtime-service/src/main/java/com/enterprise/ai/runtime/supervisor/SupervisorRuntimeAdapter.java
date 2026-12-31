package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionEventSink;
import com.enterprise.ai.runtime.execution.TrustedPersonalMemoryContext;
import com.enterprise.ai.runtime.execution.EmbedPageContext;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentSkillBindingSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeResolvedWorkflowTarget;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.interaction.a2ui.AgentUiTurn;
import java.util.List;
import java.util.Map;

/** Supervisor orchestration contract implemented by the configured planning runtime. */
public interface SupervisorRuntimeAdapter {

    SupervisorResult execute(SupervisorRequest request);

    /** Resolve the stable identity used by the input continuation before consuming a selection. */
    default SupervisorRuntimeAdapter forInteractiveProfile(RuntimeAgentView agent,
            com.enterprise.ai.runtime.agent.AgentExecutionPolicies policy) { return this; }

    /** Server profile fingerprint. Built-in engines without an external profile leave it unset. */
    default String interactiveBinding() { return null; }
    /** Stable identity for pinned input continuations. Null disables interactive turns. */
    default String interactiveEngine() { return null; }

    /** Read planners may use validated parameters at dispatch, never automatic context or write tools. */
    default boolean readOnlyPlanner() { return false; }

    /**
     * Continues a Supervisor run after a Workflow interaction completes.
     * Must not re-plan from the original user intent or re-execute completed Workflow tools.
     */
    default SupervisorResult continueAfterWorkflowInteraction(Map<String, Object> continuation,
                                                              Map<String, Object> workflowResult,
                                                              SupervisorRequest request) {
        throw new UnsupportedOperationException("Supervisor continuation is not supported by this adapter");
    }

    record SupervisorRequest(RuntimeAgentView agent,
                             RuntimeAgentConfigSnapshot config,
                             List<RuntimeAgentWorkflowToolSnapshot> workflowTools,
                             Map<String, Object> input,
                             PolicyApprovalGrant approvalGrant,
                             RuntimeAgentExecutionEventSink eventSink,
                             RuntimeAgentExecutionCancellation cancellation,
                             WorkflowExecutionIdentity identity,
                             List<RuntimeResolvedWorkflowTarget> resolvedTargets,
                             TrustedPersonalMemoryContext personalMemory,
                             List<RuntimeAgentSkillBindingSnapshot> skills,
                             List<RemoteAgentBinding> remoteAgents,
                             RuntimeEvalExecutionContext evalContext,
                             EmbedPageContext page,
                             AgentUiTurn ui,
                             RuntimeMemoryAccess.Grant memoryGrant) {
        public SupervisorRequest {
            workflowTools = workflowTools == null ? List.of() : List.copyOf(workflowTools);
            eventSink = eventSink == null ? RuntimeAgentExecutionEventSink.NOOP : eventSink;
            cancellation = cancellation == null ? RuntimeAgentExecutionCancellation.NOOP : cancellation;
            resolvedTargets = resolvedTargets == null ? List.of() : List.copyOf(resolvedTargets);
            skills = skills == null ? List.of() : List.copyOf(skills);
            remoteAgents = remoteAgents == null ? List.of() : List.copyOf(remoteAgents);
            page = page == null ? EmbedPageContext.EMPTY : page;
            evalContext = evalContext == null ? RuntimeEvalExecutionContext.none() : evalContext;
            memoryGrant = memoryGrant == null ? RuntimeMemoryAccess.Grant.NONE : memoryGrant.restrict(config, identity,
                    evalContext.isEvaluation() || approvalGrant != null || ui != null && ui.query() != null);
            personalMemory = !memoryGrant.read() || personalMemory == null || agent == null
                    ? TrustedPersonalMemoryContext.empty() : personalMemory.forProject(agent.projectCode());
        }

        /** Replace turn input while retaining the published bindings and trusted execution context. */
        public SupervisorRequest withInput(Map<String, Object> nextInput) {
            return new SupervisorRequest(agent, config, workflowTools, nextInput, approvalGrant, eventSink,
                    cancellation, identity, resolvedTargets, personalMemory, skills, remoteAgents, evalContext, page, ui, memoryGrant);
        }
    }

    /** Immutable execution snapshot; Supervisor never receives the A2A persistence entity. */
    static List<RemoteAgentBinding> remoteAgentSnapshots(
            com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContext context) {
        if (context == null || context.remoteAgents() == null || context.remoteAgents().isEmpty()) {
            return List.of();
        }
        return context.remoteAgents().stream()
                .filter(java.util.Objects::nonNull)
                .map(binding -> new SupervisorRuntimeAdapter.RemoteAgentBinding(
                        binding.getId(),
                        binding.getPrincipalId(),
                        binding.getRemoteAgentId(),
                        binding.getRemoteAgentRevisionId(),
                        binding.getRemoteAgentKeySnapshot(),
                        binding.getToolName(),
                        binding.getDescriptionSnapshot(),
                        binding.getAllowedSkillIdsJson(),
                        binding.getOutputModesJson(),
                        binding.getRiskLevel(),
                        binding.getPermissionKey(),
                        binding.getEnabled()))
                .toList();
    }

    record RemoteAgentBinding(Long id,
                              Long principalId,
                              Long remoteAgentId,
                              Long remoteAgentRevisionId,
                              String remoteAgentKeySnapshot,
                              String toolName,
                              String descriptionSnapshot,
                              String allowedSkillIdsJson,
                              String outputModesJson,
                              String riskLevel,
                              String permissionKey,
                              Boolean enabled) {

        public Long getId() { return id; }
        public Long getPrincipalId() { return principalId; }
        public Long getRemoteAgentId() { return remoteAgentId; }
        public Long getRemoteAgentRevisionId() { return remoteAgentRevisionId; }
        public String getRemoteAgentKeySnapshot() { return remoteAgentKeySnapshot; }
        public String getToolName() { return toolName; }
        public String getDescriptionSnapshot() { return descriptionSnapshot; }
        public String getAllowedSkillIdsJson() { return allowedSkillIdsJson; }
        public String getOutputModesJson() { return outputModesJson; }
        public String getRiskLevel() { return riskLevel; }
        public String getPermissionKey() { return permissionKey; }
        public Boolean getEnabled() { return enabled; }
    }

    record SupervisorResult(boolean success,
                            String code,
                            String answer,
                            String traceId,
                            List<Map<String, Object>> steps,
                            Map<String, Object> metadata,
                            Object uiRequest) {
    }
}
