package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.identity.BusinessUserSyncService.BusinessSystemAccount;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissions;
import com.enterprise.ai.control.mcp.application.employee.AssistantCapabilityService;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeProtocolService;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeProtocolService.*;
import com.enterprise.ai.control.mcp.application.port.AgentCapabilityModulePort;
import com.enterprise.ai.control.mcp.domain.employee.McpEmployeeAccess;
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
    private final McpEmployeeProtocolService employees = mock(McpEmployeeProtocolService.class);
    private final AssistantCapabilityService tools = mock(AssistantCapabilityService.class);
    private final AgentCapabilityModulePort modules = mock(AgentCapabilityModulePort.class);
    private final AgentPageCatalogPort pages = mock(AgentPageCatalogPort.class);
    private final AgentBusinessReferences references = mock(AgentBusinessReferences.class);
    private final AgentBusinessCatalogController controller = new AgentBusinessCatalogController(
            access, employees, tools, modules, pages, references);
    private final McpEmployeeAccess project = new McpEmployeeAccess(1L, 12L, 7L, "shop", "商城", true);

    @BeforeEach void setUp() {
        when(access.requireProject(PlatformPermissions.AGENT_READ, 7L, "shop")).thenReturn(actor);
    }

    private AgentBusinessCatalogController.Request request(String employee, String role) {
        return new AgentBusinessCatalogController.Request(7L, "shop", "copilot", employee,
                List.of(role), Map.of(), List.of("default"), true);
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
                new AssistantDirectory(project, 22L, List.of(item))));
        var revision = mock(McpPublicationRevision.class);
        when(revision.id()).thenReturn(22L);
        var system = new SystemSession(project, null, revision,
                new BusinessSystemAccount("shop", "alice", "Alice", List.of("ops")));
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
        when(revision.id()).thenReturn(23L);
        assertEquals(409, assertThrows(ResponseStatusException.class,
                () -> controller.catalog(request("alice", "ops"))).getStatusCode().value());
    }
}
