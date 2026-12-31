package com.enterprise.ai.control.agentskill;

import com.enterprise.ai.control.identity.ResourceAccessService;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.enterprise.ai.control.identity.PlatformPrincipal;

import com.enterprise.ai.control.agentskill.AgentSkillContracts.SkillSummary;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformUserEntity;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentSkillAccessPolicyTest {

    private final AgentSkillAccessPolicy policy = new AgentSkillAccessPolicy();

    @Test
    void independentPermissionsAreNotInferredFromLegacyAdministratorOrProjectAccess() {
        var resources = mock(ResourceAccessService.class);
        policy.setResources(resources);
        var actor = session(7L, List.of("PLATFORM_ADMIN"), "INDEPENDENT", "*");
        var skill = skill("INDEPENDENT", 7L, null);
        assertFalse(policy.canAccess(actor, "skill:read", skill));
        assertFalse(policy.canEditMetadata(actor, skill));
        assertFalse(policy.canBindWithProjectCredential(skill, "orders"));
        assertFalse(policy.canBindToAgentProject(skill, null));
        when(resources.allows(actor, "SKILL", "11", "READ")).thenReturn(true);
        assertTrue(policy.canAccess(actor, "skill:read", skill));
        assertFalse(policy.canDownload(actor, skill));
        assertFalse(policy.canReadFiles(actor, skill));
        assertFalse(policy.canAccess(actor, "skill:bind", skill));
        when(resources.allows(actor, "SKILL", "11", "FILE_READ")).thenReturn(true);
        assertTrue(policy.canReadFiles(actor, skill));
        assertFalse(policy.canDownload(actor, skill));
        when(resources.allows(actor, "SKILL", "11", "DOWNLOAD")).thenReturn(true);
        assertTrue(policy.canDownload(actor, skill));
        when(resources.allows(actor, "SKILL", "11", "USE")).thenReturn(true);
        assertTrue(policy.canAccess(actor, "skill:bind", skill));
        var projectOnly = session(8L, List.of(), "PROJECT", "orders");
        when(resources.allows(projectOnly, "SKILL", "11", "USE")).thenReturn(true);
        assertFalse(policy.canAccess(projectOnly, "skill:bind", skill));
        assertFalse(policy.canBindToApp(skill, "AGENT", "one"));
        when(resources.allowsUse("AGENT", "one", "SKILL", "11")).thenReturn(true);
        assertTrue(policy.canBindToApp(skill, "AGENT", "one"));
        assertFalse(policy.canBindToApp(skill, "WORKFLOW", "one"));
    }

    @Test
    void privateSkillIsVisibleOnlyToItsOwnerOrPlatformAdmin() {
        SkillSummary skill = skill("PRIVATE", 7L, null);

        assertTrue(policy.canAccess(session(7L, List.of(), "GLOBAL", "*"), "skill:read", skill));
        assertFalse(policy.canAccess(session(8L, List.of(), "GLOBAL", "*"), "skill:read", skill));
        assertTrue(policy.canAccess(session(8L, List.of("PLATFORM_ADMIN"), "GLOBAL", "*"),
                "skill:read", skill));
    }

    @Test
    void projectSkillRequiresMatchingGrantAndMatchingAgentProject() {
        SkillSummary skill = skill("PROJECT", 7L, "finance-core");
        PlatformAuthenticatedSession matching = session(8L, List.of(), "PROJECT", "finance-core");
        PlatformAuthenticatedSession other = session(8L, List.of(), "PROJECT", "hr-core");

        assertTrue(policy.canAccess(matching, "skill:read", skill));
        assertFalse(policy.canAccess(other, "skill:read", skill));
        assertDoesNotThrow(() -> policy.requireAgentProject(skill, "finance-core"));
        assertThrows(AgentSkillException.class, () -> policy.requireAgentProject(skill, "hr-core"));
        assertThrows(AgentSkillException.class, () -> policy.requireAgentProject(skill, null));
    }

    @Test
    void sharedAndPublicGovernanceRequiresGlobalGrantButProjectUsersMayReadAndBind() {
        SkillSummary shared = skill("SHARED", null, null);
        PlatformAuthenticatedSession projectReader = session(8L, List.of(), "PROJECT", "finance-core");
        PlatformAuthenticatedSession projectPublisher = sessionWithPermission(
                8L, "skill:publish", "PROJECT", "finance-core");
        PlatformAuthenticatedSession globalPublisher = sessionWithPermission(
                8L, "skill:publish", "GLOBAL", "*");

        assertTrue(policy.canAccess(projectReader, "skill:read", shared));
        assertTrue(policy.canAccess(projectReader, "skill:bind", shared));
        assertFalse(policy.canAccess(projectPublisher, "skill:publish", shared));
        assertTrue(policy.canAccess(globalPublisher, "skill:publish", shared));
        assertDoesNotThrow(() -> policy.requireAgentBindScope(
                projectReader, "skill:bind", "finance-core"));
        assertThrows(AgentSkillException.class, () -> policy.requireAgentBindScope(
                projectReader, "skill:bind", "hr-core"));
        assertThrows(AgentSkillException.class, () -> policy.requireAgentBindScope(
                projectReader, "skill:bind", null));
    }

    @Test
    void missingPermissionUsesTheStableSkillAccessDeniedContract() {
        PlatformAuthenticatedSession reader = sessionWithPermission(
                8L, "skill:read", "GLOBAL", "*");

        AgentSkillException failure = assertThrows(AgentSkillException.class,
                () -> policy.requirePermission(reader, "skill:import"));

        assertEquals("SKILL_ACCESS_DENIED", failure.code());
        assertEquals(org.springframework.http.HttpStatus.FORBIDDEN, failure.status());
    }

    @Test
    void projectCredentialCanBindOnlySharedPublicOrSameProjectSkills() {
        assertTrue(policy.canBindWithProjectCredential(skill("PUBLIC", null, null), "finance-core"));
        assertTrue(policy.canBindWithProjectCredential(skill("SHARED", null, null), "finance-core"));
        assertTrue(policy.canBindWithProjectCredential(
                skill("PROJECT", null, "finance-core"), "finance-core"));
        assertFalse(policy.canBindWithProjectCredential(
                skill("PROJECT", null, "hr-core"), "finance-core"));
        assertFalse(policy.canBindWithProjectCredential(
                skill("PRIVATE", 7L, null), "finance-core"));
        assertThrows(AgentSkillException.class, () -> policy.requireProjectCredentialBind(
                skill("PRIVATE", 7L, null), "finance-core"));
    }

    private PlatformAuthenticatedSession session(Long userId,
                                                 List<String> roles,
                                                 String scopeType,
                                                 String scopeValue) {
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(userId);
        user.setUsername("user-" + userId);
        return new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user),
                "session",
                LocalDateTime.now().plusHours(1),
                roles,
                List.of("skill:read", "skill:import", "skill:bind"),
                List.of(
                        new PlatformPermissionGrant("skill:read", scopeType, scopeValue),
                        new PlatformPermissionGrant("skill:import", scopeType, scopeValue),
                        new PlatformPermissionGrant("skill:bind", scopeType, scopeValue)));
    }

    private PlatformAuthenticatedSession sessionWithPermission(Long userId,
                                                               String permission,
                                                               String scopeType,
                                                               String scopeValue) {
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(userId);
        user.setUsername("user-" + userId);
        return new PlatformAuthenticatedSession(
                PlatformPrincipal.fromUser(user),
                "session",
                LocalDateTime.now().plusHours(1),
                List.of(),
                List.of(permission),
                List.of(new PlatformPermissionGrant(permission, scopeType, scopeValue)));
    }

    private SkillSummary skill(String visibility, Long ownerUserId, String projectCode) {
        return new SkillSummary(
                11L, "team", "demo-skill", "Demo", "Description", visibility,
                ownerUserId, projectCode, "ACTIVE", 21L, 21L, 1L, LocalDateTime.now(),
                "1.0.0", "PUBLISHED", "1.0.0", false, null);
    }
}
