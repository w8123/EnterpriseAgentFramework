package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.agent.*;
import com.enterprise.ai.runtime.client.ResourceUseClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelCatalogClient;
import com.enterprise.ai.runtime.execution.AgentInputSessionService;
import com.enterprise.ai.runtime.execution.RuntimeAgentRunLifecyclePort;
import com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort;
import com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalService;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.interaction.a2ui.AgentUiTurn;
import com.enterprise.ai.runtime.internal.RuntimeAgentExecutionInternalController.TrustedAgentExecuteRequest;
import com.enterprise.ai.runtime.internal.RuntimeAgentExecutionInternalController.TrustedIdentityPayload;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import com.enterprise.ai.runtime.supervisor.RuntimeAgentExecutionService;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeAgentChatOptionsTest {
    private final RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
    private final SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
    private final ResourceUseClient grants = mock(ResourceUseClient.class, CALLS_REAL_METHODS);
    private final RuntimeSupervisorApprovalPort approvals = mock(RuntimeSupervisorApprovalPort.class);
    private final RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
            resolver, supervisor, approvals, null, null, mock(RuntimeAgentRunLifecyclePort.class));
    private final RuntimeAgentExecutionInternalController controller = new RuntimeAgentExecutionInternalController(service, null, 8000);

    private RuntimeAgentExecutionContext prepare(String project) {
        var agent = new RuntimeAgentExecutionView("a", project == null ? null : 2L, project, "agent",
                "助手", null, null, null, true, 3L, null, null, "STUDIO");
        var config = RuntimeAgentConfigSnapshot.builder().id(3L).versionNo(2).agentId("a").status("ACTIVE")
                .modelInstanceId("m1").personalMemoryRead(true).configJson("""
                {"modelSelection":{"mode":"LIMITED","modelInstanceIds":["m1","m2"]}}
                """).build();
        var context = new RuntimeAgentExecutionContext(agent, config, List.of(), List.of(), List.of(), List.of(), null);
        when(resolver.resolve("a")).thenReturn(Optional.of(context));
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "OK", "answer", "trace", List.of(), Map.of(), null));
        RuntimeModelCatalogClient catalog = (type, status) -> ResponseEntity.ok(List.of(
                Map.of("id","m1","status","ACTIVE","modelType","LLM","capabilities",List.of("chat")),
                Map.of("id","m2","status","ACTIVE","modelType","LLM","capabilities",List.of("chat")),
                Map.of("id","m3","status","ACTIVE","modelType","LLM","capabilities",List.of("chat"))));
        ReflectionTestUtils.setField(service,"models",new RuntimeAgentModels(catalog, grants));
        ReflectionTestUtils.setField(service,"dependencies",new RuntimeAgentDependencyGuard(grants));
        return context;
    }

    @Test void onlyVerifiedControlOwnerSeesOptions() {
        prepare("demohr");
        var request = new MockHttpServletRequest();
        var payload = new TrustedAgentExecuteRequest(Map.of("agentId","a","projectCode","demohr"),
                new TrustedIdentityPayload("EMBED_SESSION", "t", "u","demohr", List.of()), null, null, null, null, false);
        assertEquals(403,controller.chatOptions(request,payload).getStatusCode().value());
        request.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR, new VerifiedInternalServiceAuth(
                InternalServiceAuthHeaders.CALLER_CONTROL, "EMBED_SESSION","t","u"));
        var options = controller.chatOptions(request,payload).getBody();
        assertNotNull(options);
        assertTrue(options.personalMemoryEnabled());
        assertEquals(2,options.models().size());
        assertEquals("m1",options.defaultModelInstanceId());
        var other = new TrustedAgentExecuteRequest(Map.of("agentId","a","projectCode","other"),
                new TrustedIdentityPayload("EMBED_SESSION", "t", "u","other", List.of()), null, null, null, null, false);
        assertEquals(404, controller.chatOptions(request,other).getStatusCode().value());
    }

    @Test void hostedOptionsRequireExactVersionAndAppGrantsAndNeverExposePersonalMemory() {
        prepare(null);
        var request = new MockHttpServletRequest();
        request.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR, new VerifiedInternalServiceAuth(
                InternalServiceAuthHeaders.CALLER_CONTROL, "HOSTED_APP","default","platform-user:4"));
        var payload = new TrustedAgentExecuteRequest(Map.of("agentId","a","entryType","HOSTED_APP","agentConfigVersionId",3),null,null, null, null, null, false);
        assertEquals(404,controller.chatOptions(request,payload).getStatusCode().value());
        when(grants.check(new ResourceUseClient.Request("AGENT","a","MODEL","m1")))
                .thenReturn(new ResourceUseClient.Decision(true, false));
        var options = controller.chatOptions(request,payload).getBody();
        assertNotNull(options);
        assertFalse(options.personalMemoryEnabled());
        assertEquals(List.of(new RuntimeAgentModels.Option("m1","m1")),options.models());
        var stale = new TrustedAgentExecuteRequest(Map.of("agentId","a","entryType","HOSTED_APP","agentConfigVersionId",2),null,null, null, null, null, false);
        assertEquals(404,controller.chatOptions(request,stale).getStatusCode().value());
    }

    @Test void selectedModelReachesSupervisorAndIsNotMixedWithBusinessInput() {
        var published = prepare("demohr");
        var identity = WorkflowExecutionIdentity.fromEmbedSession("tenant", 2L, "demohr","user");
        var response = service.execute(Map.of("agentId","a","message","查风险","modelInstanceId","m2"),false,null,null,identity);
        assertEquals(true,response.get("success"));
        assertEquals("m2",((Map<?,?>)response.get("metadata")).get("modelInstanceId"));
        var denied = service.execute(Map.of("agentId","a","message","查风险","modelInstanceId","m3"),false,null,null,identity);
        assertEquals("AGENT_MODEL_UNAVAILABLE", ((Map<?,?>)denied.get("metadata")).get("code"));
        assertEquals("AGENT_MODEL_UNAVAILABLE", denied.get("code"));
        var captured = ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(captured.capture());
        assertEquals("m2",captured.getValue().config().getModelInstanceId());
        assertEquals("m1",published.config().getModelInstanceId());
        assertFalse(captured.getValue().input().containsKey("modelInstanceId"));
    }

    @Test void approvalResumesThePinnedVersionAndTheOriginalModel() {
        var published = prepare("demohr");
        when(resolver.resolvePinned("a", 3L)).thenReturn(Optional.of(published));
        var grant = new RuntimeSupervisorApprovalPort.PolicyApprovalGrant("spv_1", "write", "update", Map.of(), "user", Map.of());
        when(approvals.prepareResume(any(),any(),any())).thenReturn(new RuntimeSupervisorApprovalService.ResumeDecision(
                true, false, "a", 3L, Map.of("agentId","a","modelInstanceId","m2","message","提交"), grant, "",
                "attempt", Map.of("action","confirm"), null));
        when(approvals.completeResume(any(),any(),any(),any())).thenAnswer(call -> call.getArgument(3));
        var identity = WorkflowExecutionIdentity.fromEmbedSession("tenant", 2L, "demohr", "user");
        var response = service.execute(Map.of("interactionId","spv_1","modelInstanceId","m1"),false,null,null,identity);
        assertEquals(true,response.get("success"));
        var captured = ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(captured.capture());
        assertEquals("m2",captured.getValue().config().getModelInstanceId());
        verify(resolver,never()).resolve(any());
    }

    @Test void inputResumeUsesServerModelEvenIfSubmittedModelDiffers() {
        prepare("demohr");
        var inputs = mock(AgentInputSessionService.class);
        ReflectionTestUtils.invokeMethod(service, "setAgentInputs", inputs);
        when(supervisor.interactiveEngine()).thenReturn("TEST_ENGINE");
        String interaction = AgentInputSessionService.newId();
        when(inputs.resume(any(), eq(interaction), any(), any())).thenAnswer(inv -> {
            java.util.function.Function<AgentInputSessionService.Reply, Map<String, Object>> callback = inv.getArgument(3);
            var saved = Map.<String, Object>of("engine", "TEST_ENGINE", "name", "risks", "kind", "CAPABILITY",
                    "revision", "3", "question", "查风险", "workflowCalls", 0, "modelInstanceId", "m2",
                    "binding", Map.of("types", Map.of("year", "integer"),
                            "inputSchema", Map.of("properties", Map.of("year", Map.of("type", "integer")))));
            return callback.apply(new AgentInputSessionService.Reply(false, Map.of("year", "2026"), saved, "original"));
        });
        var identity = WorkflowExecutionIdentity.fromEmbedSession("tenant", 2L, "demohr","user");
        var body = Map.<String, Object>of("agentId","a","sessionId","chat","interactionId",interaction,
                AgentUiTurn.KEY, AgentUiTurn.Capability.BASIC_V1, "modelInstanceId","m1");
        service.execute(body,false,null,null,identity);
        var captured = ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(captured.capture());
        assertEquals("m2",captured.getValue().config().getModelInstanceId());
    }
}
