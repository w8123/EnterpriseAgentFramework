package com.enterprise.ai.control.businessresources;

import com.enterprise.ai.common.capability.ProjectModuleCatalog.*;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Directory;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Item;
import com.enterprise.ai.control.businessresources.BusinessResourceDirectory.Project;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformDelegatedRequestScope;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.mcp.application.port.McpPlatformBusinessResourcesPort.Operation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BusinessResourceMcpAdapterTest {
    private static final String KEY = "m_" + "1".repeat(32);
    private final BusinessResourceDirectory directory = mock(BusinessResourceDirectory.class);
    private final BusinessResourceGovernance governance = new BusinessResourceGovernance(
            mock(InternalToolReleaseService.class),
            mock(com.enterprise.ai.control.pageworkbench.application.PageCatalogApplicationService.class),
            mock(com.enterprise.ai.control.pageworkbench.application.PageReviewStatusPort.class));
    private final BusinessResourceMcpAdapter adapter = new BusinessResourceMcpAdapter(directory, governance, new PlatformDelegatedRequestScope());
    private final Project project = new Project(1L, "shop", "商城", true, "REGISTERED", null, false);
    private final Entry entry = new Entry(KEY, "履约", "", "ACTIVE", 1);
    private final Directory view = new Directory(1L, "shop", "商城", true, "REGISTERED", null, false,
            List.of(entry), List.of(page(1), page(2)), null);

    private static Item page(long id) {
        return page(id, KEY, List.of());
    }

    private static Item page(long id, String primary, List<String> references) {
        return new Item("PAGE", id, "order-" + id, "订单", "ACTIVE", primary, references, 0L, false,
                "READ", null, null, "/orders", null, 2, null, null, null)
                .withStage("PENDING", "动作待核对");
    }

    private static PlatformAuthenticatedSession actor(boolean canWrite) {
        var read = new PlatformPermissionGrant("platform:read", "PROJECT", "shop");
        var write = new PlatformPermissionGrant("platform:write", "PROJECT", "shop");
        return new PlatformAuthenticatedSession(new PlatformPrincipal(7L, "developer", "开发者"),
                "test", null, List.of(), List.of(), canWrite ? List.of(read, write) : List.of(read));
    }

    @BeforeEach void request() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        when(directory.project("shop", true)).thenReturn(project);
    }

    @AfterEach void clear() { RequestContextHolder.resetRequestAttributes(); }

    @Test void checksTheActualProjectAndBothPermissionsBeforeResolvingAnything() {
        assertThrows(ResponseStatusException.class, () -> adapter.invoke(actor(true), "other", Operation.GET, Map.of()));
        assertThrows(ResponseStatusException.class, () -> adapter.invoke(actor(false), "shop", Operation.CREATE, Map.of()));
        verifyNoInteractions(directory);
    }

    @Test void limitsPageResultsAndNeverReturnsConsoleImportTokens() {
        when(directory.get(project)).thenReturn(view);
        var response = adapter.invoke(actor(true), "shop", Operation.GET, Map.of("subjectType", "PAGE",
                "moduleKey", KEY, "keyword", "ORDER", "pageSize", 1, "page", 2));
        var body = (Map<?, ?>) response.getBody();
        assertEquals(List.of(page(2)), body.get("resources"));
        assertEquals(List.of(entry), body.get("modules"));
        assertEquals(2, body.get("total"));
        assertEquals(false, body.get("hasMore"));
        assertFalse(body.toString().contains("console-import-token"));
        assertEquals(0, ((Map<?, ?>) adapter.invoke(actor(true), "shop", Operation.GET,
                Map.of("stage", "OPEN")).getBody()).get("total"));
        assertEquals(2, ((Map<?, ?>) adapter.invoke(actor(true), "shop", Operation.GET,
                Map.of("stage", "PENDING")).getBody()).get("total"));
        assertThrows(IllegalArgumentException.class, () -> adapter.invoke(actor(true), "shop", Operation.GET, Map.of("stage", "LIVE")));
        assertThrows(IllegalArgumentException.class, () -> adapter.invoke(actor(true), "shop", Operation.GET, Map.of("page", -1)));
    }

    @Test void matchesConsoleOwnershipAndReferencesBeforePagingIncludingUnassignedResources() {
        String other = "m_" + "2".repeat(32);
        var loose = page(2, null, List.of());
        var shared = page(3, other, List.of(KEY));
        var looseShared = page(4, null, List.of(KEY));
        var resources = List.of(page(1), loose, shared, looseShared, page(5, other, List.of()));
        when(directory.get(project)).thenReturn(new Directory(1L, "shop", "商城", true, "REGISTERED", null, false,
                List.of(entry), resources, null));

        var all = (Map<?, ?>) adapter.invoke(actor(true), "shop", Operation.GET, Map.of()).getBody();
        assertEquals(resources, all.get("resources"));
        var unassigned = (Map<?, ?>) adapter.invoke(actor(true), "shop", Operation.GET,
                Map.of("moduleKey", "~unassigned")).getBody();
        assertEquals(List.of(loose, looseShared), unassigned.get("resources"));
        var scoped = (Map<?, ?>) adapter.invoke(actor(true), "shop", Operation.GET,
                Map.of("moduleKey", KEY, "pageSize", 1, "page", 2)).getBody();
        assertEquals(3, scoped.get("total"));
        assertEquals(List.of(shared), scoped.get("resources"));
        assertEquals(true, scoped.get("hasMore"));
        assertThrows(IllegalArgumentException.class, () -> adapter.invoke(actor(true), "shop", Operation.GET,
                Map.of("moduleKey", " ")));
    }

    @Test void onlyReturnsEvidenceOnTheRequestedPageAndNeverTheConfirmationToken() {
        var group = new ModuleSuggestions.Group("orders", "订单", null, List.of(
                new ModuleSuggestions.Suggestion("PAGE", 1, "来源模块", false)));
        var preview = new ModuleSuggestions.Preview("human-only", List.of(group), 1,
                List.of(new ModuleSuggestions.Subject("PAGE", 2)));
        when(directory.get(project)).thenReturn(new Directory(1L, "shop", "商城", true, "REGISTERED", null, false,
                List.of(entry), view.resources(), preview));
        var result = (Map<?, ?>) adapter.invoke(actor(true), "shop", Operation.GET,
                Map.of("pageSize", 1, "page", 2)).getBody();
        var suggestions = (Map<?, ?>) result.get("moduleSuggestions");
        assertEquals(List.of(), suggestions.get("groups"));
        assertEquals(preview.unresolvedItems(), suggestions.get("unresolvedItems"));
        assertFalse(result.toString().contains("human-only"));
    }

    @Test void editsOnlyMetadataAndForwardsRevisionAndCompleteAssignments() {
        var create = new Create("履约", "");
        var update = new Update("订单", "分类", "ACTIVE", 1L);
        var assignment = new Assignments(List.of(new Assignment("PAGE", 2L, KEY, List.of(), 0L)));
        when(directory.create(project, create)).thenReturn(view);
        when(directory.update(project, KEY, update)).thenReturn(view);
        when(directory.assign(project, assignment)).thenReturn(view);
        adapter.invoke(actor(true), "shop", Operation.CREATE, Map.of("name", "履约"));
        adapter.invoke(actor(true), "shop", Operation.UPDATE, Map.of("moduleKey", KEY, "name", "订单",
                "description", "分类", "expectedRevision", 1));
        var item = new LinkedHashMap<String, Object>(Map.of("subjectType", "PAGE", "subjectId", 2,
                "expectedRevision", 0, "primaryModuleKey", KEY, "referenceModuleKeys", List.of()));
        var args = Map.<String, Object>of("items", List.of(item));
        adapter.invoke(actor(true), "shop", Operation.ASSIGN, args);
        item.put("projectId", 2);
        assertThrows(IllegalArgumentException.class, () -> adapter.invoke(actor(true), "shop", Operation.ASSIGN, args));
        item.remove("projectId");
        item.remove("primaryModuleKey");
        assertThrows(IllegalArgumentException.class, () -> adapter.invoke(actor(true), "shop", Operation.ASSIGN, args));
        item.put("primaryModuleKey", null);
        item.put("expectedRevision", 0.5);
        assertThrows(IllegalArgumentException.class, () -> adapter.invoke(actor(true), "shop", Operation.ASSIGN, args));
        verify(directory).create(project, create);
        verify(directory).update(project, KEY, update);
        verify(directory).assign(project, assignment);
    }
}
