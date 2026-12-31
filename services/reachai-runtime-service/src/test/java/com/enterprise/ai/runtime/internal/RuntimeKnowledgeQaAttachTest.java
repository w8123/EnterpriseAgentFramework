package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService;
import com.enterprise.ai.runtime.agent.RuntimeAgentService;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowFreshnessService;
import com.enterprise.ai.runtime.internal.RuntimeKnowledgeQaWorkflowService.AttachKnowledgeRequest;
import com.enterprise.ai.runtime.internal.RuntimeKnowledgeQaWorkflowService.AttachView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowAgentAttachmentPort;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowManagementService;
import com.enterprise.ai.runtime.workflow.aicoding.RuntimeWorkflowAiCodingService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.List;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowFreshnessViews.WorkflowAgentReferencesView;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowFreshnessViews.WorkflowAgentReferenceView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionView;
import static org.junit.jupiter.api.Assertions.assertThrows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeKnowledgeQaAttachTest {

    private final RuntimeAgentService agentService = mock(RuntimeAgentService.class);
    private final RuntimeWorkflowManagementService workflows = mock(RuntimeWorkflowManagementService.class);
    private final RuntimeWorkflowAgentAttachmentPort attachmentPort = mock(RuntimeWorkflowAgentAttachmentPort.class);
    private final RuntimeAgentWorkflowFreshnessService freshness = mock(RuntimeAgentWorkflowFreshnessService.class);
    private final RuntimeKnowledgeQaWorkflowService service = new RuntimeKnowledgeQaWorkflowService(
            agentService,
            mock(RuntimeAgentConfigService.class),
            freshness,
            workflows,
            mock(RuntimeWorkflowAiCodingService.class),
            attachmentPort,
            new ObjectMapper());

    @Test
    void reportsVersionsAndOnlyAgentsPinnedToTheVersionThatReferencesEachBase() {
        var workflow = RuntimeWorkflowDefinitionView.builder().id("wf").status("ACTIVE").projectCode("orders")
                .graphSpecJson("""
                        {"nodes":[{"type":"KNOWLEDGE_WRITE","config":{"knowledgeBaseCode":"draft"}}]}
                        """).build();
        when(workflows.list(null, null, null, null, null)).thenReturn(List.of(workflow));
        var pinned = RuntimeWorkflowVersionView.builder().id(1L).workflowId("wf").version("v1").status("RETIRED")
                .graphSpecSnapshotJson("""
                    {"nodes":[{"id":"fetch","type":"KNOWLEDGE_RETRIEVAL","config":{"knowledgeBaseCodes":["policy"],
                    "similarityThreshold":0.34,"topK":8,"searchMode":"keyword","query":"private","metadataFilters":["secret"]}}]}
                    """).build();
        var latest = RuntimeWorkflowVersionView.builder().id(2L).workflowId("wf").version("v2").status("ACTIVE")
                .graphSpecSnapshotJson("""
                    {"nodes":[{"type":"KNOWLEDGE_WRITE","config":{"knowledgeBaseCode":"inbox"}}]}
                    """).build();
        when(workflows.listReferencedGraphs()).thenReturn(List.of(latest, pinned));
        var pin = new WorkflowAgentReferenceView("agent", "A", "key", 42L, "orders", true, 3L, 4, "tool", 1L, "v1", 2L, "v2", true);
        when(freshness.workflowReferences("wf")).thenReturn(new WorkflowAgentReferencesView("wf", 2L, "v2", 1, List.of(pin)));
        var rows = service.usage(List.of("policy", "inbox", "draft"));
        var policy = rows.get(0).workflows().get(0);
        assertTrue(policy.publishedReference());
        assertFalse(policy.draftReference());
        assertEquals("v1", policy.agents().get(0).workflowVersion());
        assertEquals(8, policy.retrievalProfiles().get(0).topK());
        assertEquals(.34, policy.retrievalProfiles().get(0).similarityThreshold());
        assertFalse(rows.toString().contains("secret"));
        assertFalse(rows.toString().contains("private"));
        assertTrue(rows.get(1).workflows().get(0).publishedWriteReference());
        assertTrue(rows.get(1).workflows().get(0).agents().isEmpty());
        assertFalse(rows.get(2).workflows().get(0).publishedReference());
        assertTrue(rows.get(2).workflows().get(0).draftReference());
    }

    @Test
    void independentInspectionResolvesTheModelWithoutPersistingADraftOrPublishing() {
        when(agentService.findById("agent-1")).thenReturn(Optional.of(new RuntimeAgentView(
                "agent-1", null, null, "policy", "Policy", null, "PRIVATE", null, true,
                null, null, null, "DRAFT", null, 0, null, null, null, null, null, null, null)));
        when(workflows.findByKeySlug(anyString())).thenReturn(Optional.empty());
        var view = service.attach("agent-1",
                new AttachKnowledgeRequest("policy", "Policy", "model-1", "tester", false, 17L, false, null, true));
        assertNull(view.workflowId());
        assertFalse(view.workflowCreated());
        assertEquals("model-1", view.modelInstanceId());
        verify(workflows).findByKeySlug(anyString());
        org.mockito.Mockito.verifyNoMoreInteractions(workflows, attachmentPort);
    }

    @Test
    void preparingForTheDraftLeavesTheAgentConfigAlone() {
        when(agentService.findById("agent-1")).thenReturn(Optional.of(new RuntimeAgentView(
                "agent-1", 7L, "yudao-erp", "erp-assistant", "ERP 助手", null, "PROJECT", null, true,
                null, null, null, "DRAFT", null, 0, null, null, null, null, null, null, null)));
        when(workflows.findByKeySlug("kb-qa-yudao-erp-erp_policy")).thenReturn(Optional.of(
                RuntimeWorkflowDefinitionView.builder()
                        .id("wf-kb").keySlug("kb-qa-yudao-erp-erp_policy").name("知识问答：ERP 制度")
                        .projectId(7L).status("ACTIVE").build()));

        AttachView view = service.attach("agent-1",
                new AttachKnowledgeRequest("erp_policy", "ERP 制度", "model-1", "tester", false, null, false, null, false));

        assertEquals("wf-kb", view.workflowId());
        assertEquals("kb-qa-yudao-erp-erp_policy", view.workflowKeySlug());
        assertFalse(view.workflowCreated());
        assertNull(view.agentConfigVersion());
        assertTrue(view.toolDescription().contains("ERP 制度"));
        when(workflows.listVersions("wf-kb")).thenReturn(List.of(RuntimeWorkflowVersionView.builder().status("ACTIVE")
                .graphSpecSnapshotJson("""
                   {"nodes":[{"type":"KNOWLEDGE_RETRIEVAL","config":{"knowledgeBaseCodes":["erp_policy"],"expectedBaseId":19}}]}
                   """).build()));
        assertThrows(IllegalArgumentException.class, () -> service.attach("agent-1",
                new AttachKnowledgeRequest("erp_policy", "ERP 制度", "model-1", "tester", false, 20L, false, null, false)));
        verify(attachmentPort, never()).attachInKnownProject(anyLong(), anyString(), any());
    }
}
