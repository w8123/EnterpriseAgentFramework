package com.enterprise.ai.control.mcp.api.management;

import com.enterprise.ai.control.activity.ActivityConsoleController;
import com.enterprise.ai.control.activity.ActivityService;
import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.mcp.application.usage.*;
import com.enterprise.ai.control.mcp.application.employee.McpWriteApprovalService;
import com.enterprise.ai.control.mcp.application.port.McpWriteApprovalRepository;
import com.enterprise.ai.control.mcp.application.port.McpWriteApprovalRepository.WorkRow;
import java.time.LocalDateTime;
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

    private MockHttpServletRequest request(PlatformPermissionGrant... grants) {
        var request = new MockHttpServletRequest();
        var session = new PlatformAuthenticatedSession(viewer.user(), "session", null, List.of(),
                java.util.Arrays.stream(grants).map(PlatformPermissionGrant::permissionCode).toList(), List.of(grants));
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, session);
        return request;
    }

    @Test void modelAndRunReadersCannotAccessEmployeeUsageOrAuditExports() {
        var service = mock(AiUsageService.class);
        var cost = mock(AiCostService.class);
        var export = mock(AiAuditExportService.class);
        var access = new McpHubManagementAccess();
        var api = new McpUsageController(service, access, cost, export, null);
        var activity = new ActivityConsoleController(null, null, access, null);
        var model = request(new PlatformPermissionGrant(PlatformPermissions.MODEL_READ, "GLOBAL", "*"),
                new PlatformPermissionGrant(PlatformPermissions.PLATFORM_READ, "GLOBAL", "*"));
        var runs = request(new PlatformPermissionGrant(PlatformPermissions.RUNOPS_READ, "GLOBAL", "*"),
                new PlatformPermissionGrant(READ, "PROJECT", "erp"));
        for (var request : List.of(model, runs)) {
            assertThrows(ResponseStatusException.class, () -> api.report(request, 7, null));
            assertThrows(ResponseStatusException.class, () -> api.auditExport(request, 7, null, null));
            assertThrows(ResponseStatusException.class, () -> activity.report(request, 7, "hr"));
        }
        assertThrows(ResponseStatusException.class, () -> api.range(model, 7, null));
        assertThrows(ResponseStatusException.class, () -> api.cost(model, 7, null, null));
        assertTrue(api.range(runs, 7, null).systems().isEmpty());
        verifyNoInteractions(service, export, cost);
        api.cost(runs, 7, null, null);
        verify(cost).report(any(UsageWindow.class), eq(true), eq(false));
        api.cost(runs, 7, "erp", null);
        verify(cost).report(any(UsageWindow.class), eq(true), eq(true));
        api.report(runs, 7, "erp");
        verify(service).report(eq(7), eq("erp"), eq(true), any(), any());
    }

    @Test void auditLoginsRequireBothGlobalGrantsAndAnUnfilteredReport() {
        var export = mock(AiAuditExportService.class);
        when(export.export(any(UsageWindow.class), anyBoolean(), anyBoolean()))
                .thenReturn(new AiAuditExportService.Export(new byte[0], 0, false, 7, null, List.of()));
        var api = new McpUsageController(null, new McpHubManagementAccess(), null, export, mock(PlatformAuthAuditService.class));
        var mcp = new PlatformPermissionGrant(READ, "GLOBAL", "*");
        var global = request(mcp, new PlatformPermissionGrant(PlatformPermissions.PLATFORM_READ, "GLOBAL", "*"));
        api.auditExport(request(mcp), 7, null, null);
        api.auditExport(global, 7, "erp", null);
        api.auditExport(global, 7, null, null);
        verify(export, times(2)).export(any(UsageWindow.class), eq(false), eq(false));
        verify(export).export(any(UsageWindow.class), eq(false), eq(true));
    }

    @Test void usageDetailsRequireTheRequestedProjectAndChatAlsoRequiresMatchingRunAccess() {
        var service = mock(AiUsageService.class);
        var activity = mock(ActivityService.class);
        var access = new McpHubManagementAccess();
        var api = new McpUsageController(service, access, null, null, null);
        var config = new ActivityConsoleController(activity, null, access, null);
        var reader = request(new PlatformPermissionGrant(READ, "PROJECT", "erp"),
                new PlatformPermissionGrant(PlatformPermissions.RUNOPS_READ, "PROJECT", "hr"));
        long asOf = System.currentTimeMillis();
        assertThrows(ResponseStatusException.class, () -> config.setting(reader, "hr"));
        assertThrows(ResponseStatusException.class, () -> api.evidence(reader, UsageEvidence.Kind.CHAT, 7, "erp", asOf,
                false, null, null, null, false, 0, null, null, null, null));
        assertThrows(ResponseStatusException.class, () -> api.evidence(reader, UsageEvidence.Kind.CALL, 7, "hr", asOf,
                false, null, null, null, false, 0, null, null, null, null));
        assertThrows(ResponseStatusException.class, () -> api.evidence(reader, UsageEvidence.Kind.CALL, 7, "erp", 1L,
                false, null, null, null, false, 0, null, null, null, null));
        verifyNoInteractions(service, activity);
        config.setting(reader, "erp");
        verify(activity).setting("erp");
    }

    @Test void activityManagementRequiresReadAndManagerGrantsForTheSameProject() {
        var service = mock(ActivityService.class);
        var api = new ActivityConsoleController(service, null, new McpHubManagementAccess(), mock(PlatformAuthAuditService.class));
        var request = request(new PlatformPermissionGrant(READ, "PROJECT", "erp"),
                new PlatformPermissionGrant(PlatformPermissions.PLATFORM_WRITE, "GLOBAL", "*"),
                new PlatformPermissionGrant(PlatformPermissions.EMBED_MANAGE, "GLOBAL", "*"),
                new PlatformPermissionGrant(MANAGE_EMPLOYEE_CONNECTIONS, "PROJECT", "hr"));
        assertThrows(ResponseStatusException.class, () -> api.updateSetting(request, "erp", null));
        assertThrows(ResponseStatusException.class, () -> api.updateSetting(request, "hr", null));
        verifyNoInteractions(service);
        var manager = request(new PlatformPermissionGrant(READ, "PROJECT", "erp"),
                new PlatformPermissionGrant(MANAGE_WRITE_APPROVALS, "PROJECT", "erp"));
        when(service.updateSetting("erp", null, "test")).thenReturn(mock(ActivityService.Setting.class));
        api.updateSetting(manager, "erp", null);
        verify(service).updateSetting("erp", null, "test");
    }

    @Test void listTotalsAndSingleRecordsRespectTheSameGrant() {
        assertEquals(List.of("a", "b"), readableProjects(viewer, null));
        assertEquals(List.of("a"), readableProjects(viewer, " a "));
        assertThrows(ResponseStatusException.class, () -> readableProjects(viewer, "c"));
        assertThrows(ResponseStatusException.class, () -> checkProject(viewer, READ_PAYLOAD, "a"));
        assertThrows(ResponseStatusException.class, () -> checkProject(viewer, READ, null));
    }

    @Test void approvalBadgeIsLimitedToProjectsWithReadAndManageGrants() {
        var service = mock(McpWriteApprovalService.class);
        var api = new McpWriteApprovalController(service, new McpHubManagementAccess(), null, mock(PersonalBusinessIdentity.class));
        var request = request(new PlatformPermissionGrant(READ, "PROJECT", "erp"),
                new PlatformPermissionGrant(READ, "PROJECT", "hr"),
                new PlatformPermissionGrant(MANAGE_WRITE_APPROVALS, "PROJECT", "erp"),
                new PlatformPermissionGrant(MANAGE_WRITE_APPROVALS, "PROJECT", "crm"));
        api.list(request, null, "PENDING", null, 1, 0);
        verify(service).list(eq(List.of("erp", "hr")), eq("PENDING"), isNull(), eq(1), eq(0), any(), eq(List.of("erp")), eq(List.of()));
        api.list(request, "hr", "PENDING", null, 1, 0);
        verify(service).list(eq(List.of("hr")), eq("PENDING"), isNull(), eq(1), eq(0), any(), eq(List.of()), eq(List.of()));
        api.list(request(new PlatformPermissionGrant(READ, "GLOBAL", "*"),
                new PlatformPermissionGrant(MANAGE_WRITE_APPROVALS, "PROJECT", "erp")), null, "PENDING", null, 1, 0);
        verify(service).list(isNull(), eq("PENDING"), isNull(), eq(1), eq(0), any(), eq(List.of("erp")), eq(List.of()));
        when(service.projectCode(5L)).thenReturn("crm");
        assertThrows(ResponseStatusException.class, () -> api.approve(request, 5, null));
        verify(service, never()).approve(anyLong(), any(), any());
    }

    @Test void personalMcpWorkRequiresMatchingCurrentEmployeeAndReadAndManageOnTheSameProject() {
        var identities = mock(PersonalBusinessIdentity.class);
        var repository = mock(McpWriteApprovalRepository.class);
        when(identities.personnel(1L)).thenReturn(List.of(7L));
        var account = new BusinessUserSyncService.BusinessSystemAccount("a", "alice", "Alice", List.of());
        when(identities.activeTargets(1L)).thenReturn(List.of(new PersonalBusinessIdentity.Target("tenant", 7, account)));
        var now = LocalDateTime.now();
        when(repository.workRows(eq(List.of("a")),eq("test"),eq(List.of(7L)),any())).thenReturn(List.of(
                new WorkRow(1L,"a","tenant",7L,"alice","tool",null,"PENDING",null,now,now.plusDays(1)),
                new WorkRow(2L,"a","tenant",7L,"old","tool",null,"PENDING",null,now,now.plusDays(1)),
                new WorkRow(3L,"a","tenant",8L,"bob","tool",null,"PENDING",null,now,now.plusDays(1)),
                new WorkRow(4L,"b","tenant",8L,"bob","tool",null,"PENDING",null,now,now.plusDays(1)),
                new WorkRow(5L,"a","other",7L,"alice","tool",null,"PENDING",null,now,now.plusDays(1)),
                new WorkRow(6L,"a","tenant",7L,"alice","tool",null,"PENDING",null,now,now.minusDays(1))));
        var items = new McpApprovalWorkSource(repository, identities, new McpHubManagementAccess()).load(viewer);
        assertEquals(List.of("1","3","6"), items.stream().map(i -> i.ref()).toList());
        assertEquals(List.of("follow","todo","done"), items.stream().map(i -> i.state()).toList());
        assertTrue(items.get(2).report());
        assertEquals("已过期", items.get(2).status());
    }

    @Test void employeeCannotDecideTheirOwnApprovalDespiteGlobalGrants() {
        var service = mock(McpWriteApprovalService.class);
        var identities = mock(PersonalBusinessIdentity.class);
        when(identities.personnel(1L)).thenReturn(List.of(7L));
        when(service.projectCode(5L)).thenReturn("erp");
        when(service.applicant(5L)).thenReturn(7L);
        var api = new McpWriteApprovalController(service, new McpHubManagementAccess(), null, identities);
        var request = request(new PlatformPermissionGrant("*", "GLOBAL", "*"));
        assertThrows(ResponseStatusException.class, () -> api.approve(request, 5, null));
        assertThrows(ResponseStatusException.class, () -> api.reject(request, 5, null));
        verify(service, never()).approve(anyLong(), any(), any());
        verify(service, never()).reject(anyLong(), any(), any());
    }

    @Test void approvalGrantInOneProjectCannotAuthorizeAnother() {
        var request = new MockHttpServletRequest();
        request.setAttribute(PlatformConsoleAuthInterceptor.SESSION_REQUEST_ATTRIBUTE, viewer);
        var service = mock(McpWriteApprovalService.class);
        var controller = new McpWriteApprovalController(service, new McpHubManagementAccess(), mock(PlatformAuthAuditService.class), mock(PersonalBusinessIdentity.class));
        when(service.projectCode(1L)).thenReturn("b");
        when(service.projectCode(2L)).thenReturn("c");
        controller.get(request, 1);
        verify(service).get(1, false, List.of());
        assertThrows(ResponseStatusException.class, () -> controller.approve(request, 1, null));
        assertThrows(ResponseStatusException.class, () -> controller.get(request, 2));
        verify(service, never()).approve(anyLong(), any(), any());
    }
}
