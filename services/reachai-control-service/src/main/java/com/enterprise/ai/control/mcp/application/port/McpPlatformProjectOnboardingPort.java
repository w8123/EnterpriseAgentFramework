package com.enterprise.ai.control.mcp.application.port;

import com.enterprise.ai.control.identity.PlatformAiConnectionService.ConnectionIdentity;
import org.springframework.http.ResponseEntity;

public interface McpPlatformProjectOnboardingPort {
    java.util.List<String> EXECUTOR_PROVIDERS = java.util.List.of(
            "CODEX", "CLAUDE_CODE", "CURSOR", "TRAE", "WORKBUDDY", "GEMINI_CLI",
            "OPENCLAW", "HERMES_AGENT", "ANTIGRAVITY", "WINDSURF", "GITHUB_COPILOT", "OTHER");

    ResponseEntity<?> start(ConnectionIdentity actor, String projectCode, String sdkLanguage, String executorProvider, Boolean embedChat);
}
