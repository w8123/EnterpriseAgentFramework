package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.workflow.RuntimeWorkflowImprovementReview;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowStudioService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowStudioService.ActiveVersionSummary;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowStudioService.SaveWorkingCopyCommand;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowStudioService.WorkflowWorkingCopyState;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeReviewedSopControllerTest {
    @Test
    void validatesScopeAndBaseBeforeRecordingOnlyTheNewRevision() {
        var studio = mock(RuntimeWorkflowStudioService.class);
        var review = mock(RuntimeWorkflowImprovementReview.class);
        var controller = new RuntimeReviewedSopController(studio, review);
        var before = mock(WorkflowWorkingCopyState.class);
        var after = mock(WorkflowWorkingCopyState.class);
        var active = new ActiveVersionSummary(12L, "v2", "ACTIVE", "admin", null, null);
        var draft = mock(SaveWorkingCopyCommand.class);
        String evidence = "b".repeat(64);
        var request = new RuntimeReviewedSopController.Save("erp", "wf", 12, "agent", evidence, draft);
        when(studio.getWorkingCopy("wf")).thenReturn(before);
        when(before.activeVersion()).thenReturn(active);
        when(before.revision()).thenReturn("base");
        when(before.projectCode()).thenReturn("another", "erp");
        when(draft.baseRevision()).thenReturn("old", "base");
        assertThrows(ResponseStatusException.class, () -> controller.save(request));
        assertThrows(ResponseStatusException.class, () -> controller.save(request));
        when(before.hasUnpublishedChanges()).thenReturn(true, false);
        assertThrows(ResponseStatusException.class, () -> controller.save(request));
        verify(studio, never()).saveWorkingCopy(any(), any());
        verifyNoInteractions(review);
        when(studio.saveWorkingCopy("wf", draft)).thenReturn(after);
        when(after.revision()).thenReturn("reviewed");
        when(after.workflowId()).thenReturn("wf");
        when(after.projectCode()).thenReturn("erp");
        when(after.hasUnpublishedChanges()).thenReturn(true);
        assertEquals("reviewed", controller.save(request).get("revision"));
        verify(review).recordSop(after, evidence, "agent", 12L);
    }
}
