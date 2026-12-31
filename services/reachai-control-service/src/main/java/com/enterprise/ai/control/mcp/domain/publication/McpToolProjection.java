package com.enterprise.ai.control.mcp.domain.publication;

import com.enterprise.ai.common.capability.InputDefaultPolicy;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.enterprise.ai.control.mcp.domain.McpDomainException;
import com.enterprise.ai.control.mcp.domain.McpDomainText;

import java.util.regex.Pattern;

/**
 * Frozen tool projection inside a publication revision: the contract external MCP
 * callers see in tools/list, plus the execution binding the protocol layer uses
 * at tools/call time. WORKFLOW projections pin the workflow version at publish
 * time so later edits never drift an already published revision.
 */
public record McpToolProjection(
        String name,
        String description,
        String inputSchemaJson,
        McpPublicationItemKind sourceKind,
        String sourceRef,
        Long workflowVersionId,
        String riskLevel,
        String capabilityContractHash,
        String minimumRiskLevel,
        Integer riskContractVersion,
        SdkWorkflowContract sdkWorkflow,
        @JsonInclude(JsonInclude.Include.NON_NULL) InputDefaultPolicy inputDefaults,
        @JsonInclude(JsonInclude.Include.NON_NULL) Long businessMethodAssetId) {

    public McpToolProjection(String name, String description, String inputSchemaJson,
            McpPublicationItemKind sourceKind, String sourceRef, Long workflowVersionId, String riskLevel,
            String capabilityContractHash, String minimumRiskLevel, Integer riskContractVersion,
            SdkWorkflowContract sdkWorkflow, InputDefaultPolicy inputDefaults) {
        this(name, description, inputSchemaJson, sourceKind, sourceRef, workflowVersionId, riskLevel,
                capabilityContractHash, minimumRiskLevel, riskContractVersion, sdkWorkflow, inputDefaults, null);
    }

    public McpToolProjection(String name, String description, String inputSchemaJson,
            McpPublicationItemKind sourceKind, String sourceRef, Long workflowVersionId, String riskLevel,
            String capabilityContractHash, String minimumRiskLevel, Integer riskContractVersion,
            SdkWorkflowContract sdkWorkflow) {
        this(name, description, inputSchemaJson, sourceKind, sourceRef, workflowVersionId, riskLevel,
                capabilityContractHash, minimumRiskLevel, riskContractVersion, sdkWorkflow, null);
    }

    public McpToolProjection withInputDefaults(InputDefaultPolicy policy) {
        return new McpToolProjection(name, description, inputSchemaJson, sourceKind, sourceRef, workflowVersionId,
                riskLevel, capabilityContractHash, minimumRiskLevel, riskContractVersion, sdkWorkflow, policy, businessMethodAssetId);
    }

    /** Source identity and schema digests from the same release as workflowVersionId. */
    public record SdkWorkflowContract(long projectId, String projectCode, String workflowCode,
                                      String inputContract, String outputContract) { }

    public McpToolProjection(String name, String description, String inputSchemaJson,
            McpPublicationItemKind sourceKind, String sourceRef, Long workflowVersionId, String riskLevel,
            String capabilityContractHash, String minimumRiskLevel, Integer riskContractVersion) {
        this(name, description, inputSchemaJson, sourceKind, sourceRef, workflowVersionId, riskLevel,
                capabilityContractHash, minimumRiskLevel, riskContractVersion, null);
    }

    private static final Pattern NAME_PATTERN = Pattern.compile("[a-zA-Z][a-zA-Z0-9_-]{0,127}");

    public McpToolProjection {
        name = McpDomainText.requireText(name, "tool name");
        if (!NAME_PATTERN.matcher(name).matches()) {
            throw new McpDomainException("MCP_TOOL_NAME_INVALID",
                    "tool name must use 1-128 letters, digits, underscores, or hyphens and start with a letter");
        }
        description = McpDomainText.optionalText(description);
        if (inputSchemaJson == null || inputSchemaJson.isBlank()) {
            throw new McpDomainException("MCP_TOOL_SCHEMA_REQUIRED",
                    "tool " + name + " requires a frozen input schema");
        }
        if (sourceKind == null) {
            throw new McpDomainException("MCP_REQUIRED_FIELD", "sourceKind is required");
        }
        sourceRef = McpDomainText.requireText(sourceRef, "sourceRef");
        riskLevel = McpDomainText.optionalText(riskLevel);
        minimumRiskLevel = McpDomainText.optionalText(minimumRiskLevel);
        if (riskContractVersion != null && riskContractVersion != 1) {
            throw new McpDomainException("MCP_TOOL_RISK_INVALID", "unsupported tool risk contract version");
        }
        if (riskContractVersion != null && !("READ".equals(minimumRiskLevel)
                || "WRITE".equals(minimumRiskLevel) || "IRREVERSIBLE".equals(minimumRiskLevel))) {
            throw new McpDomainException("MCP_TOOL_RISK_INVALID", "trusted tool risk floor is required");
        }
        if ("WRITE".equals(minimumRiskLevel) && !("WRITE".equals(riskLevel) || "IRREVERSIBLE".equals(riskLevel))
                || "IRREVERSIBLE".equals(minimumRiskLevel) && !"IRREVERSIBLE".equals(riskLevel)) {
            throw new McpDomainException("MCP_WORKFLOW_RISK_DOWNGRADE", "tool risk cannot be lower than its trusted source");
        }
        if (sourceKind == McpPublicationItemKind.WORKFLOW && workflowVersionId == null) {
            throw new McpDomainException("MCP_WORKFLOW_VERSION_REQUIRED",
                    "WORKFLOW projection " + name + " requires a pinned workflow version");
        }
    }

    public boolean hasTrustedRiskContract() {
        return Integer.valueOf(1).equals(riskContractVersion);
    }
}
