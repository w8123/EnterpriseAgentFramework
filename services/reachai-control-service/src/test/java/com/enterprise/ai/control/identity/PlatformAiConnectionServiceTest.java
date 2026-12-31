package com.enterprise.ai.control.identity;

import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlatformAiConnectionServiceTest {
    @BeforeAll
    static void initializeMybatisMetadata() {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new Configuration(), "platform-ai-connection"),
                PlatformAiConnectionEntity.class);
    }

    @Test
    void defaultsTo180DaysAndRejectsLongerCredentials() {
        Fixture fixture = fixture();
        doAnswer(call -> {
            PlatformAiConnectionEntity entity = call.getArgument(0);
            entity.setId(19L);
            return 1;
        }).when(fixture.mapper).insert(any(PlatformAiConnectionEntity.class));
        var actor = session(7L, List.of(), List.of());
        var created = fixture.service.create(actor,
                new PlatformAiConnectionService.CreateConnection("WorkBuddy", "OTHER", null));
        assertEquals(created.connection().createdAt().plusDays(180), created.connection().expiresAt());
        var error = assertThrows(ResponseStatusException.class, () -> fixture.service.create(actor,
                new PlatformAiConnectionService.CreateConnection("WorkBuddy", "OTHER", 181)));
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
    }

    @Test
    void createsAnOwnerBoundConnectionAndStoresOnlyAOneWayTokenDigest() {
        Fixture fixture = fixture();
        doAnswer(call -> {
            PlatformAiConnectionEntity entity = call.getArgument(0);
            entity.setId(19L);
            return 1;
        }).when(fixture.mapper).insert(any(PlatformAiConnectionEntity.class));

        PlatformAiConnectionService.CreatedConnection created = fixture.service.create(
                session(7L, List.of(grant("workflow:read", "PROJECT", "orders")), List.of("OPERATOR")),
                new PlatformAiConnectionService.CreateConnection("My Codex", "codex", 5));

        ArgumentCaptor<PlatformAiConnectionEntity> stored = ArgumentCaptor.forClass(PlatformAiConnectionEntity.class);
        verify(fixture.mapper).insert(stored.capture());
        assertEquals(7L, stored.getValue().getUserId());
        assertEquals("CODEX", stored.getValue().getToolKind());
        assertTrue(created.token().startsWith("rpi_"));
        assertNotEquals(created.token(), stored.getValue().getTokenHash());
        assertEquals(new PlatformSessionTokenCodec().digest(created.token()), stored.getValue().getTokenHash());
        assertFalse(stored.getValue().getRolesJson().contains(created.token()));
        assertFalse(stored.getValue().getGrantsJson().contains(created.token()));
        assertEquals("ACTIVE", created.connection().status());
        verify(fixture.audit).record(any(), eq("PLATFORM_AI_CONNECTION_CREATED"),
                eq("PLATFORM_AI_CONNECTION"), eq("19"), any());
    }

    @Test
    void managedReviewRequiresBothAnOriginalAndACurrentProjectWriteGrant() throws Exception {
        Fixture fixture = fixture();
        var connection = connection(19L, 7L);
        connection.setGrantsJson(fixture.json.writeValueAsString(List.of(
                grant(PlatformPermissions.WORKFLOW_WRITE, "PROJECT", "orders"))));
        when(fixture.mapper.selectById(19L)).thenReturn(connection);
        var user = user(7L, "ACTIVE");
        when(fixture.userMapper.selectById(7L)).thenReturn(user);
        when(fixture.authorization.authenticatedSession(eq(user), any())).thenReturn(session(7L,
                List.of(grant(PlatformPermissions.WORKFLOW_WRITE, "GLOBAL", "*")), List.of()));

        assertTrue(fixture.service.permitsManagedReview(19L, 7L, "orders"));
        assertFalse(fixture.service.permitsManagedReview(19L, 8L, "orders"));
        assertFalse(fixture.service.permitsManagedReview(19L, 7L, "billing"));
        when(fixture.authorization.authenticatedSession(eq(user), any())).thenReturn(session(7L,
                List.of(grant(PlatformPermissions.WORKFLOW_READ, "GLOBAL", "*")), List.of()));
        assertFalse(fixture.service.permitsManagedReview(19L, 7L, "orders"));
        connection.setStatus("REVOKED");
        assertFalse(fixture.service.permitsManagedReview(19L, 7L, "orders"));
        verify(fixture.mapper, never()).update(any(), any());
    }

    @Test
    void authenticatesOnlyLiveOwnerAndIntersectsOriginalAndCurrentPermissions() throws Exception {
        Fixture fixture = fixture();
        String token = "rpi_" + "a".repeat(64);
        PlatformAiConnectionEntity connection = connection(19L, 7L);
        connection.setRolesJson("[\"OPERATOR\"]");
        connection.setGrantsJson(fixture.json.writeValueAsString(List.of(
                grant("workflow:read", "PROJECT", "orders"),
                grant("workflow:write", "PROJECT", "orders"))));
        PlatformUserEntity user = user(7L, "ACTIVE");
        when(fixture.mapper.selectOne(any())).thenReturn(connection);
        when(fixture.userMapper.selectById(7L)).thenReturn(user);
        when(fixture.authorization.authenticatedSession(eq(user), any())).thenReturn(session(7L, List.of(
                grant("workflow:read", "GLOBAL", "*"),
                grant("workflow:publish", "PROJECT", "orders")), List.of("OPERATOR", "DEVELOPER")));
        when(fixture.mapper.update(any(), any())).thenReturn(1);

        PlatformAiConnectionService.ConnectionIdentity identity = fixture.service.authenticate(token).orElseThrow();

        assertEquals(19L, identity.connectionId());
        assertEquals("pai_19", identity.session().sessionId());
        assertEquals(List.of("OPERATOR"), identity.session().roles());
        assertEquals(List.of(grant("workflow:read", "PROJECT", "orders")), identity.session().permissionGrants());
        assertTrue(identity.permissionsOutdated());
        assertFalse(identity.session().hasResourcePermission("workflow:read", "PROJECT", null, "billing"));
        assertFalse(identity.session().hasResourcePermission("workflow:publish", "PROJECT", null, "orders"));
    }

    @Test
    void rejectsRevokedExpiredInactiveMalformedAndConcurrentlyRevokedConnections() {
        Fixture fixture = fixture();
        String token = "rpi_" + "a".repeat(64);
        PlatformAiConnectionEntity connection = connection(19L, 7L);
        when(fixture.mapper.selectOne(any())).thenReturn(connection);
        PlatformUserEntity active = user(7L, "ACTIVE");
        when(fixture.userMapper.selectById(7L)).thenReturn(active);

        assertTrue(fixture.service.authenticate("not-a-token").isEmpty());
        connection.setStatus("REVOKED");
        assertTrue(fixture.service.authenticate(token).isEmpty());
        connection.setStatus("ACTIVE");
        connection.setExpiresAt(LocalDateTime.now().minusSeconds(1));
        assertTrue(fixture.service.authenticate(token).isEmpty());
        connection.setExpiresAt(LocalDateTime.now().plusDays(1));
        active.setStatus("DISABLED");
        assertTrue(fixture.service.authenticate(token).isEmpty());
        active.setStatus("ACTIVE");
        connection.setRolesJson("not-json");
        assertTrue(fixture.service.authenticate(token).isEmpty());
        connection.setRolesJson("[]");
        when(fixture.authorization.authenticatedSession(eq(active), any())).thenReturn(session(7L, List.of(), List.of()));
        when(fixture.mapper.update(any(), any())).thenReturn(0);
        assertTrue(fixture.service.authenticate(token).isEmpty());
    }

    @Test
    void onlyTheOwnerMayRevokeAndTheActionIsAudited() {
        Fixture fixture = fixture();
        PlatformAiConnectionEntity connection = connection(19L, 7L);
        when(fixture.mapper.selectById(19L)).thenReturn(connection);
        PlatformAuthenticatedSession other = session(8L, List.of(), List.of());
        ResponseStatusException denied = assertThrows(ResponseStatusException.class,
                () -> fixture.service.revoke(other, 19L));
        assertEquals(HttpStatus.NOT_FOUND, denied.getStatusCode());
        verify(fixture.mapper, never()).update(any(), any());

        when(fixture.mapper.update(any(), any())).thenReturn(1);
        PlatformAiConnectionService.ConnectionView result = fixture.service.revoke(session(7L, List.of(), List.of()), 19L);
        assertEquals("REVOKED", result.status());
        verify(fixture.audit).record(any(), eq("PLATFORM_AI_CONNECTION_REVOKED"),
                eq("PLATFORM_AI_CONNECTION"), eq("19"), any());
    }

    @Test
    void onlyTheOwnerMayEnableRevokedConnectionAndTheActionIsAudited() {
        Fixture fixture = fixture();
        PlatformAiConnectionEntity connection = connection(19L, 7L);
        connection.setStatus("REVOKED");
        connection.setRevokedAt(LocalDateTime.now().minusMinutes(5));
        when(fixture.mapper.selectById(19L)).thenReturn(connection);

        ResponseStatusException denied = assertThrows(ResponseStatusException.class,
                () -> fixture.service.enable(session(8L, List.of(), List.of()), 19L));
        assertEquals(HttpStatus.NOT_FOUND, denied.getStatusCode());
        verify(fixture.mapper, never()).update(any(), any());

        when(fixture.mapper.update(any(), any())).thenReturn(1);
        PlatformAiConnectionService.ConnectionView result = fixture.service.enable(session(7L, List.of(), List.of()), 19L);
        assertEquals("ACTIVE", result.status());
        assertEquals(null, result.revokedAt());
        verify(fixture.audit).record(any(), eq("PLATFORM_AI_CONNECTION_ENABLED"),
                eq("PLATFORM_AI_CONNECTION"), eq("19"), any());
    }

    @Test
    void editingRenewsAnExpiredConnectionValidatesBoundsAndRejectsRevoked() {
        Fixture fixture = fixture();
        PlatformAiConnectionEntity connection = connection(19L, 7L);
        connection.setExpiresAt(LocalDateTime.now().minusDays(2));
        when(fixture.mapper.selectById(19L)).thenReturn(connection);
        var owner = session(7L, List.of(), List.of());

        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> fixture.service.update(owner, 19L, new PlatformAiConnectionService.UpdateConnection("  ", 30))).getStatusCode());
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> fixture.service.update(owner, 19L, new PlatformAiConnectionService.UpdateConnection("续期凭据", 181))).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> fixture.service.update(session(8L, List.of(), List.of()), 19L,
                        new PlatformAiConnectionService.UpdateConnection("续期凭据", 30))).getStatusCode());

        connection.setStatus("REVOKED");
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> fixture.service.update(owner, 19L,
                        new PlatformAiConnectionService.UpdateConnection("续期凭据", 30))).getStatusCode());

        connection.setStatus("ACTIVE");
        when(fixture.mapper.update(any(), any())).thenReturn(1);
        PlatformAiConnectionService.ConnectionView updated = fixture.service.update(
                owner, 19L, new PlatformAiConnectionService.UpdateConnection(" 我的新 Codex ", 30));
        assertEquals("我的新 Codex", updated.label());
        assertEquals("ACTIVE", updated.status());
        assertTrue(updated.expiresAt().isAfter(LocalDateTime.now().plusDays(29)));
        verify(fixture.audit).record(any(), eq("PLATFORM_AI_CONNECTION_UPDATED"),
                eq("PLATFORM_AI_CONNECTION"), eq("19"), any());
    }

    @Test
    void deletingRejectsActiveConnectionsAndAuditsNonActiveDeletion() {
        Fixture fixture = fixture();
        PlatformAiConnectionEntity active = connection(19L, 7L);
        when(fixture.mapper.selectById(19L)).thenReturn(active);
        var owner = session(7L, List.of(), List.of());

        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> fixture.service.delete(owner, 19L)).getStatusCode());
        verify(fixture.mapper, never()).update(any(), any());

        active.setStatus("REVOKED");
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> fixture.service.delete(session(8L, List.of(), List.of()), 19L)).getStatusCode());

        when(fixture.mapper.update(any(), any())).thenReturn(1);
        fixture.service.delete(owner, 19L);
        verify(fixture.audit).record(any(), eq("PLATFORM_AI_CONNECTION_DELETED"),
                eq("PLATFORM_AI_CONNECTION"), eq("19"), any());
    }

    @Test
    void detectsOutdatedPermissionSnapshotsAndSyncsWithoutChangingTokenDigest() throws Exception {
        Fixture fixture = fixture();
        PlatformAiConnectionEntity active = connection(19L, 7L);
        active.setTokenHash("digest_unchanged");
        active.setRolesJson("[\"OPERATOR\"]");
        active.setGrantsJson(fixture.json.writeValueAsString(List.of(
                grant("workflow:read", "PROJECT", "orders"),
                grant("workflow:write", "PROJECT", "orders"))));
        when(fixture.mapper.selectList(any())).thenReturn(List.of(active));
        when(fixture.mapper.selectById(19L)).thenReturn(active);

        // Permission shrinkage alone does not require manual sync (intersection already shrunk it).
        var shrunkOwner = session(7L, List.of(grant("workflow:read", "PROJECT", "orders")), List.of("OPERATOR"));
        assertFalse(fixture.service.list(shrunkOwner).get(0).permissionsOutdated());

        // New permission or broader scope marks active connection as outdated.
        var expandedOwner = session(7L, List.of(
                grant("workflow:read", "GLOBAL", "*"),
                grant("workflow:publish", "PROJECT", "orders")), List.of("OPERATOR", "DEVELOPER"));
        assertTrue(fixture.service.list(expandedOwner).get(0).permissionsOutdated());

        // Non-owner gets 404; revoked or expired connections get 409.
        assertEquals(HttpStatus.NOT_FOUND, assertThrows(ResponseStatusException.class,
                () -> fixture.service.syncPermissions(session(8L, List.of(), List.of()), 19L)).getStatusCode());
        active.setStatus("REVOKED");
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> fixture.service.syncPermissions(expandedOwner, 19L)).getStatusCode());
        active.setStatus("ACTIVE");
        active.setExpiresAt(LocalDateTime.now().minusSeconds(1));
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> fixture.service.syncPermissions(expandedOwner, 19L)).getStatusCode());

        // Active owner sync updates snapshot in place, keeps token digest, and clears outdated flag.
        active.setExpiresAt(LocalDateTime.now().plusDays(7));
        when(fixture.mapper.update(any(), any())).thenReturn(1);
        PlatformAiConnectionService.ConnectionView synced = fixture.service.syncPermissions(expandedOwner, 19L);
        assertFalse(synced.permissionsOutdated());
        assertEquals("digest_unchanged", active.getTokenHash());
        assertTrue(active.getRolesJson().contains("DEVELOPER"));
        assertTrue(active.getGrantsJson().contains("workflow:publish"));
        verify(fixture.audit).record(eq(expandedOwner), eq("PLATFORM_AI_CONNECTION_PERMISSIONS_SYNCED"),
                eq("PLATFORM_AI_CONNECTION"), eq("19"), any());
    }

    private static Fixture fixture() {
        PlatformAiConnectionMapper mapper = mock(PlatformAiConnectionMapper.class);
        PlatformUserMapper userMapper = mock(PlatformUserMapper.class);
        PlatformAuthorizationService authorization = mock(PlatformAuthorizationService.class);
        PlatformAuthAuditService audit = mock(PlatformAuthAuditService.class);
        ObjectMapper json = new ObjectMapper();
        return new Fixture(new PlatformAiConnectionService(mapper, userMapper, authorization,
                new PlatformSessionTokenCodec(), audit, json), mapper, userMapper, authorization, audit, json);
    }

    private static PlatformAiConnectionEntity connection(long id, long userId) {
        PlatformAiConnectionEntity entity = new PlatformAiConnectionEntity();
        entity.setId(id);
        entity.setUserId(userId);
        entity.setStatus("ACTIVE");
        entity.setToolKind("CODEX");
        entity.setRolesJson("[]");
        entity.setGrantsJson("[]");
        entity.setExpiresAt(LocalDateTime.now().plusDays(1));
        return entity;
    }

    private static PlatformAuthenticatedSession session(long id, List<PlatformPermissionGrant> grants, List<String> roles) {
        return new PlatformAuthenticatedSession(PlatformPrincipal.fromUser(user(id, "ACTIVE")), "pls_test",
                LocalDateTime.now().plusHours(1), roles,
                grants.stream().map(PlatformPermissionGrant::permissionCode).toList(), grants);
    }

    private static PlatformUserEntity user(long id, String status) {
        PlatformUserEntity user = new PlatformUserEntity();
        user.setId(id);
        user.setStatus(status);
        return user;
    }

    private static PlatformPermissionGrant grant(String permission, String type, String value) {
        return new PlatformPermissionGrant(permission, type, value);
    }

    private record Fixture(PlatformAiConnectionService service, PlatformAiConnectionMapper mapper,
                           PlatformUserMapper userMapper, PlatformAuthorizationService authorization,
                           PlatformAuthAuditService audit, ObjectMapper json) { }
}
