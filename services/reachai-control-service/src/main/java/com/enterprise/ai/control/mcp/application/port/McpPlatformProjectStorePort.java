package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import org.springframework.http.ResponseEntity;

import java.util.Map;

/**
 * Port for read-only inspection and search of project-isolated entity stores ({@code ReachStore})
 * through Platform MCP connections.
 */
public interface McpPlatformProjectStorePort {

    enum Operation {
        NAMESPACES,
        SEARCH,
        GET
    }

    ResponseEntity<?> call(PlatformAuthenticatedSession actor,
                           Operation operation,
                           String projectCode,
                           Map<String, Object> arguments);
}
