package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import org.springframework.http.ResponseEntity;

import java.util.Map;

/** Business capability classification and group resources through the console's project-authorized catalog facade. */
public interface McpPlatformCatalogResourcePort {
    ResponseEntity<?> call(PlatformAuthenticatedSession actor, String method, long projectId, String path,
                           Map<String, String> query, Object body);
}
