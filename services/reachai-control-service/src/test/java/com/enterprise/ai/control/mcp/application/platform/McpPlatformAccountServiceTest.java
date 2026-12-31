package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.mcp.application.port.McpPlatformAccountPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformAccountPort.Operation;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

class McpPlatformAccountServiceTest {
    private final McpPlatformAccountPort port = mock(McpPlatformAccountPort.class);
    private final PlatformAiApprovalService approvals = mock(PlatformAiApprovalService.class);
    private final McpPlatformAccountService service = new McpPlatformAccountService(port, approvals, new ObjectMapper());
    private final PlatformAiConnectionService.ConnectionIdentity admin = identity(new PlatformPermissionGrant("platform:admin", "GLOBAL", "*"));

    @Test void readsAndChangesNeedGlobalPlatformAdmin() {
        var projectAdmin = identity(new PlatformPermissionGrant("platform:admin", "PROJECT", "orders"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> service.users(projectAdmin, null, 10));
        assertEquals(403, service.request(projectAdmin, McpPlatformAccountService.Change.REVOKE_SESSIONS, 7L, Map.of(), "u").getStatusCode().value());
        verifyNoInteractions(port, approvals);
    }

    @Test void neverChangesItsOwnersAccountOrARoleItsOwnerHolds() {
        stubDirectory("张三");
        var self = service.request(admin, McpPlatformAccountService.Change.REPLACE_GRANTS, 42L,
                Map.of("grants", List.of(Map.of("roleId", 1, "scopeType", "GLOBAL", "scopeValue", "*"))), "u");
        assertEquals(403, self.getStatusCode().value());
        assertEquals(Map.of("code", "PLATFORM_ACCOUNT_SELF_CHANGE_FORBIDDEN"), self.getBody());
        assertEquals(403, service.request(admin, McpPlatformAccountService.Change.UPDATE_ROLE, 1L, Map.of("roleName", "新名"), "u").getStatusCode().value());
        verifyNoInteractions(approvals);
    }

    @Test void updateFreezesTheAccountAndRefusesDriftBeforeDispatch() {
        stubDirectory("张三");
        service.request(admin, McpPlatformAccountService.Change.UPDATE_USER, 7L, Map.of("status", "DISABLED"), "inv");
        @SuppressWarnings("unchecked") ArgumentCaptor<Map<String, Object>> frozen = ArgumentCaptor.forClass(Map.class);
        verify(approvals).prepare(eq(admin), eq("ACCOUNT_CHANGE"), eq("PLATFORM_USER:7"), frozen.capture());
        var before = (Map<?, ?>) frozen.getValue().get("before");
        assertFalse(before.containsKey("lastLoginAt"));
        assertFalse(before.containsKey("activeSessionCount"));
        assertEquals("DISABLED", ((Map<?, ?>) frozen.getValue().get("after")).get("status"));
        assertEquals("张三", ((Map<?, ?>) frozen.getValue().get("after")).get("displayName"));
        when(approvals.claim(admin, "approval", "ACCOUNT_CHANGE"))
                .thenReturn(new PlatformAiApprovalService.Claim("approval", "ACCOUNT_CHANGE", "PLATFORM_USER:7", frozen.getValue()));

        stubDirectory("别人改过");
        assertEquals(409, service.execute(admin, "approval").getStatusCode().value());
        verify(approvals).finish(admin, "approval", "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
        verify(port, never()).call(any(), eq(Operation.UPDATE_USER), any(), any(), any());

        stubDirectory("张三");
        doReturn(ResponseEntity.ok(Map.of("id", 7))).when(port).call(any(), eq(Operation.UPDATE_USER), eq(7L), any(), any());
        assertEquals(200, service.execute(admin, "approval").getStatusCode().value());
        verify(approvals).finish(admin, "approval", "SUCCEEDED", null);

        doThrow(new RuntimeException("lost")).when(port).call(any(), eq(Operation.UPDATE_USER), eq(7L), any(), any());
        assertEquals(202, service.execute(admin, "approval").getStatusCode().value());
        verify(approvals).finish(admin, "approval", "UNKNOWN", "PLATFORM_APPROVAL_EXECUTION_UNKNOWN");
    }

    @Test void grantsAreLabelledForReviewButDispatchedAsCommands() {
        stubDirectory("张三");
        service.request(admin, McpPlatformAccountService.Change.REPLACE_GRANTS, 7L,
                Map.of("grants", List.of(Map.of("roleId", 2, "scopeType", "PROJECT", "scopeValue", "orders"))), "inv");
        @SuppressWarnings("unchecked") ArgumentCaptor<Map<String, Object>> frozen = ArgumentCaptor.forClass(Map.class);
        verify(approvals).prepare(eq(admin), eq("ACCOUNT_CHANGE"), eq("PLATFORM_USER:7"), frozen.capture());
        var grant = (Map<?, ?>) ((List<?>) ((Map<?, ?>) frozen.getValue().get("after")).get("grants")).get(0);
        assertEquals("DEVELOPER", grant.get("roleCode"));
        when(approvals.claim(admin, "approval", "ACCOUNT_CHANGE"))
                .thenReturn(new PlatformAiApprovalService.Claim("approval", "ACCOUNT_CHANGE", "PLATFORM_USER:7", frozen.getValue()));
        assertEquals("13", frozen.getValue().get("directoryRevision"));
        doReturn(ResponseEntity.ok(List.of())).when(port).replaceGrants(any(), eq(7L), eq("13"), any());
        assertEquals(200, service.execute(admin, "approval").getStatusCode().value());
        verify(port).replaceGrants(eq(admin.session()), eq(7L), eq("13"),
                eq(List.of(Map.of("roleId", 2, "scopeType", "PROJECT", "scopeValue", "orders"))));
        assertEquals(400, service.request(admin, McpPlatformAccountService.Change.REPLACE_GRANTS, 7L,
                Map.of("grants", List.of(Map.of("roleId", 99, "scopeType", "GLOBAL", "scopeValue", "*"))), "u").getStatusCode().value());
    }

    @Test void incompleteOrInvalidScopesNeverReachApproval() {
        stubDirectory("张三");
        for (var grant : List.of(
                Map.of("scopeType", "GLOBAL", "scopeValue", "*"),
                Map.of("roleId", 2, "scopeValue", "*"),
                Map.of("roleId", 2, "scopeType", "GLOBAL"),
                Map.of("roleId", 2, "scopeType", "GLOBAL", "scopeValue", "orders"),
                Map.of("roleId", 2, "scopeType", "PROJECT", "scopeValue", " "),
                Map.of("roleId", 2, "scopeType", "PROJECT", "scopeValue", 123),
                Map.of("roleId", 2, "scopeType", "UNKNOWN", "scopeValue", "*"),
                Map.of("roleId", 2, "scopeType", "INDEPENDENT", "scopeValue", "orders"))) {
            assertEquals(400, service.request(admin, McpPlatformAccountService.Change.REPLACE_GRANTS, 7L,
                    Map.of("grants", List.of(grant)), "grant").getStatusCode().value(), grant.toString());
        }
        verifyNoInteractions(approvals);
        verify(port, never()).replaceGrants(any(), anyLong(), any(), any());
    }

    @Test void globalGrantRequiresTheReviewedWildcardOnReplay() {
        stubDirectory("张三");
        var grants = List.of(Map.<String, Object>of("roleId", 1, "scopeType", "GLOBAL", "scopeValue", "*"));
        assertEquals(200, service.request(admin, McpPlatformAccountService.Change.REPLACE_GRANTS, 7L,
                Map.of("grants", grants), "grant").getStatusCode().value());
        @SuppressWarnings("unchecked") ArgumentCaptor<Map<String, Object>> frozen = ArgumentCaptor.forClass(Map.class);
        verify(approvals).prepare(eq(admin), eq("ACCOUNT_CHANGE"), eq("PLATFORM_USER:7"), frozen.capture());
        when(approvals.claim(admin, "ok", "ACCOUNT_CHANGE"))
                .thenReturn(new PlatformAiApprovalService.Claim("ok", "ACCOUNT_CHANGE", "PLATFORM_USER:7", frozen.getValue()));
        doReturn(ResponseEntity.ok(List.of())).when(port).replaceGrants(any(), eq(7L), eq("13"), any());
        assertEquals(200, service.execute(admin, "ok").getStatusCode().value());
        verify(port).replaceGrants(eq(admin.session()), eq(7L), eq("13"), eq(grants));

        var broken = new LinkedHashMap<>(frozen.getValue());
        broken.put("request", Map.of("grants", List.of(Map.of("roleId", 1, "scopeType", "GLOBAL"))));
        when(approvals.claim(admin, "bad", "ACCOUNT_CHANGE"))
                .thenReturn(new PlatformAiApprovalService.Claim("bad", "ACCOUNT_CHANGE", "PLATFORM_USER:7", broken));
        assertEquals(400, service.execute(admin, "bad").getStatusCode().value());
        verify(approvals).finish(admin, "bad", "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
        verify(port, times(1)).replaceGrants(any(), anyLong(), any(), any());
    }

    @Test void accountAndIdentitySchemasRequireAllScopeAndIdentityFields() {
        var schema = new com.fasterxml.jackson.databind.ObjectMapper();
        var grant = schema.valueToTree(McpPlatformInputSchemas.account()).at("/properties/grants/items");
        assertEquals(schema.valueToTree(List.of("roleId", "scopeType", "scopeValue")), grant.get("required"));
        var identity = schema.valueToTree(McpPlatformInputSchemas.identity());
        assertEquals(schema.valueToTree(List.of("appId", "externalUserId")), identity.get("required"));
        assertEquals("string", identity.at("/properties/deptId/type").asText());
    }

    @Test void missingOrChangedRevisionRefusesGrantsBeforeDispatch() {
        var request = Map.<String, Object>of("grants", List.of());
        var change = McpPlatformAccountService.Change.REPLACE_GRANTS;
        for (String missing : Arrays.asList(null, "", "bad", "12,13")) {
            stubDirectory("张三", missing);
            assertEquals(409, service.request(admin, change, 7L, request, "inv").getStatusCode().value());
        }
        verifyNoInteractions(approvals);
        stubDirectory("张三");
        assertEquals(400, service.request(admin, change, 7L,
                Map.of("grants", List.of(), "directoryRevision", "21"), "inv").getStatusCode().value());
        service.request(admin, change, 7L, request, "inv");
        @SuppressWarnings("unchecked") ArgumentCaptor<Map<String, Object>> snapshot = ArgumentCaptor.forClass(Map.class);
        verify(approvals).prepare(eq(admin), eq("ACCOUNT_CHANGE"), eq("PLATFORM_USER:7"), snapshot.capture());
        var frozen = snapshot.getValue();
        var invalid = new LinkedHashMap<>(frozen);
        invalid.remove("directoryRevision");
        when(approvals.claim(admin, "stale", "ACCOUNT_CHANGE"))
                .thenReturn(new PlatformAiApprovalService.Claim("stale", "ACCOUNT_CHANGE", "PLATFORM_USER:7", frozen));
        when(approvals.claim(admin, "missing", "ACCOUNT_CHANGE"))
                .thenReturn(new PlatformAiApprovalService.Claim("missing", "ACCOUNT_CHANGE", "PLATFORM_USER:7", invalid));
        assertEquals(409, service.execute(admin, "missing").getStatusCode().value());
        stubDirectory("张三", "14");
        assertEquals(409, service.execute(admin, "stale").getStatusCode().value());
        verify(approvals).finish(admin, "stale", "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
        verify(port, never()).replaceGrants(any(), anyLong(), any(), any());
    }

    @Test void invalidRoleAndPermissionIdsCannotSelectAnotherAccountResource() {
        stubDirectory("张三");
        doReturn(ResponseEntity.ok(List.of(Map.of("id", 2, "permissionCode", "platform:read"))))
                .when(port).call(any(), eq(Operation.PERMISSIONS), isNull(), any(), isNull());
        for (Object id : List.of("2", 2.5, new java.math.BigInteger("18446744073709551618"))) {
            assertEquals(400, service.request(admin, McpPlatformAccountService.Change.REPLACE_GRANTS, 7L,
                    Map.of("grants", List.of(Map.of("roleId", id, "scopeType", "GLOBAL", "scopeValue", "*"))), "inv").getStatusCode().value());
            assertEquals(400, service.request(admin, McpPlatformAccountService.Change.CREATE_ROLE, null,
                    Map.of("roleCode", "ADMIN", "roleName", "Admin", "permissionIds", List.of(id)), "inv")
                    .getStatusCode().value());
        }
        verifyNoInteractions(approvals);
    }

    private void stubDirectory(String displayName) {
        stubDirectory(displayName, "13");
    }

    private void stubDirectory(String displayName, String revision) {
        var other = new LinkedHashMap<String, Object>();
        other.put("id", 7); other.put("username", "dev01"); other.put("displayName", displayName); other.put("email", null);
        other.put("mobile", null); other.put("status", "ACTIVE"); other.put("lastLoginAt", UUID.randomUUID().toString());
        other.put("activeSessionCount", new Random().nextInt(5)); other.put("grants", List.of());
        var self = Map.of("id", 42, "username", "operator", "displayName", "操作员", "status", "ACTIVE",
                "grants", List.of(Map.of("roleId", 1, "roleCode", "PLATFORM_ADMIN", "scopeType", "GLOBAL", "scopeValue", "*")));
        var users = ResponseEntity.ok();
        if (revision != null) users.header(McpPlatformAccountPort.DIRECTORY_REVISION, revision);
        doReturn(users.body(List.of(self, other))).when(port).call(any(), eq(Operation.USERS), isNull(), any(), isNull());
        doReturn(ResponseEntity.ok(List.of(
                Map.of("id", 1, "roleCode", "PLATFORM_ADMIN", "roleName", "平台管理员", "status", "ACTIVE", "userCount", 1),
                Map.of("id", 2, "roleCode", "DEVELOPER", "roleName", "开发人员", "status", "ACTIVE", "userCount", 3))))
                .when(port).call(any(), eq(Operation.ROLES), isNull(), any(), isNull());
    }

    private static PlatformAiConnectionService.ConnectionIdentity identity(PlatformPermissionGrant grant) {
        return new PlatformAiConnectionService.ConnectionIdentity(19L, "CODEX", new PlatformAuthenticatedSession(
                new PlatformPrincipal(42L, "operator", "操作员"), "session", null, List.of(), List.of(), List.of(grant)));
    }
}
