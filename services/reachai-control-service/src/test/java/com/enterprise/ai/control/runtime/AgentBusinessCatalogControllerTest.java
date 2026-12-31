package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.BusinessUserSyncService.BusinessSystemAccount;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.identity.PersonalBusinessIdentity;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory;
import com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.*;
import com.enterprise.ai.control.mcp.application.port.AgentCapabilityModulePort;
import com.enterprise.ai.control.mcp.application.employee.EmployeeOperationService.Access;
import com.enterprise.ai.control.mcp.domain.publication.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentBusinessCatalogControllerTest {
    private final RuntimeManagementAccess access = mock(RuntimeManagementAccess.class);
    private final PlatformAuthenticatedSession actor = mock(PlatformAuthenticatedSession.class);
    private final EmployeeOperationService employees = mock(EmployeeOperationService.class);
    private final AssistantCapabilityService tools = mock(AssistantCapabilityService.class);
    private final AgentCapabilityModulePort modules = mock(AgentCapabilityModulePort.class);
    private final AgentPageCatalogPort pages = mock(AgentPageCatalogPort.class);
    private final AgentBusinessReferences references = mock(AgentBusinessReferences.class);
    private final InternalToolDirectory providers = mock(InternalToolDirectory.class);
    private final BusinessApplicationDirectory applications = mock(BusinessApplicationDirectory.class);
    private final PersonalBusinessIdentity identities = mock(PersonalBusinessIdentity.class);
    private final ResourceAccessService resources = mock(ResourceAccessService.class);
    private final AgentBusinessCatalogController controller = new AgentBusinessCatalogController(
            access, employees, tools, modules,
            new AgentBusinessPublication(employees, tools, modules, pages, new com.fasterxml.jackson.databind.ObjectMapper()), references,
            providers, applications, identities, resources);
    private final Access project = new Access(7L, "shop", "商城", true, 0L);

    @BeforeEach void setUp() {
        when(access.requireProject(PlatformPermissions.AGENT_READ, 7L, "shop")).thenReturn(actor);
    }

    private AgentBusinessCatalogController.Request request(String employee, String role) {
        return new AgentBusinessCatalogController.Request(7L, "shop", "copilot", employee,
                List.of(role), Map.of(), List.of("default"), true, null, null, null);
    }

    @Test void workflowPreviewUsesOnlyTheAssignedEmployeeAndAppReadOperations() {
        var app = new Application("WORKFLOW", "wf");
        var request = new AgentBusinessCatalogController.Request(7L, "shop", null, null, null, null, null,
                false, app.kind(), app.id(), 9L);
        when(access.require(PlatformPermissions.WORKFLOW_READ)).thenReturn(actor);
        when(providers.sources(app)).thenReturn(List.of(new InternalToolDirectory.Source(7L, "shop", "商城")));
        var sources = controller.systems(app.kind(), app.id());
        verify(access).requireAction(actor, PlatformPermissions.WORKFLOW_READ, app.id(), null, null);
        assertEquals("shop", sources.getBody().get(0).projectCode());
        assertEquals("no-store", sources.getHeaders().getCacheControl());
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> controller.catalog(request)).getStatusCode().value());
        var scope = new Access(7L, "shop", "商城", true, 0L, app);
        var read = new McpToolProjection("alias", "查询", "{}", McpPublicationItemKind.CAPABILITY,
                "shop:list", null, "READ", "c".repeat(64), "READ", 1);
        var hidden = new McpToolProjection("hidden", "明细", "{}", McpPublicationItemKind.HTTP_API,
                "http-api:shop:default:" + "d".repeat(64), null, "READ", "a".repeat(64), "READ", 1);
        var items = List.of(read, hidden);
        when(employees.applicationDirectory(app, 7L, "shop")).thenReturn(Optional.of(
                new AssistantDirectory(scope, 26L, items, false)));
        when(actor.hasGlobalPermission(PlatformPermissions.BUSINESS_USER_READ)).thenReturn(true);
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> controller.catalog(request)).getStatusCode().value());
        when(resources.allows(actor, "WORKFLOW", "wf", "DEBUG")).thenReturn(true);
        assertEquals(422, assertThrows(ResponseStatusException.class,
                () -> controller.catalog(request)).getStatusCode().value());
        verifyNoInteractions(identities);
        when(applications.mayUse(9L, app)).thenReturn(true);
        var account = new BusinessSystemAccount("shop", "alice", "Alice", List.of("ops"));
        var target = new PersonalBusinessIdentity.Target("east", 12L, account);
        when(identities.resolve(9L, "shop")).thenReturn(new PersonalBusinessIdentity.Resolution(target, null));
        var system = new SystemSession(scope, new Revision(26L, 26, items), account, false);
        var session = new EmployeeSession(null, List.of(system), Map.of());
        when(employees.applicationSession(app, 7L, "shop", target, true)).thenReturn(Optional.of(session));
        when(tools.previewBytes(session)).thenReturn(Map.of("alias", 50));
        when(tools.version(scope, 26L, read)).thenReturn("e".repeat(64));
        when(tools.version(scope, 26L, hidden)).thenReturn("d".repeat(64));
        when(modules.index(7L, "shop", true, Set.of())).thenReturn(AgentCapabilityModulePort.Index.empty());
        var visible = controller.catalog(request).getBody().items();
        assertEquals(1, visible.size());
        assertEquals(50, visible.get(0).bytes());
        verifyNoInteractions(pages, references);
    }

    @Test void previewNeedsBothEmployeeReadAndProjectDebugBeforeResolvingAnEmployee() {
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> controller.catalog(request("alice", "ops"))).getStatusCode().value());
        when(actor.hasGlobalPermission(PlatformPermissions.BUSINESS_USER_READ)).thenReturn(true);
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> controller.catalog(request("alice", "ops"))).getStatusCode().value());
        verifyNoInteractions(employees, tools, pages, references);
    }

    @Test void unavailableEmployeePublicationCannotExposePageOrInterfaceInventory() {
        var response = controller.catalog(request(null, "ops"));
        assertFalse(response.getBody().opened());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        verifyNoInteractions(tools, modules, pages, references);
    }

    @Test void estimatesOnlyUseTheMatchingEmployeeAndRevisionAndWorkflowReadIsSeparate() {
        when(actor.hasGlobalPermission(PlatformPermissions.BUSINESS_USER_READ)).thenReturn(true);
        when(access.allowsProject(actor, PlatformPermissions.AGENT_DEBUG, "shop")).thenReturn(true);
        var item = new McpToolProjection("alias", "查询", "{}", McpPublicationItemKind.CAPABILITY,
                "shop:list", null, "READ", "c".repeat(64), "READ", 1);
        when(employees.assistantDirectory("shop")).thenReturn(Optional.of(
                new AssistantDirectory(project, 22L, List.of(item), true)));
        when(tools.version(project, 22L, item)).thenReturn("a".repeat(64));
        var system = new SystemSession(project, new Revision(22L, 22, List.of(item)),
                new BusinessSystemAccount("shop", "alice", "Alice", List.of("ops")), true);
        var session = new EmployeeSession(null, List.of(system), Map.of());
        when(employees.previewAssistant("shop", "alice")).thenReturn(Optional.of(session));
        when(modules.index(7L, "shop", true, Set.of())).thenReturn(AgentCapabilityModulePort.Index.empty());
        when(tools.previewBytes(session)).thenReturn(Map.of("alias", 145));
        assertEquals(422, assertThrows(ResponseStatusException.class,
                () -> controller.catalog(request("alice", "admin"))).getStatusCode().value());
        verifyNoInteractions(tools);
        var regular = controller.catalog(request(null, "ops")).getBody();
        assertNull(regular.items().get(0).bytes());
        var preview = controller.catalog(request("alice", "ops")).getBody();
        assertTrue(preview.canPreview());
        assertEquals("CAPABILITY:shop:list", preview.items().get(0).key());
        assertEquals(145, preview.items().get(0).bytes());
        verifyNoInteractions(references);
        when(employees.assistantDirectory("shop")).thenReturn(Optional.of(
                new AssistantDirectory(project, 23L, List.of(item), true)));
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> controller.catalog(request("alice", "ops"))).getStatusCode().value());
    }
}
