package com.enterprise.ai.internal;

import com.enterprise.ai.domain.dto.RetrievalTestResponse;
import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.internalauth.KnowledgeInternalAuthFilter;
import com.enterprise.ai.repository.KnowledgeBaseRepository;
import com.enterprise.ai.retrieval.KnowledgeRetrievalCore;
import com.enterprise.ai.retrieval.KnowledgeRetrievalCoreResponse;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ProjectKnowledgeSearchControllerTest {
    private final KnowledgeBaseRepository bases = mock(KnowledgeBaseRepository.class);
    private final KnowledgeRetrievalCore retrieval = mock(KnowledgeRetrievalCore.class);
    private final ProjectKnowledgeSearchController controller = new ProjectKnowledgeSearchController(bases, retrieval);
    private final MockHttpServletRequest servlet = new MockHttpServletRequest();
    private final ProjectKnowledgeSearchController.Search query = new ProjectKnowledgeSearchController.Search(17, "q", 1, null, null, null);

    @Test
    void workflowResolutionRequiresAPositiveBaseIdFromVerifiedControl() throws Exception {
        var lookup = new ProjectKnowledgeSearchController.Lookup(17L, null);
        assertEquals(403, assertThrows(ResponseStatusException.class,
                () -> controller.resolve(servlet, "orders", lookup)).getStatusCode().value());
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();
        for (String payload : List.of("{\"code\":\"policy\"}", "{\"baseId\":0}")) {
            mvc.perform(post("/internal/knowledge/project-ingress/projects/orders/knowledge/resolve")
                    .requestAttr(KnowledgeInternalAuthFilter.VERIFIED_PROJECT_ATTRIBUTE, "orders")
                    .contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isForbidden());
        }
        verifyNoInteractions(bases, retrieval);

        servlet.setAttribute(KnowledgeInternalAuthFilter.VERIFIED_PROJECT_ATTRIBUTE, "orders");
        var granted = base("orders");
        granted.setId(17L);
        when(bases.selectById(17L)).thenReturn(base("other"), granted);
        assertThrows(ResponseStatusException.class, () -> controller.resolve(servlet, "orders", lookup));
        assertEquals(Map.of("baseId", 17L, "code", "policy"), controller.resolve(servlet, "orders", lookup));
        verify(bases, times(2)).selectById(17L);
        verifyNoInteractions(retrieval);
    }

    @Test
    void unverifiedCallerDisabledBaseAndOtherProjectCannotSearch() {
        assertThrows(ResponseStatusException.class, () -> controller.search(servlet, "orders", query));
        verifyNoInteractions(bases, retrieval);
        servlet.setAttribute(KnowledgeInternalAuthFilter.VERIFIED_PROJECT_ATTRIBUTE, "orders");
        var disabled = base("orders");
        disabled.setStatus(0);
        when(bases.selectById(17L)).thenReturn(base("other"), disabled);
        assertThrows(ResponseStatusException.class, () -> controller.search(servlet, "orders", query));
        assertThrows(ResponseStatusException.class, () -> controller.search(servlet, "orders", query));
        verifyNoInteractions(retrieval);
    }

    @Test
    void workspaceBaseNeedsTheExactWorkspaceExplicitlyGrantedByControl() {
        servlet.setAttribute(KnowledgeInternalAuthFilter.VERIFIED_PROJECT_ATTRIBUTE, "orders");
        var workspaceBase = base(null);
        workspaceBase.setScope("WORKSPACE");
        workspaceBase.setWorkspaceId("finance");
        when(bases.selectById(17L)).thenReturn(workspaceBase);
        assertThrows(ResponseStatusException.class, () -> controller.search(servlet, "orders", query));
        assertThrows(ResponseStatusException.class, () -> controller.search(servlet, "orders",
                new ProjectKnowledgeSearchController.Search(17, "q", 1, "default", null, null)));
        verifyNoInteractions(retrieval);
        var result = KnowledgeRetrievalCoreResponse.builder().items(List.of()).build();
        when(retrieval.retrievePinnedBase(any(), eq(17L))).thenReturn(result);
        assertTrue(controller.search(servlet, "orders",
                new ProjectKnowledgeSearchController.Search(17, "q", 1, "finance", null, null)).isEmpty());
    }

    @Test
    void releasesOnlyPinnedLocalEvidenceAndRechecksBaseAfterLookup() {
        servlet.setAttribute(KnowledgeInternalAuthFilter.VERIFIED_PROJECT_ATTRIBUTE, "orders");
        var base = base("orders");
        when(bases.selectById(17L)).thenReturn(base);
        var hit = RetrievalTestResponse.RetrievalItem.builder().chunkDbId(6L).chunkId("c1").fileId("f1")
                .knowledgeBaseCode("policy").fileName("Returns").content("policy text").build();
        var result = KnowledgeRetrievalCoreResponse.builder().items(List.of(hit)).build();
        when(retrieval.retrievePinnedBase(any(), eq(17L))).thenReturn(result);
        assertEquals("policy text", controller.search(servlet, "orders", query).get(0).content());
        when(bases.selectById(17L)).thenReturn(base, (KnowledgeBase) null);
        assertThrows(ResponseStatusException.class, () -> controller.search(servlet, "orders", query));
    }

    @Test
    void pinnedWorkflowBindingRejectsRecreatedBaseAndProjectScopeChangesBeforeContentRelease() {
        var runtime = new KnowledgeRetrievalInternalController(retrieval, bases);
        var pin = new com.enterprise.ai.common.knowledge.ProjectKnowledgeBinding(17, "policy", "orders", null);
        var request = new KnowledgeRetrievalInternalController.RetrievalRequest(
                "refund", List.of("policy"), null, 5, null, null, null, null, List.of(pin), null, null, null, null, null, null, null, false, false);
        when(bases.selectById(17L)).thenReturn(null, base("other"));
        assertThrows(ResponseStatusException.class, () -> runtime.retrieve(request));
        assertThrows(ResponseStatusException.class, () -> runtime.retrieve(request));
        verifyNoInteractions(retrieval);
    }

    private KnowledgeBase base(String project) {
        var base = new KnowledgeBase();
        base.setCode("policy");
        base.setProjectCode(project);
        base.setScope("PROJECT");
        base.setStatus(1);
        base.setSourceType("LOCAL");
        return base;
    }
}
