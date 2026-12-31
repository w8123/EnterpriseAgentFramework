package com.enterprise.ai.control.runtime;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.identity.ResourceAccessService;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BusinessApplicationDirectoryTest {
    private static final String RESERVE = "http-api:wms:default:" + "a".repeat(64);
    final RuntimeProxyClient runtime = mock(RuntimeProxyClient.class);
    final HostedAgentAccessPort host = mock(HostedAgentAccessPort.class);
    final BusinessApplicationDirectory apps = new BusinessApplicationDirectory(mock(ResourceAccessService.class),runtime);
    final Map<String,Object> agent = Map.of("id","a","projectId",17,"projectCode","erp","keySlug","stock",
            "enabled",true,"activeConfigVersionId",31,"allowedRolesJson","[\"buyer\"]");

    BusinessApplicationDirectoryTest() {
        ReflectionTestUtils.setField(apps,"hosted",host);
        when(runtime.getAgent("a")).thenReturn(ResponseEntity.ok(agent));
    }

    @Test void onlyAnUnambiguousProjectSessionWithAnAllowedRoleResolves() {
        when(runtime.listEmbedAgentIdentities("erp","embed-identity"))
                .thenReturn(ResponseEntity.ok(List.of(agent)),ResponseEntity.ok(List.of(agent)),ResponseEntity.ok(List.of(agent,agent)));
        when(runtime.agentVersion("a",31L)).thenReturn(ResponseEntity.ok(
                Map.of("id",31,"status","ACTIVE","agentId","a","configJson","{}")));
        when(host.requireProjectLogin("erp","a","stock","s","default","e",List.of("buyer"))).thenReturn(7L);
        assertThrows(ResponseStatusException.class, () -> apps.projectEntry("erp","stock","s","default","e",List.of("visitor")));
        assertEquals(7L,apps.projectEntry("erp","stock","s","default","e",List.of("buyer")).user());
        assertThrows(ResponseStatusException.class, () -> apps.projectEntry("erp","stock","s","default","e",List.of("buyer")));
        verify(host,times(1)).requireProjectLogin("erp","a","stock","s","default","e",List.of("buyer"));
    }

    @Test void projectLoginCannotBypassThePublishedTenantAllowlist() {
        var config = """
          {"policy":{"allowedTenantIds":["other"]}}
          """;
        when(runtime.agentVersion("a",31L)).thenReturn(ResponseEntity.ok(
                Map.of("id",31,"status","ACTIVE","agentId","a","configJson",config)));
        var app = new com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application("AGENT","a");
        assertThrows(ResponseStatusException.class,() -> apps.projectEmployee(app,"31","erp","s","default","e"));
        verifyNoInteractions(host);
    }

    @Test void activeVersionWithoutWriteRequestCannotReceiveAWriteGrant() {
        var resources = mock(ResourceAccessService.class);
        var directory = new BusinessApplicationDirectory(resources,runtime);
        when(resources.isRegistered("AGENT","a")).thenReturn(true);
        when(runtime.getAgent("a")).thenReturn(ResponseEntity.ok(Map.of("id","a","enabled",true,"activeConfigVersionId",31)));
        when(runtime.agentVersion("a",31L)).thenReturn(ResponseEntity.ok(Map.of(
                "id",31,"status","ACTIVE","agentId","a","configJson","{}")));
        assertFalse(directory.declaresWrite("a","31","mall","CAPABILITY","save"));
        assertThrows(ResponseStatusException.class, () -> directory.writeGrantVersion("a","31"));
    }

    @Test void personalAndHostedFormsRespectTheSameEntryRestrictionsAsConversation() {
        var resources = mock(ResourceAccessService.class);
        var directory = new BusinessApplicationDirectory(resources,runtime);
        ReflectionTestUtils.setField(directory,"hosted",host);
        when(resources.isRegistered("AGENT","a")).thenReturn(true);
        when(resources.allowsPersonalUse(7,"AGENT","a")).thenReturn(true);
        var row = new HashMap<String,Object>(Map.of("id","a","enabled",true,"activeConfigVersionId",31));
        when(runtime.getAgent("a")).thenReturn(ResponseEntity.ok(row));
        var active = new HashMap<String,Object>(Map.of("id",31,"status","ACTIVE","agentId","a","configJson","{}"));
        when(runtime.agentVersion("a",31L)).thenReturn(ResponseEntity.ok(active));
        var app = new com.enterprise.ai.control.mcp.application.port.InternalToolDirectory.Application("AGENT","a");
        var entry = new BusinessWriteService.Entry(7,"a","31","HOSTED_APP","erp","s");
        directory.requireIndependentWritePolicy(app,"31");
        row.put("allowedRolesJson","[\"buyer\"]");
        assertThrows(ResponseStatusException.class,() -> directory.requireIndependentWritePolicy(app,"31"));
        assertThrows(ResponseStatusException.class,() -> directory.requireWriteEntry(entry,"wms"));
        row.remove("allowedRolesJson");
        active.put("configJson","""
                {"policy":{"allowedTenantIds":["other"]}}
                """);
        assertThrows(ResponseStatusException.class,() -> directory.requireIndependentWritePolicy(app,"31"));
        assertThrows(ResponseStatusException.class,() -> directory.requireWriteEntry(entry,"wms"));
        verifyNoInteractions(host);
    }

    @Test void materializingTheDefaultOwnerScopeDoesNotInvalidateAReviewedWrite() {
        var row = new HashMap<String,Object>(Map.of("agentId","a","id",31,"status","DRAFT","updatedAt","2026-12-26T03:00:00"));
        var draft = """
            {"businessDiscovery":{"sourceVersion":2,
              "writeRequests":[{"projectId":2,"projectCode":"wms","sourceKind":"HTTP_API","sourceRef":"%s"}]}}
            """.formatted(RESERVE);
        row.put("configJson",draft);
        when(runtime.agentVersion("a",31L)).thenReturn(ResponseEntity.ok(row));
        var digest = apps.writeGrantVersion("a","31");
        row.put("status","ACTIVE");
        row.put("configJson",draft.replace("\"sourceVersion\":2,", """
             "sourceVersion":2,"scope":{"projectCode":"erp","mode":"ALL","follow":"ALL",
             "modules":{},"include":[],"exclude":[],"pins":{}},
             """));
        assertEquals(digest,apps.writeGrantVersion("a","31"));
    }

    @Test void activationMetadataAndServerPinsPreserveTheCandidateButEditsInvalidateIt() {
        var row = new HashMap<String,Object>();
        row.put("agentId","a");
        row.put("id",31);
        row.put("status","DRAFT");
        var draft = """
            {"businessDiscovery":{"sourceVersion":2,"scope":{"projectCode":"erp"},
              "writeRequests":[{"projectId":2,"projectCode":"wms","sourceKind":"HTTP_API","sourceRef":"%s"}]}}
            """.formatted(RESERVE);
        row.put("configJson",draft);
        when(runtime.agentVersion("a",31L)).thenReturn(ResponseEntity.ok(row));
        assertThrows(ResponseStatusException.class, () -> apps.writeGrantVersion("a","31"));
        row.put("updatedAt","2026-12-26T03:00:00");
        var digest = apps.writeGrantVersion("a","31");
        row.put("status","ACTIVE");
        row.put("publishedBy","admin");
        row.put("configJson",draft.replace("\"erp\"","\"erp\",\"pins\":{\"CAPABILITY:read\":[\"v1\"]}"));
        assertEquals(digest,apps.writeGrantVersion("a","31"));
        assertTrue(apps.declaresWrite("a","31","wms","HTTP_API",RESERVE));
        assertFalse(apps.declaresWrite("a","31","wms","HTTP_API","http-api:wms:default:" + "b".repeat(64)));
        row.put("updatedAt","2026-12-26T03:00:01");
        assertNotEquals(digest,apps.writeGrantVersion("a","31"));
        row.put("updatedAt","2026-12-26T03:00:00");
        row.put("systemPrompt","changed");
        assertNotEquals(digest,apps.writeGrantVersion("a","31"));
        row.put("status","ARCHIVED");
        assertThrows(ResponseStatusException.class, () -> apps.writeGrantVersion("a","31"));
    }
}
