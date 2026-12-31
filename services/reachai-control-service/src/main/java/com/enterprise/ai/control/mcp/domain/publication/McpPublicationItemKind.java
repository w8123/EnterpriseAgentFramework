package com.enterprise.ai.control.mcp.domain.publication;

import com.enterprise.ai.control.mcp.domain.McpDomainText;

/** Source of a publication item: a Capability business method, an accepted HTTP API, or a published Workflow. */
public enum McpPublicationItemKind {
    CAPABILITY,
    HTTP_API,
    WORKFLOW;

    public static McpPublicationItemKind parse(String value) {
        return McpDomainText.parseEnum(McpPublicationItemKind.class, value, "sourceKind");
    }
}
