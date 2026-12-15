package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import org.springframework.http.ResponseEntity;

import java.util.Map;

/**
 * Port for Prompt Registry management operations invoked through Platform MCP connections.
 */
public interface McpPlatformPromptRegistryPort {

    enum Operation {
        LIST,
        GET,
        VERSIONS,
        DIFF,
        RENDER,
        PUBLISH_VERSION,
        ASSIGN_LABEL
    }

    ResponseEntity<?> call(PlatformAuthenticatedSession actor,
                           Operation operation,
                           String projectCode,
                           String promptKey,
                           Map<String, Object> arguments);
}
