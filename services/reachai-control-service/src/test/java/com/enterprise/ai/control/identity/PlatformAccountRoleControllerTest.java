package com.enterprise.ai.control.identity;

import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlatformAccountRoleControllerTest {

    @BeforeAll
    static void initializeMyBatisMetadata() {
        initialize("platform-account-user", PlatformUserEntity.class);
        initialize("platform-account-role", PlatformRoleEntity.class);
        initialize("platform-account-user-role", PlatformUserRoleEntity.class);
        initialize("platform-account-permission", PlatformPermissionEntity.class);
        initialize("platform-account-role-permission", PlatformRolePermissionEntity.class);
        initialize("platform-account-login-session", PlatformLoginSessionEntity.class);
        initialize("platform-account-audit", PlatformAuthAuditEventEntity.class);
    }

    @Test
    void createsLocalAccountWithStrongPasswordAndNoImplicitPrivilege() {
        Fixture fixture = fixture();
        when(fixture.passwordEncoder.encode("LongEnough123")).thenReturn("encoded-password");
        when(fixture.userRoleMapper.selectList(any())).thenReturn(List.of());
        when(fixture.sessionMapper.selectCount(any())).thenReturn(0L);
        doAnswer(invocation -> {
            PlatformUserEntity user = invocation.getArgument(0);
            user.setId(11L);
            return 1;
        }).when(fixture.userMapper).insert(any());

        var response = fixture.controller.createUser(
                new MockHttpServletRequest(),
                new PlatformAccountRoleController.AccountUserCreateCommand(
                        "Zhang.San", "张三", "zhang.san@example.com", null,
                        "LongEnough123", "ACTIVE", List.of(), null, null, null, null));

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertNotNull(response.getBody());
        assertEquals("zhang.san", response.getBody().username());
        assertTrue(response.getBody().grants().isEmpty());
        ArgumentCaptor<PlatformUserEntity> userCaptor = ArgumentCaptor.forClass(PlatformUserEntity.class);
        verify(fixture.userMapper).insert(userCaptor.capture());
        assertEquals("encoded-password", userCaptor.getValue().getPasswordHash());
        verify(fixture.auditService).record(
                any(), eq("PLATFORM_ACCOUNT_CREATED"), eq("PLATFORM_USER"), eq("11"), any());

        ResponseStatusException weakPassword = assertThrows(
                ResponseStatusException.class,
                () -> fixture.controller.createUser(
                        new MockHttpServletRequest(),
                        new PlatformAccountRoleController.AccountUserCreateCommand(
                                "weak.user", "Weak", null, null, "short", "ACTIVE", List.of(), null, null, null, null)));
        assertEquals(HttpStatus.BAD_REQUEST, weakPassword.getStatusCode());
    }

    @Test
    void listsAccountsWithBatchedGrantAndSessionQueries() {
        Fixture fixture = fixture();
        PlatformUserEntity first = user(7L, "designer");
        PlatformUserEntity second = user(8L, "operator");
        PlatformRoleEntity designerRole = role(2L, "DEVELOPER", "SYSTEM");
        PlatformUserRoleEntity grant = userRole(7L, 2L, "PROJECT", "PROJECT_A");
        PlatformLoginSessionEntity session = new PlatformLoginSessionEntity();
        session.setUserId(7L);
        session.setSessionId("pls_designer");
        session.setExpiresAt(LocalDateTime.now().plusHours(1));
        when(fixture.userMapper.selectList(any())).thenReturn(List.of(first, second));
        when(fixture.userRoleMapper.selectList(any())).thenReturn(List.of(grant));
        when(fixture.roleMapper.selectBatchIds(any())).thenReturn(List.of(designerRole));
        when(fixture.sessionMapper.selectList(any())).thenReturn(List.of(session));

        when(fixture.directory.revision()).thenReturn("12");
        var response = fixture.controller.listUsers(new MockHttpServletRequest());
        assertEquals("12", response.getHeaders().getFirst("X-ReachAI-Directory-Revision"));
        var order = org.mockito.Mockito.inOrder(fixture.directory, fixture.userMapper);
        order.verify(fixture.directory).revision();
        order.verify(fixture.userMapper).selectList(any());

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(2, response.getBody().size());
        assertEquals(1L, response.getBody().get(0).activeSessionCount());
        assertEquals("DEVELOPER", response.getBody().get(0).grants().get(0).roleCode());
        assertEquals(0L, response.getBody().get(1).activeSessionCount());
        verify(fixture.userRoleMapper, times(1)).selectList(any());
        verify(fixture.sessionMapper, times(1)).selectList(any());
    }

    @Test
    void createsCustomRoleAndRejectsAdministratorOnlyPermissions() {
        Fixture fixture = fixture();
        PlatformPermissionEntity workflowRead = permission(5L, "workflow:read");
        when(fixture.permissionMapper.selectBatchIds(any())).thenReturn(List.of(workflowRead));
        when(fixture.rolePermissionMapper.selectList(any())).thenReturn(List.of(rolePermission(21L, 5L)));
        when(fixture.userRoleMapper.selectList(any())).thenReturn(List.of());
        doAnswer(invocation -> {
            PlatformRoleEntity role = invocation.getArgument(0);
            role.setId(21L);
            return 1;
        }).when(fixture.roleMapper).insert(any());

        var response = fixture.controller.createRole(
                new MockHttpServletRequest(),
                new PlatformAccountRoleController.RoleCreateCommand(
                        "knowledge_editor", "知识维护员", "维护项目知识", "ACTIVE", List.of(5L)));

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertEquals("KNOWLEDGE_EDITOR", response.getBody().roleCode());
        assertEquals("CUSTOM", response.getBody().roleKind());
        assertEquals(List.of("workflow:read"), response.getBody().permissionCodes());
        ArgumentCaptor<PlatformRoleEntity> roleCaptor = ArgumentCaptor.forClass(PlatformRoleEntity.class);
        verify(fixture.roleMapper).insert(roleCaptor.capture());
        assertEquals("CUSTOM", roleCaptor.getValue().getRoleKind());
        verify(fixture.rolePermissionMapper).insert(any());

        PlatformPermissionEntity platformAdmin = permission(9L, PlatformPermissions.PLATFORM_ADMIN);
        when(fixture.permissionMapper.selectBatchIds(any())).thenReturn(List.of(platformAdmin));
        ResponseStatusException reserved = assertThrows(
                ResponseStatusException.class,
                () -> fixture.controller.createRole(
                        new MockHttpServletRequest(),
                        new PlatformAccountRoleController.RoleCreateCommand(
                                "unsafe_admin", "Unsafe", null, "ACTIVE", List.of(9L))));
        assertEquals(HttpStatus.CONFLICT, reserved.getStatusCode());
    }

    @Test
    void unknownPermissionsCannotBeAddedOrCopiedAndDoNotReplaceExistingGrants() {
        Fixture f = fixture();
        when(f.permissionMapper.selectBatchIds(any())).thenReturn(List.of(permission(5L, "workflow:read")));
        when(f.roleMapper.selectById(21L)).thenReturn(role(21L, "CUSTOM_ROLE", "CUSTOM"));
        when(f.rolePermissionMapper.selectList(any())).thenReturn(List.of(rolePermission(21L, 5L)));
        var request = new MockHttpServletRequest();
        var ids = List.of(5L, 9L);
        var copy = new PlatformAccountRoleController.RoleCreateCommand("copied_role", "复制", null, "ACTIVE", ids);
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> f.controller.createRole(request, copy)).getStatusCode());
        var add = new PlatformAccountRoleController.RoleUpdateCommand("角色", null, "ACTIVE", ids, false);
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> f.controller.updateRole(request, 21L, add)).getStatusCode());
        verify(f.rolePermissionMapper, never()).delete(any());
        verify(f.rolePermissionMapper, never()).insert(any());
    }

    @Test
    void independentScopeRequiresACustomRoleWithOnlyResourceActions() {
        Fixture f = fixture();
        var actor = grantRequest();
        var target = user(7L,"author");
        var author = role(21L,"APP_AUTHOR","CUSTOM");
        var requested = new PlatformAccountRoleController.RoleGrantCommand(21L,"INDEPENDENT","*");
        when(f.userMapper.selectById(7L)).thenReturn(target);
        when(f.roleMapper.selectBatchIds(any())).thenReturn(List.of(author));
        when(f.roleMapper.selectOne(any())).thenReturn(role(1L,"PLATFORM_ADMIN","SYSTEM"));
        when(f.rolePermissionMapper.selectList(any())).thenReturn(List.of(rolePermission(21L,9L)));
        when(f.permissionMapper.selectBatchIds(any())).thenReturn(List.of(permission(9L,PlatformPermissions.AGENT_WRITE)));
        assertEquals(HttpStatus.OK,f.controller.saveUserGrants(actor,7L,List.of(requested)).getStatusCode());
        verify(f.directory).lock("12");
        var inserted = ArgumentCaptor.forClass(PlatformUserRoleEntity.class);
        verify(f.userRoleMapper).insert(inserted.capture());
        assertEquals("INDEPENDENT",inserted.getValue().getScopeType());
        assertEquals("*",inserted.getValue().getScopeValue());
        assertThrows(ResponseStatusException.class,() -> f.controller.saveUserGrants(actor,7L,List.of(
                new PlatformAccountRoleController.RoleGrantCommand(21L,"INDEPENDENT","erp"))));
        when(f.roleMapper.selectBatchIds(any())).thenReturn(List.of(role(21L,"DEVELOPER","SYSTEM")));
        assertThrows(ResponseStatusException.class,() -> f.controller.saveUserGrants(actor,7L,List.of(requested)));
        when(f.roleMapper.selectBatchIds(any())).thenReturn(List.of(author));
        when(f.permissionMapper.selectBatchIds(any())).thenReturn(List.of(permission(9L,PlatformPermissions.PLATFORM_WRITE)));
        assertThrows(ResponseStatusException.class,() -> f.controller.saveUserGrants(actor,7L,List.of(requested)));
        when(f.roleMapper.selectById(21L)).thenReturn(author);
        when(f.userRoleMapper.selectCount(any())).thenReturn(1L);
        assertThrows(ResponseStatusException.class,() -> f.controller.updateRole(actor,21L,
                new PlatformAccountRoleController.RoleUpdateCommand("新增平台权限",null,"ACTIVE",List.of(9L),false)));
    }

    @Test
    void acceptsOneRoleAcrossMultipleCanonicalProjects() {
        Fixture fixture = fixture();
        PlatformUserEntity target = user(7L, "designer");
        PlatformRoleEntity designer = role(2L, "DEVELOPER", "SYSTEM");
        PlatformRoleEntity administrator = role(1L, "PLATFORM_ADMIN", "SYSTEM");
        when(fixture.userMapper.selectById(7L)).thenReturn(target);
        when(fixture.roleMapper.selectBatchIds(any())).thenReturn(List.of(designer));
        when(fixture.roleMapper.selectOne(any())).thenReturn(administrator);
        when(fixture.projectClient.getProjectByCode("PROJECT_A"))
                .thenReturn(Map.of("projectCode", "PROJECT_A"));
        when(fixture.projectClient.getProjectByCode("PROJECT_B"))
                .thenReturn(Map.of("projectCode", "PROJECT_B"));
        when(fixture.userRoleMapper.selectActiveGlobalPlatformAdministratorGrantsForUpdate())
                .thenReturn(List.of());
        when(fixture.userRoleMapper.selectList(any())).thenReturn(List.of());

        var response = fixture.controller.saveUserGrants(
                grantRequest(),
                7L,
                List.of(
                        new PlatformAccountRoleController.RoleGrantCommand(2L, "PROJECT", "PROJECT_A"),
                        new PlatformAccountRoleController.RoleGrantCommand(2L, "PROJECT", "PROJECT_B")));

        assertEquals(HttpStatus.OK, response.getStatusCode());
        ArgumentCaptor<PlatformUserRoleEntity> grantCaptor =
                ArgumentCaptor.forClass(PlatformUserRoleEntity.class);
        verify(fixture.userRoleMapper, times(2)).insert(grantCaptor.capture());
        assertEquals(List.of("PROJECT_A", "PROJECT_B"), grantCaptor.getAllValues().stream()
                .map(PlatformUserRoleEntity::getScopeValue).toList());
    }

    @Test
    void activeOwnerRequiresHandoverBeforeDeactivationOrSessionRevocation() {
        Fixture fixture = fixture();
        when(fixture.userMapper.selectById(7L)).thenReturn(user(7L,"employee"));
        org.mockito.Mockito.doThrow(new ResponseStatusException(HttpStatus.CONFLICT,"先交接"))
                .when(fixture.directory).requireHandoverComplete(7L);
        var conflict = assertThrows(ResponseStatusException.class, () -> fixture.controller.updateUser(
                new MockHttpServletRequest(),7L,new PlatformAccountRoleController.AccountUserUpdateCommand(
                        "Employee",null,null,"INACTIVE", null, null)));
        assertEquals(HttpStatus.CONFLICT,conflict.getStatusCode());
        verify(fixture.directory).requireHandoverComplete(7L);
        verify(fixture.userMapper,never()).updateById(any());
        verify(fixture.sessionMapper,never()).update(any(),any());
    }

    @Test
    void cannotDeactivateTheFinalActiveGlobalAdministrator() {
        Fixture fixture = fixture();
        PlatformUserEntity administrator = user(7L, "admin");
        when(fixture.userMapper.selectById(7L)).thenReturn(administrator);
        when(fixture.userRoleMapper.selectActiveGlobalPlatformAdministratorGrantsForUpdate())
                .thenReturn(List.of(userRole(7L, 1L, "GLOBAL", "*")));

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> fixture.controller.updateUser(
                        new MockHttpServletRequest(),
                        7L,
                        new PlatformAccountRoleController.AccountUserUpdateCommand(
                                "Administrator", null, null, "INACTIVE", null, null)));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        verify(fixture.userMapper, never()).updateById(any());
        verify(fixture.sessionMapper, never()).update(any(), any());
    }

    @Test
    void listsAuditEventsWithoutOptionalFilters() {
        Fixture fixture = fixture();
        when(fixture.auditEventMapper.selectList(any())).thenReturn(List.of());

        var response = fixture.controller.listAuditEvents(
                new MockHttpServletRequest(), null, null, 100);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertTrue(response.getBody().isEmpty());
        verify(fixture.auditEventMapper).selectList(any());
    }

    @Test
    void revokingAllSessionsAlsoRevokesTheUsersAiConnections() {
        Fixture fixture = fixture();
        when(fixture.userMapper.selectById(7L)).thenReturn(user(7L, "operator"));
        when(fixture.sessionMapper.update(any(), any())).thenReturn(2);

        var response = fixture.controller.revokeUserSessions(new MockHttpServletRequest(), 7L);

        assertEquals(2, response.getBody().revokedSessions());
        verify(fixture.aiConnections).revokeForUser(7L);
    }

    @Test
    void changingOnlyPermissionsInvalidatesAnApprovalForTheSameRole() {
        var db = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var revision = new java.util.concurrent.atomic.AtomicLong(12);
        when(db.update("update control_personnel_version set revision=revision+1 where id=1"))
                .thenAnswer(invocation -> { revision.incrementAndGet(); return 1; });
        when(db.queryForObject("select revision from control_personnel_version where id=1 for update", Long.class))
                .thenAnswer(invocation -> revision.get());
        var f = fixture(new PersonnelDirectory(db, mock(PlatformUserMapper.class)));
        var oldApproval = grantRequest();
        when(f.userMapper.selectById(7L)).thenReturn(user(7L, "operator"));
        when(f.roleMapper.selectById(21L)).thenReturn(role(21L, "CUSTOM_ROLE", "CUSTOM"));
        when(f.rolePermissionMapper.selectList(any())).thenReturn(List.of(rolePermission(21L, 5L)),
                List.of(rolePermission(21L, 6L)));
        when(f.permissionMapper.selectBatchIds(any())).thenReturn(List.of(permission(6L, "workflow:write")));
        f.controller.updateRole(new MockHttpServletRequest(), 21L,
                new PlatformAccountRoleController.RoleUpdateCommand("CUSTOM_ROLE", null, "ACTIVE", List.of(6L), false));
        var order = org.mockito.Mockito.inOrder(db, f.rolePermissionMapper);
        order.verify(db).update("update control_personnel_version set revision=revision+1 where id=1");
        order.verify(f.rolePermissionMapper, org.mockito.Mockito.atLeastOnce()).selectList(any());
        assertEquals(13L, revision.get());
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> f.controller.saveUserGrants(oldApproval, 7L,
                        List.of(new PlatformAccountRoleController.RoleGrantCommand(21L, "PROJECT", "orders"))))
                .getStatusCode());
        verify(f.userRoleMapper, never()).delete(any());
    }

    @Test
    void rejectsMissingAndStaleDirectoryRevisionsBeforeChangingRoles() {
        var db = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        when(db.queryForObject("select revision from control_personnel_version where id=1 for update", Long.class))
                .thenReturn(13L);
        Fixture f = fixture(new PersonnelDirectory(db, mock(PlatformUserMapper.class)));
        when(f.userMapper.selectById(7L)).thenReturn(user(7L, "operator"));
        for (var request : List.of(new MockHttpServletRequest(), grantRequest())) {
            var error = assertThrows(ResponseStatusException.class, () -> f.controller.saveUserGrants(request, 7L, List.of()));
            assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        }
        verify(db, times(2)).queryForObject("select revision from control_personnel_version where id=1 for update", Long.class);
        verify(db, never()).update("update control_personnel_version set revision=revision+1 where id=1");
        org.mockito.Mockito.verifyNoInteractions(f.userRoleMapper);
    }

    private Fixture fixture() {
        return fixture(mock(PersonnelDirectory.class));
    }

    private Fixture fixture(PersonnelDirectory directory) {
        PlatformUserMapper userMapper = mock(PlatformUserMapper.class);
        PlatformRoleMapper roleMapper = mock(PlatformRoleMapper.class);
        PlatformUserRoleMapper userRoleMapper = mock(PlatformUserRoleMapper.class);
        PlatformPermissionMapper permissionMapper = mock(PlatformPermissionMapper.class);
        PlatformRolePermissionMapper rolePermissionMapper = mock(PlatformRolePermissionMapper.class);
        PlatformLoginSessionMapper sessionMapper = mock(PlatformLoginSessionMapper.class);
        PlatformAiConnectionService aiConnections = mock(PlatformAiConnectionService.class);
        PlatformAuthAuditEventMapper auditEventMapper = mock(PlatformAuthAuditEventMapper.class);
        PlatformRequestAuthorization requestAuthorization = mock(PlatformRequestAuthorization.class);
        PlatformAuthAuditService auditService = mock(PlatformAuthAuditService.class);
        PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
        CapabilityProjectOnboardingClient projectClient = mock(CapabilityProjectOnboardingClient.class);
        PlatformAuthenticatedSession actor = authenticatedSession(user(99L, "root-admin"));
        when(requestAuthorization.requireGlobalPermission(any(), eq(PlatformPermissions.PLATFORM_ADMIN)))
                .thenReturn(actor);
        PlatformAccountRoleController controller = new PlatformAccountRoleController(
                userMapper,
                roleMapper,
                userRoleMapper,
                permissionMapper,
                rolePermissionMapper,
                sessionMapper,
                aiConnections,
                auditEventMapper,
                requestAuthorization,
                auditService,
                passwordEncoder,
                projectClient,
                mock(PlatformAuthProviderMapper.class), directory);
        return new Fixture(controller, userMapper, roleMapper, userRoleMapper, permissionMapper,
                rolePermissionMapper, sessionMapper, aiConnections, auditEventMapper, auditService,
                passwordEncoder, projectClient, directory);
    }

    private static MockHttpServletRequest grantRequest() {
        var request = new MockHttpServletRequest();
        request.addHeader("X-ReachAI-Directory-Revision", "12");
        return request;
    }

    @Test
    void rejectsMissingRoleKindAndIncompleteGlobalGrantBeforeWriting() {
        Fixture fixture = fixture();
        var role = role(2L, "DEVELOPER", null);
        when(fixture.userMapper.selectById(7L)).thenReturn(user(7L, "author"));
        when(fixture.roleMapper.selectBatchIds(any())).thenReturn(List.of(role));
        var conflict = assertThrows(ResponseStatusException.class, () -> fixture.controller.saveUserGrants(
                grantRequest(), 7L, List.of(new PlatformAccountRoleController.RoleGrantCommand(2L, "GLOBAL", "*"))));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());
        role.setRoleKind("SYSTEM");
        var invalid = assertThrows(ResponseStatusException.class, () -> fixture.controller.saveUserGrants(
                grantRequest(), 7L, List.of(new PlatformAccountRoleController.RoleGrantCommand(2L, "GLOBAL", null))));
        assertEquals(HttpStatus.BAD_REQUEST, invalid.getStatusCode());
        verify(fixture.userRoleMapper, never()).insert(any());
        verify(fixture.userRoleMapper, never()).delete(any());
    }

    private static void initialize(String namespace, Class<?> entityType) {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new Configuration(), namespace), entityType);
    }

    private PlatformAuthenticatedSession authenticatedSession(PlatformUserEntity user) {
        return new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user),
                "pls_admin",
                LocalDateTime.now().plusHours(1),
                List.of("PLATFORM_ADMIN"),
                List.of(PlatformPermissions.PLATFORM_ADMIN),
                List.of(new PlatformPermissionGrant(PlatformPermissions.PLATFORM_ADMIN, "GLOBAL", "*")));
    }

    private PlatformUserEntity user(Long id, String username) {
        PlatformUserEntity entity = new PlatformUserEntity();
        entity.setId(id);
        entity.setUsername(username);
        entity.setDisplayName(username);
        entity.setStatus("ACTIVE");
        entity.setSourceProvider("LOCAL");
        entity.setExternalSubject("local:" + username);
        return entity;
    }

    private PlatformRoleEntity role(Long id, String code, String kind) {
        PlatformRoleEntity entity = new PlatformRoleEntity();
        entity.setId(id);
        entity.setRoleCode(code);
        entity.setRoleName(code);
        entity.setRoleKind(kind);
        entity.setStatus("ACTIVE");
        return entity;
    }

    private PlatformPermissionEntity permission(Long id, String code) {
        PlatformPermissionEntity entity = new PlatformPermissionEntity();
        entity.setId(id);
        entity.setPermissionCode(code);
        entity.setPermissionName(code);
        entity.setResourceType("WORKFLOW");
        entity.setAction("READ");
        return entity;
    }

    private PlatformRolePermissionEntity rolePermission(Long roleId, Long permissionId) {
        PlatformRolePermissionEntity entity = new PlatformRolePermissionEntity();
        entity.setRoleId(roleId);
        entity.setPermissionId(permissionId);
        return entity;
    }

    private PlatformUserRoleEntity userRole(Long userId, Long roleId, String scopeType, String scopeValue) {
        PlatformUserRoleEntity entity = new PlatformUserRoleEntity();
        entity.setUserId(userId);
        entity.setRoleId(roleId);
        entity.setScopeType(scopeType);
        entity.setScopeValue(scopeValue);
        return entity;
    }

    private record Fixture(
            PlatformAccountRoleController controller,
            PlatformUserMapper userMapper,
            PlatformRoleMapper roleMapper,
            PlatformUserRoleMapper userRoleMapper,
            PlatformPermissionMapper permissionMapper,
            PlatformRolePermissionMapper rolePermissionMapper,
            PlatformLoginSessionMapper sessionMapper,
            PlatformAiConnectionService aiConnections,
            PlatformAuthAuditEventMapper auditEventMapper,
            PlatformAuthAuditService auditService,
            PasswordEncoder passwordEncoder,
            CapabilityProjectOnboardingClient projectClient, PersonnelDirectory directory) {
    }
}
