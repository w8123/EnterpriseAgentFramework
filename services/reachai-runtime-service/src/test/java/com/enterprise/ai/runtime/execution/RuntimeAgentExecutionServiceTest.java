package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter;
import com.enterprise.ai.runtime.supervisor.RuntimeAgentExecutionService;
import com.enterprise.ai.runtime.supervisor.RuntimeMemoryAccess;
import com.enterprise.ai.runtime.client.control.RuntimePersonalMemoryClient;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContext;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContextResolver;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionView;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentRemoteBindingEntity;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import org.junit.jupiter.api.Test;
import com.enterprise.ai.runtime.interaction.a2ui.AgentUiTurn;
import org.springframework.test.util.ReflectionTestUtils;
import org.mockito.ArgumentCaptor;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeAgentExecutionServiceTest {

    @Test
    void firstConsoleTurnBindsItsPublicSessionBeforeDelegatingToTheSelectedEngine() {
        var supervisor = mock(SupervisorRuntimeAdapter.class);
        var service = interactiveService(supervisor, mock(AgentInputSessionService.class));
        var response = service.execute(Map.of("agentId", "spaces", "message", "查场地",
                        AgentUiTurn.KEY, AgentUiTurn.Capability.BASIC_V1), false, null, null,
                WorkflowExecutionIdentity.fromAgent("tenant", null, null, "employee"));
        var captured = ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(captured.capture());
        var turn = captured.getValue();
        assertTrue(turn.ui() != null);
        assertFalse(turn.input().containsKey(AgentUiTurn.KEY));
        assertTrue(String.valueOf(response.get("sessionId")).matches("[0-9a-f]{16}"));
        assertEquals(response.get("sessionId"), turn.input().get("sessionId"));
        assertEquals("TEST_ENGINE", ((Map<?, ?>) response.get("metadata")).get("runtimeType"));
    }

    @Test
    void projectRolloutUsesResolvedProjectAndRequiresANegotiatedTurn() {
        var supervisor = mock(SupervisorRuntimeAdapter.class);
        var service = interactiveService(supervisor, mock(AgentInputSessionService.class));
        var actor = WorkflowExecutionIdentity.fromAgent("tenant", null, null, "employee");
        var input = Map.<String, Object>of("agentId", "spaces", "message", "查场地", "projectCode", "pilot",
                AgentUiTurn.KEY, AgentUiTurn.Capability.BASIC_V1);
        ReflectionTestUtils.setField(service, "uiProjects", "pilot");
        service.execute(input, false, null, null, actor);
        ReflectionTestUtils.setField(service, "uiProjects", "pilot, FACILITIES ");
        service.execute(input, false, null, null, actor);
        service.execute(Map.of("agentId", "spaces", "message", "查场地", AgentUiTurn.KEY, "BASIC_V1"),
                false, null, null, actor);
        var requests = ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor, org.mockito.Mockito.times(3)).execute(requests.capture());
        assertNull(requests.getAllValues().get(0).ui());
        assertTrue(requests.getAllValues().get(1).ui() != null);
        assertNull(requests.getAllValues().get(2).ui());
    }

    @Test
    void resumeRebuildsCurrentPolicyContextAndDropsCallerSuppliedActions() {
        var supervisor = mock(SupervisorRuntimeAdapter.class);
        var inputs = mock(AgentInputSessionService.class);
        var service = interactiveService(supervisor, inputs);
        String id = AgentInputSessionService.newId();
        when(inputs.resume(any(), eq(id), any(), any())).thenAnswer(inv -> {
            java.util.function.Function<AgentInputSessionService.Reply, Map<String, Object>> callback = inv.getArgument(3);
            var saved = Map.<String, Object>of("engine", "TEST_ENGINE", "name", "listRooms", "kind", "CAPABILITY",
                    "revision", "3", "question", "查空闲场地", "workflowCalls", 0,
                    "binding", Map.of("types", Map.of("seats", "integer"),
                            "inputSchema", Map.of("properties", Map.of("seats", Map.of("type", "integer")))));
            return callback.apply(new AgentInputSessionService.Reply(false, Map.of("seats", "4"), saved, "original"));
        });
        var actor = WorkflowExecutionIdentity.fromEmbedSession("tenant", 7L, "facilities", "staff", List.of("reader"));
        var body = Map.<String, Object>of("agentId", "spaces", "sessionId", "chat", "interactionId", id,
                AgentUiTurn.KEY, AgentUiTurn.Capability.BASIC_V1, "roles", List.of("fake"), "message", "override",
                "arguments", Map.of("name", "change"), "uiSubmit", Map.of("other", "ignored"));
        service.execute(body, false, null, null, actor);
        var captured = ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(captured.capture());
        var turn = captured.getValue();
        assertEquals("tenant", turn.input().get("tenantId"));
        assertEquals("staff", turn.input().get("userId"));
        assertEquals("facilities", turn.input().get("projectCode"));
        assertEquals(List.of("reader"), turn.input().get("roles"));
        assertEquals("查空闲场地", turn.input().get("message"));
        assertEquals("original", turn.input().get("traceId"));
        assertEquals(Map.of("seats", 4L), turn.ui().query().parameters());
        assertFalse(turn.input().containsKey("arguments"));
        assertFalse(turn.input().containsKey("uiSubmit"));
    }

    private RuntimeAgentExecutionService interactiveService(SupervisorRuntimeAdapter adapter, AgentInputSessionService inputs) {
        var resolver = mock(RuntimeAgentExecutionContextResolver.class);
        var service = new RuntimeAgentExecutionService(resolver, adapter, null, null, null, mock(RuntimeRunLifecycleService.class));
        ReflectionTestUtils.invokeMethod(service, "setAgentInputs", inputs);
        var resolved = context(agent("agent-1", "spaces", "facilities"), activeConfig(), List.of());
        when(resolver.resolve("spaces")).thenReturn(Optional.of(resolved));
        when(adapter.interactiveEngine()).thenReturn("TEST_ENGINE");
        when(adapter.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "OK", "answer", "trace-1", List.of(), Map.of(), null));
        return service;
    }

    @Test void isolatesEmbedPageFromExecutionInputAndRefusesForgedOrResumedPageData() {
        var resolver = mock(RuntimeAgentExecutionContextResolver.class);
        var supervisor = mock(SupervisorRuntimeAdapter.class);
        var service = new RuntimeAgentExecutionService(resolver, supervisor, null, null, null, mock(RuntimeRunLifecycleService.class));
        var resolved = context(agent("agent-1", "orders-bot", "orders"), activeConfig(), List.of());
        when(resolver.resolve("orders-bot")).thenReturn(Optional.of(resolved));
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "OK", "answer", "trace-1", List.of(), Map.of(), null));
        var caller = WorkflowExecutionIdentity.fromEmbedSession("t", null, "orders", "42");
        var body = new LinkedHashMap<String,Object>(Map.of("agentId", "orders-bot", "entryType", "EMBED",
                "projectCode", "orders", "message", "why"));
        var facts = Map.<String,Object>of("title","仅限本轮");
        body.put("__embedPageObservation", facts);
        assertTrue(EmbedPageContext.take(body).facts().isEmpty());
        EmbedPageContext.attach(body, caller, facts);
        var result = service.execute(body, true, null, null, caller);
        var captured = ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(captured.capture());
        assertEquals(facts, captured.getValue().page().facts());
        assertFalse(captured.getValue().input().containsKey("__embedPageObservation"));
        assertFalse(result.toString().contains("仅限本轮"));
        body.put("interactionId", "resume");
        EmbedPageContext.attach(body, caller, facts);
        assertTrue(EmbedPageContext.take(body).facts().isEmpty());
        body.remove("interactionId");
        body.put("projectCode", "other");
        EmbedPageContext.attach(body, caller, facts);
        assertTrue(EmbedPageContext.take(body).facts().isEmpty());
    }

    @Test void sdkAgentChecksCurrentModelAndSandboxGrantsForItsPinnedVersionBeforeDispatch() {
        var resolver = mock(RuntimeAgentExecutionContextResolver.class);
        var supervisor = mock(SupervisorRuntimeAdapter.class);
        var service = new RuntimeAgentExecutionService(resolver, supervisor, null, null, null, mock(RuntimeRunLifecycleService.class));
        var client = mock(com.enterprise.ai.runtime.client.control.RuntimeSdkResourceGrantClient.class);
        var grants = new com.enterprise.ai.runtime.client.control.RuntimeSdkResourceGuard(client);
        service.setSdkResources(new com.enterprise.ai.runtime.agent.RuntimeSdkAgentResourceAccess(grants,
                new com.fasterxml.jackson.databind.ObjectMapper()));
        var sdkAgent = new RuntimeAgentExecutionView("agent-1", 7L, "orders", "orders-bot", "Orders", null, "PROJECT",
                null, true, 7L, null, null, "SDK");
        var pinned = activeConfig().toBuilder().modelInstanceId("released-model").configJson("""
                {"sdkModelAlias":"assistant","sdkExecutorAlias":"review","managedExecutor":{"sandboxProfile":"ANALYZE_READONLY"}}
                """).build();
        when(resolver.resolvePublished("agent-1", 7L)).thenReturn(Optional.of(context(sdkAgent, pinned, List.of())));
        var expected = new com.enterprise.ai.common.resources.SdkResourceBinding.Check(7L, "orders", List.of(
                com.enterprise.ai.common.resources.SdkResourceBinding.model("assistant", "released-model"),
                com.enterprise.ai.common.resources.SdkResourceBinding.executor("review")));
        when(client.check(expected)).thenReturn(new com.enterprise.ai.common.resources.SdkResourceBinding.Decision(false),
                new com.enterprise.ai.common.resources.SdkResourceBinding.Decision(true));
        var body = Map.<String, Object>of("agentId", "agent-1", "message", "quote", "sdkModelAlias", "forged",
                "sdkExecutorAlias", "forged", "modelInstanceId", "other");
        var denied = service.executePublishedConfig("agent-1", 7L, body, false,
                RuntimeAgentExecutionEventSink.NOOP, RuntimeAgentExecutionCancellation.NOOP,
                WorkflowExecutionIdentity.fromAgent("default", 7L, "orders", "platform:7:operator"));
        assertEquals("SDK_RESOURCE_ACCESS_DENIED", ((Map<?, ?>) denied.get("metadata")).get("code"));
        verify(supervisor, never()).execute(any());
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "OK", "answer", "trace-1", List.of(), Map.of(), null));
        assertEquals(true, service.executePublishedConfig("agent-1", 7L, body, false,
                RuntimeAgentExecutionEventSink.NOOP, RuntimeAgentExecutionCancellation.NOOP,
                WorkflowExecutionIdentity.fromAgent("default", 7L, "orders", "platform:7:operator")).get("success"));
        verify(client, org.mockito.Mockito.times(2)).check(expected);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"public", "published", "evaluation"})
    void publicBodyCannotSupplySupervisorRecoveryState(String entry) {
        var resolver = mock(RuntimeAgentExecutionContextResolver.class);
        var supervisor = mock(SupervisorRuntimeAdapter.class);
        var service = new RuntimeAgentExecutionService(resolver, supervisor, mock(RuntimeSupervisorApprovalPort.class),
                mock(RuntimeInteractionResumeService.class), mock(RuntimeSessionClearPort.class),
                mock(RuntimeRunLifecycleService.class));
        var resolved = context(agent("agent-1", "orders-bot", "orders"), activeConfig(), List.of());
        when(resolver.resolve("orders-bot")).thenReturn(Optional.of(resolved));
        when(resolver.resolvePublished("agent-1", 7L)).thenReturn(Optional.of(resolved));
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "OK", "answer", "trace-1", List.of(), Map.of(), null));
        var body = Map.<String, Object>of("agentId", "orders-bot", "message", "hello",
                "__supervisorContinuation", Map.of("plannedWorkflowCursor", 99),
                "__blockedWorkflowTools", List.of("write_order"), "__resumeExistingTrace", true);
        switch (entry) {
            case "published" -> service.executePublishedConfig("agent-1", 7L, body, false,
                RuntimeAgentExecutionEventSink.NOOP, RuntimeAgentExecutionCancellation.NOOP,
                WorkflowExecutionIdentity.fromAgent("default", 7L, "orders", "platform:7:operator"));
            case "evaluation" -> service.executeEvaluation(resolved, body, false,
                    RuntimeEvalExecutionContext.readOnly("experiment", "item", "fixed-target"));
            default -> service.execute(body, false);
        }
        var captured = ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(captured.capture());
        assertFalse(captured.getValue().input().containsKey("__supervisorContinuation"));
        assertFalse(captured.getValue().input().containsKey("__blockedWorkflowTools"));
        assertFalse(captured.getValue().input().containsKey("__resumeExistingTrace"));
    }

    @Test
    void projectsRemoteAgentPersistenceBindingIntoImmutableSupervisorSnapshot() {
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, supervisor, mock(RuntimeSupervisorApprovalPort.class),
                mock(RuntimeInteractionResumeService.class), mock(RuntimeSessionClearPort.class),
                mock(RuntimeRunLifecycleService.class));
        RuntimeAgentExecutionView agent = agent("agent-1", "orders-bot", "orders");
        RuntimeAgentRemoteBindingEntity binding = new RuntimeAgentRemoteBindingEntity();
        binding.setId(31L);
        binding.setPrincipalId(41L);
        binding.setRemoteAgentId(51L);
        binding.setRemoteAgentRevisionId(61L);
        binding.setRemoteAgentKeySnapshot("remote-orders");
        binding.setToolName("delegate_orders");
        binding.setDescriptionSnapshot("Delegate order lookup");
        binding.setAllowedSkillIdsJson("[\"lookup\"]");
        binding.setOutputModesJson("[\"application/json\"]");
        binding.setRiskLevel("READ");
        binding.setPermissionKey("a2a.orders.read");
        binding.setEnabled(true);
        RuntimeAgentExecutionContext resolved = new RuntimeAgentExecutionContext(
                agent, activeConfig(), List.of(), List.of(), List.of(com.enterprise.ai.runtime.agent.RuntimeAgentRemoteBindingView.fromEntity(binding)), List.of(),
                new RuntimeAgentExecutionContext.ResolveTimings(1L, 2L, 3L, 4L, 5L, 6L, 21L));
        when(resolver.resolve("orders-bot")).thenReturn(Optional.of(resolved));
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "OK", "answer", "trace-remote", List.of(), Map.of(), null));

        service.execute(Map.of("agentId", "orders-bot", "message", "delegate"), false);

        ArgumentCaptor<SupervisorRuntimeAdapter.SupervisorRequest> captor =
                ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(captor.capture());
        SupervisorRuntimeAdapter.RemoteAgentBinding snapshot =
                captor.getValue().remoteAgents().get(0);
        assertEquals(31L, snapshot.id());
        assertEquals(41L, snapshot.principalId());
        assertEquals(51L, snapshot.remoteAgentId());
        assertEquals(61L, snapshot.remoteAgentRevisionId());
        assertEquals("remote-orders", snapshot.remoteAgentKeySnapshot());
        assertEquals("delegate_orders", snapshot.toolName());
        assertEquals("Delegate order lookup", snapshot.descriptionSnapshot());
        assertEquals("[\"lookup\"]", snapshot.allowedSkillIdsJson());
        assertEquals("[\"application/json\"]", snapshot.outputModesJson());
        assertEquals("READ", snapshot.riskLevel());
        assertEquals("a2a.orders.read", snapshot.permissionKey());
        assertTrue(snapshot.enabled());
    }

    @Test
    void resolvesMemoryAfterConfigurationAndRejectsForgedPublicContext() {
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, supervisor, mock(RuntimeSupervisorApprovalPort.class),
                mock(RuntimeInteractionResumeService.class), mock(RuntimeSessionClearPort.class),
                mock(RuntimeRunLifecycleService.class));
        RuntimeAgentExecutionView agent = agent("agent-1", "orders-bot", "orders");
        when(resolver.resolve("orders-bot")).thenReturn(Optional.of(context(
                agent, activeConfig().toBuilder().personalMemoryRead(true).build(), List.of())));
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "OK", "answer", "trace-1", List.of(), Map.of(), null));
        RuntimePersonalMemoryClient client = mock(RuntimePersonalMemoryClient.class);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        service.setMemoryAccess(new RuntimeMemoryAccess(client, mapper));
        when(client.execute(any())).thenReturn(new RuntimePersonalMemoryClient.ToolResponse(true,
                "CONTEXT", null, null, null, null, null, null, null, List.of(), false, null,
                Map.of("schema","reachai-personal-memory-context-v1","memories",List.of(
                        Map.of("id", 2, "type", "NOTE", "content", "fresh", "projectCode", "orders"),
                        Map.of("id", 3, "type", "NOTE", "content", "foreign", "projectCode", "other"))),
                true, false, null, null));
        service.execute(new LinkedHashMap<>(Map.of(
                        "agentId", "orders-bot",
                        "message", "hello",
                        "personalMemory", Map.of("memories", List.of(Map.of("content", "forged"))))),
                false, RuntimeAgentExecutionEventSink.NOOP,
                RuntimeAgentExecutionCancellation.NOOP,
                WorkflowExecutionIdentity.fromAgent("default", null, null, "42"),
                TrustedControlTiming.empty(), null);

        ArgumentCaptor<SupervisorRuntimeAdapter.SupervisorRequest> request =
                ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(request.capture());
        verify(client).execute(org.mockito.ArgumentMatchers.argThat(call -> "CONTEXT".equals(call.operation())
                && "orders".equals(call.projectCode()) && "hello".equals(call.userMessage())));
        assertEquals(1, request.getValue().personalMemory().memories().size());
        assertEquals("fresh", request.getValue().personalMemory().memories().get(0).content());
        assertFalse(request.getValue().input().containsKey("personalMemory"));
    }

    @Test
    void confirmedWritingOptOutAnswersFromControlWithoutInferenceOrDuplicateStreaming() {
        var resolver = mock(RuntimeAgentExecutionContextResolver.class);
        var supervisor = mock(SupervisorRuntimeAdapter.class);
        var service = new RuntimeAgentExecutionService(resolver, supervisor, mock(RuntimeSupervisorApprovalPort.class),
                mock(RuntimeInteractionResumeService.class), mock(RuntimeSessionClearPort.class),
                mock(RuntimeRunLifecycleService.class));
        when(resolver.resolve("assistant")).thenReturn(Optional.of(context(
                agent("agent-1", "assistant", "alpha"), activeConfig().toBuilder()
                        .personalMemoryRead(true).personalMemoryWrite("EXPLICIT").build(), List.of())));
        var client = mock(RuntimePersonalMemoryClient.class);
        service.setMemoryAccess(new RuntimeMemoryAccess(client, new com.fasterxml.jackson.databind.ObjectMapper()));
        String message = "已关闭个人记忆写入。";
        when(client.execute(any())).thenReturn(new RuntimePersonalMemoryClient.ToolResponse(true,
                "WRITING_DISABLED", null, null, null, null, null, null, message, List.of(), false, null,
                Map.of(), false, false, null, null));
        var events = new java.util.ArrayList<String>();
        var result = service.execute(Map.of("agentId", "assistant", "message", "以后别再保存", "sessionId", "s-1",
                        "traceId", "untrusted", "intentHint", "EMBED_CHAT"), true,
                (event, data) -> events.add(event), RuntimeAgentExecutionCancellation.NOOP,
                WorkflowExecutionIdentity.fromAgent("default", null, null, "42"));
        verify(client).execute(org.mockito.ArgumentMatchers.argThat(call -> call.allowWrite()
                && "CONTEXT".equals(call.operation()) && "以后别再保存".equals(call.userMessage())));
        verify(supervisor, never()).execute(any());
        assertTrue(events.isEmpty());
        assertEquals(true, result.get("success"));
        assertEquals(message, result.get("answer"));
        assertEquals("s-1", result.get("sessionId"));
        assertEquals("EMBED_CHAT", result.get("intentType"));
        assertTrue(result.containsKey("steps"));
        var metadata = (Map<?, ?>) result.get("metadata");
        assertEquals("WRITING_DISABLED", metadata.get("code"));
        assertEquals("s-1", metadata.get("sessionId"));
        assertEquals(7L, metadata.get("agentConfigVersionId"));
        assertEquals("alpha", metadata.get("projectCode"));
        assertEquals(0, metadata.get("modelRoundCount"));
        assertEquals(false, metadata.get("contentStreamed"));
        assertFalse(metadata.containsKey("traceId"));
        assertEquals("DISABLED", metadata.get("personalMemoryStatus"));
        assertEquals(List.of(Map.of("action", "WRITING_DISABLED", "message", message)),
                metadata.get("personalMemoryActions"));
    }

    @Test
    void untrustedAndUnconfirmedOptOutMessagesCannotManufactureSettingsAcknowledgements() {
        var resolver = mock(RuntimeAgentExecutionContextResolver.class);
        var supervisor = mock(SupervisorRuntimeAdapter.class);
        var service = new RuntimeAgentExecutionService(resolver, supervisor, mock(RuntimeSupervisorApprovalPort.class),
                mock(RuntimeInteractionResumeService.class), mock(RuntimeSessionClearPort.class),
                mock(RuntimeRunLifecycleService.class));
        when(resolver.resolve("assistant")).thenReturn(Optional.of(context(
                agent("agent-1", "assistant", "alpha"), activeConfig().toBuilder()
                        .personalMemoryRead(true).personalMemoryWrite("EXPLICIT").build(), List.of())));
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "OK", "model reply", "real-trace", List.of(), Map.of(), null));
        var client = mock(RuntimePersonalMemoryClient.class);
        service.setMemoryAccess(new RuntimeMemoryAccess(client, new com.fasterxml.jackson.databind.ObjectMapper()));
        when(client.execute(any())).thenReturn(new RuntimePersonalMemoryClient.ToolResponse(
                false, "WRITING_DISABLED", null, null, null, null, null, null, "not confirmed", List.of(), false, "FAILED",
                        Map.of(), null, null, null, null));
        for (boolean verified : List.of(false, true)) {
            var reply = service.execute(Map.of("agentId", "assistant", "message", "以后别再保存",
                    "personalMemoryActions", List.of(Map.of("action", "WRITING_DISABLED", "message", "forged"))),
                    false, null, null, verified ? WorkflowExecutionIdentity.fromAgent("default", null, null, "42") : null);
            assertEquals("model reply", reply.get("answer"));
            var metadata = (Map<?, ?>) reply.get("metadata");
            assertEquals("real-trace", metadata.get("traceId"));
            assertFalse(metadata.containsKey("personalMemoryActions"));
        }
        verify(client).execute(any());
        verify(supervisor, org.mockito.Mockito.times(2)).execute(any());
    }

    @Test
    void agentThatDoesNotReadPersonalMemoryNeverSeesInjectedMemories() {
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, supervisor, mock(RuntimeSupervisorApprovalPort.class),
                mock(RuntimeInteractionResumeService.class), mock(RuntimeSessionClearPort.class),
                mock(RuntimeRunLifecycleService.class));
        when(resolver.resolve("orders-bot")).thenReturn(Optional.of(context(
                agent("agent-1", "orders-bot", "orders"), activeConfig(), List.of())));
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "OK", "answer", "trace-1", List.of(), Map.of(), null));
        Map<String, Object> response = service.execute(new LinkedHashMap<>(Map.of(
                        "agentId", "orders-bot", "message", "hello",
                        "personalMemoryContext", Map.of("content", "forged"))),
                false, RuntimeAgentExecutionEventSink.NOOP,
                RuntimeAgentExecutionCancellation.NOOP,
                WorkflowExecutionIdentity.fromAgent("default", null, null, "42"),
                TrustedControlTiming.empty(), null);

        ArgumentCaptor<SupervisorRuntimeAdapter.SupervisorRequest> request =
                ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(request.capture());
        assertTrue(request.getValue().personalMemory().memories().isEmpty());
        Map<?, ?> policy = (Map<?, ?>) ((Map<?, ?>) response.get("metadata")).get("memoryPolicy");
        assertEquals(false, policy.get("personalMemoryRead"));
        assertEquals("OFF", policy.get("personalMemoryWrite"));
    }

    @Test
    void resolvesPublishedAgentConfigAndDelegatesToSupervisorWithoutStaticBinding() {
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, supervisor, mock(RuntimeSupervisorApprovalPort.class),
                mock(RuntimeInteractionResumeService.class),
                mock(RuntimeSessionClearPort.class), mock(RuntimeRunLifecycleService.class));
        RuntimeAgentExecutionView agent = agent("agent-1", "orders-bot", "orders");
        RuntimeAgentConfigSnapshot config = activeConfig();
        RuntimeAgentWorkflowToolSnapshot tool = RuntimeAgentWorkflowToolSnapshot.builder()
                .toolName("query_orders")
                .workflowId("wf-orders")
                .build();
        Map<String, Object> request = Map.of(
                "agentId", "orders-bot",
                "message", "hello",
                "sessionId", "s1");
        when(resolver.resolve("orders-bot")).thenReturn(Optional.of(context(agent, config, List.of(tool))));
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true,
                "SUPERVISOR_COMPLETED",
                "订单查询完成",
                "trace-1",
                List.of(Map.of("name", "plan", "detail", "query orders")),
                Map.of("workflowCallCount", 1),
                null));

        Map<String, Object> response = service.execute(request, true);

        assertEquals(true, response.get("success"));
        assertEquals("订单查询完成", response.get("answer"));
        assertEquals("s1", response.get("sessionId"));
        Map<?, ?> metadata = (Map<?, ?>) response.get("metadata");
        assertEquals("SUPERVISOR_COMPLETED", metadata.get("code"));
        assertEquals(7L, metadata.get("agentConfigVersionId"));
        assertEquals("trace-1", metadata.get("traceId"));
        verify(resolver).resolve("orders-bot");
        verify(supervisor).execute(any());

    }

    @Test
    void trustedDebugTargetRunsExactDraftConfigAsDebugEntry() {
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, supervisor, mock(RuntimeSupervisorApprovalPort.class),
                mock(RuntimeInteractionResumeService.class), mock(RuntimeSessionClearPort.class),
                mock(RuntimeRunLifecycleService.class));
        RuntimeAgentConfigSnapshot draft = activeConfig().toBuilder().id(12L).versionNo(3).status("DRAFT").build();
        when(resolver.resolvePinned("orders-bot", 12L)).thenReturn(Optional.of(
                context(agent("agent-1", "orders-bot", "orders"), draft, List.of())));
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "SUPERVISOR_COMPLETED", "ok", "trace-debug", List.of(), Map.of(), null));

        Map<String, Object> response = service.execute(new LinkedHashMap<>(Map.of(
                        "agentId", "orders-bot", "message", "hi", "entryType", "EMBED")), false,
                RuntimeAgentExecutionEventSink.NOOP, RuntimeAgentExecutionCancellation.NOOP,
                null, null, 12L);

        ArgumentCaptor<SupervisorRuntimeAdapter.SupervisorRequest> captor =
                ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(captor.capture());
        assertEquals(12L, captor.getValue().config().getId());
        assertEquals("DEBUG", captor.getValue().input().get("entryType"));
        Map<?, ?> metadata = (Map<?, ?>) response.get("metadata");
        assertEquals("DRAFT", metadata.get("agentConfigStatus"));
        assertEquals(3, metadata.get("agentConfigVersion"));
        verify(resolver, never()).resolve(any());
    }

    @Test
    void publicBodyCannotSelectDebugConfig() {
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, supervisor, mock(RuntimeSupervisorApprovalPort.class),
                mock(RuntimeInteractionResumeService.class), mock(RuntimeSessionClearPort.class),
                mock(RuntimeRunLifecycleService.class));
        when(resolver.resolve("orders-bot")).thenReturn(Optional.of(
                context(agent("agent-1", "orders-bot", "orders"), activeConfig(), List.of())));
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "SUPERVISOR_COMPLETED", "ok", "trace-1", List.of(), Map.of(), null));

        service.execute(Map.of("agentId", "orders-bot", "message", "hi",
                RuntimeAgentExecutionService.DEBUG_CONFIG_VERSION_KEY, 12L), false);

        ArgumentCaptor<SupervisorRuntimeAdapter.SupervisorRequest> captor =
                ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(captor.capture());
        assertEquals(7L, captor.getValue().config().getId());
        assertFalse(captor.getValue().input().containsKey(RuntimeAgentExecutionService.DEBUG_CONFIG_VERSION_KEY));
        verify(resolver, never()).resolvePinned(any(), any());
    }

    @Test
    void executesCapturedDraftTargetAndIgnoresCallerEvalAndAgentOverrides() {
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, supervisor, mock(RuntimeSupervisorApprovalPort.class),
                mock(RuntimeInteractionResumeService.class), mock(RuntimeSessionClearPort.class),
                mock(RuntimeRunLifecycleService.class));
        RuntimeAgentConfigSnapshot draft = activeConfig().toBuilder()
                .id(12L)
                .status("DRAFT")
                .build();
        RuntimeAgentExecutionContext captured = context(
                agent("agent-draft", "orders-draft", "orders"), draft, List.of());
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "SUPERVISOR_COMPLETED", "ok", "trace-eval", List.of(), Map.of(), null));
        RuntimeEvalExecutionContext evaluation =
                RuntimeEvalExecutionContext.readOnly("exp-1", "item-1", "fingerprint-1");

        Map<String, Object> response = service.executeEvaluation(captured, new LinkedHashMap<>(Map.of(
                "agentId", "forged-active-agent",
                "message", "query",
                "evalMode", false,
                "evaluationPolicy", Map.of("mode", "NONE"))), true, evaluation);

        ArgumentCaptor<SupervisorRuntimeAdapter.SupervisorRequest> requestCaptor =
                ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(requestCaptor.capture());
        assertEquals("agent-draft", requestCaptor.getValue().input().get("agentId"));
        assertEquals("EVAL", requestCaptor.getValue().input().get("entryType"));
        assertFalse(requestCaptor.getValue().input().containsKey("evalMode"));
        assertFalse(requestCaptor.getValue().input().containsKey("evaluationPolicy"));
        assertEquals(evaluation, requestCaptor.getValue().evalContext());
        assertEquals(12L, requestCaptor.getValue().config().getId());
        assertEquals("DRAFT", requestCaptor.getValue().config().getStatus());
        assertEquals("fingerprint-1", ((Map<?, ?>) response.get("metadata"))
                .get("evalTargetFingerprint"));
        verify(resolver, never()).resolve(any());
    }

    @Test
    void returnsRuntimeOwnedErrorWhenAgentCannotBeResolved() {
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, mock(SupervisorRuntimeAdapter.class),
                mock(RuntimeSupervisorApprovalPort.class), mock(RuntimeInteractionResumeService.class),
                mock(RuntimeSessionClearPort.class), mock(RuntimeRunLifecycleService.class));
        when(resolver.resolve("missing")).thenReturn(Optional.empty());

        Map<String, Object> response = service.execute(Map.of("agentId", "missing"), false);

        assertEquals(false, response.get("success"));
        assertEquals("Agent not found: missing", response.get("answer"));
        assertFalse(response.containsKey("steps"));
        assertEquals("RUNTIME_AGENT_NOT_FOUND", ((Map<?, ?>) response.get("metadata")).get("code"));
    }

    @Test
    void refusesDraftOnlyAgentInsteadOfFallingBackToBinding() {
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, supervisor, mock(RuntimeSupervisorApprovalPort.class),
                mock(RuntimeInteractionResumeService.class),
                mock(RuntimeSessionClearPort.class), mock(RuntimeRunLifecycleService.class));
        when(resolver.resolve("orders-bot")).thenReturn(Optional.of(context(
                agent("agent-1", "orders-bot", "orders"), null, List.of())));

        Map<String, Object> response = service.execute(Map.of("agentId", "orders-bot"), true);

        assertEquals(false, response.get("success"));
        assertEquals("RUNTIME_AGENT_CONFIG_NOT_PUBLISHED", ((Map<?, ?>) response.get("metadata")).get("code"));
        assertTrue(response.get("answer").toString().contains("no published Supervisor configuration"));
    }

    @Test
    void resumesSupervisorApprovalWithServerIssuedOneTimeGrant() {
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeSupervisorApprovalPort approvals = mock(RuntimeSupervisorApprovalPort.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, supervisor, approvals, mock(RuntimeInteractionResumeService.class),
                mock(RuntimeSessionClearPort.class), mock(RuntimeRunLifecycleService.class));
        RuntimeAgentExecutionView agent = agent("agent-1", "orders-bot", "orders");
        RuntimeAgentConfigSnapshot config = activeConfig();
        RuntimeSupervisorApprovalPort.PolicyApprovalGrant grant = new RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv_1", "orders:write", "update_order", Map.of("orderId", "O-1"), "u-1", Map.of());
        when(approvals.prepareResume(any(), any(), any()))
                .thenReturn(new RuntimeSupervisorApprovalService.ResumeDecision(
                        true, false, "agent-1", 7L,
                        Map.of("message", "更新订单", "sessionId", "s1", "agentId", "agent-1",
                                "traceId", "trace-original"),
                        grant, "审批已通过", "attempt-1", Map.of("action", "confirm"), null));
        when(approvals.completeResume(any(), any(), any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(3));
        when(resolver.resolvePinned("agent-1", 7L)).thenReturn(Optional.of(context(agent, config, List.of())));
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "SUPERVISOR_COMPLETED", "订单已更新", "trace-original", List.of(), Map.of(), null));
        WorkflowExecutionIdentity trustedIdentity =
                WorkflowExecutionIdentity.fromAgent("default", 7L, "orders", "u-1");

        Map<String, Object> response = service.execute(Map.of(
                "interactionId", "spv_1",
                "traceId", "trace-submit-must-not-win",
                "sessionId", "s1",
                "userId", "forged-body-user",
                "uiSubmit", Map.of("action", "confirm")), true,
                RuntimeAgentExecutionEventSink.NOOP,
                RuntimeAgentExecutionCancellation.NOOP,
                trustedIdentity);

        assertEquals(true, response.get("success"));
        assertEquals("订单已更新", response.get("answer"));
        verify(approvals).prepareResume(any(), any(), same(trustedIdentity));
        ArgumentCaptor<SupervisorRuntimeAdapter.SupervisorRequest> captor =
                ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(captor.capture());
        assertEquals(grant, captor.getValue().approvalGrant());
        assertEquals("agent-1", captor.getValue().input().get("agentId"));
        assertEquals("trace-original", captor.getValue().input().get("traceId"));
        assertEquals(true, captor.getValue().input().get("__resumeExistingTrace"));
        assertEquals("trace-original", ((Map<?, ?>) response.get("metadata")).get("traceId"));
    }

    @Test
    void resumesEmbedApprovalWithPinnedOriginalAliasAndIgnoresForgedSubmission() {
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeSupervisorApprovalPort approvals = mock(RuntimeSupervisorApprovalPort.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, supervisor, approvals, mock(RuntimeInteractionResumeService.class),
                mock(RuntimeSessionClearPort.class), mock(RuntimeRunLifecycleService.class));
        RuntimeAgentExecutionView agent = agent("agent-1", "orders-bot", "orders");
        RuntimeAgentConfigSnapshot config = activeConfig();
        RuntimeSupervisorApprovalPort.PolicyApprovalGrant grant = new RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv_1", "orders:write", "update_order", Map.of("orderId", "O-1"), "u-1", Map.of());
        when(approvals.prepareResume(any(), any(), any()))
                .thenReturn(new RuntimeSupervisorApprovalService.ResumeDecision(
                        true, false, "agent-1", 7L,
                        Map.of("message", "更新订单", "sessionId", "s1", "agentId", "orders-bot",
                                "traceId", "trace-original"),
                        grant, "审批已通过", "attempt-1", Map.of("action", "confirm"), null));
        when(approvals.completeResume(any(), any(), any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(3));
        when(resolver.resolvePinned("agent-1", 7L)).thenReturn(Optional.of(context(agent, config, List.of())));
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "SUPERVISOR_COMPLETED", "订单已更新", "trace-original", List.of(), Map.of(), null));
        WorkflowExecutionIdentity trustedIdentity =
                WorkflowExecutionIdentity.fromEmbedSession("default", 7L, "orders", "u-1");

        Map<String, Object> response = service.execute(Map.of(
                "interactionId", "spv_1",
                "traceId", "trace-submit-must-not-win",
                "sessionId", "s1",
                "userId", "forged-body-user", "agentId", "other-agent",
                "uiSubmit", Map.of("action", "confirm")), true,
                RuntimeAgentExecutionEventSink.NOOP,
                RuntimeAgentExecutionCancellation.NOOP,
                trustedIdentity);

        assertEquals(true, response.get("success"));
        assertEquals("订单已更新", response.get("answer"));
        verify(approvals).prepareResume(any(), any(), same(trustedIdentity));
        ArgumentCaptor<SupervisorRuntimeAdapter.SupervisorRequest> captor =
                ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(captor.capture());
        assertEquals(grant, captor.getValue().approvalGrant());
        assertEquals("orders-bot", captor.getValue().input().get("agentId"));
        assertEquals("trace-original", captor.getValue().input().get("traceId"));
        assertEquals(true, captor.getValue().input().get("__resumeExistingTrace"));
        assertEquals("trace-original", ((Map<?, ?>) response.get("metadata")).get("traceId"));
    }

    @Test
    void returnsCompletedSupervisorApprovalReplayWithoutExecutingAgain() {
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeSupervisorApprovalPort approvals = mock(RuntimeSupervisorApprovalPort.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, supervisor, approvals, mock(RuntimeInteractionResumeService.class),
                mock(RuntimeSessionClearPort.class), mock(RuntimeRunLifecycleService.class));
        Map<String, Object> replay = Map.of(
                "success", true,
                "answer", "订单已更新",
                "metadata", Map.of(
                        "code", "SUPERVISOR_COMPLETED",
                        "interactionId", "spv_1",
                        "idempotentReplay", true));
        when(approvals.prepareResume(any(), any(), any()))
                .thenReturn(new RuntimeSupervisorApprovalService.ResumeDecision(
                        false, false, "agent-1", 7L, Map.of(), null, "",
                        "attempt-1", Map.of("action", "confirm"), replay));

        Map<String, Object> response = service.execute(Map.of(
                "interactionId", "spv_1",
                "idempotencyKey", "attempt-1",
                "uiSubmit", Map.of("action", "confirm")), true);

        assertEquals(replay, response);
        verify(supervisor, never()).execute(any());
        verify(resolver, never()).resolve(any());
        verify(approvals, never()).completeResume(any(), any(), any(), any());
    }

    @Test
    void returnsSafeResultWhenUserRejectsSupervisorApproval() {
        RuntimeSupervisorApprovalPort approvals = mock(RuntimeSupervisorApprovalPort.class);
        RuntimeRunLifecycleService runLifecycle = mock(RuntimeRunLifecycleService.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                mock(RuntimeAgentExecutionContextResolver.class), mock(SupervisorRuntimeAdapter.class), approvals,
                mock(RuntimeInteractionResumeService.class),
                mock(RuntimeSessionClearPort.class), runLifecycle);
        when(approvals.prepareResume(any(), any(), any())).thenReturn(
                new RuntimeSupervisorApprovalService.ResumeDecision(
                        false, true, "agent-1", 7L, Map.of("traceId", "trace-original"), null,
                        "用户已拒绝执行该 Workflow Tool", "attempt-1", Map.of("action", "reject"), null));
        when(approvals.completeResume(any(), any(), any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(3));

        Map<String, Object> response = service.execute(Map.of(
                "interactionId", "spv_1",
                "traceId", "trace-submit-must-not-win",
                "uiSubmit", Map.of("action", "reject")), false);

        assertEquals(true, response.get("success"));
        assertEquals("SUPERVISOR_ACTION_REJECTED", ((Map<?, ?>) response.get("metadata")).get("code"));
        assertEquals("trace-original", ((Map<?, ?>) response.get("metadata")).get("traceId"));
        verify(runLifecycle).resumeAgent("trace-original");
        verify(runLifecycle).finishAgent(
                org.mockito.ArgumentMatchers.eq("trace-original"),
                org.mockito.ArgumentMatchers.eq(false),
                org.mockito.ArgumentMatchers.eq("SUPERVISOR_ACTION_REJECTED"),
                any(), any(), any(), any());
    }

    @Test
    void resumesWorkflowInteractionUsingSessionTraceIdNotRequestTraceId() {
        RuntimeInteractionResumeService resumeService = mock(RuntimeInteractionResumeService.class);
        RuntimeRunLifecycleService runLifecycle = mock(RuntimeRunLifecycleService.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                mock(RuntimeAgentExecutionContextResolver.class), supervisor,
                mock(RuntimeSupervisorApprovalPort.class), resumeService,
                mock(RuntimeSessionClearPort.class), runLifecycle);
        when(resumeService.resume(any(), any(), any())).thenReturn(Map.of(
                "success", true,
                "code", "RUNTIME_GRAPH_EXECUTED",
                "answer", "done",
                "status", "COMPLETED",
                "waiting", false,
                "traceId", "session-trace-original",
                "runId", "session-run-original",
                "interactionId", "wfi_abc"));

        Map<String, Object> response = service.execute(Map.of(
                "interactionId", "wfi_abc",
                "traceId", "brand-new-submit-trace",
                "sessionId", "chat-1",
                "appId", "app-1",
                "userId", "user-1",
                "values", Map.of("q", "1")), false);

        assertEquals(true, response.get("success"));
        assertEquals("session-trace-original", response.get("traceId"));
        assertEquals("session-run-original", response.get("runId"));
        assertEquals("session-trace-original", ((Map<?, ?>) response.get("metadata")).get("traceId"));
        ArgumentCaptor<String> finishTrace = ArgumentCaptor.forClass(String.class);
        verify(runLifecycle).finishAgent(finishTrace.capture(), any(Boolean.class), any(), any(), any(), any(), any());
        assertEquals("session-trace-original", finishTrace.getValue());
        verify(supervisor, never()).execute(any());
    }

    @Test
    void cancellingWorkflowInteractionProducesTerminalEnvelopeWithoutAnotherUiRequest() {
        RuntimeInteractionResumeService resumeService = mock(RuntimeInteractionResumeService.class);
        RuntimeRunLifecycleService runLifecycle = mock(RuntimeRunLifecycleService.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                mock(RuntimeAgentExecutionContextResolver.class), mock(SupervisorRuntimeAdapter.class),
                mock(RuntimeSupervisorApprovalPort.class), resumeService,
                mock(RuntimeSessionClearPort.class), runLifecycle);
        when(resumeService.resume(any(), any(), any())).thenReturn(Map.of(
                "success", true, "code", "RUNTIME_GRAPH_CANCELLED", "answer", "Interaction cancelled",
                "status", "CANCELLED", "waiting", false, "traceId", "trace-original",
                "runId", "run-original", "interactionId", "wfi_abc"));
        var events = new java.util.ArrayList<String>();
        Map<String, Object> response = service.execute(Map.of(
                        "interactionId", "wfi_abc", "sessionId", "chat-1", "action", "cancel"),
                true, (event, data) -> events.add(event), RuntimeAgentExecutionCancellation.NOOP, null);

        assertEquals(true, response.get("success"));
        assertFalse(response.containsKey("uiRequest"));
        assertTrue(events.isEmpty());
        Map<?, ?> metadata = (Map<?, ?>) response.get("metadata");
        assertEquals("RUNTIME_GRAPH_CANCELLED", metadata.get("code"));
        assertEquals("CANCELLED", metadata.get("interactionStatus"));
        assertEquals(false, metadata.get("interactionPending"));
        verify(runLifecycle).finishAgent(eq("trace-original"), eq(true), eq("RUNTIME_GRAPH_CANCELLED"),
                any(), any(), any(), any());
    }

    @Test
    void pageActionPreconditionFailureDoesNotResumeSupervisorOrProduceSuccessAnswer() {
        RuntimeInteractionResumeService resumeService = mock(RuntimeInteractionResumeService.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeRunLifecycleService runLifecycle = mock(RuntimeRunLifecycleService.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                mock(RuntimeAgentExecutionContextResolver.class), supervisor,
                mock(RuntimeSupervisorApprovalPort.class), resumeService,
                mock(RuntimeSessionClearPort.class), runLifecycle);
        when(resumeService.resume(any(), any(), any())).thenReturn(Map.of(
                "success", false, "code", "PAGE_BRIDGE_PRECONDITION_FAILED",
                "answer", "页面操作未执行，请核对输入后重试。", "status", "FAILED", "waiting", false,
                "traceId", "trace-original", "runId", "run-original", "interactionId", "wfi_abc",
                "continuation", Map.of("agentId", "agent-1", "agentConfigVersionId", 7L)));

        Map<String, Object> response = service.execute(Map.of(
                "interactionId", "wfi_abc", "sessionId", "chat-1", "action", "confirm"), false);

        assertEquals(false, response.get("success"));
        assertEquals("PAGE_BRIDGE_PRECONDITION_FAILED", ((Map<?, ?>) response.get("metadata")).get("code"));
        assertEquals("页面操作未执行，请核对输入后重试。", response.get("answer"));
        assertFalse(response.containsKey("uiRequest"));
        verify(supervisor, never()).execute(any());
        verify(runLifecycle).finishAgent(eq("trace-original"), eq(false), eq("PAGE_BRIDGE_PRECONDITION_FAILED"),
                any(), any(), any(), any());
    }

    @Test
    void consumesSupervisorContinuationAfterWorkflowInteraction() {
        RuntimeInteractionResumeService resumeService = mock(RuntimeInteractionResumeService.class);
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, supervisor, mock(RuntimeSupervisorApprovalPort.class),
                resumeService, mock(RuntimeSessionClearPort.class), mock(RuntimeRunLifecycleService.class));
        RuntimeAgentExecutionView agent = agent("agent-1", "orders-bot", "orders");
        RuntimeAgentConfigSnapshot config = activeConfig();
        when(resumeService.resume(any(), any(), any())).thenReturn(Map.of(
                "success", true,
                "code", "RUNTIME_GRAPH_EXECUTED",
                "answer", "workflow-done",
                "status", "COMPLETED",
                "waiting", false,
                "traceId", "trace-cont",
                "runId", "run-cont",
                "interactionId", "wfi_cont",
                "continuation", Map.ofEntries(
                        Map.entry("agentId", "agent-1"), Map.entry("agentConfigVersionId", 7L),
                        Map.entry("traceId", "trace-cont"), Map.entry("waitingToolName", "query_orders"),
                        Map.entry("continuationSchemaVersion", 4), Map.entry("planNo", 1),
                        Map.entry("plannedWorkflowToolNames", List.of("query_orders")),
                        Map.entry("plannedWorkflowCursor", 0), Map.entry("completedWorkflowToolNames", List.of()),
                        Map.entry("completedPlanPositions", List.of()), Map.entry("blockedWorkflowToolNames", List.of()),
                        Map.entry("recordedPlan", Map.of("steps", List.of("query_orders"), "planNo", 1,
                                "kind", "PLAN", "workflowToolNames", List.of("query_orders"))),
                        Map.entry("executionCallCounts", Map.of("workflow", 1, "a2a", 0, "managed", 0, "handoff", 0)),
                        Map.entry("originalInput", Map.of("message", "查订单", "sessionId", "s1")))));
        when(resolver.resolvePinned("agent-1", 7L)).thenReturn(Optional.of(context(agent, config, List.of())));
        when(supervisor.continueAfterWorkflowInteraction(any(), any(), any())).thenReturn(
                new SupervisorRuntimeAdapter.SupervisorResult(
                        true, "SUPERVISOR_COMPLETED", "final-answer", "trace-cont",
                        List.of(), Map.of("continuationConsumed", true, "continuationMode", "LAST_WORKFLOW_STEP"),
                        null));

        Map<String, Object> response = service.execute(Map.of(
                "interactionId", "wfi_cont",
                "traceId", "should-not-win",
                "sessionId", "s1",
                "appId", "orders",
                "userId", "u1"), false);

        assertEquals(true, response.get("success"));
        assertEquals("final-answer", response.get("answer"));
        assertEquals("trace-cont", response.get("traceId"));
        assertEquals(true, ((Map<?, ?>) response.get("metadata")).get("continuationConsumed"));
        ArgumentCaptor<SupervisorRuntimeAdapter.SupervisorRequest> continuationRequest =
                ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).continueAfterWorkflowInteraction(any(), any(), continuationRequest.capture());
        assertTrue(String.valueOf(continuationRequest.getValue().input().get("__memoryTurnId"))
                .matches("[0-9a-f-]{36}"));
        verify(supervisor, never()).execute(any());
    }

    @Test
    void executesSpecifiedArchivedConfigWithoutResolvingCurrentActiveConfig() {
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, supervisor, mock(RuntimeSupervisorApprovalPort.class),
                mock(RuntimeInteractionResumeService.class),
                mock(RuntimeSessionClearPort.class), mock(RuntimeRunLifecycleService.class));
        RuntimeAgentExecutionView agent = agent("agent-1", "orders-bot", "orders");
        RuntimeAgentConfigSnapshot archived = RuntimeAgentConfigSnapshot.builder()
                .id(91L)
                .agentId("agent-1")
                .versionNo(4)
                .status("ARCHIVED")
                .build();
        RuntimeAgentWorkflowToolSnapshot pinnedTool = RuntimeAgentWorkflowToolSnapshot.builder()
                .agentId("agent-1")
                .agentConfigVersionId(91L)
                .workflowId("wf-orders")
                .workflowVersionId(42L)
                .toolName("query_orders_v4")
                .build();
        when(resolver.resolvePublished("agent-1", 91L))
                .thenReturn(Optional.of(context(agent, archived, List.of(pinnedTool))));
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "SUPERVISOR_COMPLETED", "历史配置执行完成", "trace-replay",
                List.of(), Map.of("workflowCallCount", 1), null));

        Map<String, Object> response = service.executePublishedConfig(
                "agent-1",
                91L,
                Map.of("message", "重放这次运行", "traceId", "trace-replay"),
                true,
                RuntimeAgentExecutionEventSink.NOOP, RuntimeAgentExecutionCancellation.NOOP,
                WorkflowExecutionIdentity.fromAgent("default", 7L, "orders", "platform:7:operator"));

        assertEquals(true, response.get("success"));
        assertEquals("历史配置执行完成", response.get("answer"));
        assertEquals(91L, ((Map<?, ?>) response.get("metadata")).get("agentConfigVersionId"));
        verify(resolver).resolvePublished("agent-1", 91L);
        ArgumentCaptor<SupervisorRuntimeAdapter.SupervisorRequest> captor =
                ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(captor.capture());
        assertEquals(archived, captor.getValue().config());
        assertEquals(List.of(pinnedTool), captor.getValue().workflowTools());
        assertEquals("REPLAY", captor.getValue().input().get("entryType"));
    }

    @Test
    void publicExecuteIgnoresNestedControlTimingAndOuterControlKeys() {
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, supervisor, mock(RuntimeSupervisorApprovalPort.class),
                mock(RuntimeInteractionResumeService.class),
                mock(RuntimeSessionClearPort.class), mock(RuntimeRunLifecycleService.class));
        RuntimeAgentExecutionView agent = agent("agent-1", "orders-bot", "orders");
        RuntimeAgentConfigSnapshot config = activeConfig();
        when(resolver.resolve("orders-bot")).thenReturn(Optional.of(context(agent, config, List.of())));
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "SUPERVISOR_COMPLETED", "你好", "trace-timing",
                List.of(), Map.of("decisionMode", "DIRECT", "modelRoundCount", 1), null));

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("agentId", "orders-bot");
        request.put("message", "你好");
        request.put("entryType", "EMBED");
        request.put("intentHint", "EMBED_CHAT");
        request.put("control.sessionLookupMs", 987654L);
        request.put("metadata", Map.of("control.userMessageAuditMs", 876543L));
        request.put("controlTiming", Map.of(
                "control.sessionLookupMs", 987654L,
                "control.userMessageAuditMs", 876543L,
                "control.preRuntimeMs", 765432L));

        Map<String, Object> response = service.execute(request, false);
        Map<?, ?> metadata = (Map<?, ?>) response.get("metadata");
        assertNull(metadata.get("control.sessionLookupMs"));
        assertNull(metadata.get("control.userMessageAuditMs"));
        assertNull(metadata.get("control.preRuntimeMs"));
        assertFalse(metadata.containsKey("controlTiming"));

        ArgumentCaptor<SupervisorRuntimeAdapter.SupervisorRequest> captor =
                ArgumentCaptor.forClass(SupervisorRuntimeAdapter.SupervisorRequest.class);
        verify(supervisor).execute(captor.capture());
        assertFalse(captor.getValue().input().containsKey("controlTiming"));
        assertFalse(captor.getValue().input().containsKey("control.sessionLookupMs"));
    }

    @Test
    void trustedControlTimingParameterMergesAllowlistedFieldsOnly() {
        RuntimeAgentExecutionContextResolver resolver = mock(RuntimeAgentExecutionContextResolver.class);
        SupervisorRuntimeAdapter supervisor = mock(SupervisorRuntimeAdapter.class);
        RuntimeAgentExecutionService service = new RuntimeAgentExecutionService(
                resolver, supervisor, mock(RuntimeSupervisorApprovalPort.class),
                mock(RuntimeInteractionResumeService.class),
                mock(RuntimeSessionClearPort.class), mock(RuntimeRunLifecycleService.class));
        RuntimeAgentExecutionView agent = agent("agent-1", "orders-bot", "orders");
        RuntimeAgentConfigSnapshot config = activeConfig();
        when(resolver.resolve("orders-bot")).thenReturn(Optional.of(context(agent, config, List.of())));
        when(supervisor.execute(any())).thenReturn(new SupervisorRuntimeAdapter.SupervisorResult(
                true, "SUPERVISOR_COMPLETED", "你好", "trace-trusted-timing",
                List.of(), Map.of("decisionMode", "DIRECT", "modelRoundCount", 1), null));

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("agentId", "orders-bot");
        request.put("message", "你好");
        // Body forgery must still be ignored when trusted timing is supplied separately.
        request.put("controlTiming", Map.of("control.sessionLookupMs", 9999L));

        TrustedControlTiming timing = new TrustedControlTiming(12L, 3L, 18L);
        Map<String, Object> response = service.execute(
                request, false,
                RuntimeAgentExecutionEventSink.NOOP,
                RuntimeAgentExecutionCancellation.NOOP,
                WorkflowExecutionIdentity.fromEmbedSession("default", null, null, "user-1"),
                timing, null);
        Map<?, ?> metadata = (Map<?, ?>) response.get("metadata");
        assertEquals(12L, ((Number) metadata.get("control.sessionLookupMs")).longValue());
        assertEquals(3L, ((Number) metadata.get("control.userMessageAuditMs")).longValue());
        assertEquals(18L, ((Number) metadata.get("control.preRuntimeMs")).longValue());
        assertNull(metadata.get("control.assistantAuditMs"));
    }

    private RuntimeAgentConfigSnapshot activeConfig() {
        RuntimeAgentConfigSnapshot config = RuntimeAgentConfigSnapshot.builder()
                .id(7L)
                .agentId("agent-1")
                .versionNo(2)
                .status("ACTIVE")
                .build();
        return config;
    }

    private RuntimeAgentExecutionContext context(RuntimeAgentExecutionView agent,
                                                 RuntimeAgentConfigSnapshot config,
                                                 List<RuntimeAgentWorkflowToolSnapshot> tools) {
        return new RuntimeAgentExecutionContext(agent, config, tools, List.of(), List.of(), List.of(),
                new RuntimeAgentExecutionContext.ResolveTimings(1L, 2L, 3L, 0L, 0L, 4L, 10L));
    }

    private RuntimeAgentExecutionView agent(String id, String keySlug, String projectCode) {
        return new RuntimeAgentExecutionView(
                id, 7L, projectCode, keySlug, "Orders Bot", null, "PROJECT",
                null, true, 7L, null, null, "STUDIO");
    }

    @Test
    void workflowCardsRespectTheSameVersionAndProjectOnBothTransportsWithoutChangingTheSavedPendingForm() {
        var supervisor = mock(SupervisorRuntimeAdapter.class);
        var service = interactiveService(supervisor, mock(AgentInputSessionService.class));
        var actor = WorkflowExecutionIdentity.fromAgent("tenant", null, null, "employee");
        var card = Map.of("extension", Map.of("interactionType","COLLECT_INPUT","a2ui", Map.of("messages",List.of())),
                "fields", List.of(Map.of("key","date")), "interactionId","pending");
        when(supervisor.execute(any())).thenAnswer(invocation -> {
            SupervisorRuntimeAdapter.SupervisorRequest turn = invocation.getArgument(0);
            turn.eventSink().emit("ui.requested",card);
            turn.eventSink().emit("turn.waiting",Map.of("uiRequest",card));
            return new SupervisorRuntimeAdapter.SupervisorResult(false,"WAITING_USER","fill","trace",
                    List.of(),Map.of(),card);
        });
        var input = new LinkedHashMap<String,Object>(Map.of("agentId","spaces","message","排班",
                AgentUiTurn.KEY,AgentUiTurn.Capability.BASIC_V1,"projectCode","forged"));
        for (String mode : List.of("forged","facilities","old")) {
            var frames = new LinkedHashMap<String,Object>();
            boolean legacy = "old".equals(mode);
            ReflectionTestUtils.setField(service,"uiProjects",legacy ? "facilities" : mode);
            if (legacy) input.remove(AgentUiTurn.KEY);
            var result = service.execute(input,false,frames::put,null,actor);
            var form = (Map<?,?>) result.get("uiRequest");
            assertEquals("facilities".equals(mode), ((Map<?,?>)form.get("extension")).containsKey("a2ui"));
            assertEquals(card.get("fields"),form.get("fields"));
            assertEquals("pending",form.get("interactionId"));
            assertEquals(form,frames.get("ui.requested"));
            assertEquals(form,((Map<?,?>)frames.get("turn.waiting")).get("uiRequest"));
        }
        assertTrue(((Map<?,?>)card.get("extension")).containsKey("a2ui"));
    }


    @Test
    void workflowResumeConsumesSignedDisplayHintsAndNeverTreatsThemAsFormValues() {
        var body = new LinkedHashMap<String,Object>();
        body.put("date","2026-12-24");
        body.put(AgentUiTurn.KEY,AgentUiTurn.Capability.BASIC_V1);
        body.put(AgentUiTurn.CATALOG_KEY,List.of("demo.calendar"));
        var owner = WorkflowExecutionIdentity.fromEmbedSession("tenant",null,"facilities","employee");
        var display = com.enterprise.ai.runtime.interaction.a2ui.WorkflowPresentation.takeForResume(body,"facilities",owner);
        assertTrue(display.negotiated());
        assertEquals(Map.of("date","2026-12-24"),body);
        body.put(AgentUiTurn.KEY,AgentUiTurn.Capability.BASIC_V1);
        assertFalse(com.enterprise.ai.runtime.interaction.a2ui.WorkflowPresentation.takeForResume(body,"other",owner).negotiated());
    }

}
