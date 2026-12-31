package com.enterprise.ai.workflowwrite;

import com.enterprise.ai.domain.KnowledgeBaseSettings;
import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.repository.KnowledgeBaseLookup;
import com.enterprise.ai.service.KnowledgeService;
import com.enterprise.ai.service.impl.KnowledgeIndexWriteService.WorkflowUpsertCommand;
import com.enterprise.ai.service.impl.KnowledgeIndexWriteService.WorkflowUpsertOutcome;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class KnowledgeWorkflowWriteAuthorizationTest {
    @Test
    void onlyExplicitlyAuthorizedWorkflowCanReadExactlyOneIndependentBase() {
        var bound = new com.enterprise.ai.common.knowledge.WorkflowKnowledgeScope(null, 42L, true);
        var other = new com.enterprise.ai.common.knowledge.WorkflowKnowledgeScope(null, 42L);
        assertEquals(true, bound.allows(42L, "RESOURCE", "default", null));
        assertEquals(false, bound.allows(43L, "RESOURCE", "default", null));
        assertEquals(false, bound.allows(42L, "WORKSPACE", "default", null));
        assertEquals(false, bound.allows(42L, "RESOURCE", "another", null));
        assertEquals(false, other.allows(42L, "RESOURCE", "default", null));
        assertEquals(false, new com.enterprise.ai.common.knowledge.WorkflowKnowledgeScope("sales", 42L)
                .allows(42L, "RESOURCE", "default", "sales"));
    }

    @Test
    void targetMustHaveMatchingProjectOwnerAndBeLocalKnowledgeBase() {
        var lookup = mock(KnowledgeBaseLookup.class);
        var service = mock(KnowledgeService.class);
        var controller = new KnowledgeWorkflowWriteInternalController(lookup, service,
                com.enterprise.ai.workflowwrite.ChunkStrategyTestSupport.factory());
        var kb = new KnowledgeBase();
        kb.setCode("kb");
        kb.setStatus(1);
        when(lookup.requireByCode("kb")).thenReturn(kb);
        var request = new KnowledgeWorkflowWriteInternalController.WriteTextRequest("kb", "text", "title", "project-a", "key");
        assertEquals(500, controller.writeText(request).getCode());
        kb.setProjectCode("project-b");
        assertEquals(500, controller.writeText(request).getCode());

        kb.setProjectCode("project-a");
        kb.setSourceType(KnowledgeBaseSettings.SOURCE_EXTERNAL);
        var externalResult = controller.writeText(request);
        assertEquals(500, externalResult.getCode());
        assertEquals("外部知识库不支持工作流直接写入", externalResult.getMessage());
        verifyNoInteractions(service);

        kb.setSourceType(KnowledgeBaseSettings.SOURCE_LOCAL);
        when(service.upsertWorkflowText(any())).thenReturn(null).thenAnswer(call -> {
            WorkflowUpsertCommand command = call.getArgument(0);
            return new WorkflowUpsertOutcome(command.fileId(), command.chunks().size(), command.knowledgeBaseCode(), false);
        });
        assertEquals(500, controller.writeText(request).getCode());
        var result = controller.writeText(request);
        assertEquals(200, result.getCode());
        assertEquals("kb", result.getData().get("knowledgeBaseCode"));
        assertEquals(1, result.getData().get("chunkCount"));
        verify(service, org.mockito.Mockito.times(2)).upsertWorkflowText(any());
        org.mockito.Mockito.verifyNoMoreInteractions(service);
    }
}
