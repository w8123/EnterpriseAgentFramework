package com.enterprise.ai.workflowwrite;

import com.enterprise.ai.domain.KnowledgeBaseSettings;
import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.repository.KnowledgeBaseLookup;
import com.enterprise.ai.service.KnowledgeService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class KnowledgeWorkflowWriteAuthorizationTest {
    @Test
    void targetMustHaveMatchingProjectOwnerAndBeLocalKnowledgeBase() {
        var lookup = mock(KnowledgeBaseLookup.class);
        var service = mock(KnowledgeService.class);
        var controller = new KnowledgeWorkflowWriteInternalController(lookup, service);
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
        assertEquals(200, controller.writeText(request).getCode());
        verify(service).upsertWorkflowText(any());
        verify(service, never()).deleteByFileId(any(), any());
    }
}
