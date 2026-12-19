package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContextResolver;
import com.enterprise.ai.runtime.client.model.RuntimeModelCatalogClient;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PersonalDocumentExecutionTest {
    private final RuntimeModelCatalogClient models = mock(RuntimeModelCatalogClient.class);
    private final RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
    private final SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
    private final RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
            resolver, supervisor, null, null, null, null);
    private final WorkflowExecutionIdentity user = WorkflowExecutionIdentity.fromAgent("default", null, null, "91");
    private Map<String, Object> body(String doc, String session) {
        return Map.of("message", "请润色", "sessionId", session, "agentId", "enterprise",
                "modelInstanceId", "other", "managedExecutorRequested", true, "roles", List.of("admin"),
                "workspace", Map.of("type", "document", "documentId", doc, "revision", 2, "title", "纪要",
                        "mode", "suggest", "blocks", List.of(Map.of("id", "p1", "kind", "paragraph", "text", "原文"))));
    }

    @Test void scopedModelAndWorkspaceWithoutEnterpriseBindings() {
        service.setDocumentModels(models);
        when(models.firstActiveLlmId()).thenReturn("default-llm");
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "OK", "完成", "trace", List.of(), Map.of("workspaceEnabled", true), null));
        var result = service.executeDocument(body("d1", "enterprise"), user);
        assertEquals(true, result.get("success"));
        var session = (String) result.get("sessionId");
        assertNotEquals("enterprise", session);
        assertEquals(session, service.executeDocument(body("d1", session), user).get("sessionId"));
        assertNotEquals(session, service.executeDocument(body("d2", session), user).get("sessionId"));
        var captor = ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor, times(3)).execute(captor.capture());
        var request = captor.getValue();
        assertEquals("default-llm", request.config().getModelInstanceId());
        assertEquals("ALLOW_LIST", request.config().getToolCatalogMode());
        assertFalse(request.config().getPersonalMemoryRead());
        assertTrue(request.workflowTools().isEmpty() && request.skills().isEmpty() && request.remoteAgents().isEmpty());
        assertTrue(request.input().containsKey("workspace"));
        for (String field : List.of("roles", "managedExecutorRequested", "agentId", "modelInstanceId"))
            assertFalse(request.input().containsKey(field));
        verifyNoInteractions(resolver);
    }

    @Test void missingModelInvalidDocumentOrUnverifiedUserNeverInvokesSupervisor() {
        service.setDocumentModels(models);
        assertEquals(false, service.executeDocument(body("d1", ""), null).get("success"));
        assertEquals(false, service.executeDocument(Map.of("message", "起草"), user).get("success"));
        verifyNoInteractions(models);
        assertEquals(false, service.executeDocument(body("d1", ""), user).get("success"));
        verify(models).firstActiveLlmId();
        verifyNoInteractions(supervisor, resolver);
    }
}
