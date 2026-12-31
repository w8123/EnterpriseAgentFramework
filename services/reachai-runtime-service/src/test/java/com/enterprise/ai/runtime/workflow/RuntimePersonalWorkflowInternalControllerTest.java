package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeInteractionResumeService;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimePersonalWorkflowInternalControllerTest {

    @org.junit.jupiter.api.extension.RegisterExtension
    final WorkflowPersistenceFixture persistence = new WorkflowPersistenceFixture();

    @Test void signedPersonalWorkflowRunsOnlyTheCurrentPublishedIndependentSnapshot() throws Exception {
        var definitions = mock(RuntimeWorkflowDefinitionMapper.class);
        var versions = mock(RuntimeWorkflowVersionMapper.class);
        var snapshots = mock(RuntimePublishedWorkflowSnapshotQuery.class);
        var json = new ObjectMapper();
        var graph = new RuntimeGraphSpecExecutor(json,mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),mock(RuntimeControlCatalogClient.class), null, null, null);
        var service = new RuntimeProjectWorkflowExecutionService(definitions,versions,snapshots,graph,
                mock(RuntimeWorkflowInteractionSessionService.class),mock(RuntimeInteractionResumeService.class),json,
                persistence.executionStore(json),
                new RuntimeWorkflowWebhookDispatcher(json),
                new RuntimeWorkflowOtelTraceExporter(json, "", ""));
        var controller = new RuntimePersonalWorkflowInternalController(service);
        var request = new MockHttpServletRequest();
        var command = new RuntimePersonalWorkflowInternalController.Command("wf123",null,Map.of("title","安全制度"));
        assertEquals(401,controller.run(request,command).getStatusCode().value());
        verifyNoInteractions(definitions,versions,snapshots);
        request.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR,new VerifiedInternalServiceAuth(
                InternalServiceAuthHeaders.CALLER_CONTROL,InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                "default","platform-user:8"));
        var definition = new RuntimeWorkflowDefinitionEntity();
        definition.setId("wf123");
        definition.setStatus("DRAFT");
        when(definitions.selectById("wf123")).thenReturn(definition);
        assertEquals(403,controller.run(request,command).getStatusCode().value());
        definition.setStatus("ACTIVE");
        definition.setProjectCode("erp");
        assertEquals(403,controller.run(request,command).getStatusCode().value());
        definition.setProjectCode(null);
        var version = new RuntimeWorkflowVersionEntity();
        version.setId(17L);
        version.setWorkflowId("wf123");
        version.setStatus("ACTIVE");
        when(versions.listActive("wf123")).thenReturn(List.of(version));
        String spec = json.writeValueAsString(Map.of("schemaVersion",2,"entryNodeId","answer",
                "exitNodeIds",List.of("answer"),"nodes",List.of(Map.of("id","answer","type","ANSWER",
                        "config",Map.of("template","{{ params.title }}"))),"edges",List.of()));
        when(snapshots.resolve("wf123",17L)).thenReturn(
                new RuntimePublishedWorkflowSnapshot("wf123",17L,spec,"GENERAL",null,null,null,null, null));
        var result = controller.run(request,command);
        assertEquals(200,result.getStatusCode().value());
        assertTrue(result.getBody().success());
        assertEquals("wf123",result.getBody().workflowId());
        assertEquals(17L,result.getBody().versionId());
        assertEquals("安全制度",result.getBody().answer());
    }
}
