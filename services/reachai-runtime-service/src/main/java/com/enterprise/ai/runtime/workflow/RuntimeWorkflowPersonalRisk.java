package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Classify the actual published dependency chain. A SUB_WORKFLOW node alone says nothing about its sources. */
record RuntimeWorkflowPersonalRisk(boolean mounted, boolean readOnly) {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final RuntimeWorkflowPersonalRisk UNVERIFIED = new RuntimeWorkflowPersonalRisk(true, false);
    static final RuntimeWorkflowPersonalRisk NOT_APPLICABLE = new RuntimeWorkflowPersonalRisk(false, false);

    /** Retired local formulas remain usable. Any workflow carrying a business read must still be active. */
    RuntimeWorkflowPersonalRisk forVersion(String status) {
        return mounted && !"ACTIVE".equals(status) ? UNVERIFIED : this;
    }

    static RuntimeWorkflowPersonalRisk inspect(String graphJson, RuntimeWorkflowVersionMapper versions) {
        if (graphJson == null || graphJson.isBlank()) return NOT_APPLICABLE;
        try {
            return inspect(graphJson, versions, 0);
        } catch (java.io.IOException | IllegalArgumentException malformed) {
            return UNVERIFIED;
        }
    }

    private static RuntimeWorkflowPersonalRisk inspect(String raw, RuntimeWorkflowVersionMapper versions, int depth)
            throws java.io.IOException {
        GraphSpec graph = JSON.readValue(raw, GraphSpec.class);
        if (graph == null) return UNVERIFIED;
        boolean mounted = RuntimeBusinessWorkflowPolicy.mounted(graph);
        if (graph.getNodes() == null) return NOT_APPLICABLE;
        Map<Long, String> pins = new LinkedHashMap<>();
        boolean noPause = true;
        for (var node : graph.getNodes()) {
            if (node == null) return UNVERIFIED;
            if (!"SUB_WORKFLOW".equals(AgentGraphNodeType.normalize(node.getType()))) continue;
            var config = node.getConfig();
            if (config == null || depth >= 3) return UNVERIFIED;
            String id = Objects.toString(config.get("workflowId"), "").trim();
            String version = Objects.toString(config.get("versionId"), "").trim();
            if (id.isBlank() || !version.matches("[1-9][0-9]{0,17}")) return UNVERIFIED;
            String other = pins.put(Long.parseLong(version), id);
            if (other != null && !other.equals(id)) return UNVERIFIED;
            noPause &= !Boolean.parseBoolean(Objects.toString(config.get("allowPause")));
        }
        if (pins.isEmpty()) return new RuntimeWorkflowPersonalRisk(mounted, RuntimeBusinessWorkflowPolicy.readOnly(graph));

        // Personal delegation is bounded to Agent -> Workflow -> child Workflow. Inspect deeper
        // chains for ordinary local callers too, but never forward personal reads through them.
        boolean readOnly = depth == 0 && !mounted && noPause && RuntimeBusinessWorkflowPolicy.localParent(raw);
        for (var row : versions.selectBatchIds(java.util.List.copyOf(pins.keySet()))) {
            String expected = pins.remove(row.getId());
            if (expected == null || !expected.equals(row.getWorkflowId())) return UNVERIFIED;
            var child = RuntimePublishedWorkflowSnapshot.read(row);
            if (child.projectId() != null || child.projectCode() != null) return UNVERIFIED;
            var nested = inspect(child.graphSpecJson(), versions, depth + 1).forVersion(row.getStatus());
            mounted |= nested.mounted();
            readOnly &= nested.readOnly();
        }
        return pins.isEmpty() ? new RuntimeWorkflowPersonalRisk(mounted, readOnly) : UNVERIFIED;
    }

}
