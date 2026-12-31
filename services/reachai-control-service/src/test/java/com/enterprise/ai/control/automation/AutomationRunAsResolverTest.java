package com.enterprise.ai.control.automation;

import com.enterprise.ai.control.identity.BusinessUserSyncService;
import com.enterprise.ai.control.identity.BusinessUserSyncService.BusinessSystemAccount;
import com.enterprise.ai.control.identity.RuntimeUserMappingLookup;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AutomationRunAsResolverTest {

    private final RuntimeUserMappingLookup mappings = mock(RuntimeUserMappingLookup.class);
    private final BusinessUserSyncService businessUsers = mock(BusinessUserSyncService.class);
    private final com.enterprise.ai.control.identity.AutomationAuthorizerAccess access =
            mock(com.enterprise.ai.control.identity.AutomationAuthorizerAccess.class);

    @org.junit.jupiter.api.BeforeEach
    void allowAuthorizer() {
        when(access.current(org.mockito.ArgumentMatchers.eq(7L), any(), any())).thenReturn(true);
    }

    private final AutomationRunAsResolver resolver = new AutomationRunAsResolver(
            mappings, businessUsers, access);

    @Test
    void servicePrincipalNeverBorrowsEmployeeAccountAndStillRequiresLiveAuthorization() {
        var request = new AutomationRunAsResolver.Request("default", "platform-user:7", 3L, "erp", "WORKFLOW", "SERVICE_ACCOUNT");
        assertEquals("SERVICE_AUTHORIZED", resolver.resolve(request).code());
        when(access.current(7L, "erp", "WORKFLOW")).thenReturn(false);
        assertEquals("AUTOMATION_AUTHORIZATION_REVOKED", resolver.resolve(request).code());
        assertEquals("AUTOMATION_AUTHORIZATION_REVOKED", resolver.resolve(
                new AutomationRunAsResolver.Request("default", "platform-user:7", 3L, "erp", "WORKFLOW", "EMPLOYEE")).code());
        verifyNoInteractions(mappings, businessUsers);
    }

    @Test
    void resolvesTheAuthorizersCurrentAccountAndRoles() {
        when(mappings.activeExternalUserIds("default", 7L, "yudao-erp")).thenReturn(List.of("staff01"));
        when(businessUsers.activeAccountByExternalUser("default", "yudao-erp", "staff01"))
                .thenReturn(Optional.of(new BusinessSystemAccount("yudao-erp", "staff01", "员工", List.of("sales"))));

        var result = resolver.resolve(new AutomationRunAsResolver.Request("Default", "platform-user:7", 3L, "yudao-erp", "WORKFLOW", "EMPLOYEE"));

        assertTrue(result.resolved());
        assertEquals("staff01", result.externalUserId());
        assertEquals(List.of("sales"), result.roles());
        assertEquals("default", result.tenantId());
    }

    @Test
    void rechecksTheSamePlatformAuthorizerAfterDetachmentAndReassignment() {
        var request = new AutomationRunAsResolver.Request("default", "platform-user:7", 3L, "erp", "WORKFLOW", "EMPLOYEE");
        when(mappings.activeExternalUserIds("default", 7L, "erp"))
                .thenReturn(List.of("former")).thenReturn(List.of()).thenReturn(List.of("current"));
        when(businessUsers.activeAccountByExternalUser("default", "erp", "former"))
                .thenReturn(Optional.of(new BusinessSystemAccount("erp", "former", "员工", List.of("sales"))));
        when(businessUsers.activeAccountByExternalUser("default", "erp", "current"))
                .thenReturn(Optional.of(new BusinessSystemAccount("erp", "current", "员工", List.of("ops"))));

        assertEquals("former", resolver.resolve(request).externalUserId());
        assertEquals(AutomationRunAsResolver.NO_MAPPING, resolver.resolve(request).code());
        var changed = resolver.resolve(request);
        assertEquals("current", changed.externalUserId());
        assertEquals(List.of("ops"), changed.roles());
    }

    @Test
    void requiresAPersonnelBindingForTheTargetSystem() {
        when(mappings.activeExternalUserIds("default", 7L, "yudao-erp")).thenReturn(List.of());

        var result = resolver.resolve(new AutomationRunAsResolver.Request("default", "platform-user:7", 3L, "yudao-erp", "WORKFLOW", "EMPLOYEE"));

        assertFalse(result.resolved());
        assertEquals(AutomationRunAsResolver.NO_MAPPING, result.code());
        verifyNoInteractions(businessUsers);
    }

    @Test
    void refusesWhenTwoAccountsAreMappedForTheSameSystem() {
        when(mappings.activeExternalUserIds("default", 7L, "yudao-erp")).thenReturn(List.of("a", "b"));

        var result = resolver.resolve(new AutomationRunAsResolver.Request("default", "platform-user:7", 3L, "yudao-erp", "WORKFLOW", "EMPLOYEE"));

        assertEquals(AutomationRunAsResolver.AMBIGUOUS, result.code());
        verifyNoInteractions(businessUsers);
    }

    @Test
    void refusesADisabledAccountAndNonPlatformActors() {
        when(mappings.activeExternalUserIds("default", 7L, "yudao-erp")).thenReturn(List.of("staff01"));
        when(businessUsers.activeAccountByExternalUser(any(), any(), any())).thenReturn(Optional.empty());

        assertEquals(AutomationRunAsResolver.ACCOUNT_INACTIVE, resolver.resolve(
                new AutomationRunAsResolver.Request("default", "platform-user:7", 3L, "yudao-erp", "WORKFLOW", "EMPLOYEE")).code());
        assertEquals(AutomationRunAsResolver.INVALID, resolver.resolve(
                new AutomationRunAsResolver.Request("default", "automation:abc", 3L, "yudao-erp", "WORKFLOW", "EMPLOYEE")).code());
        verify(mappings).activeExternalUserIds("default", 7L, "yudao-erp");
    }
}
