package com.enterprise.ai.control.resources;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.mcp.application.port.McpPlatformResourceGrantsReadPort;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
final class ProjectResourceGrantsMcpAdapter implements McpPlatformResourceGrantsReadPort {
    private final ProjectResourceGrantsAdminController controller;
    private final PlatformDelegatedRequestScope scope;

    @Override
    public ResponseEntity<?> getProjectResourceGrants(PlatformAuthenticatedSession actor, String projectCode) {
        return scope.run(actor, request -> {
            ResponseEntity<ApiResult<ProjectResourceGrantsAdminController.GrantView>> response =
                    controller.get(request, projectCode);
            if (response == null || !response.getStatusCode().is2xxSuccessful()) {
                return response == null ? ResponseEntity.status(502).build() : response;
            }
            ApiResult<ProjectResourceGrantsAdminController.GrantView> body = response.getBody();
            return ResponseEntity.ok(body == null ? null : body.getData());
        });
    }
}
