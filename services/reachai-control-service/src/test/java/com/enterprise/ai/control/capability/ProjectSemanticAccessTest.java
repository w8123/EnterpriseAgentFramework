package com.enterprise.ai.control.capability;

import com.enterprise.ai.control.client.capability.CapabilitySemanticClient;
import com.enterprise.ai.control.mcp.application.port.PageSemanticDirectory;
import com.enterprise.ai.control.identity.*;
import com.enterprise.ai.control.internalauth.InternalServiceAuthRequestAttributes;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ProjectSemanticAccessTest {
    private final CapabilitySemanticClient client = mock(CapabilitySemanticClient.class);
    private final PageSemanticDirectory pages = mock(PageSemanticDirectory.class);
    private final ProjectSemanticMcpAdapter adapter = new ProjectSemanticMcpAdapter(client, new PlatformDelegatedRequestScope());

    private static PlatformAuthenticatedSession actor(String permission) {
        return new PlatformAuthenticatedSession(new PlatformPrincipal(42L, "test", "test"), "session", null,
                List.of(), List.of(permission), List.of(new PlatformPermissionGrant(permission, "PROJECT", "orders")));
    }

    @Test void allFiveManagementOperationsRequireTheCorrectProjectGrant() {
        var read = actor("platform:read");
        var write = actor("platform:write");
        for (String suffix : List.of("", "/cards", "/glossary", "/disputes/item/resolve")) {
            String path = "/api/registry/projects/orders/semantics" + suffix;
            assertEquals(PlatformConsoleRoutePolicy.CredentialDomain.PLATFORM_SESSION,
                    PlatformConsoleRoutePolicy.credentialDomainFor(path));
            var rule = PlatformConsolePermissionPolicy.ruleFor(path).orElseThrow();
            assertTrue(PlatformConsolePermissionPolicy.admits(rule, "GET", path, read));
            assertFalse(PlatformConsolePermissionPolicy.admits(rule, "PUT", path, read));
            assertTrue(PlatformConsolePermissionPolicy.admits(rule, "PUT", path, write));
            assertFalse(PlatformConsolePermissionPolicy.admits(rule, "POST", path.replace("orders", "other"), write));
        }
        assertThrows(ResponseStatusException.class, () -> adapter.get(read, "other", Map.of()));
        assertThrows(ResponseStatusException.class, () -> adapter.upsert(read, "orders", Map.of()));
        verifyNoInteractions(client);
    }

    @Test void catalogRequestsOnlyTheVisibleCapabilitiesInItsProject() {
        var names = List.of("orders:list", "orders:total");
        new ProjectSemanticController(client, pages).cards("orders", names, null, null, 1, names.size(), null);
        verify(client).get("orders", names, null, null, 1, 2, null);
    }

    @Test void inventoryDoesNotMixProjectsOrExposeAllItemsWithEveryPage() {
        var read = actor("platform:read");
        var query = Map.<String, Object>of("displayInventory",true, "page",2, "pageSize",1);
        when(client.get("orders",null,null,null,1,0,null))
                .thenReturn(Map.of("projectId",8, "projectCode","orders", "revision",6, "displayItems",List.of("a","b"),
                        "displayIndex",Map.of("private","all")))
                .thenReturn(Map.of("projectId",8, "projectCode","other", "revision",7, "displayItems",List.of()));
        var result = (Map<?, ?>) adapter.get(read,"orders",query).getBody();
        assertEquals(2, result.get("total"));
        assertEquals(6, result.get("revision"));
        assertEquals(List.of("b"), result.get("displayItems"));
        assertFalse(result.containsKey("displayIndex"));
        assertThrows(ResponseStatusException.class, () -> adapter.get(read,"orders",query));
        assertThrows(IllegalArgumentException.class, () -> adapter.get(read,"orders",Map.of("displayInventory",true,"module","a")));
        assertThrows(IllegalArgumentException.class, () -> adapter.get(read,"orders",Map.of("displayInventory",true,"pageSize",151)));
        assertThrows(IllegalArgumentException.class, () -> adapter.get(read,"orders",Map.of("displayInventory","false")));
    }

    @Test void previewPreservesRevisionAndCannotChooseItsActorOrDeclareVerification() {
        var items = List.of(Map.of("key","monthly","title","月度金额","status","PENDING"));
        var input = Map.<String,Object>of("preview",true,"expectedRevision",0,"displayItems",items);
        var console = new ProjectSemanticController(client,pages);
        var write = actor("platform:write");
        assertThrows(ResponseStatusException.class, () -> console.glossary("orders",Map.of("displayItems",items,"verified",true)));
        assertThrows(IllegalArgumentException.class, () -> adapter.upsert(write,"orders",Map.of("preview",true)));
        var previous = RequestContextHolder.getRequestAttributes();
        try {
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
            adapter.upsert(write,"orders",input);
            console.glossary("orders",input);
        } finally {
            RequestContextHolder.setRequestAttributes(previous);
        }
        for (String source : List.of("AI","CONSOLE"))
            verify(client).upsert("orders",Map.of("source",source,"displayItems",items,"expectedRevision",0,"preview",true));
    }

    @Test void directoryForwardsScopeAndPaginationOnlyForAnExplicitProjection() {
        var controller = new ProjectSemanticController(client, pages);
        String module = "project-module:unclassified";
        var result = controller.cards("orders", null, module, "流水", 2, 150, "directory");
        assertEquals("no-store", result.getHeaders().getCacheControl());
        verify(client).get("orders", null, module, "流水", 2, 150, "directory");
        var invalid = assertThrows(ResponseStatusException.class, () ->
                controller.cards("orders", null, module, "流水", 2, 150, "unknown"));
        assertEquals(400, invalid.getStatusCode().value());
        verifyNoMoreInteractions(client);
        verifyNoInteractions(pages);
    }

    @Test void pageChoicesBelongToTheRequestedProjectAndAreNotPartOfCardData() {
        var controller = new ProjectSemanticController(client, pages);
        var choices = List.of(new PageSemanticDirectory.Page("home", "首页", "/new"));
        when(pages.active(8, "orders")).thenReturn(choices);
        when(client.get("orders", null, null, null, 1, 0, null))
                .thenReturn(Map.of("projectCode", "orders", "projectId", 8))
                .thenReturn(Map.of("projectCode", "other", "projectId", 8));
        var response = controller.overview("orders");
        assertEquals(choices, ((Map<?, ?>) response.getBody()).get("registeredPages"));
        assertThrows(ResponseStatusException.class, () -> controller.overview("orders"));
        verify(pages).active(8, "orders");
    }

    @Test void objectDictionaryUsesTheProjectWriteGrantAndTrustedSource() {
        var objects = List.of(Map.of("key","product","name","产品","identifiers",List.of(Map.of("key","id","name","内码"))));
        var input = Map.<String,Object>of("objects",objects);
        var write = actor("platform:write");
        assertThrows(ResponseStatusException.class, () -> adapter.upsert(actor("platform:read"),"orders",input));
        assertThrows(ResponseStatusException.class, () -> adapter.upsert(write,"other",input));
        var controller = new ProjectSemanticController(client,pages);
        assertThrows(ResponseStatusException.class, () -> controller.glossary("orders",Map.of("source","AI","objects",objects)));
        verifyNoInteractions(client);
        var previous = RequestContextHolder.getRequestAttributes();
        try {
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
            adapter.upsert(write,"orders",input);
        } finally {
            RequestContextHolder.setRequestAttributes(previous);
        }
        controller.glossary("orders",input);
        verify(client).upsert("orders",Map.of("source","AI","objects",objects));
        verify(client).upsert("orders",Map.of("source","CONSOLE","objects",objects));
    }

    @Test void trustedEntryDeterminesSourceAndActor() {
        var request = new MockHttpServletRequest();
        var previous = RequestContextHolder.getRequestAttributes();
        var cards = List.of(Map.of("qualifiedName", "orders:list", "summary", "明细"));
        var key = InternalServiceAuthRequestAttributes.PLATFORM_SESSION_ACTOR_ID;
        try {
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
            when(client.upsert(eq("orders"), anyMap())).thenAnswer(inv -> {
                assertEquals("42", request.getAttribute(key));
                return Map.of("revision", 2);
            });
            adapter.upsert(actor("platform:write"), "orders", Map.of("source", "CONSOLE", "updatedBy", 99, "cards", cards));
            assertNull(request.getAttribute(key));
            verify(client).upsert("orders", Map.of("source", "AI", "cards", cards));
        } finally {
            RequestContextHolder.setRequestAttributes(previous);
        }
        reset(client);
        var console = new ProjectSemanticController(client, pages);
        console.saveCard("orders", new java.util.LinkedHashMap<>(cards.get(0)));
        verify(client).upsert("orders", Map.of("source", "CONSOLE", "cards", cards));
        assertThrows(ResponseStatusException.class, () -> console.glossary("orders", Map.of("disputes", List.of())));
    }
}
