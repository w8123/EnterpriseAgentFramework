package com.enterprise.ai.control.mcp.application.platform;

import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.mcp.application.port.McpPlatformIdentityPort;
import com.enterprise.ai.control.mcp.application.port.McpPlatformIdentityPort.Operation;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class McpPlatformIdentityMappingServiceTest {
    private final McpPlatformIdentityPort identities = mock(McpPlatformIdentityPort.class);
    private final PlatformAiApprovalService approvals = mock(PlatformAiApprovalService.class);
    private final McpPlatformIdentityMappingService service =
            new McpPlatformIdentityMappingService(identities, approvals, new ObjectMapper());
    private final PlatformAiConnectionService.ConnectionIdentity actor =
            new PlatformAiConnectionService.ConnectionIdentity(19L, "CODEX",
                    new PlatformAuthenticatedSession(new PlatformPrincipal(42L, "operator", "操作员"), "session", null, List.of(),
                            List.of(PlatformPermissions.BUSINESS_USER_READ, PlatformPermissions.BUSINESS_USER_MANAGE), List.of()));

    @Test
    void businessIdentitySaveRunsOnceAndRefusesWhenIdentityChangedSinceReview() {
        doReturn(ResponseEntity.ok(List.of())).when(identities)
                .call(eq(actor.session()), eq(Operation.BUSINESS_USER_IDENTITIES), eq(11L), eq(Map.of()), isNull());
        Map<String, Object> fields = Map.of("appId", "yudao-erp", "externalUserId", "101");
        service.request(actor, McpPlatformIdentityMappingService.Change.BUSINESS_IDENTITY_SAVE, 11L, fields, "inv");
        @SuppressWarnings("unchecked") ArgumentCaptor<Map<String, Object>> frozen = ArgumentCaptor.forClass(Map.class);
        verify(approvals).prepare(eq(actor), eq("IDENTITY_MAPPING_CHANGE"), eq("BUSINESS_USER:11"), frozen.capture());
        when(approvals.claim(actor, "approval", "IDENTITY_MAPPING_CHANGE")).thenReturn(new PlatformAiApprovalService.Claim(
                "approval", "IDENTITY_MAPPING_CHANGE", "BUSINESS_USER:11", frozen.getValue()));

        doReturn(ResponseEntity.ok(List.of(new LinkedHashMap<>(Map.of("id", 3, "appId", "yudao-erp", "externalUserId", "999")))))
                .when(identities).call(eq(actor.session()), eq(Operation.BUSINESS_USER_IDENTITIES), eq(11L), eq(Map.of()), isNull());
        assertEquals(409, service.execute(actor, "approval").getStatusCode().value());
        verify(identities, never()).call(any(), eq(Operation.BUSINESS_IDENTITY_SAVE), any(), any(), any());

        doReturn(ResponseEntity.ok(List.of())).when(identities)
                .call(eq(actor.session()), eq(Operation.BUSINESS_USER_IDENTITIES), eq(11L), eq(Map.of()), isNull());
        doReturn(ResponseEntity.ok(Map.of("id", 9))).when(identities)
                .call(eq(actor.session()), eq(Operation.BUSINESS_IDENTITY_SAVE), eq(11L), eq(Map.of()), eq(fields));
        assertEquals(200, service.execute(actor, "approval").getStatusCode().value());
        verify(approvals).finish(actor, "approval", "SUCCEEDED", null);
    }

    @Test
    void aPagedResponseCannotBeMistakenForTheFullBindingList() {
        doReturn(ResponseEntity.ok(Map.of("records", List.of()))).when(identities)
                .call(actor.session(), Operation.BUSINESS_USER_IDENTITIES, 11L, Map.of(), null);
        assertEquals(502, service.request(actor, McpPlatformIdentityMappingService.Change.BUSINESS_IDENTITY_SAVE,
                11L, Map.of("appId", "orders", "externalUserId", "101"), "inv").getStatusCode().value());
        verifyNoInteractions(approvals);
    }

    @Test
    void lostSaveIsUnknownAndNotResent() {
        doReturn(ResponseEntity.ok(List.of())).when(identities)
                .call(eq(actor.session()), eq(Operation.BUSINESS_USER_IDENTITIES), eq(11L), eq(Map.of()), isNull());
        Map<String, Object> fields = Map.of("appId", "yudao-erp", "externalUserId", "101");
        service.request(actor, McpPlatformIdentityMappingService.Change.BUSINESS_IDENTITY_SAVE, 11L, fields, "inv");
        @SuppressWarnings("unchecked") ArgumentCaptor<Map<String, Object>> frozen = ArgumentCaptor.forClass(Map.class);
        verify(approvals).prepare(eq(actor), eq("IDENTITY_MAPPING_CHANGE"), eq("BUSINESS_USER:11"), frozen.capture());
        when(approvals.claim(actor, "approval", "IDENTITY_MAPPING_CHANGE")).thenReturn(new PlatformAiApprovalService.Claim(
                "approval", "IDENTITY_MAPPING_CHANGE", "BUSINESS_USER:11", frozen.getValue()));
        doThrow(new IllegalStateException("socket closed")).when(identities)
                .call(eq(actor.session()), eq(Operation.BUSINESS_IDENTITY_SAVE), eq(11L), eq(Map.of()), eq(fields));
        assertEquals(202, service.execute(actor, "approval").getStatusCode().value());
        verify(identities, times(1)).call(eq(actor.session()), eq(Operation.BUSINESS_IDENTITY_SAVE), eq(11L), eq(Map.of()), eq(fields));
        verify(approvals).finish(actor, "approval", "UNKNOWN", "PLATFORM_APPROVAL_EXECUTION_UNKNOWN");
    }
}
