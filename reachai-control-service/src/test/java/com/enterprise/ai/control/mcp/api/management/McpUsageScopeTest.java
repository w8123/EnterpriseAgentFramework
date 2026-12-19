package com.enterprise.ai.control.mcp.api.management;

import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.mcp.application.employee.McpWriteApprovalService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static com.enterprise.ai.control.mcp.api.management.McpHubManagementAccess.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class McpUsageScopeTest {
    private final PlatformAuthenticatedSession viewer = new PlatformAuthenticatedSession(
            new PlatformPrincipal(1L, "test", "Test"), "session", null, List.of(),
            List.of(READ, MANAGE_WRITE_APPROVALS), List.of(
            new PlatformPermissionGrant(READ, "PROJECT", "a"),
            new PlatformPermissionGrant(READ, "PROJECT", "b"),
            new PlatformPermissionGrant(MANAGE_WRITE_APPROVALS, "PROJECT", "a")));

    @Test void listTotalsAndSingleRecordsRespectTheSameGrant() {
        assertEquals(List.of("a", "b"), readableProjects(viewer, null));
        assertEquals(List.of("a"), readableProjects(viewer, " a "));
        assertThrows(ResponseStatusException.class, () -> readableProjects(viewer, "c"));
        assertThrows(ResponseStatusException.class, () -> checkProject(viewer, READ_PAYLOAD, "a"));
        assertThrows(ResponseStatusException.class, () -> checkProject(viewer, READ, null));
    }

    @Test void approvalGrantInOneProjectCannotAuthorizeAnother() {
        var request = new MockHttpServletRequest();
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, viewer);
        var service = mock(McpWriteApprovalService.class);
        var controller = new McpWriteApprovalController(service, new McpHubManagementAccess(), mock(PlatformAuthAuditService.class));
        when(service.projectCode(1L)).thenReturn("b");
        when(service.projectCode(2L)).thenReturn("c");
        controller.get(request, 1);
        verify(service).get(1, false);
        assertThrows(ResponseStatusException.class, () -> controller.approve(request, 1, null));
        assertThrows(ResponseStatusException.class, () -> controller.get(request, 2));
        verify(service, never()).approve(anyLong(), any(), any());
    }
}
