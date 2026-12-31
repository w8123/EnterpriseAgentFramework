package com.enterprise.ai.control.knowledge;

import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.PlatformPermissionGrant;
import com.enterprise.ai.control.identity.PlatformPrincipal;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KnowledgeImportWorkSourceTest {
    @Test void resourceRevocationAndChangedProjectGrantsHideParsingWork() throws Exception {
        var gateway = mock(KnowledgeBizIndexGateway.class);
        var resources = mock(ResourceAccessService.class);
        var json = new ObjectMapper();
        var source = new KnowledgeImportWorkSource(gateway, resources, json, "mine");
        var read = new PlatformPermissionGrant("knowledge:read", "PROJECT", "erp");
        var actor = new PlatformAuthenticatedSession(new PlatformPrincipal(12L, "a", "a"), "id",
                LocalDateTime.now(), List.of(), List.of(), List.of(read));
        var resource = new KnowledgeImportWorkSource.Scope("42", "default", null, "RESOURCE");
        var project = new KnowledgeImportWorkSource.Scope("43", "default", "other", "PROJECT");
        var rows = List.of(new KnowledgeImportWorkSource.Job("dij_1", "a", resource, "PARSED", false, 1, 10),
                new KnowledgeImportWorkSource.Job("dij_2", "b", project, "PARSED", false, 1, 20));
        when(gateway.exchange("GET", KnowledgeBizIndexGateway.DOCUMENT_IMPORT_INTERNAL_ROOT + "/personal-work",
                "mine", "12", null, null)).thenReturn(new KnowledgeBizIndexGateway.GatewayResponse(
                        200, "application/json", json.writeValueAsBytes(Map.of("data", rows))));
        when(resources.actionsById(actor, "KNOWLEDGE")).thenReturn(Map.of("42", Set.of("READ", "WRITE")));
        assertEquals(1, source.load(actor).size());
        assertEquals("todo", source.load(actor).get(0).state());
        when(resources.actionsById(actor, "KNOWLEDGE")).thenReturn(Map.of("42", Set.of("READ")));
        assertEquals("follow", source.load(actor).get(0).state());
        when(resources.actionsById(actor, "KNOWLEDGE")).thenReturn(Map.of());
        assertTrue(source.load(actor).isEmpty());
    }
}
