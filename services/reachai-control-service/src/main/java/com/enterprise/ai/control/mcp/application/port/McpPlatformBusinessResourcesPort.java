package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import org.springframework.http.ResponseEntity;

import java.util.Map;

public interface McpPlatformBusinessResourcesPort {
    enum Operation { GET, CREATE, UPDATE, ASSIGN }

    ResponseEntity<?> invoke(PlatformAuthenticatedSession actor, String projectCode,
                             Operation operation, Map<String, Object> arguments);
}
