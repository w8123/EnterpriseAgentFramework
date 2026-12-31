package com.enterprise.ai.control.identity;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.util.List;

import static com.enterprise.ai.control.identity.PlatformPermissions.*;

/** Re-resolve approver status and effective roles at dispatch, without reusing a login cookie. */
@Component
@RequiredArgsConstructor
public class BusinessWriteReviewAccess {
    private final PlatformAuthorizationService authorization;
    private final PlatformUserMapper users;

    /** null means both permissions are global; the empty list never grants any project. */
    public static List<String> projects(PlatformAuthenticatedSession actor) {
        if (actor.hasGlobalPermission(MCP_HUB_READ) && actor.hasGlobalPermission(MCP_WRITE_APPROVAL_MANAGE)) return null;
        return actor.permissionGrants().stream().filter(g -> "PROJECT".equalsIgnoreCase(g.scopeType()))
                .map(PlatformPermissionGrant::scopeValue).filter(v -> v != null && !v.isBlank()).map(String::trim)
                .distinct().filter(code -> actor.hasResourcePermission(MCP_HUB_READ, "PROJECT", null, code)
                        && actor.hasResourcePermission(MCP_WRITE_APPROVAL_MANAGE, "PROJECT", null, code)).toList();
    }

    public boolean current(long id, String code) {
        var user = users.selectById(id);
        if (user == null || !"ACTIVE".equals(user.getStatus())) return false;
        return permits(authorization.resolvePermissionGrants(authorization.resolveRoleGrants(id)), code);
    }

    public boolean permits(List<PlatformPermissionGrant> grants, String code) {
        return grants.stream().anyMatch(g -> g.grantsResource(MCP_HUB_READ, "PROJECT", null, code))
                && grants.stream().anyMatch(g -> g.grantsResource(MCP_WRITE_APPROVAL_MANAGE, "PROJECT", null, code));
    }
}
