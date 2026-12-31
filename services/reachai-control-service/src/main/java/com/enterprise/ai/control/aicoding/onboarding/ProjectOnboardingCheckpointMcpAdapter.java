package com.enterprise.ai.control.aicoding.onboarding;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import com.enterprise.ai.control.mcp.application.port.McpPlatformOnboardingCheckpointPort;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/**
 * Bridges Platform MCP tools {@code reachai_onboarding_checkpoint},
 * {@code reachai_onboarding_checkpoint_report}, {@code reachai_onboarding_modules_select}
 * and {@code reachai_onboarding_await_decision}
 * to {@link ProjectOnboardingCheckpointService}.
 */
@Component
@RequiredArgsConstructor
class ProjectOnboardingCheckpointMcpAdapter implements McpPlatformOnboardingCheckpointPort {

    private final ProjectOnboardingCheckpointService checkpointService;

    @Override
    public ResponseEntity<?> readCheckpoint(ConnectionIdentity actor, String projectCode) {
        return ResponseEntity.ok(checkpointService.readForMcp(actor, projectCode));
    }

    @Override
    public ResponseEntity<?> reportCheckpoint(ConnectionIdentity actor, Map<String, Object> command) {
        try {
            return ResponseEntity.ok(checkpointService.reportFromMcp(actor, command));
        } catch (IllegalStateException conflict) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, conflict.getMessage(), conflict);
        }
    }

    @Override
    public ResponseEntity<?> selectModules(ConnectionIdentity actor, String projectCode, List<String> selectedModuleKeys,
                                            int expectedRevision) {
        return ResponseEntity.ok(checkpointService.selectModulesFromMcp(actor, projectCode, selectedModuleKeys, expectedRevision));
    }

    @Override
    public ResponseEntity<?> awaitDecision(ConnectionIdentity actor, String projectCode, int waitSeconds) {
        return ResponseEntity.ok(checkpointService.awaitDecisionFromMcp(actor, projectCode, waitSeconds));
    }
}
