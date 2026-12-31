package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.agent.graph.GraphSpecToolContract;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Editor hints contain no example employee data. Execution authority comes from the owner-verified snapshot. */
public record RuntimeWorkflowRehearsal(List<String> approvalIds, List<Tool> tools) {
    public record Tool(String nodeId, String qualifiedName, List<String> inputFields) {}
    public record Contract(String sideEffect, String bindingRevision) {}
    private static final ObjectMapper JSON = new ObjectMapper();

    public static RuntimeWorkflowRehearsal describe(String graphJson) {
        if (graphJson == null || graphJson.isBlank()) return null;
        GraphSpec graph;
        try {
            graph = JSON.readValue(graphJson, GraphSpec.class);
        } catch (Exception invalid) {
            throw new IllegalArgumentException("无法读取审批演练的流程结构", invalid);
        }
        if (graph == null || graph.getNodes() == null) return null;
        List<String> decisions = new ArrayList<>();
        List<Tool> tools = new ArrayList<>();
        for (GraphSpec.Node node : graph.getNodes()) {
            if (node == null) continue;
            String type = AgentGraphNodeType.normalize(node.getType());
            if ("HUMAN_APPROVAL".equals(type)) decisions.add(node.getId());
            if (!"TOOL".equals(type)) continue;
            List<String> fields = node.actionInputs().keySet().stream().sorted().toList();
            tools.add(new Tool(node.getId(), GraphSpecToolContract.resolve(node), fields));
        }
        return decisions.isEmpty() ? null : new RuntimeWorkflowRehearsal(List.copyOf(decisions), List.copyOf(tools));
    }
}
