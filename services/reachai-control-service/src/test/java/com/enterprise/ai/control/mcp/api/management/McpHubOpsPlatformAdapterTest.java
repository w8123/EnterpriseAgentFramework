package com.enterprise.ai.control.mcp.api.management;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformAuthAuditService;
import com.enterprise.ai.control.mcp.application.calllog.McpCallLogReader;
import org.springframework.web.server.ResponseStatusException;
import com.enterprise.ai.control.mcp.application.overview.McpHubOverviewReader;
import com.enterprise.ai.control.mcp.application.port.McpPlatformOpsReadPort.Read;
import com.enterprise.ai.control.mcp.application.usage.UsageEvidence;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class McpHubOpsPlatformAdapterTest {
    private final McpCallLogController callLogs = mock(McpCallLogController.class);
    private final McpPlatformConversationReader conversations = mock(McpPlatformConversationReader.class);
    private final PlatformDelegatedRequestScope scope = mock(PlatformDelegatedRequestScope.class);
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final McpUsageController usage = mock(McpUsageController.class);
    private final McpHubOpsPlatformAdapter adapter = new McpHubOpsPlatformAdapter(mock(McpHubOverviewReader.class), mock(McpHubManagementAccess.class), usage,
            callLogs, mock(McpEmployeeConnectionController.class), mock(McpWriteApprovalController.class), conversations, scope);
    private final PlatformAuthenticatedSession actor = new PlatformAuthenticatedSession(new PlatformPrincipal(1L, "u", "U"), "s", null,
            List.of(), List.of("mcp-hub:read"), List.of());

    @SuppressWarnings("unchecked")
    McpHubOpsPlatformAdapterTest() {
        when(scope.run(eq(actor), any())).thenAnswer(call -> ((Function<HttpServletRequest, ResponseEntity<?>>) call.getArgument(1)).apply(request));
    }

    @Test void onlyOutboundLogsCanBeQueriedWithinTheGrantedProject() {
        var reader = mock(McpCallLogReader.class);
        var access = mock(McpHubManagementAccess.class);
        var controller = new McpCallLogController(reader, access, mock(PlatformAuthAuditService.class));
        var projectActor = new PlatformAuthenticatedSession(actor.user(), "s", null, List.of(), actor.permissions(),
                List.of(new PlatformPermissionGrant(McpHubManagementAccess.READ, "PROJECT", "orders")));
        when(access.require(request, McpHubManagementAccess.READ)).thenReturn(projectActor);
        assertEquals(400, assertThrows(ResponseStatusException.class, () -> controller.list(request,
                "orders", "INBOUND", null, null, null, null, null, null, null, 7, 50, 0)).getStatusCode().value());
        verifyNoInteractions(reader);
        var page = new McpCallLogReader.Page(List.of(), 0, 50, 0);
        when(reader.page(List.of("orders"), "OUTBOUND", null, null, null, null, null, null, null, 7, 50, 0)).thenReturn(page);
        assertEquals(page, controller.list(request, "orders", "OUTBOUND", null, null, null, null, null, null, null, 7, 50, 0));
        adapter.read(actor, Read.MCP_CALL_LOGS, null, Map.of("projectCode", "orders", "days", 7, "limit", 50, "offset", 0));
        verify(callLogs).list(request, "orders", null, null, null, null, null, null, null, null, 7, 50, 0);
    }

    @Test void callLogDetailUsesTheConsoleEndpointThatGatesBodies() {
        adapter.read(actor, Read.MCP_CALL_LOG, "12", Map.of());
        verify(callLogs).detail(request, 12L);
    }

    @Test void conversationsGoToTheRunCenterReader() {
        doReturn(ResponseEntity.ok(List.of())).when(conversations).read(actor, "sess-1", Map.of());
        assertEquals(200, adapter.read(actor, Read.CONVERSATION, "sess-1", Map.of()).getStatusCode().value());
        verifyNoInteractions(scope);
    }

    @Test void evidenceUsesTheScopedConsoleQueryAndTheOriginalReportWindow() {
        long asOf = System.currentTimeMillis();
        adapter.read(actor, Read.MCP_USAGE_EVIDENCE, null,
                Map.of("kind", "CALL", "projectCode", "orders", "asOf", asOf, "days", 14, "failures", true,
                        "toolName", "lookup", "offset", 20));
        verify(usage).evidence(request, UsageEvidence.Kind.CALL, 14, "orders", asOf, true, "lookup",
                null, null, false, 20, null, null, null, null);
    }
}
