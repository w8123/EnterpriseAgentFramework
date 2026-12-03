package com.enterprise.ai.internal;

import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.internalauth.KnowledgeProjectIngressAuthFilter;
import com.enterprise.ai.repository.KnowledgeBaseRepository;
import com.enterprise.ai.retrieval.KnowledgeRetrievalCore;
import com.enterprise.ai.retrieval.KnowledgeRetrievalCoreResponse;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ProjectKnowledgeSearchControllerTest {
    private final KnowledgeBaseRepository bases = mock(KnowledgeBaseRepository.class);
    private final KnowledgeRetrievalCore retrieval = mock(KnowledgeRetrievalCore.class);
    private final ProjectKnowledgeSearchController controller = new ProjectKnowledgeSearchController(bases, retrieval);
    private final MockHttpServletRequest servlet = new MockHttpServletRequest();
    private final ProjectKnowledgeSearchController.Search query = new ProjectKnowledgeSearchController.Search(17, "q", 1, null);

    @Test
    void unverifiedCallerPrivateBaseAndOtherProjectCannotSearch() {
        assertThrows(ResponseStatusException.class, () -> controller.search(servlet, "orders", query));
        verifyNoInteractions(bases, retrieval);
        servlet.setAttribute(KnowledgeProjectIngressAuthFilter.VERIFIED_PROJECT_ATTRIBUTE, "orders");
        when(bases.selectById(17L)).thenReturn(base("other", "ALL_CALLERS"), base("orders", "FILE_GRANTS"));
        assertThrows(ResponseStatusException.class, () -> controller.search(servlet, "orders", query));
        assertThrows(ResponseStatusException.class, () -> controller.search(servlet, "orders", query));
        verifyNoInteractions(retrieval);
    }

    @Test
    void sharedBaseNeedsTheExactWorkspaceExplicitlyGrantedByControl() {
        servlet.setAttribute(KnowledgeProjectIngressAuthFilter.VERIFIED_PROJECT_ATTRIBUTE, "orders");
        var shared = base(null, "ALL_CALLERS");
        shared.setScope("WORKSPACE");
        shared.setWorkspaceId("finance");
        when(bases.selectById(17L)).thenReturn(shared);
        assertThrows(ResponseStatusException.class, () -> controller.search(servlet, "orders", query));
        assertThrows(ResponseStatusException.class, () -> controller.search(servlet, "orders",
                new ProjectKnowledgeSearchController.Search(17, "q", 1, "default")));
        verifyNoInteractions(retrieval);
        var result = KnowledgeRetrievalCoreResponse.builder().items(List.of()).build();
        when(retrieval.retrieveOpenBase(any(), eq(17L))).thenReturn(result);
        when(retrieval.isCurrent(result)).thenReturn(true);
        assertTrue(controller.search(servlet, "orders",
                new ProjectKnowledgeSearchController.Search(17, "q", 1, "finance")).isEmpty());
    }

    @Test
    void releasesOnlyCurrentEvidenceAndRechecksBaseAfterLookup() {
        servlet.setAttribute(KnowledgeProjectIngressAuthFilter.VERIFIED_PROJECT_ATTRIBUTE, "orders");
        var base = base("orders", "ALL_CALLERS");
        when(bases.selectById(17L)).thenReturn(base);
        var hit = KnowledgeRetrievalCoreResponse.RetrievalItem.builder().chunkDbId(6L).chunkId("c1").fileId("f1")
                .knowledgeBaseCode("policy").fileName("Returns").content("policy text").build();
        var result = KnowledgeRetrievalCoreResponse.builder().items(List.of(hit)).build();
        when(retrieval.retrieveOpenBase(any(), eq(17L))).thenReturn(result);
        when(retrieval.isCurrent(result)).thenReturn(true, false);
        assertEquals("policy text", controller.search(servlet, "orders", query).get(0).content());
        assertThrows(ResponseStatusException.class, () -> controller.search(servlet, "orders", query));
        when(retrieval.isCurrent(result)).thenReturn(true);
        when(bases.selectById(17L)).thenReturn(base, (KnowledgeBase) null);
        assertThrows(ResponseStatusException.class, () -> controller.search(servlet, "orders", query));
    }

    @Test
    void pinnedWorkflowBindingRejectsRecreatedBaseAndProjectScopeChangesBeforeContentRelease() {
        var runtime = new KnowledgeRetrievalInternalController(retrieval, bases);
        var pin = new com.enterprise.ai.common.knowledge.ProjectKnowledgeBinding(17, "policy", "orders", null);
        var request = new KnowledgeRetrievalInternalController.RetrievalRequest(
                "refund", java.util.List.of("policy"), null, 5, null, null, null, null, java.util.List.of(pin));
        org.mockito.Mockito.when(bases.selectById(17L)).thenReturn(null, base("other", "ALL_CALLERS"));
        assertThrows(ResponseStatusException.class, () -> runtime.retrieve(request));
        assertThrows(ResponseStatusException.class, () -> runtime.retrieve(request));
        verifyNoInteractions(retrieval);
    }

    private KnowledgeBase base(String project, String mode) {
        var base = new KnowledgeBase();
        base.setCode("policy");
        base.setProjectCode(project);
        base.setScope("PROJECT");
        base.setStatus(1);
        base.setSourceType("LOCAL");
        base.setAccessMode(mode);
        return base;
    }
}
