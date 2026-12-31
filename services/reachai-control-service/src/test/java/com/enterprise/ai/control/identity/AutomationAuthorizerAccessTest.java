package com.enterprise.ai.control.identity;

import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AutomationAuthorizerAccessTest {
    @Test
    void requiresActiveAuthorizerAndLiveTargetAndAutomationGrantsInTheSameSystem() {
        var users = mock(PlatformUserMapper.class);
        var grants = mock(PlatformAuthorizationService.class);
        var access = new AutomationAuthorizerAccess(grants, users);
        var user = new PlatformUserEntity();
        user.setStatus("ACTIVE");
        when(users.selectById(7L)).thenReturn(user);
        var manage = new PlatformPermissionGrant("automation:write", "PROJECT", "sales");
        var target = new PlatformPermissionGrant("workflow:read", "PROJECT", "sales");
        when(grants.resolvePermissionGrants(any())).thenReturn(List.of(manage, target));
        assertTrue(access.current(7L, "sales", "WORKFLOW"));
        assertFalse(access.current(7L, "other", "WORKFLOW"));
        assertFalse(access.current(7L, "sales", "AGENT"));
        user.setStatus("DISABLED");
        assertFalse(access.current(7L, "sales", "WORKFLOW"));
        user.setStatus("ACTIVE");
        when(grants.resolvePermissionGrants(any())).thenReturn(List.of(target));
        assertFalse(access.current(7L, "sales", "WORKFLOW"));
    }
}
