package com.enterprise.ai.runtime.workflow.proposal;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.fasterxml.jackson.annotation.JsonCreator;

import java.util.List;
import java.util.Map;

public record RuntimeWorkflowProposalEditRequest(
        String workflowId,
        String workflowName,
        String instruction,
        String projectCode,
        String workflowKind,
        String modelInstanceId,
        Map<String, Object> currentCanvas,
        GraphSpec currentGraphSpec,
        List<String> selectedNodeIds,
        List<String> selectedEdgeIds,
        List<RuntimeWorkflowProposalResourceView> tools,
        List<RuntimeWorkflowProposalResourceView> capabilities,
        List<RuntimeWorkflowProposalResourceView> knowledgeBases,
        List<RuntimeWorkflowProposalResourceView> pageActions) {

    @JsonCreator
    public RuntimeWorkflowProposalEditRequest {
    }

    public RuntimeWorkflowProposalEditRequest(
            String workflowId,
            String workflowName,
            String instruction,
            String projectCode,
            String workflowKind,
            String modelInstanceId,
            Map<String, Object> currentCanvas,
            GraphSpec currentGraphSpec,
            List<String> selectedNodeIds,
            List<String> selectedEdgeIds,
            List<RuntimeWorkflowProposalResourceView> tools,
            List<RuntimeWorkflowProposalResourceView> capabilities,
            List<RuntimeWorkflowProposalResourceView> knowledgeBases) {
        this(workflowId, workflowName, instruction, projectCode, workflowKind, modelInstanceId,
                currentCanvas, currentGraphSpec, selectedNodeIds, selectedEdgeIds,
                tools, capabilities, knowledgeBases, List.of());
    }
}
