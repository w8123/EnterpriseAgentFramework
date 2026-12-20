package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import org.springframework.http.ResponseEntity;

import java.util.Map;

/**
 * Port for reading, reporting, and awaiting developer decisions on a project's lightweight
 * onboarding checkpoint from Platform MCP tools.
 */
public interface McpPlatformOnboardingCheckpointPort {

    ResponseEntity<?> readCheckpoint(ConnectionIdentity actor, String projectCode);

    ResponseEntity<?> reportCheckpoint(ConnectionIdentity actor, Map<String, Object> command);

    ResponseEntity<?> awaitDecision(ConnectionIdentity actor, String projectCode, int waitSeconds);
}
