package com.enterprise.ai.runtime.workflow;


import com.enterprise.ai.runtime.workflow.aicoding.AiCodingAttachmentException;
import com.enterprise.ai.runtime.internal.RuntimeAgentSupervisorWorkflowAttachmentService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowAgentAttachmentPort.ActiveConfigRef;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowAgentAttachmentPort.AgentRef;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowAgentAttachmentPort.AttachmentResult;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowAgentAttachmentPort.PageAssistantAttachRequest;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowAgentAttachmentPort.WorkflowRef;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimePageAssistantWorkflowAttachmentServiceTest {

    @Test
    void absentToolNameUsesTheSameSlugRulesAsTheSupervisor() {
        var port = mock(RuntimeWorkflowAgentAttachmentPort.class);
        var service = new RuntimePageAssistantWorkflowAttachmentService(port);
        when(port.attachPageAssistantOnly(eq("wf"), any())).thenReturn(new AttachmentResult(
                "workflow-tool-attachment.v1", 7L, "orders", new AgentRef("a", "copilot"),
                new WorkflowRef("wf", " 42--order/lookup ", "PAGE_ASSISTANT"),
                new ActiveConfigRef(1L, 1, "ACTIVE"), null, true, false, null));
        assertEquals("workflow_42_order_lookup", service.attachPublishedPageWorkflow("wf", null).toolName());
        assertEquals("workflow_tool", RuntimeWorkflowAgentAttachmentPort.fallbackToolName("a"));
        assertEquals(128, RuntimeWorkflowAgentAttachmentPort.fallbackToolName("long".repeat(40)).length());
    }

    @Test
    void delegatesPageAssistantAttachToGenericService() {
        RuntimeAgentSupervisorWorkflowAttachmentService generic =
                mock(RuntimeAgentSupervisorWorkflowAttachmentService.class);
        RuntimePageAssistantWorkflowAttachmentService service =
                new RuntimePageAssistantWorkflowAttachmentService(generic);
        when(generic.attachPageAssistantOnly(eq("wf-1"), any(PageAssistantAttachRequest.class)))
                .thenReturn(new AttachmentResult(
                        "workflow-tool-attachment.v1",
                        7L,
                        "orders",
                        new AgentRef("agent-1", "orders-page-copilot"),
                        new WorkflowRef("wf-1", "orders-page-assistant", "PAGE_ASSISTANT"),
                        new ActiveConfigRef(21L, 2, "ACTIVE"),
                        "orders_page_assistant",
                        true,
                        false, null));

        RuntimePageAssistantWorkflowAttachment result = service.attachPublishedPageWorkflow("wf-1",
                new RuntimePageAssistantWorkflowAttachRequest(
                        null, "orders", "agent-1", "model-1", "wizard", null));

        assertEquals("agent-1", result.agentId());
        assertEquals("orders-page-copilot", result.agentKeySlug());
        assertEquals("wf-1", result.workflowId());
        assertEquals("orders_page_assistant", result.toolName());
        assertEquals(21L, result.configVersionId());
        assertEquals(2, result.configVersionNo());
        assertEquals("ACTIVE", result.configStatus());
        assertTrue(result.published());
        verify(generic).attachPageAssistantOnly(eq("wf-1"), any(PageAssistantAttachRequest.class));
    }

    @Test
    void rejectsNonPageAssistantThroughGenericService() {
        RuntimeAgentSupervisorWorkflowAttachmentService generic =
                mock(RuntimeAgentSupervisorWorkflowAttachmentService.class);
        RuntimePageAssistantWorkflowAttachmentService service =
                new RuntimePageAssistantWorkflowAttachmentService(generic);
        when(generic.attachPageAssistantOnly(eq("wf-1"), any(PageAssistantAttachRequest.class)))
                .thenThrow(new AiCodingAttachmentException(
                        "WORKFLOW_KIND_NOT_SUPPORTED",
                        "Page Assistant attach endpoint only accepts PAGE_ASSISTANT, got: GENERAL"));

        AiCodingAttachmentException ex = assertThrows(AiCodingAttachmentException.class,
                () -> service.attachPublishedPageWorkflow("wf-1",
                        new RuntimePageAssistantWorkflowAttachRequest(
                                null, "orders", "agent-1", "model-1", "wizard", null)));
        assertEquals("WORKFLOW_KIND_NOT_SUPPORTED", ex.code());
    }
}
