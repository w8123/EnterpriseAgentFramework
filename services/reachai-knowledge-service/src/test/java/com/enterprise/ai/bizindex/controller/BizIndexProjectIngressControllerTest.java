package com.enterprise.ai.bizindex.controller;

import com.enterprise.ai.bizindex.domain.dto.BizBatchUpsertRequest;
import com.enterprise.ai.bizindex.service.*;
import com.enterprise.ai.bizindex.template.BizSchema;
import com.enterprise.ai.internalauth.KnowledgeInternalAuthFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BizIndexProjectIngressControllerTest {
    private final BizIndexDataService service = mock(BizIndexDataService.class);
    private final BizIndexProjectIngressController controller = new BizIndexProjectIngressController(
            service, mock(BizIndexService.class), mock(BizIndexSearchService.class));
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void forwardsOnlyMatchingVerifiedProject() {
        var request = new MockHttpServletRequest();
        request.setAttribute(KnowledgeInternalAuthFilter.VERIFIED_PROJECT_ATTRIBUTE, "orders");
        request.setAttribute(KnowledgeInternalAuthFilter.VERIFIED_CREDENTIAL_ATTRIBUTE, "credential:1");
        var batch = new BizBatchUpsertRequest(21L, List.of(mapper.createObjectNode()));
        controller.batch(request, "orders", "orders_idx", bytes(batch));
        verify(service).write(new BizIndexAccess.Project(21L, "orders"), "orders_idx", batch.items(), false);
    }

    @Test
    void rejectsControllerInvocationWithDifferentProjectOrNoCredential() {
        var request = new MockHttpServletRequest();
        request.setAttribute(KnowledgeInternalAuthFilter.VERIFIED_PROJECT_ATTRIBUTE, "other");
        var failure = assertThrows(ResponseStatusException.class, () -> controller.delete(request, "orders", "orders_idx",
                bytes(mapper.createObjectNode().put("projectId", 21L).put("bizId", "O-1"))));
        assertEquals(403, failure.getStatusCode().value());
        request.setAttribute(KnowledgeInternalAuthFilter.VERIFIED_PROJECT_ATTRIBUTE, "orders");
        assertThrows(ResponseStatusException.class, () -> controller.delete(request, "orders", "orders_idx",
                bytes(mapper.createObjectNode().put("projectId", 21L).put("bizId", "O-1"))));
        verifyNoInteractions(service);
    }

    private static byte[] bytes(Object value) {
        return BizSchema.json(value).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
}
