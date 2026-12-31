package com.enterprise.ai.control.identity;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PlatformAuthorizationServiceTest {

    @Test
    void approvalOptionsRequireAnExplicitlyActiveUser() {
        var authorization = mock(PlatformRequestAuthorization.class);
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        var users = mock(PlatformUserMapper.class);
        var editor = new PlatformAuthenticatedSession(PlatformPrincipal.fromUser(user(7L)), "pls_7",
                LocalDateTime.now().plusHours(1), List.of(), List.of(PlatformPermissions.WORKFLOW_WRITE),
                List.of(new PlatformPermissionGrant(PlatformPermissions.WORKFLOW_WRITE, "PROJECT", "orders")));
        when(authorization.requireAuthenticated(request)).thenReturn(editor);
        var active = user(7L);
        active.setStatus("ACTIVE");
        active.setUsername("editor");
        var inactive = user(8L);
        inactive.setStatus("INACTIVE");
        var unknown = user(9L);
        unknown.setStatus(null);
        when(users.selectList(any())).thenReturn(List.of(unknown, inactive, active));

        var response = new WorkflowApproverOptionsController(authorization, users).approverOptions(request);
        var options = (List<?>) response.getBody().get("users");
        assertEquals(1, options.size());
        assertEquals("editor", ((java.util.Map<?, ?>) options.get(0)).get("username"));
    }

    @Test
    void businessUserReadPermissionDoesNotGrantManagement() {
        PlatformAuthorizationService service = new PlatformAuthorizationService(
                mock(PlatformUserRoleMapper.class),
                mock(PlatformRoleMapper.class),
                mock(PlatformRolePermissionMapper.class),
                mock(PlatformPermissionMapper.class));
        PlatformAuthenticatedSession authenticated = new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user(7L)),
                "pls_7",
                LocalDateTime.now().plusHours(1),
                List.of("BUSINESS_USER_READER"),
                List.of(PlatformPermissions.BUSINESS_USER_READ),
                List.of(new PlatformPermissionGrant(
                        PlatformPermissions.BUSINESS_USER_READ, "GLOBAL", "*")));

        assertTrue(authenticated.hasGlobalPermission(PlatformPermissions.BUSINESS_USER_READ));
        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> service.requireGlobalPermission(
                        authenticated, PlatformPermissions.BUSINESS_USER_MANAGE));

        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
    }

    @Test
    void incompleteOrUnknownGrantsCannotAcquireGlobalOrScopedAccess() {
        var users = mock(PlatformUserRoleMapper.class);
        var roles = mock(PlatformRoleMapper.class);
        var service = new PlatformAuthorizationService(users, roles,
                mock(PlatformRolePermissionMapper.class), mock(PlatformPermissionMapper.class));
        when(users.selectList(any())).thenReturn(List.of(grant(7L, 3L, null, "*"),
                grant(7L, 3L, "GLOBAL", null), grant(7L, 3L, "GLOBAL", "orders"),
                grant(7L, 3L, "UNKNOWN", "orders"), grant(7L, 3L, "PROJECT", "*"),
                grant(7L, 3L, "WORKSPACE", " "), grant(7L, 3L, "PROJECT", "orders")));
        when(roles.selectBatchIds(any())).thenReturn(List.of(role(3L, "DEVELOPER", "ACTIVE")));
        var grants = service.resolveRoleGrants(7L);
        assertEquals(1, grants.size());
        assertEquals("PROJECT", grants.get(0).scopeType());
        assertEquals("orders", grants.get(0).scopeValue());
    }

    @Test
    void resolvesDatabasePermissionsOnlyForActiveRolesAndGlobalScope() {
        PlatformUserRoleMapper userRoleMapper = mock(PlatformUserRoleMapper.class);
        PlatformRoleMapper roleMapper = mock(PlatformRoleMapper.class);
        PlatformRolePermissionMapper rolePermissionMapper = mock(PlatformRolePermissionMapper.class);
        PlatformPermissionMapper permissionMapper = mock(PlatformPermissionMapper.class);
        PlatformAuthorizationService service = new PlatformAuthorizationService(
                userRoleMapper, roleMapper, rolePermissionMapper, permissionMapper);
        PlatformUserEntity user = user(7L);
        PlatformLoginSessionEntity loginSession = session("pls_7", 7L);
        PlatformRoleEntity admin = role(3L, "PLATFORM_ADMIN", "ACTIVE");
        PlatformRoleEntity disabled = role(4L, "AUDITOR", "INACTIVE");
        PlatformRolePermissionEntity binding = new PlatformRolePermissionEntity();
        binding.setRoleId(3L);
        binding.setPermissionId(9L);
        PlatformPermissionEntity permission = new PlatformPermissionEntity();
        permission.setId(9L);
        permission.setPermissionCode("platform:admin");

        when(userRoleMapper.selectList(any())).thenReturn(List.of(
                grant(7L, 3L, "GLOBAL", "*"),
                grant(7L, 4L, "GLOBAL", "*")));
        when(roleMapper.selectBatchIds(any())).thenReturn(List.of(admin, disabled));
        when(rolePermissionMapper.selectList(any())).thenReturn(List.of(binding));
        when(permissionMapper.selectBatchIds(any())).thenReturn(List.of(permission));

        PlatformAuthenticatedSession authenticated = service.authenticatedSession(user, loginSession);

        assertEquals(List.of("PLATFORM_ADMIN"), authenticated.roles());
        assertEquals(List.of("platform:admin"), authenticated.permissions());
        assertTrue(authenticated.hasGlobalPermission("platform:admin"));
    }

    @Test
    void independentRoleIsCappedAtSupportedActionsEvenWithStalePermissionBindings() {
        var users = mock(PlatformUserRoleMapper.class);
        var roles = mock(PlatformRoleMapper.class);
        var bindings = mock(PlatformRolePermissionMapper.class);
        var permissions = mock(PlatformPermissionMapper.class);
        var service = new PlatformAuthorizationService(users,roles,bindings,permissions);
        var role = role(3L,"AUTHOR","ACTIVE");
        role.setRoleKind("CUSTOM");
        when(users.selectList(any())).thenReturn(List.of(grant(7L,3L,"INDEPENDENT","*")));
        when(roles.selectBatchIds(any())).thenReturn(List.of(role));
        var supported = new PlatformRolePermissionEntity();
        supported.setRoleId(3L); supported.setPermissionId(1L);
        var unsupported = new PlatformRolePermissionEntity();
        unsupported.setRoleId(3L); unsupported.setPermissionId(2L);
        when(bindings.selectList(any())).thenReturn(List.of(supported,unsupported));
        var scoped = new PlatformPermissionEntity();
        scoped.setId(1L); scoped.setPermissionCode(PlatformPermissions.AGENT_WRITE);
        var admin = new PlatformPermissionEntity();
        admin.setId(2L); admin.setPermissionCode("*");
        when(permissions.selectBatchIds(any())).thenReturn(List.of(scoped,admin));
        var author = service.authenticatedSession(user(7L),session("pls",7L));
        assertEquals(List.of(PlatformPermissions.AGENT_WRITE),author.permissions());
        assertFalse(author.hasGlobalPermission(PlatformPermissions.AGENT_WRITE));
        assertFalse(author.hasResourcePermission(PlatformPermissions.AGENT_WRITE,"PROJECT",null,"erp"));
        role.setRoleKind("SYSTEM");
        assertTrue(service.authenticatedSession(user(7L),session("pls",7L)).permissions().isEmpty());
    }

    @Test
    void projectScopedPermissionCannotElevateToPlatformAdministration() {
        PlatformUserRoleMapper userRoleMapper = mock(PlatformUserRoleMapper.class);
        PlatformRoleMapper roleMapper = mock(PlatformRoleMapper.class);
        PlatformRolePermissionMapper rolePermissionMapper = mock(PlatformRolePermissionMapper.class);
        PlatformPermissionMapper permissionMapper = mock(PlatformPermissionMapper.class);
        PlatformAuthorizationService service = new PlatformAuthorizationService(
                userRoleMapper, roleMapper, rolePermissionMapper, permissionMapper);
        PlatformRoleEntity admin = role(3L, "PLATFORM_ADMIN", "ACTIVE");
        PlatformRolePermissionEntity binding = new PlatformRolePermissionEntity();
        binding.setRoleId(3L);
        binding.setPermissionId(9L);
        PlatformPermissionEntity permission = new PlatformPermissionEntity();
        permission.setId(9L);
        permission.setPermissionCode("platform:admin");
        when(userRoleMapper.selectList(any())).thenReturn(List.of(grant(7L, 3L, "PROJECT", "demo")));
        when(roleMapper.selectBatchIds(any())).thenReturn(List.of(admin));
        when(rolePermissionMapper.selectList(any())).thenReturn(List.of(binding));
        when(permissionMapper.selectBatchIds(any())).thenReturn(List.of(permission));

        PlatformAuthenticatedSession authenticated = service.authenticatedSession(user(7L), session("pls_7", 7L));
        assertThrows(ResponseStatusException.class, () -> service.requirePermission(authenticated, "platform:admin"));
        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> service.requireGlobalPermission(authenticated, "platform:admin"));

        assertFalse(authenticated.hasGlobalPermission("platform:admin"));
        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
    }

    @Test
    void resourcePermissionHonorsWorkspaceProjectHierarchyAndKeepsSharedGlobal() {
        PlatformAuthenticatedSession authenticated = new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user(7L)),
                "pls_7",
                LocalDateTime.now().plusHours(1),
                List.of("PROJECT_OWNER"),
                List.of("platform:read", "platform:write"),
                List.of(
                        new PlatformPermissionGrant("platform:read", "WORKSPACE", "workspace-a"),
                        new PlatformPermissionGrant("platform:write", "PROJECT", "orders")));

        assertTrue(authenticated.hasResourcePermission(
                "platform:read", "WORKSPACE", "workspace-a", null));
        assertTrue(authenticated.hasResourcePermission(
                "platform:read", "PROJECT", "workspace-a", "billing"));
        assertTrue(authenticated.hasResourcePermission(
                "platform:write", "PROJECT", "workspace-a", "orders"));
        assertFalse(authenticated.hasResourcePermission(
                "platform:write", "PROJECT", "workspace-a", "billing"));
        assertFalse(authenticated.hasResourcePermission(
                "platform:read", "SHARED", "workspace-a", null));
    }

    private PlatformUserEntity user(Long id) {
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(id);
        user.setStatus("ACTIVE");
        return user;
    }

    private PlatformLoginSessionEntity session(String sessionId, Long userId) {
        PlatformLoginSessionEntity session = new PlatformLoginSessionEntity();
        session.setSessionId(sessionId);
        session.setUserId(userId);
        session.setExpiresAt(LocalDateTime.now().plusHours(1));
        return session;
    }

    private PlatformRoleEntity role(Long id, String code, String status) {
        PlatformRoleEntity role = new PlatformRoleEntity();
        role.setId(id);
        role.setRoleCode(code);
        role.setStatus(status);
        return role;
    }

    private PlatformUserRoleEntity grant(Long userId, Long roleId, String scopeType, String scopeValue) {
        PlatformUserRoleEntity grant = new PlatformUserRoleEntity();
        grant.setUserId(userId);
        grant.setRoleId(roleId);
        grant.setScopeType(scopeType);
        grant.setScopeValue(scopeValue);
        return grant;
    }
}
