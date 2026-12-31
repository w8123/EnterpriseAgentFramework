package com.enterprise.ai.control.identity;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BusinessUserDirectoryControllerTest {

    @org.junit.jupiter.api.BeforeAll
    static void initializeMetadata() {
        var config = new org.apache.ibatis.session.Configuration();
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(config, "external-role"),
                ExternalUserRoleBindingEntity.class);
    }

    @Test
    void rejectsDirectoryReadsBeforeQueryingIdentityData() {
        BusinessUserMapper userMapper = mock(BusinessUserMapper.class);
        ExternalUserBindingMapper bindingMapper = mock(ExternalUserBindingMapper.class);
        ExternalUserRoleBindingMapper roleBindingMapper = mock(ExternalUserRoleBindingMapper.class);
        PlatformRequestAuthorization requestAuthorization = mock(PlatformRequestAuthorization.class);
        PlatformAuthAuditService authAuditService = mock(PlatformAuthAuditService.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        BusinessUserDirectoryController controller = new BusinessUserDirectoryController(
                userMapper,
                bindingMapper,
                roleBindingMapper,
                requestAuthorization,
                authAuditService, mock(PlatformUserMapper.class));
        when(requestAuthorization.requireGlobalPermission(
                request, PlatformPermissions.BUSINESS_USER_READ))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> controller.listBusinessUsers(request, 1, 20, "default", null, null));

        assertEquals(HttpStatus.FORBIDDEN, error.getStatusCode());
        verifyNoInteractions(userMapper, bindingMapper, roleBindingMapper, authAuditService);
    }

    @Test
    void listsBusinessUsersWithIdentityAndRoleSummary() {
        BusinessUserMapper userMapper = mock(BusinessUserMapper.class);
        ExternalUserBindingMapper bindingMapper = mock(ExternalUserBindingMapper.class);
        ExternalUserRoleBindingMapper roleBindingMapper = mock(ExternalUserRoleBindingMapper.class);
        PlatformRequestAuthorization requestAuthorization = mock(PlatformRequestAuthorization.class);
        PlatformAuthAuditService authAuditService = mock(PlatformAuthAuditService.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        BusinessUserDirectoryController controller = new BusinessUserDirectoryController(
                userMapper,
                bindingMapper,
                roleBindingMapper,
                requestAuthorization,
                authAuditService, mock(PlatformUserMapper.class));
        BusinessUserEntity user = businessUser(7L, "global-jsh", "jsh");
        ExternalUserBindingEntity binding = binding(11L, 7L, "bzjs12", "jsh");
        ExternalUserRoleBindingEntity role = roleBinding(21L, 7L, "APPROVER", "审批人");
        when(userMapper.selectCount(any())).thenReturn(1L);
        when(userMapper.selectList(any())).thenReturn(List.of(user));
        when(bindingMapper.selectList(any())).thenReturn(List.of(binding));
        when(roleBindingMapper.selectList(any())).thenReturn(List.of(role));

        ResponseEntity<BusinessUserDirectoryController.PageResult<BusinessUserDirectoryController.BusinessUserView>> response =
                controller.listBusinessUsers(request, 1, 20, "default", "jsh", "ACTIVE");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(1L, response.getBody().total());
        assertEquals("global-jsh", response.getBody().records().get(0).globalUserId());
        assertEquals(1, response.getBody().records().get(0).bindingCount());
        assertEquals(List.of("bzjs12:jsh"), response.getBody().records().get(0).externalIdentities());
        assertEquals(List.of("APPROVER"), response.getBody().records().get(0).roleCodes());
        verify(requestAuthorization).requireGlobalPermission(
                request, PlatformPermissions.BUSINESS_USER_READ);
    }

    @Test
    void updatesBusinessUserAndSavesExternalIdentity() {
        BusinessUserMapper userMapper = mock(BusinessUserMapper.class);
        ExternalUserBindingMapper bindingMapper = mock(ExternalUserBindingMapper.class);
        ExternalUserRoleBindingMapper roleBindingMapper = mock(ExternalUserRoleBindingMapper.class);
        PlatformRequestAuthorization requestAuthorization = mock(PlatformRequestAuthorization.class);
        PlatformAuthAuditService authAuditService = mock(PlatformAuthAuditService.class);
        PlatformAuthenticatedSession actor = mock(PlatformAuthenticatedSession.class);
        HttpServletRequest request = mock(HttpServletRequest.class);
        BusinessUserDirectoryController controller = new BusinessUserDirectoryController(
                userMapper,
                bindingMapper,
                roleBindingMapper,
                requestAuthorization,
                authAuditService, mock(PlatformUserMapper.class));
        when(requestAuthorization.requireGlobalPermission(
                request, PlatformPermissions.BUSINESS_USER_MANAGE)).thenReturn(actor);
        BusinessUserEntity user = businessUser(7L, "global-jsh", "jsh");
        when(userMapper.selectById(7L)).thenReturn(user);
        ExternalUserBindingEntity binding = binding(11L, 7L, "bzjs12", "jsh");
        when(bindingMapper.selectList(any())).thenReturn(List.of(binding));
        when(bindingMapper.selectOne(any())).thenReturn(binding);
        when(bindingMapper.selectByIdForUpdate(11L)).thenReturn(binding);
        ExternalUserRoleBindingEntity role = roleBinding(21L, 7L, "APPROVER", "审批人");
        when(roleBindingMapper.selectList(any())).thenReturn(List.of(role));

        ResponseEntity<BusinessUserDirectoryController.BusinessUserView> updated =
                controller.updateBusinessUser(request, 7L, new BusinessUserDirectoryController.BusinessUserUpdateCommand(
                        "global-jsh",
                        "Jason",
                        "jsh@example.com",
                        "13800000000",
                "ACTIVE", null, null));
        ResponseEntity<List<BusinessUserDirectoryController.ExternalIdentityView>> identities =
                controller.listBusinessUserIdentities(request, 7L);
        ResponseEntity<BusinessUserDirectoryController.ExternalIdentityView> saved =
                controller.saveBusinessUserIdentity(request, 7L, new BusinessUserDirectoryController.ExternalIdentityCommand(
                        11L,
                        "bzjs12",
                        "jsh",
                        "Jason",
                        "D01",
                        "研发部",
                        "ACTIVE",
                        List.of("APPROVER")));

        assertEquals("Jason", updated.getBody().displayName());
        assertEquals("jsh", identities.getBody().get(0).externalUserId());
        assertEquals(List.of("APPROVER"), saved.getBody().roles().stream().map(
                BusinessUserDirectoryController.ExternalRoleView::roleCode).toList());
        verify(userMapper).updateById(any());
        verify(bindingMapper).updateById(any());
        verify(roleBindingMapper, never()).deleteById(21L);
        verify(roleBindingMapper, never()).insert(any());
        verify(requestAuthorization).requireGlobalPermission(
                request, PlatformPermissions.BUSINESS_USER_READ);
        verify(requestAuthorization, org.mockito.Mockito.times(2)).requireGlobalPermission(
                request, PlatformPermissions.BUSINESS_USER_MANAGE);
        verify(authAuditService).record(
                eq(actor),
                eq("BUSINESS_USER_PROFILE_UPDATED"),
                eq("BUSINESS_USER"),
                eq("7"),
                any());
        verify(authAuditService).record(
                eq(actor),
                eq("BUSINESS_USER_IDENTITY_SAVED"),
                eq("EXTERNAL_USER_BINDING"),
                eq("11"),
                any());
    }

    @Test
    void changingDepartmentWithoutRolesKeepsDisabledSyncedBindingsAndAuditsTheirActualCount() {
        var edit = new IdentityEdit();
        edit.binding.setStatus("DISABLED");
        when(edit.roles.selectList(any())).thenReturn(List.of(edit.approver, edit.reader));
        var saved = edit.save("bzjs12", null);
        assertEquals("研发部", saved.deptName());
        assertEquals("DISABLED", saved.status());
        assertEquals("SDK", saved.roles().get(0).source());
        assertEquals("审批人", saved.roles().get(0).roleName());
        assertEquals("DISABLED", saved.roles().get(0).status());
        assertEquals("MANUAL", saved.roles().get(1).source());
        verify(edit.bindings).updateById(edit.binding);
        verify(edit.roles).selectList(any());
        org.mockito.Mockito.verifyNoMoreInteractions(edit.roles);
        verify(edit.audit).record(eq(edit.actor), eq("BUSINESS_USER_IDENTITY_SAVED"),
                eq("EXTERNAL_USER_BINDING"), eq("11"),
                org.mockito.ArgumentMatchers.argThat(details -> Integer.valueOf(2).equals(details.get("roleCount"))));
    }

    @Test
    void explicitRolesChangeOnlyRemovedAndNewCodes() {
        var edit = new IdentityEdit();
        when(edit.roles.selectList(any())).thenReturn(List.of(edit.approver, edit.reader));
        edit.save("bzjs12", List.of("APPROVER", "WRITER", " WRITER "));
        verify(edit.roles, never()).deleteById(21L);
        verify(edit.roles).deleteById(22L);
        var added = org.mockito.ArgumentCaptor.forClass(ExternalUserRoleBindingEntity.class);
        verify(edit.roles).insert(added.capture());
        assertEquals("WRITER", added.getValue().getRoleCode());
        assertEquals("MANUAL", added.getValue().getSource());
        assertEquals("ACTIVE", added.getValue().getStatus());
    }

    @Test
    void explicitEmptyRolesRevokeOnlyTheExactIdentity() {
        var edit = new IdentityEdit();
        var foreign = roleBinding(23L, 7L, "FOREIGN", "外部");
        foreign.setTenantId("other");
        when(edit.roles.selectList(any())).thenReturn(List.of(edit.approver, edit.reader, foreign), List.of());
        assertTrue(edit.save("bzjs12", List.of()).roles().isEmpty());
        verify(edit.roles).deleteById(21L);
        verify(edit.roles).deleteById(22L);
        verify(edit.roles, never()).deleteById(23L);
        verify(edit.roles, never()).insert(any());
    }

    @Test
    void rejectsImplicitRoleTransferAndInvalidRoleClearsBeforeUpdatingIdentity() {
        var edit = new IdentityEdit();
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> edit.save("other-app", null)).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> edit.save("bzjs12", List.of(" "))).getStatusCode());
        verify(edit.bindings, never()).updateById(any());
        verifyNoInteractions(edit.roles, edit.audit);
    }

    @Test
    void omittingRolesStillRequiresBusinessUserManagePermission() {
        var edit = new IdentityEdit();
        when(edit.authorization.requireGlobalPermission(edit.request, PlatformPermissions.BUSINESS_USER_MANAGE))
                .thenThrow(new ResponseStatusException(HttpStatus.FORBIDDEN));
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> edit.save("bzjs12", null)).getStatusCode());
        verifyNoInteractions(edit.users, edit.bindings, edit.roles, edit.audit);
    }

    private class IdentityEdit {
        final BusinessUserMapper users = mock(BusinessUserMapper.class);
        final ExternalUserBindingMapper bindings = mock(ExternalUserBindingMapper.class);
        final ExternalUserRoleBindingMapper roles = mock(ExternalUserRoleBindingMapper.class);
        final PlatformRequestAuthorization authorization = mock(PlatformRequestAuthorization.class);
        final PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
        final HttpServletRequest request = mock(HttpServletRequest.class);
        final PlatformAuthenticatedSession actor = mock(PlatformAuthenticatedSession.class);
        final ExternalUserBindingEntity binding = binding(11L, 7L, "bzjs12", "jsh");
        final ExternalUserRoleBindingEntity approver = roleBinding(21L, 7L, "APPROVER", "审批人");
        final ExternalUserRoleBindingEntity reader = roleBinding(22L, 7L, "READER", "读者");

        IdentityEdit() {
            approver.setStatus("DISABLED");
            reader.setSource("MANUAL");
            when(authorization.requireGlobalPermission(request, PlatformPermissions.BUSINESS_USER_MANAGE)).thenReturn(actor);
            when(users.selectById(7L)).thenReturn(businessUser(7L, "global-jsh", "jsh"));
            when(bindings.selectByIdForUpdate(11L)).thenReturn(binding);
        }

        BusinessUserDirectoryController.ExternalIdentityView save(String app, List<String> codes) {
            var controller = new BusinessUserDirectoryController(users, bindings, roles, authorization, audit, mock(PlatformUserMapper.class));
            return controller.saveBusinessUserIdentity(request, 7L, new BusinessUserDirectoryController.ExternalIdentityCommand(
                    11L, app, "jsh", "Jason", "D01", "研发部", null, codes)).getBody();
        }
    }

    @Test
    void identityIdCannotBeMovedBetweenUsersOrTenants() {
        var users = mock(BusinessUserMapper.class);
        var bindings = mock(ExternalUserBindingMapper.class);
        var roles = mock(ExternalUserRoleBindingMapper.class);
        var authorization = mock(PlatformRequestAuthorization.class);
        var audit = mock(PlatformAuthAuditService.class);
        var request = mock(HttpServletRequest.class);
        var controller = new BusinessUserDirectoryController(users, bindings, roles, authorization, audit, mock(PlatformUserMapper.class));
        when(users.selectById(7L)).thenReturn(businessUser(7L, "g", "name"));
        var foreign = binding(11L, 8L, "erp", "42");
        when(bindings.selectByIdForUpdate(11L)).thenReturn(foreign);
        var command = new BusinessUserDirectoryController.ExternalIdentityCommand(11L, "erp", "42", null, null, null, "ACTIVE", List.of());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> controller.saveBusinessUserIdentity(request, 7L, command)).getStatusCode());
        foreign.setBusinessUserId(7L); foreign.setTenantId("another-tenant");
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> controller.saveBusinessUserIdentity(request, 7L, command)).getStatusCode());
        verify(bindings, org.mockito.Mockito.never()).updateById(any());
        verifyNoInteractions(roles, audit);
    }

    @Test
    void identityDetailsUseOnlyTheCurrentTenantAndOwner() {
        var users = mock(BusinessUserMapper.class);
        var bindings = mock(ExternalUserBindingMapper.class);
        var roles = mock(ExternalUserRoleBindingMapper.class);
        var request = mock(HttpServletRequest.class);
        var controller = new BusinessUserDirectoryController(users, bindings, roles,
                mock(PlatformRequestAuthorization.class), mock(PlatformAuthAuditService.class), mock(PlatformUserMapper.class));
        var foreign = businessUser(7L, "g", "user");
        foreign.setTenantId("other");
        when(users.selectById(7L)).thenReturn(foreign, businessUser(7L, "g", "user"));
        assertEquals(HttpStatus.NOT_FOUND, controller.listBusinessUserIdentities(request, 7L).getStatusCode());
        verifyNoInteractions(bindings, roles);
        var wrongTenant = binding(12L, 7L, "erp", "user");
        wrongTenant.setTenantId("other");
        when(bindings.selectList(any())).thenReturn(List.of(wrongTenant, binding(13L, 8L, "erp", "user")));
        assertTrue(controller.listBusinessUserIdentities(request, 7L).getBody().isEmpty());
        verifyNoInteractions(roles);
    }

    @Test
    void editingIdentityKeyRemovesOldRolesAndUsesTenantScopedNewRoles() {
        var users = mock(BusinessUserMapper.class);
        var bindings = mock(ExternalUserBindingMapper.class);
        var roles = mock(ExternalUserRoleBindingMapper.class);
        var authorization = mock(PlatformRequestAuthorization.class);
        var audit = mock(PlatformAuthAuditService.class);
        var request = mock(HttpServletRequest.class);
        var controller = new BusinessUserDirectoryController(users, bindings, roles, authorization, audit, mock(PlatformUserMapper.class));
        when(users.selectById(7L)).thenReturn(businessUser(7L, "g", "name"));
        var existing = binding(11L, 7L, "old-app", "old-user");
        when(bindings.selectByIdForUpdate(11L)).thenReturn(existing);
        var oldRole = new ExternalUserRoleBindingEntity();
        oldRole.setId(31L); oldRole.setTenantId("default"); oldRole.setBusinessUserId(7L);
        oldRole.setAppId("old-app"); oldRole.setExternalUserId("old-user");
        var otherRole = new ExternalUserRoleBindingEntity();
        otherRole.setId(32L); otherRole.setTenantId("default"); otherRole.setBusinessUserId(7L);
        otherRole.setAppId("old-app"); otherRole.setExternalUserId("OLD-USER");
        when(roles.selectList(any())).thenReturn(List.of(oldRole, otherRole), List.of(), List.of());
        controller.saveBusinessUserIdentity(request, 7L, new BusinessUserDirectoryController.ExternalIdentityCommand(
                11L, "new-app", "new-user", null, null, null, "ACTIVE", List.of("reader")));
        verify(roles).deleteById(31L);
        verify(roles, org.mockito.Mockito.never()).deleteById(32L);
    }

    private BusinessUserEntity businessUser(Long id, String globalUserId, String displayName) {
        BusinessUserEntity entity = new BusinessUserEntity();
        entity.setId(id);
        entity.setTenantId("default");
        entity.setGlobalUserId(globalUserId);
        entity.setDisplayName(displayName);
        entity.setStatus("ACTIVE");
        entity.setSource("SDK");
        return entity;
    }

    private ExternalUserBindingEntity binding(Long id, Long userId, String appId, String externalUserId) {
        ExternalUserBindingEntity entity = new ExternalUserBindingEntity();
        entity.setId(id);
        entity.setTenantId("default");
        entity.setBusinessUserId(userId);
        entity.setAppId(appId);
        entity.setExternalUserId(externalUserId);
        entity.setExternalUserName(externalUserId);
        entity.setStatus("ACTIVE");
        return entity;
    }

    private ExternalUserRoleBindingEntity roleBinding(Long id, Long userId, String roleCode, String roleName) {
        ExternalUserRoleBindingEntity entity = new ExternalUserRoleBindingEntity();
        entity.setId(id);
        entity.setTenantId("default");
        entity.setBusinessUserId(userId);
        entity.setAppId("bzjs12");
        entity.setExternalUserId("jsh");
        entity.setRoleCode(roleCode);
        entity.setRoleName(roleName);
        entity.setStatus("ACTIVE");
        entity.setSource("SDK");
        return entity;
    }
}
