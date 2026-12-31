package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

/**
 * Port for reading, reporting, and awaiting developer decisions on a project's lightweight
 * onboarding checkpoint from Platform MCP tools.
 */
public interface McpPlatformOnboardingCheckpointPort {

    int MAX_OPERATIONS_PER_MODULE = 2_000;
    int MAX_OPERATIONS_PER_PROJECT = 8_000;

    ResponseEntity<?> readCheckpoint(ConnectionIdentity actor, String projectCode);

    ResponseEntity<?> reportCheckpoint(ConnectionIdentity actor, Map<String, Object> command);

    ResponseEntity<?> selectModules(ConnectionIdentity actor, String projectCode, List<String> selectedModuleKeys,
                                    int expectedRevision);

    ResponseEntity<?> awaitDecision(ConnectionIdentity actor, String projectCode, int waitSeconds);
}
