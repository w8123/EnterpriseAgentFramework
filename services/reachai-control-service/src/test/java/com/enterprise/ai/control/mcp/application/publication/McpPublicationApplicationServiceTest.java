package com.enterprise.ai.control.mcp.application.publication;

import com.enterprise.ai.control.mcp.application.CompositeMcpItemContractResolver;
import com.enterprise.ai.control.mcp.application.port.McpClientRepository;
import com.enterprise.ai.control.mcp.application.port.McpPublicationRepository;
import com.enterprise.ai.control.mcp.domain.publication.McpPublication;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItem;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationItemKind;
import com.enterprise.ai.control.mcp.domain.publication.McpPublicationStatus;
import com.enterprise.ai.control.mcp.domain.publication.McpToolProjection;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class McpPublicationApplicationServiceTest {

    @Test void currentNamesCountsAndRiskUseTheSameAvailableProjection() throws Exception {
        var repository = mock(McpPublicationRepository.class);
        var json = new ObjectMapper();
        var service = new McpPublicationApplicationService(repository, mock(McpClientRepository.class),
                mock(McpPrecheckService.class), mock(CompositeMcpItemContractResolver.class), json);
        var pub = new McpPublication(1L, "orders", "Orders", McpPublicationStatus.PUBLISHED, 7L, null, null);
        var item = new McpPublicationItem(2L, 1L, McpPublicationItemKind.CAPABILITY, "orders:list",
                "lookup", null, null, true, null, null);
        var tool = McpPrecheckService.applyOverrides(new McpToolProjection("list", "Lookup", "{}",
                McpPublicationItemKind.CAPABILITY, "orders:list", null, "READ", "f".repeat(64), "READ",
                1, null, null, 41L), item);
        assertEquals(41L, tool.businessMethodAssetId());
        var revision = new com.enterprise.ai.control.mcp.domain.publication.McpPublicationRevision(
                7L,1L,1,List.of(tool),"{\"write\":5}",java.time.LocalDateTime.now());
        when(repository.findById(1L)).thenReturn(Optional.of(pub));
        when(repository.findRevisions(1L)).thenReturn(List.of(revision));
        var detail = service.detail(1L);
        assertEquals(List.of("lookup"), detail.availableToolNames());
        assertEquals(1, detail.revisions().get(0).toolCount());
        var risk = json.readTree(detail.revisions().get(0).riskSummaryJson());
        assertEquals(1, risk.path("read").intValue());
        assertEquals(0, risk.path("write").intValue());
    }

    @Test
    void refusesAutomaticExpansionWithUnrelatedUnpublishedChanges() {
        var repository = mock(McpPublicationRepository.class);
        var precheck = mock(McpPrecheckService.class);
        var service = new McpPublicationApplicationService(repository, mock(McpClientRepository.class),
                precheck, mock(CompositeMcpItemContractResolver.class), new ObjectMapper());
        var publication = new McpPublication(1L, "orders", "Orders", McpPublicationStatus.PUBLISHED, 7L, null, null);
        var tool = new McpToolProjection("lookup", "Lookup", "{}", McpPublicationItemKind.CAPABILITY,
                "orders:lookup", null, "READ", "a".repeat(64), "READ", 1);
        var revision = new com.enterprise.ai.control.mcp.domain.publication.McpPublicationRevision(
                7L,1L,1,List.of(tool),"{}",java.time.LocalDateTime.now());
        var prepared = mock(McpPrecheckService.PreparedSources.class);
        when(repository.findRevision(1L,7L)).thenReturn(Optional.of(revision));
        when(precheck.resolveEnabledItems(publication, prepared)).thenReturn(List.of(tool));
        assertEquals(true,service.matchesPublishedRevision(publication, prepared));
        when(precheck.resolveEnabledItems(publication, prepared)).thenReturn(List.of());
        assertEquals(false,service.matchesPublishedRevision(publication, prepared));
    }


    @Test
    void listAcceptsMissingOptionalFilters() {
        McpPublicationRepository publicationRepository = mock(McpPublicationRepository.class);
        McpClientRepository clientRepository = mock(McpClientRepository.class);
        McpPrecheckService precheckService = mock(McpPrecheckService.class);
        CompositeMcpItemContractResolver contractResolver =
                mock(CompositeMcpItemContractResolver.class);
        McpPublicationRepository.Page expected =
                new McpPublicationRepository.Page(List.of(), 0);
        when(publicationRepository.findPage(null, null, 20, 0)).thenReturn(expected);
        McpPublicationApplicationService service = new McpPublicationApplicationService(
                publicationRepository, clientRepository, precheckService,
                contractResolver, new ObjectMapper());

        McpPublicationRepository.Page actual = service.list(null, null, null, null);

        assertEquals(expected, actual);
        verify(publicationRepository).findPage(null, null, 20, 0);
    }

    @Test
    void resolvePreviewUsesTheInjectedContractResolver() {
        McpPublicationRepository publicationRepository = mock(McpPublicationRepository.class);
        McpClientRepository clientRepository = mock(McpClientRepository.class);
        McpPrecheckService precheckService = mock(McpPrecheckService.class);
        CompositeMcpItemContractResolver contractResolver =
                mock(CompositeMcpItemContractResolver.class);
        McpPublication publication = new McpPublication(
                1L, "orders", "Orders MCP", McpPublicationStatus.DRAFT,
                null, null, null);
        McpPublicationItem item = new McpPublicationItem(
                10L, 1L, McpPublicationItemKind.CAPABILITY, "orders:lookup",
                "externalLookup", "External lookup", null, true, null, null);
        McpToolProjection resolved = new McpToolProjection(
                "lookup", "Lookup", "{\"type\":\"object\",\"properties\":{}}",
                McpPublicationItemKind.CAPABILITY, "orders:lookup", null, "READ", "a".repeat(64), "READ", 1);
        when(publicationRepository.findById(1L)).thenReturn(Optional.of(publication));
        when(publicationRepository.findItems(1L)).thenReturn(List.of(item));
        when(contractResolver.resolve(McpPublicationItemKind.CAPABILITY, "orders:lookup"))
                .thenReturn(resolved);
        McpPublicationApplicationService service = new McpPublicationApplicationService(
                publicationRepository, clientRepository, precheckService,
                contractResolver, new ObjectMapper());

        List<Map<String, Object>> preview = service.resolvePreview(1L);

        assertEquals(1, preview.size());
        assertEquals(true, preview.get(0).get("resolvable"));
        @SuppressWarnings("unchecked")
        Map<String, Object> tool = (Map<String, Object>) preview.get(0).get("tool");
        assertEquals("externalLookup", tool.get("name"));
        assertEquals("External lookup", tool.get("description"));
        JsonNode schema = assertInstanceOf(JsonNode.class, tool.get("inputSchema"));
        assertTrue(schema.path("properties").isObject());
        verify(contractResolver).resolve(McpPublicationItemKind.CAPABILITY, "orders:lookup");
    }
}
