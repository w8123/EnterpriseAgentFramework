package com.enterprise.ai.control.mcp.application.protocol;

import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;

import java.util.List;
import java.util.Map;

/** Expectations supplied by a typed client. Only authenticated publication snapshots supply candidates. */
public record McpWorkflowBinding(String projectCode, String workflowCode, String inputContract, String outputContract,
                                 String name) {
    public static final String METHOD = "reachai/workflows/call";

    public static McpWorkflowBinding from(Map<String, Object> params) {
        String input = required(params, "inputContract");
        String output = required(params, "outputContract");
        if (!input.matches("[A-Za-z0-9_-]{43}") || !output.matches("[A-Za-z0-9_-]{43}")) throw invalid();
        return new McpWorkflowBinding(optional(params, "projectCode"), required(params, "workflowCode"),
                input, output, optional(params, "name"));
    }

    public boolean matches(String exposedName, McpToolProjection tool, Long ownerId, String ownerCode) {
        var contract = tool.sdkWorkflow();
        return tool.hasTrustedRiskContract() && tool.sourceKind() == McpPublicationItemKind.WORKFLOW
                && contract != null && (name == null || name.equals(exposedName))
                && ownerCode.equals(contract.projectCode()) && (ownerId == null || ownerId == contract.projectId())
                && (projectCode == null || projectCode.equals(ownerCode))
                && workflowCode.equals(contract.workflowCode()) && inputContract.equals(contract.inputContract())
                && outputContract.equals(contract.outputContract());
    }

    public static <T> T unique(List<T> matches) {
        if (matches.isEmpty()) throw new McpDomainException("MCP_WORKFLOW_BINDING_NOT_FOUND",
                "No authorized publication matches the SDK Workflow and its contract");
        if (matches.size() > 1) throw new McpDomainException("MCP_WORKFLOW_BINDING_AMBIGUOUS",
                "Multiple publications match the SDK Workflow; specify the published name");
        return matches.get(0);
    }

    private static String optional(Map<String, Object> params, String key) {
        return params.containsKey(key) ? required(params, key) : null;
    }

    private static String required(Map<String, Object> params, String key) {
        if (!(params.get(key) instanceof String value) || value.isBlank()) throw invalid();
        return value;
    }

    private static McpDomainException invalid() {
        return new McpDomainException("MCP_WORKFLOW_BINDING_INVALID", "Invalid typed Workflow binding");
    }
}
