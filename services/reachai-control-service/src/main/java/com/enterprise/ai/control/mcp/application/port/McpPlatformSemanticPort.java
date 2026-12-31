package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import org.springframework.http.ResponseEntity;

import java.util.Map;

public interface McpPlatformSemanticPort {
    ResponseEntity<?> get(PlatformAuthenticatedSession actor, String projectCode, Map<String, Object> query);
    ResponseEntity<?> upsert(PlatformAuthenticatedSession actor, String projectCode, Map<String, Object> input);
}
