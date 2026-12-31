package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.BusinessReadBinding;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;

/** Personal reads must not be forwarded to outbound nodes or persisted in resumable runs. */
public final class RuntimeBusinessWorkflowPolicy {
    private RuntimeBusinessWorkflowPolicy() {}
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> LOCAL = Set.of("USER_INPUT", "ANSWER", "IF_ELSE", "VARIABLE_ASSIGN",
            "VARIABLE_AGGREGATOR", "TEMPLATE", "PARALLEL", "LOOP", "LIST_OPERATOR");

    public static boolean mounted(String graphJson) {
        var graph = parse(graphJson);
        return mounted(graph) || graph.getNodes() != null && graph.getNodes().stream().anyMatch(n ->
                n != null && "SUB_WORKFLOW".equals(AgentGraphNodeType.normalize(n.getType())));
    }

    public static boolean mounted(GraphSpec graph) {
        return graph != null && graph.getNodes() != null && graph.getNodes().stream().anyMatch(BusinessReadBinding::present);
    }

    public static boolean readOnly(String graphJson) {
        return readOnly(parse(graphJson));
    }

    public static boolean readOnly(GraphSpec graph) {
        return graph != null && graph.getNodes() != null && !graph.getNodes().isEmpty()
                && graph.getNodes().stream().allMatch(node -> node != null && (BusinessReadBinding.present(node)
                ? "TOOL".equals(AgentGraphNodeType.normalize(node.getType()))
                : LOCAL.contains(AgentGraphNodeType.normalize(node.getType()))));
    }

    static boolean localParent(String graphJson) {
        var graph = parse(graphJson);
        return graph.getNodes() != null && graph.getNodes().stream().allMatch(n -> n != null
                && (LOCAL.contains(AgentGraphNodeType.normalize(n.getType())) || "SUB_WORKFLOW".equals(n.getType())));
    }

    private static GraphSpec parse(String graphJson) {
        try { return JSON.readValue(graphJson, GraphSpec.class); }
        catch (Exception e) { throw new IllegalArgumentException("无法核验流程来源",e); }
    }
}
