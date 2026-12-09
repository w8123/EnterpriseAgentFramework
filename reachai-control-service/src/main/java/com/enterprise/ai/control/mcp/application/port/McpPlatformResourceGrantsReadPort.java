package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import org.springframework.http.ResponseEntity;

/** Read-only view of project resource alias grants (models, executors, knowledge bases) via console checks. */
public interface McpPlatformResourceGrantsReadPort {
    ResponseEntity<?> getProjectResourceGrants(PlatformAuthenticatedSession actor, String projectCode);
}
