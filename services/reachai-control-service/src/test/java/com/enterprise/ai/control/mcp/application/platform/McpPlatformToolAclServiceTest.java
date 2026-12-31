package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.governance.ControlToolAclPlatformOperations;
import com.enterprise.ai.control.governance.ControlToolAclPlatformOperations.Operation;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.junit.jupiter.api.Assertions.*;

class McpPlatformToolAclServiceTest {
    private final ControlToolAclPlatformOperations port = mock(ControlToolAclPlatformOperations.class);
    private final PlatformAiApprovalService approvals = mock(PlatformAiApprovalService.class);
    private final McpPlatformToolAclService service = new McpPlatformToolAclService(port, approvals, new ObjectMapper());
    private final PlatformAiConnectionService.ConnectionIdentity actor = new PlatformAiConnectionService.ConnectionIdentity(19L, "CODEX",
            new PlatformAuthenticatedSession(new PlatformPrincipal(42L, "operator", "操作员"), "session", null, List.of(), List.of(), List.of()));

    @Test void createNormalizesTheRuleAndRefusesUnknownFields() {
        service.request(actor, Operation.CREATE, null, Map.of("roleCode", " sales ", "targetName", "create_customer", "targetKind", "tool", "permission", "allow", "enabled", true),
                "00000000-0000-0000-0000-000000000001");
        ArgumentCaptor<Map<String, Object>> frozen = captor();
        verify(approvals).prepare(eq(actor), eq("TOOL_ACL_CHANGE"), eq("TOOL_ACL:NEW"), frozen.capture());
        Map<?, ?> after = (Map<?, ?>) frozen.getValue().get("after");
        assertEquals("sales", after.get("roleCode"));
        assertEquals("ALLOW", after.get("permission"));
        assertEquals("TOOL", after.get("targetKind"));
        assertEquals(true, after.get("enabled"));
        assertEquals(400, service.request(actor, Operation.CREATE, null, Map.of("roleCode", "sales", "targetName", "x", "permission", "allow", "enabled", true, "targetKind", "tool", "id", 9),
                "00000000-0000-0000-0000-000000000002").getStatusCode().value());
        verifyNoMoreInteractions(approvals);
        when(approvals.claim(actor, "new", "TOOL_ACL_CHANGE"))
                .thenReturn(new PlatformAiApprovalService.Claim("new", "TOOL_ACL_CHANGE", "TOOL_ACL:NEW", frozen.getValue()));
        doReturn(ResponseEntity.status(409).build()).when(port)
                .change(eq(actor.session()), eq(Operation.CREATE), isNull(), isNull(), argThat(after::equals));
        assertEquals(409, service.execute(actor, "new").getStatusCode().value());
        verify(approvals).finish(actor, "new", "FAILED", "PLATFORM_APPROVAL_TOOL_ACL_REJECTED");
    }

    @Test void incompleteRulesAndTruncatedProjectIdsCannotReachApproval() {
        var rule = Map.<String, Object>of("roleCode", "sales", "targetName", "x", "targetKind", "TOOL",
                "permission", "DENY", "enabled", false);
        for (String field : List.of("targetKind", "permission", "enabled")) {
            var missing = new LinkedHashMap<>(rule);
            missing.remove(field);
            assertEquals(400, service.request(actor, Operation.CREATE, null, missing, "inv").getStatusCode().value());
        }
        var batch = Map.<String, Object>of("roleCode", "sales", "targets", List.of(Map.of("kind", "TOOL", "name", "x")));
        assertEquals(400, service.requestBatch(actor, batch, "inv").getStatusCode().value());
        assertEquals(400, service.requestBatch(actor, Map.of("roleCode", "sales", "permission", "ALLOW",
                "targets", List.of(Map.of("name", "x"))), "inv").getStatusCode().value());
        for (Object id : List.of(8.5, "8", new java.math.BigInteger("18446744073709551624"))) {
            var command = new LinkedHashMap<>(rule);
            command.put("projectId", id);
            assertEquals(400, service.request(actor, Operation.CREATE, null, command, "inv").getStatusCode().value());
            var bulk = new LinkedHashMap<>(batch);
            bulk.put("permission", "ALLOW");
            bulk.put("projectId", id);
            assertEquals(400, service.requestBatch(actor, bulk, "inv").getStatusCode().value());
        }
        verifyNoInteractions(approvals, port);
    }

    @Test void missingUpdateFieldsPreserveDisabledProjectScopeAndToggleNeedsAnExplicitBoolean() {
        var previous = stored(false, "v1");
        previous.put("projectId", 8L);
        previous.put("projectCode", "orders");
        doReturn(ResponseEntity.ok(previous)).when(port).find(actor.session(), 5L);
        assertEquals(400, service.request(actor, Operation.TOGGLE, 5L, Map.of(), "inv").getStatusCode().value());
        verifyNoInteractions(approvals);
        service.request(actor, Operation.UPDATE, 5L, Map.of("roleCode", "sales", "targetKind", "TOOL",
                "targetName", "x", "permission", "DENY"), "inv");
        var frozen = captor();
        verify(approvals).prepare(eq(actor), eq("TOOL_ACL_CHANGE"), eq("TOOL_ACL:5"), frozen.capture());
        var after = (Map<?, ?>) frozen.getValue().get("after");
        assertEquals(false, after.get("enabled"));
        assertEquals(8, after.get("projectId"));
        assertEquals("orders", after.get("projectCode"));
    }

    @Test void batchGrantFreezesTheRulesItWouldOverwriteAndRunsOnce() {
        var existing = new ArrayList<Map<String, Object>>(List.of(Map.of("id", 3, "roleCode", "sales", "targetName", "create_customer", "permission", "DENY")));
        doAnswer(call -> existing).when(port).batchExisting(eq(actor.session()), eq("sales"), isNull(), isNull(), any());
        service.requestBatch(actor, Map.of("roleCode", "sales", "permission", "allow", "targets", List.of(Map.of("kind", "tool", "name", "create_customer"), Map.of("kind", "tool", "name", "query_stock"))),
                "00000000-0000-0000-0000-000000000003");
        ArgumentCaptor<Map<String, Object>> frozen = captor();
        verify(approvals).prepare(eq(actor), eq("TOOL_ACL_CHANGE"), eq("TOOL_ACL:BATCH"), frozen.capture());
        assertEquals(1, ((List<?>) frozen.getValue().get("overwritten")).size());
        assertEquals("ALLOW", ((Map<?, ?>) frozen.getValue().get("after")).get("permission"));
        when(approvals.claim(actor, "approval", "TOOL_ACL_CHANGE"))
                .thenReturn(new PlatformAiApprovalService.Claim("approval", "TOOL_ACL_CHANGE", "TOOL_ACL:BATCH", frozen.getValue()));

        existing.add(Map.of("id", 4, "roleCode", "sales", "targetName", "query_stock", "permission", "DENY"));
        assertEquals(409, service.execute(actor, "approval").getStatusCode().value());
        verify(port, never()).grantBatch(any(), any(), any());

        existing.remove(1);
        doReturn(ResponseEntity.ok(Map.of("ok", true, "count", 2))).when(port).grantBatch(eq(actor.session()), any(), eq(existing));
        assertEquals(200, service.execute(actor, "approval").getStatusCode().value());
        verify(approvals).finish(actor, "approval", "SUCCEEDED", null);
        assertEquals(400, service.requestBatch(actor, Map.of("roleCode", "sales", "permission", "ALLOW", "targets", List.of(Map.of("kind", "TOOL", "name", "a"), Map.of("kind", "TOOL", "name", "a"))),
                "00000000-0000-0000-0000-000000000004").getStatusCode().value());
    }

    @Test void aRuleChangedByAnotherPersonIsRefusedBeforeDispatch() {
        doReturn(ResponseEntity.ok(stored(true, "2026-10-30T10:00:00"))).when(port).find(actor.session(), 5L);
        service.request(actor, Operation.TOGGLE, 5L, Map.of("enabled", false), "00000000-0000-0000-0000-000000000001");
        ArgumentCaptor<Map<String, Object>> frozen = captor();
        verify(approvals).prepare(any(), any(), eq("TOOL_ACL:5"), frozen.capture());
        when(approvals.claim(actor, "approval", "TOOL_ACL_CHANGE"))
                .thenReturn(new PlatformAiApprovalService.Claim("approval", "TOOL_ACL_CHANGE", "TOOL_ACL:5", frozen.getValue()));
        doReturn(ResponseEntity.ok(stored(true, "2026-10-30T10:05:00"))).when(port).find(actor.session(), 5L);
        assertEquals(409, service.execute(actor, "approval").getStatusCode().value());
        verify(approvals).finish(actor, "approval", "FAILED", "PLATFORM_APPROVAL_PRE_DISPATCH_FAILED");
        verify(port, never()).change(any(), any(), any(), any(), any());
    }

    @Test void changedUnderLockRejectsTheExactApprovedBeforeAndToggleInOrder() {
        var original = stored(true, "2026-10-30T10:00:00");
        doReturn(ResponseEntity.ok(original)).when(port).find(actor.session(), 5L);
        service.request(actor, Operation.TOGGLE, 5L, Map.of("enabled", false), "inv");
        var frozen = captor();
        verify(approvals).prepare(any(), any(), eq("TOOL_ACL:5"), frozen.capture());
        when(approvals.claim(actor, "approval", "TOOL_ACL_CHANGE"))
                .thenReturn(new PlatformAiApprovalService.Claim("approval", "TOOL_ACL_CHANGE", "TOOL_ACL:5", frozen.getValue()));
        var expectedBefore = new LinkedHashMap<>(original);
        expectedBefore.remove("id");
        doThrow(new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT))
                .when(port).change(actor.session(), Operation.TOGGLE, 5L, expectedBefore, Map.of("enabled", false));
        var result = service.execute(actor, "approval");
        assertEquals(409, result.getStatusCode().value());
        assertEquals(Map.of("code", "TOOL_ACL_CHANGED"), result.getBody());
        verify(port).change(actor.session(), Operation.TOGGLE, 5L, expectedBefore, Map.of("enabled", false));
        verify(approvals).finish(actor, "approval", "FAILED", "PLATFORM_APPROVAL_TOOL_ACL_REJECTED");
    }

    @Test void batchConflictUnderLockUsesTheReviewedRowsAndStops() {
        var existing = List.of(Map.<String, Object>of("id", 3, "roleCode", "sales", "targetName", "order", "permission", "DENY"));
        doReturn(existing).when(port).batchExisting(eq(actor.session()), eq("sales"), isNull(), isNull(), any());
        service.requestBatch(actor, Map.of("roleCode", "sales", "permission", "ALLOW",
                "targets", List.of(Map.of("kind", "TOOL", "name", "order"))), "inv");
        var frozen = captor();
        verify(approvals).prepare(any(), any(), eq("TOOL_ACL:BATCH"), frozen.capture());
        when(approvals.claim(actor, "batch", "TOOL_ACL_CHANGE"))
                .thenReturn(new PlatformAiApprovalService.Claim("batch", "TOOL_ACL_CHANGE", "TOOL_ACL:BATCH", frozen.getValue()));
        doThrow(new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT))
                .when(port).grantBatch(eq(actor.session()), argThat(frozen.getValue().get("after")::equals), eq(existing));
        assertEquals(409, service.execute(actor, "batch").getStatusCode().value());
        verify(port).grantBatch(eq(actor.session()), argThat(frozen.getValue().get("after")::equals), eq(existing));
        verify(approvals).finish(actor, "batch", "FAILED", "PLATFORM_APPROVAL_TOOL_ACL_REJECTED");
    }

    @Test void approvedDeleteRunsOnceAndALostResultIsUnknown() {
        doReturn(ResponseEntity.ok(stored(true, "2026-10-30T10:00:00"))).when(port).find(actor.session(), 5L);
        service.request(actor, Operation.DELETE, 5L, null, "00000000-0000-0000-0000-000000000001");
        ArgumentCaptor<Map<String, Object>> frozen = captor();
        verify(approvals).prepare(any(), any(), any(), frozen.capture());
        when(approvals.claim(actor, "approval", "TOOL_ACL_CHANGE"))
                .thenReturn(new PlatformAiApprovalService.Claim("approval", "TOOL_ACL_CHANGE", "TOOL_ACL:5", frozen.getValue()));
        doThrow(new IllegalStateException("db")).when(port).change(eq(actor.session()), eq(Operation.DELETE), eq(5L),
                argThat(frozen.getValue().get("before")::equals), eq(Map.of()));
        assertEquals(202, service.execute(actor, "approval").getStatusCode().value());
        verify(approvals).finish(actor, "approval", "UNKNOWN", "PLATFORM_APPROVAL_EXECUTION_UNKNOWN");
        verify(port, times(1)).change(any(), any(), any(), any(), any());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ArgumentCaptor<Map<String, Object>> captor() { return (ArgumentCaptor) ArgumentCaptor.forClass(Map.class); }

    private static Map<String, Object> stored(boolean enabled, String updatedAt) {
        var row = new LinkedHashMap<String, Object>();
        row.put("id", 5); row.put("roleCode", "sales"); row.put("projectId", null); row.put("projectCode", null);
        row.put("targetKind", "TOOL"); row.put("targetName", "create_customer"); row.put("permission", "ALLOW"); row.put("note", null);
        row.put("enabled", enabled); row.put("updatedAt", updatedAt);
        return row;
    }
}
