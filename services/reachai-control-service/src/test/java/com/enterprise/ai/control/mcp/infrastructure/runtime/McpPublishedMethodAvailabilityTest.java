package com.enterprise.ai.control.mcp.infrastructure.runtime;

import com.enterprise.ai.common.capability.InternalToolContracts;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.client.capability.CapabilityProxyClient;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationRevision;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class McpPublishedMethodAvailabilityTest {
    private final CapabilityProjectOnboardingClient projects = mock(CapabilityProjectOnboardingClient.class);
    private final CapabilityProxyClient capability = mock(CapabilityProxyClient.class);
    private final McpPublishedMethodAvailability availability = new McpPublishedMethodAvailability(projects, capability);
    private static final String HASH = "f".repeat(64);

    private McpToolProjection method(String name, Long assetId) {
        return new McpToolProjection(name, "", "{}", McpPublicationItemKind.CAPABILITY, "shop:" + name,
                null, "READ", HASH, "READ", 1, null, null, assetId);
    }

    private Map<String,Object> row(String ref, long id, String created) {
        return Map.of("projectId", 7, "projectCode", "shop", "assetType", "BUSINESS_METHOD", "assetId", id,
                "qualifiedName", ref, "enabled", true, "sourceAvailability", "READY", "contractHash", HASH,
                "createTime", created);
    }

    private McpPublicationRevision revision(List<McpToolProjection> tools) {
        return new McpPublicationRevision(8L, 1L, 1, tools, "{}", LocalDateTime.parse("2026-01-01T12:00"));
    }

    @Test void aMatchingNameAndContractCannotResurrectRemovedMethods() {
        var workflow = new McpToolProjection("workflow", "", "{}", McpPublicationItemKind.WORKFLOW, "wf", 4L, "READ", null, "READ", 1);
        var original = revision(List.of(method("removed", 5L), method("replaced", 6L), method("kept", 7L),
                method("legacyReplaced", null), method("legacyKept", null), workflow));
        when(projects.getProjectByCode("shop")).thenReturn(Map.of("projectId", 7, "projectCode", "shop"));
        var rows = Map.of("shop:replaced", row("shop:replaced", 8L, "2026-01-01T12:00"),
                "shop:kept", row("shop:kept", 7L, "2026-01-01T12:00"),
                "shop:legacyReplaced", row("shop:legacyReplaced", 9L, "2026-01-01T12:01"),
                "shop:legacyKept", row("shop:legacyKept", 10L, "2025-12-01T12:00"));
        when(capability.internalToolContracts(any())).thenReturn(new InternalToolContracts.Result(7L,"shop",rows,Map.of(),List.of()));
        var filtered = availability.current(original);
        assertEquals(List.of("kept","workflow"), filtered.tools().stream().map(McpToolProjection::name).toList());
        assertThrows(com.enterprise.ai.control.mcp.domain.McpDomainException.class, () -> filtered.tool("legacyKept"));
        assertNull(original.tool("legacyKept").businessMethodAssetId());
        assertEquals(6, original.tools().size());
        when(capability.internalToolContracts(any())).thenThrow(new IllegalStateException());
        assertEquals(List.of(workflow), availability.current(original).tools());
    }

    @Test void mixedProjectDetailAndSummaryIdsCannotBindPublishedTools() {
        when(projects.getProjectByCode("shop")).thenReturn(Map.of("id", 9, "projectId", 7, "projectCode", "shop"));
        assertTrue(availability.current(revision(List.of(method("kept", 7L)))).tools().isEmpty());
        verifyNoInteractions(capability);
    }

    @Test void invalidOwnerOrAssetIdsNeverMatchByTruncation() {
        var original = revision(List.of(method("kept", 7L)));
        when(projects.getProjectByCode("shop")).thenReturn(Map.of("projectId", 7, "projectCode", "shop"));
        for (String key : List.of("projectId", "assetId")) {
            for (Object invalid : List.of("7", 7.1, new java.math.BigInteger("18446744073709551623"))) {
                var owner = new HashMap<>(row("shop:kept", 7L, "2025-01-01T00:00"));
                owner.put(key, invalid);
                when(capability.internalToolContracts(any())).thenReturn(
                        new InternalToolContracts.Result(7L, "shop", Map.of("shop:kept", owner), Map.of(), List.of()));
                assertTrue(availability.current(original).tools().isEmpty());
            }
        }
    }

    @Test void repeatedReferencesAcrossRevisionsAreFetchedOnceInBoundedBatches() {
        when(projects.getProjectByCode("shop")).thenReturn(Map.of("projectId", 7L, "projectCode", "shop"));
        var snapshot = revision(IntStream.range(0, 1333).mapToObj(i -> method("read" + i, 41L)).toList());
        when(capability.internalToolContracts(any())).thenAnswer(invocation -> {
            InternalToolContracts.Request request = invocation.getArgument(0);
            assertTrue(request.methods().size() <= InternalToolContracts.BATCH_SIZE);
            var rows = new HashMap<String,Map<String,Object>>();
            request.methods().forEach(ref -> rows.put(ref, row(ref, 41L, "2025-12-01T12:00")));
            return new InternalToolContracts.Result(7L, "shop", rows, Map.of(), List.of());
        });
        assertEquals(List.of(snapshot, snapshot), availability.current(List.of(snapshot, snapshot)));
        verify(projects).getProjectByCode("shop");
        verify(capability, times(7)).internalToolContracts(any());
    }
}
