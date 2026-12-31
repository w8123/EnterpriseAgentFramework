package com.enterprise.ai.control.aicoding.onboarding;

import com.enterprise.ai.control.mcp.application.CompositeMcpItemContractResolver;
import com.enterprise.ai.control.mcp.application.employee.McpEmployeeAccessService;
import com.enterprise.ai.control.mcp.application.port.McpClientRepository;
import com.enterprise.ai.control.mcp.application.port.McpPublicationRepository;
import com.enterprise.ai.control.mcp.application.publication.McpPrecheckService;
import com.enterprise.ai.control.mcp.application.publication.McpPublicationApplicationService;
import com.enterprise.ai.control.mcp.domain.employee.McpEmployeeAccess;
import com.enterprise.ai.control.mcp.domain.publication.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OnboardingEmployeePublicationTest {
    private final ObjectMapper json = new ObjectMapper();
    private final McpEmployeeAccessService access = mock(McpEmployeeAccessService.class);
    private final McpPublicationRepository repository = mock(McpPublicationRepository.class);
    private final CompositeMcpItemContractResolver resolver = mock(CompositeMcpItemContractResolver.class);
    private final McpPrecheckService precheck = new McpPrecheckService(repository, resolver);
    private final McpPublicationApplicationService publications = new McpPublicationApplicationService(repository,
            mock(McpClientRepository.class), precheck, resolver, json);
    private final OnboardingEmployeePublication service =
            new OnboardingEmployeePublication(access, publications, repository, precheck, json);
    private final OnboardingProjectCatalog.ProjectMeta project =
            new OnboardingProjectCatalog.ProjectMeta(1,"shop","商城",true,"java",true,null,null);
    private final List<Map<String,Object>> methods = List.of(Map.of("name","list","qualifiedName","shop:list","state","ACCEPTED"));
    private final List<McpPublicationItem> items = new ArrayList<>();
    private final ObjectNode root = json.createObjectNode();

    @BeforeEach void fixture() {
        var module = root.putArray("modules").addObject().put("moduleKey","orders").put("selected",true);
        module.putArray("capabilities").addObject().put("name","list").put("sideEffect","READ");
        module.putArray("operations").addObject().put("key","orders").put("capability","list").put("title","订单");
        var pub = new AtomicReference<>(new McpPublication(7L,"shop-employee","商城",McpPublicationStatus.DRAFT,null,null,null));
        var binding = new McpEmployeeAccess(8L,7L,1L,"shop","商城",true,true);
        when(access.findByProjectCode("shop")).thenReturn(Optional.of(binding));
        when(access.bindProjectPublication(7L,1L,"shop","商城",true,true)).thenReturn(binding);
        when(repository.findById(7L)).thenAnswer(call -> Optional.of(pub.get()));
        when(repository.findItems(7L)).thenAnswer(call -> List.copyOf(items));
        when(repository.saveItem(any())).thenAnswer(call -> {
            McpPublicationItem item = call.getArgument(0);
            var saved = new McpPublicationItem(1L,7L,item.sourceKind(),item.sourceRef(),null,null,null,true,null,null);
            items.add(saved);
            return saved;
        });
        when(repository.nextRevisionNo(7L)).thenReturn(1);
        var revision = new AtomicReference<McpPublicationRevision>();
        when(repository.saveRevision(any())).thenAnswer(call -> {
            McpPublicationRevision r = call.getArgument(0);
            revision.set(new McpPublicationRevision(9L,7L,1,r.tools(),r.riskSummaryJson(),r.publishedAt()));
            return revision.get();
        });
        when(repository.findRevision(7L,9L)).thenAnswer(call -> Optional.of(revision.get()));
        when(repository.findRevisions(7L)).thenAnswer(call -> Optional.ofNullable(revision.get()).stream().toList());
        when(repository.save(any())).thenAnswer(call -> {
            pub.set(call.getArgument(0));
            return pub.get();
        });
        when(resolver.resolve(McpPublicationItemKind.CAPABILITY,"shop:list")).thenReturn(
                new McpToolProjection("orders","订单","{}",McpPublicationItemKind.CAPABILITY,"shop:list",
                        null,"READ","a".repeat(64),"READ",1));
    }

    @Test void onlyThePreflightResolvesRemoteToolsAndTheCommitVerifiesPublishedCoverage() {
        var commit = service.prepare(project,root,null,methods);
        verify(resolver).resolve(McpPublicationItemKind.CAPABILITY,"shop:list");
        verify(repository,never()).saveRevision(any());
        clearInvocations(resolver);
        var result = commit.get();
        verifyNoInteractions(resolver);
        assertEquals(true,result.get("writeApprovalRequired"));
        assertEquals(1,items.size());
        assertEquals("shop:list",service.published(project).get(0).sourceRef());
    }

    @Test void concurrentDraftEditIsNotPublishedAlongWithTheReviewedSelection() {
        var commit = service.prepare(project,root,null,methods);
        items.add(new McpPublicationItem(2L,7L,McpPublicationItemKind.CAPABILITY,"shop:other",null,null,null,true,null,null));
        assertThrows(IllegalStateException.class,commit::get);
        verify(repository,never()).saveItem(any());
        verify(repository,never()).saveRevision(any());
        verify(access,never()).bindProjectPublication(anyLong(),any(),any(),any(),anyBoolean(),any());
    }
}
