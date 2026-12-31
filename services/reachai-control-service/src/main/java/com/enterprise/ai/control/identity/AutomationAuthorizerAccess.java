package com.enterprise.ai.control.identity;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Scheduled work does not keep a login session alive. Resolve the current grants for its authorizer. */
@Component
@RequiredArgsConstructor
public class AutomationAuthorizerAccess {
    private final PlatformAuthorizationService authorization;
    private final PlatformUserMapper users;

    public boolean current(long id, String projectCode, String targetType) {
        var user = users.selectById(id);
        if (user == null || !"ACTIVE".equals(user.getStatus())) return false;
        String targetPermission = switch (targetType == null ? "" : targetType) {
            case "AGENT" -> PlatformPermissions.AGENT_READ;
            case "WORKFLOW" -> PlatformPermissions.WORKFLOW_READ;
            default -> null;
        };
        if (targetPermission == null) return false;
        var grants = authorization.resolvePermissionGrants(authorization.resolveRoleGrants(id));
        return grants.stream().anyMatch(g -> g.grantsResource(PlatformPermissions.AUTOMATION_WRITE, "PROJECT", null, projectCode))
                && grants.stream().anyMatch(g -> g.grantsResource(targetPermission, "PROJECT", null, projectCode));
    }
}
