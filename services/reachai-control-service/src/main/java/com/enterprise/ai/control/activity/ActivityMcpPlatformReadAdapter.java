package com.enterprise.ai.control.activity;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.mcp.application.port.McpPlatformActivityReadPort;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
final class ActivityMcpPlatformReadAdapter implements McpPlatformActivityReadPort {
    private final ActivityConsoleController controller;
    private final PlatformDelegatedRequestScope scope;

    @Override
    public ResponseEntity<?> report(PlatformAuthenticatedSession actor, Integer days, String projectCode) {
        return scope.run(actor, request -> ResponseEntity.ok(controller.report(request, days, projectCode)));
    }

    @Override
    public ResponseEntity<?> setting(PlatformAuthenticatedSession actor, String projectCode) {
        return scope.run(actor, request -> ResponseEntity.ok(controller.setting(request, projectCode)));
    }

    @Override
    public ResponseEntity<?> insights(PlatformAuthenticatedSession actor, String projectCode) {
        return scope.run(actor, request -> ResponseEntity.ok(controller.insights(request, projectCode)));
    }
}
