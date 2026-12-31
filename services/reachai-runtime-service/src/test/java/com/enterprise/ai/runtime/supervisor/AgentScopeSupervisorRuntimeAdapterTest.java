package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.decision.DecisionEngines;
import com.enterprise.ai.runtime.decision.DecisionSettings;
import com.enterprise.ai.runtime.planner.PlannerSettings;
import com.enterprise.ai.runtime.planner.ReadPlanner;
import com.enterprise.ai.runtime.planner.ReadPlannerProtocol;
import com.enterprise.ai.runtime.planner.provider.CodexReadPlannerProvider;

import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionEventSink;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.configuration.RuntimeContextEngineeringProperties;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelUsage;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.execution.AgentInputSessionService;
import com.enterprise.ai.runtime.interaction.a2ui.AgentUiTurn;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient;
import com.enterprise.ai.runtime.client.control.RuntimePersonalMemoryClient;
import com.enterprise.ai.runtime.client.control.RuntimePersonalBusinessClient;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryService;
import com.enterprise.ai.runtime.memory.RuntimeSessionRetentionStore;
import com.enterprise.ai.runtime.memory.RuntimeSessionStateEraser;
import com.enterprise.ai.runtime.memory.RuntimeToolResultArtifactService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.enterprise.ai.runtime.managed.ManagedExecutorProperties;
import com.enterprise.ai.runtime.managed.ManagedExecutionService;
import com.enterprise.ai.runtime.managed.ManagedArtifactReadService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import java.nio.file.Path;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContext;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContextResolver;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionView;
import com.enterprise.ai.runtime.execution.RuntimeInteractionEventMapper;
import com.enterprise.ai.runtime.execution.RuntimeInteractionExpiryProcessor;
import com.enterprise.ai.runtime.execution.RuntimeInteractionSessionMapper;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AgentScopeSupervisorRuntimeAdapterTest {
    @Test
    void estimateGuidanceSeparatesLiveAmountsFromHypothesesWithoutEchoingUserText() {
        String hint = SupervisorPromptSupport.estimateGuidance("若单据获批，预计还剩多少？测试输入");
        assertTrue(hint.contains("按给定条件预计"));
        assertTrue(hint.contains("不能将算出的值称为系统实时数据"));
        assertFalse(hint.contains("测试输入"));
        assertEquals("", SupervisorPromptSupport.estimateGuidance("查当前可用余额"));
        assertEquals("", SupervisorPromptSupport.estimateGuidance(null));
    }

    @Test
    void writeSuggestionOnlyFormatsCurrentUserTextWithoutAdvertisingAnyGrantOrRunningATool() {
        String raw = """
                {"businessDiscovery":{"sourceVersion":2,"ownerEnabled":false,
                  "writeRequests":[{"projectId":9,"projectCode":"hiddenProject","sourceKind":"CAPABILITY","sourceRef":"hiddenOperation"}]}}
                """;
        var config = config(false).toBuilder().status("ACTIVE").configJson(raw)
                .toolCatalogMode("PROJECT_CAPABILITIES").policyProfile("STANDARD").build();
        var independent = new RuntimeAgentExecutionView("agent-1", null, null, "supply", "Supply", null, null, null,
                true, 7L, null, null, "STUDIO").toRuntimeAgentView(0, "AGENTSCOPE");
        var personal = WorkflowExecutionIdentity.personalAgent("platform-user:15", independent.id(), config.getId());
        var embedded = WorkflowExecutionIdentity.fromEmbedSession("default",7L,"demoqa","u");
        var input = Map.<String,Object>of("sessionId","s-buy","message","请在 purchase 创建采购申请，quantity=2");
        var answer = """
                仅供本人核对，未发起办理。
                <!--REACHAI_WRITE_SUGGESTION:{"projectCode":"purchase","name":"创建采购申请","arguments":{"quantity":2}}-->""";
        for (var request : List.of(
                new SupervisorRuntimeAdapter.SupervisorRequest(independent, config, List.of(), input, null,null,null,personal,List.of(),
                null, List.of(), List.of(), null, null, null, null),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config, List.of(), input, null,null,null,embedded,List.of(),
                null, List.of(), List.of(), null, null, null, null))) {
            var messages = new ArrayList<RuntimeModelServiceClient.ModelChatRequest>();
            var model = model(List.of(text(answer)));
            var engine = adapter(chat -> { messages.add(chat); return model.chat(chat); });
            var ownerClient = mock(RuntimeAssistantCapabilityClient.class);
            var linkedClient = mock(RuntimePersonalBusinessClient.class);
            var toolbox = new SupervisorProjectCapabilityToolbox(ownerClient, objectMapper);
            toolbox.setPersonalClient(linkedClient);
            engine.setCapabilityToolbox(toolbox);
            var result = engine.execute(request);
            assertTrue(result.success(),result.toString());
            assertEquals(answer,result.answer());
            assertEquals(1,messages.size());
            var prompt = messages.get(0).getMessages().stream().filter(m -> "system".equals(m.getRole()))
                    .map(RuntimeModelServiceClient.ModelChatRequest.ChatMessage::getContent).findFirst().orElseThrow();
            assertTrue(prompt.contains("<!--REACHAI_WRITE_SUGGESTION:"));
            assertFalse(prompt.contains("hiddenProject"));
            assertFalse(prompt.contains("hiddenOperation"));
            verifyNoInteractions(ownerClient,linkedClient);
        }
        var request = new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config, List.of(), input, null,null,null,embedded,List.of(),
                null, List.of(), List.of(), null, null, null, null);
        assertFalse(SupervisorPromptSupport.maySuggestWriteDraft(request, WorkflowExecutionIdentity.untrustedDebug()));
        assertFalse(SupervisorPromptSupport.maySuggestWriteDraft(request, WorkflowExecutionIdentity.fromAgent("default", 7L,"demoqa","u")));
        for (var other : List.of(config.toBuilder().status("DRAFT").build(), config.toBuilder().id(8L).build(),
                config.toBuilder().configJson("{}").build())) {
            assertFalse(SupervisorPromptSupport.maySuggestWriteDraft(new SupervisorRuntimeAdapter.SupervisorRequest(
                    agent(),other,List.of(),input,null,null,null,embedded,List.of(),
                null, List.of(), List.of(), null, null, null, null),embedded));
        }
    }

    @Test
    void signedPersonalAgentRunsTwoVerifiedSystemsInOneIsolatedSupervisorTurn() throws Exception {
        String order = "a".repeat(64), stock = "b".repeat(64);
        String raw = """
                {"businessDiscovery":{"sourceVersion":2,"ownerEnabled":false,"systems":[
                  {"projectId":1,"projectCode":"ERP","scope":{"projectCode":"ERP","mode":"ALL","follow":"READ",
                    "pins":{"CAPABILITY:query":["%s"]}}},
                  {"projectId":2,"projectCode":"WMS","scope":{"projectCode":"WMS","mode":"ALL","follow":"READ",
                    "pins":{"CAPABILITY:query":["%s"]}}}]}}
                """.formatted(order, stock);
        var config = config(false).toBuilder().status("ACTIVE").configJson(raw).sessionMemoryEnabled(true)
                .toolCatalogMode("PROJECT_CAPABILITIES").policyProfile("STANDARD").build();
        var agent = new RuntimeAgentExecutionView("agent-1", null, null, "supply", "Supply", null, null, null,
                true, 7L, null, null, "STUDIO");
        var identity = WorkflowExecutionIdentity.personalAgent("platform-user:15", agent.id(), config.getId());
        var remote = mock(RuntimePersonalBusinessClient.class);
        var legacy = mock(RuntimeAssistantCapabilityClient.class);
        var toolbox = new SupervisorProjectCapabilityToolbox(legacy, objectMapper);
        toolbox.setPersonalClient(remote);
        when(remote.search(any())).thenAnswer(inv -> {
            var target = inv.<RuntimePersonalBusinessClient.SearchRequest>getArgument(0);
            return new RuntimeAssistantCapabilityClient.SearchResult(true, null, 1, List.of(
                    Map.of("name", "lookup", "revision", "4", "sourceKind", "CAPABILITY", "sourceRef", "query",
                            "version", target.projectId() == 1 ? order : stock, "riskLevel", "READ")));
        });
        when(remote.call(any())).thenAnswer(inv -> new RuntimeAssistantCapabilityClient.CallResult(true, false,
                Map.of("quantity", inv.<RuntimePersonalBusinessClient.CallRequest>getArgument(0).projectId() == 1 ? 5 : 0),
                null, null, null, null, "READ", "CAPABILITY", "query", null, List.of()));
        var memory = org.mockito.Mockito.spy(RuntimeSessionMemoryService.transientOnly());
        var engine = adapter(model(List.of(
                calls(call("find", "find_business_capabilities", Map.of("query", "订单和库存"))),
                calls(call("one", "call_business_capability", Map.of("name", "sys_1_lookup", "arguments", Map.of()))),
                calls(call("two", "call_business_capability", Map.of("name", "sys_2_lookup", "arguments", Map.of()))),
                calls(call("final", "begin_final_answer", Map.of())), text("ERP 5，WMS 0"), text("ERP 5，WMS 0"))), null, memory);
        engine.setCapabilityToolbox(toolbox);
        var contexts = mock(RuntimeAgentExecutionContextResolver.class);
        when(contexts.resolve(agent.id())).thenReturn(java.util.Optional.of(new RuntimeAgentExecutionContext(
                agent, config, List.of(), List.of(), List.of(), List.of(), null)));
        var service = new RuntimeAgentExecutionService(contexts, engine, null, null, null,
                mock(com.enterprise.ai.runtime.execution.RuntimeAgentRunLifecyclePort.class));
        var request = Map.<String,Object>of("agentId", agent.id(), "message", "查订单和库存", "entryType", "PERSONAL_APP");
        assertEquals(false, service.execute(request, false).get("success"));
        verifyNoInteractions(remote);
        var result = service.execute(request, false, null, null, identity);
        assertEquals(true, result.get("success"), result.toString());
        var reads = org.mockito.ArgumentCaptor.forClass(RuntimePersonalBusinessClient.CallRequest.class);
        verify(remote, org.mockito.Mockito.times(2)).call(reads.capture());
        assertEquals(List.of("ERP", "WMS"), reads.getAllValues().stream()
                .map(RuntimePersonalBusinessClient.CallRequest::projectCode).toList());
        assertTrue(reads.getAllValues().stream().allMatch(r -> r.platformUserId() == 15));
        verify(memory).resolveTransient(any(), any(), any());
        verifyNoInteractions(legacy);
    }

    @Test
    void enabledPluginUsesBoundComputationAndTagsOnlyMatchingMessages() throws Exception {
        var catalog = mock(RuntimeControlCatalogClient.class);
        String sha = "a".repeat(64);
        var refs = List.of("calc", "incoming", "outgoing").stream().map(id -> Map.of(
                "pluginId", "demo.packing", "version", "1.0.0", "sha256", sha, "extensionId", id)).toList();
        var tool = new RuntimeControlCatalogClient.AgentPlugin("demo.packing", "1.0.0", sha, "calc", "agentTool",
                objectMapper.valueToTree(Map.of("name", "plugin_packing", "description", "装箱件数")),
                objectMapper.valueToTree(Map.of("example", Map.of("n", 1), "output", "number",
                        "code", "function main(x){return {result:x.n*12+3}}")));
        var incoming = new RuntimeControlCatalogClient.AgentPlugin("demo.packing", "1.0.0", sha, "incoming", "messageEvent",
                objectMapper.valueToTree(Map.of("on", "message.received", "containsAny", List.of("装箱","箱"), "tag", "入库")), null);
        var outgoing = new RuntimeControlCatalogClient.AgentPlugin("demo.packing", "1.0.0", sha, "outgoing", "messageEvent",
                objectMapper.valueToTree(Map.of("on", "message.completed", "containsAny", List.of("件"), "tag", "计算完成")), null);
        when(catalog.resolveAgentPlugins(objectMapper.valueToTree(refs))).thenReturn(List.of(tool, incoming, outgoing));
        when(catalog.resolveAgentPlugins(objectMapper.valueToTree(List.of(refs.get(0))))).thenReturn(List.of(tool));
        when(catalog.resolveAgentPlugins(objectMapper.valueToTree(List.of(refs.get(2))))).thenReturn(List.of(outgoing));
        var snapshot = config(false).toBuilder().configJson(objectMapper.writeValueAsString(Map.of("pluginBindings", refs))).build();
        var model = model(List.of(calls(call("p", "plugin_packing", Map.of("n", 4))), text("共计 51 件"), text("共计 51 件")));
        var requests = new ArrayList<String>();
        var adapter = adapter(req -> {
            requests.add(req.getMessages().toString());
            return model.chat(req);
        }, catalog);
        adapter.setPluginTools(new com.enterprise.ai.runtime.execution.kernel.RuntimePluginToolRunner());
        var result = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), snapshot, List.of(),
                Map.of("message", "装箱 4 箱", "sessionId", "plugin-test"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code());
        assertEquals(1, result.metadata().get("pluginToolCallCount"));
        assertEquals(List.of("入库", "计算完成"), result.metadata().get("pluginEventTags"));
        assertTrue(requests.stream().skip(1).anyMatch(s -> s.contains("51") && s.contains("result")), requests.toString());
        verify(traceService).plugin(any(), org.mockito.ArgumentMatchers.eq("PLUGIN_TOOL"),
                org.mockito.ArgumentMatchers.eq("plugin_packing"), org.mockito.ArgumentMatchers.eq(refs.get(0)),
                org.mockito.ArgumentMatchers.eq(true), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void agentPluginsRespectRoleAllowlistAndCheckActivationAgainAtCallTime() throws Exception {
        var reference = Map.of("pluginId","demo.boxes","version","1.0.0","sha256","a".repeat(64),"extensionId","calc");
        var refs = List.of(reference);
        var tool = new RuntimeControlCatalogClient.AgentPlugin("demo.boxes", "1.0.0", "a".repeat(64), "calc", "agentTool",
                objectMapper.valueToTree(Map.of("name", "plugin_calc", "description", "装箱")),
                objectMapper.valueToTree(Map.of("example", Map.of("n", 1), "output", "number", "code", "not used")));
        var catalog = mock(RuntimeControlCatalogClient.class);
        var engine = mock(com.enterprise.ai.runtime.sandbox.PluginToolExecutionPort.class);
        when(catalog.resolveAgentPlugins(any())).thenReturn(List.of(tool)).thenReturn(List.of(tool)).thenReturn(List.of());
        var config = config(false).toBuilder().configJson(objectMapper.writeValueAsString(Map.of(
                "pluginBindings", refs, "middleware", Map.of("allowedToolsByRole", Map.of("warehouse", List.of("plugin_calc")))))).build();
        var sent = new AtomicReference<RuntimeModelServiceClient.ModelChatRequest>();
        var replies = model(List.of(text("你好")));
        var hidden = adapter(request -> { sent.set(request); return replies.chat(request); }, catalog);
        hidden.setPluginTools(engine);
        var first = hidden.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config, List.of(),
                Map.of("message", "你好", "sessionId", "plugin-hidden"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(first.success(), first.code());
        assertFalse(sent.get().getTools().toString().contains("plugin_calc"));
        var active = adapter(model(List.of(calls(call("t", "plugin_calc", Map.of("n", 7))),
                text("当前不可用"), text("当前不可用"))), catalog);
        active.setPluginTools(engine);
        var open = config.toBuilder().configJson(objectMapper.writeValueAsString(Map.of("pluginBindings", refs))).build();
        var second = active.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), open, List.of(),
                Map.of("message", "装箱", "sessionId", "plugin-changed"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertEquals(1, second.metadata().get("pluginToolCallCount"));
        verifyNoInteractions(engine);
        verify(catalog, org.mockito.Mockito.times(3)).resolveAgentPlugins(objectMapper.valueToTree(refs));
    }

    @Test
    void stalePluginReferenceDoesNotRegisterOrAcceptInputOverrides() throws Exception {
        var catalog = mock(RuntimeControlCatalogClient.class);
        var refs = List.of(Map.of("pluginId","demo.packing", "version","1.0.0", "sha256","a".repeat(64), "extensionId","calc"));
        var snapshot = config(false).toBuilder().configJson(objectMapper.writeValueAsString(Map.of("pluginBindings", refs))).build();
        var adapter = adapter(model(List.of(text("普通回复"))), catalog);
        adapter.setPluginTools(new com.enterprise.ai.runtime.execution.kernel.RuntimePluginToolRunner());
        var result = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), snapshot, List.of(),
                Map.of("message", "你好", "sessionId", "plugin-stale", "pluginBindings", List.of(Map.of("code", "ignored"))),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code());
        assertEquals(1, result.metadata().get("pluginUnavailableCount"));
        assertEquals(0, result.metadata().get("pluginToolCallCount"));
        verify(catalog).resolveAgentPlugins(objectMapper.valueToTree(refs));
    }

    @Test
    void agentResolvesPinnedAndProductionInstructionsWithoutMutatingSnapshot() {
        var catalog = mock(RuntimeControlCatalogClient.class);
        var lookup = new RuntimeControlCatalogClient.PromptRequest(7L, List.of(
                new RuntimeControlCatalogClient.PromptReference("rules", 1),
                new RuntimeControlCatalogClient.PromptReference("tone", null)));
        when(catalog.resolvePrompts(lookup)).thenReturn(List.of(
                new RuntimeControlCatalogClient.PromptFragment("rules", 1, "不编造"),
                new RuntimeControlCatalogClient.PromptFragment("tone", 3, "简洁")));
        AtomicReference<RuntimeModelServiceClient.ModelChatRequest> sent = new AtomicReference<>();
        var responses = model(List.of(text("你好")));
        var runtime = adapter(request -> {
            sent.compareAndSet(null, request);
            return responses.chat(request);
        }, catalog);
        var snapshot = config(false).toBuilder().systemPrompt("规则 {{prompt:rules@v1}}，{{prompt:tone}}").build();
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), snapshot, List.of(), Map.of("message", "你好", "sessionId", "s-prompt", "projectId", 99),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code());
        assertTrue(sent.get().getMessages().stream().anyMatch(message ->
                "system".equals(message.getRole()) && message.getContent().contains("规则 不编造，简洁")));
        assertTrue(snapshot.getSystemPrompt().contains("{{prompt:tone}}"));
    }

    @Test
    void workflowTraceMarkerComesFromSupervisorNotRequestOrModelArguments() throws Exception {
        var workflowTool = tool("wf-trace", "query_team");
        stubWorkflow(workflowTool);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("done"));
        var runtime = adapter(model(List.of(
                calls(call("plan", "record_supervisor_plan", Map.of("summary", "query", "steps", List.of("query"),
                        "workflowToolNames", List.of("query_team")))),
                calls(call("query", "query_team", Map.of("__trustedSupervisorTrace", "forged-model-value"))),
                text("done"), text("done"))));
        String trace = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        var handle = new SupervisorExecutionTraceService.TraceHandle(trace, "span-1", 1L, LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("demoqa", "default", "demoqa", "AGENTSCOPE"));
        when(traceService.beginOrResume(any(), any(), any(), any(), any())).thenReturn(handle);
        var input = new LinkedHashMap<String, Object>();
        input.put("message", "query team"); input.put("sessionId", "s1");
        input.put("__trustedSupervisorTrace", Map.of("traceId", "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"));
        assertTrue(runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(workflowTool), input,
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null)).success());
        var captured = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(graphExecutor).execute(any(), captured.capture(), any(), any(), any(), any());
        Object marker = captured.getValue().get(com.enterprise.ai.runtime.execution.context.TrustedSupervisorTrace.CONTEXT_KEY);
        assertTrue(marker instanceof com.enterprise.ai.runtime.execution.context.TrustedSupervisorTrace);
        assertEquals(trace, ((com.enterprise.ai.runtime.execution.context.TrustedSupervisorTrace) marker).traceId());
    }

    @Test
    void downgradedBusinessMethodWorkflowNeverReachesExecutor() throws Exception {
        var tool = tool("wf-risk", "customer_create");
        stubWorkflow(tool);
        var responses = List.of(calls(call("plan", "record_supervisor_plan", Map.of(
                        "summary", "create", "steps", List.of("create"), "workflowToolNames", List.of("customer_create")))),
                calls(call("create", "customer_create", Map.of("name", "fixture"))));
        AtomicInteger rounds = new AtomicInteger();
        var runtime = adapter(request -> {
            int round = rounds.getAndIncrement();
            return new ModelChatResult(200, "success", round < responses.size() ? responses.get(round) : text("Cannot complete"));
        });
        var riskGuard = mock(SupervisorBusinessMethodRiskGuard.class);
        org.mockito.Mockito.doThrow(new IllegalArgumentException("BUSINESS_METHOD_WORKFLOW_RISK_DOWNGRADE"))
                .when(riskGuard).requireCompatible(any(), any());
        runtime.setBusinessMethodRiskGuard(riskGuard);

        runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool),
                Map.of("message", "create customer", "sessionId", "risk-test"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        verify(riskGuard).requireCompatible(any(), any());
        verifyNoInteractions(graphExecutor);
    }

    @Test
    void soleReadDeliversExplicitRefusalAndPreservesPartialExecutionProtection() throws Exception {
        var tool = tool("wf-orders", "order_lookup");
        stubWorkflow(tool);
        String code = "CAPABILITY_BUSINESS_REFUSED";
        String message = "无法查询这笔订单，请核对订单号。";
        Map<String, Object> refused = Map.of("nodeId", "lookup", "nodeType", "TOOL", "status", "FAILED", "failureCode", code);
        for (boolean previousOperation : List.of(false, true)) {
            var traces = new ArrayList<Map<String, Object>>();
            if (previousOperation) traces.add(Map.of("nodeId", "save", "nodeType", "TOOL", "status", "SUCCESS"));
            traces.add(refused);
            when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(
                    new com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult(false, code, message,
                            "lookup", "TOOL", List.of(), Map.of("workflowNodeTraces", traces, "publicReadRefusal", message)));
            var sequence = List.of(calls(call("plan", "record_supervisor_plan", Map.of("summary", "lookup",
                            "steps", List.of("lookup"), "workflowToolNames", List.of("order_lookup")))),
                    calls(call("lookup", "order_lookup", Map.of())), text("unverified reply"));
            AtomicInteger rounds = new AtomicInteger();
            var runtime = adapter(request -> new ModelChatResult(200, "success",
                    sequence.get(Math.min(2, rounds.getAndIncrement()))));
            var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool),
                    Map.of("message", "lookup", "sessionId", "refusal-" + previousOperation),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
            if (previousOperation) {
                assertFalse(result.success());
                assertEquals("SUPERVISOR_PLAN_INCOMPLETE", result.code());
            } else {
                assertTrue(result.success(), result.code());
                assertEquals("REFUSED", result.metadata().get("businessOutcome"));
                assertEquals(message, result.answer());
                assertEquals(2, rounds.get());
            }
        }
    }

    @Test
    void soleRequiredKnowledgeNoEvidenceIsDeliveredWithoutAnotherModelRound() throws Exception {
        var tool = tool("wf-knowledge", "knowledge_lookup");
        stubWorkflow(tool);
        workflowVersions.get(tool.getWorkflowVersionId()).setGraphSpecSnapshotJson(SupervisorKnowledgeTerminalAnswerTest.REQUIRED_GRAPH);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any()))
                .thenReturn(SupervisorKnowledgeTerminalAnswerTest.noEvidence());
        var sequence = List.of(
                calls(call("plan", "record_supervisor_plan", Map.of("summary", "lookup", "steps", List.of("lookup"),
                        "workflowToolNames", List.of("knowledge_lookup")))),
                calls(call("knowledge", "knowledge_lookup", Map.of())),
                calls(call("final", "begin_final_answer", Map.of())),
                text("An invented manual and menu"));
        AtomicInteger rounds = new AtomicInteger();
        var runtime = adapter(request -> new ModelChatResult(200, "success", sequence.get(rounds.getAndIncrement())));
        List<String> deltas = new ArrayList<>();
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool),
                Map.of("message", "lookup", "sessionId", "knowledge-no-evidence"), null,
                (event, data) -> { if ("message.delta".equals(event)) deltas.add(String.valueOf(((Map<?, ?>) data).get("text"))); },
                null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code());
        assertEquals("当前未找到可用资料。", result.answer());
        assertEquals(List.of(result.answer()), deltas);
        assertEquals(2, rounds.get(), "No final model generation may rewrite the fixed answer");
    }

    @Test
    void soleRequiredKnowledgeNoEvidenceOverridesUngatedModelTextAndForcedGeneration() throws Exception {
        var tool = tool("wf-knowledge-skips-final", "knowledge_lookup");
        stubWorkflow(tool);
        workflowVersions.get(tool.getWorkflowVersionId()).setGraphSpecSnapshotJson(SupervisorKnowledgeTerminalAnswerTest.REQUIRED_GRAPH);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any()))
                .thenReturn(SupervisorKnowledgeTerminalAnswerTest.noEvidence());
        var sequence = List.of(
                calls(call("plan", "record_supervisor_plan", Map.of("summary", "lookup", "steps", List.of("lookup"),
                        "workflowToolNames", List.of("knowledge_lookup")))),
                calls(call("knowledge", "knowledge_lookup", Map.of())),
                text("fabricated manual"));
        AtomicInteger rounds = new AtomicInteger();
        var runtime = adapter(request -> new ModelChatResult(200, "success", sequence.get(rounds.getAndIncrement())));
        List<String> deltas = new ArrayList<>();
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool),
                Map.of("message", "lookup", "sessionId", "knowledge-no-evidence-ungated"), null,
                (event, data) -> { if ("message.delta".equals(event)) deltas.add(String.valueOf(((Map<?, ?>) data).get("text"))); },
                null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code());
        assertEquals("当前未找到可用资料。", result.answer());
        assertEquals(List.of(result.answer()), deltas);
        assertEquals(2, rounds.get(), "The model must not produce or persist an ungated draft");
    }

    @Test
    void noEvidenceAnswerIsStoredAndVisibleToTheNextTrustedTurn() throws Exception {
        var mapperConfig = new org.apache.ibatis.session.Configuration();
        var assistant = new org.apache.ibatis.builder.MapperBuilderAssistant(mapperConfig, "knowledge-memory-test");
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant,
                com.enterprise.ai.runtime.memory.RuntimeConversationSessionEntity.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant,
                com.enterprise.ai.runtime.memory.RuntimeConversationEventEntity.class);
        var tool = tool("wf-knowledge-persistent", "knowledge_lookup");
        stubWorkflow(tool);
        workflowVersions.get(tool.getWorkflowVersionId()).setGraphSpecSnapshotJson(SupervisorKnowledgeTerminalAnswerTest.REQUIRED_GRAPH);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any()))
                .thenReturn(SupervisorKnowledgeTerminalAnswerTest.noEvidence());
        var sessionMapper = mock(com.enterprise.ai.runtime.memory.RuntimeConversationSessionMapper.class);
        var eventMapper = mock(com.enterprise.ai.runtime.memory.RuntimeConversationEventMapper.class);
        var session = new com.enterprise.ai.runtime.memory.RuntimeConversationSessionEntity();
        session.setId(1L); session.setTenantId("default"); session.setSessionId("knowledge-persistent");
        session.setUserId("1"); session.setAgentId("agent-1"); session.setStatus("ACTIVE"); session.setEventCount(0);
        session.setIdentitySource("AGENT");
        when(sessionMapper.selectOne(any())).thenReturn(session);
        when(sessionMapper.update(any(), any())).thenReturn(1);
        when(eventMapper.selectCount(any())).thenReturn(0L);
        var store = new io.agentscope.core.state.InMemoryAgentStateStore();
        var memory = new RuntimeSessionMemoryService(store, sessionMapper, eventMapper,
                new com.enterprise.ai.runtime.memory.RuntimeSessionMemoryProperties(
                        true, "in-memory", "", "", "", false, 40, 65535, 600),
                mock(RuntimeSessionRetentionStore.class), mock(RuntimeSessionStateEraser.class));
        var sequence = List.of(
                calls(call("plan", "record_supervisor_plan", Map.of("summary", "lookup", "steps", List.of("lookup"),
                        "workflowToolNames", List.of("knowledge_lookup")))),
                calls(call("knowledge", "knowledge_lookup", Map.of())));
        AtomicInteger rounds = new AtomicInteger();
        AtomicReference<String> nextTurnContext = new AtomicReference<>();
        var runtime = adapter(request -> {
            int round = rounds.getAndIncrement();
            if (round < sequence.size()) return new ModelChatResult(200, "success", sequence.get(round));
            nextTurnContext.set(request.getMessages().stream().map(m -> String.valueOf(m.getContent()))
                    .reduce("", (a, b) -> a + "\n" + b));
            return new ModelChatResult(200, "success", text("知道了"));
        }, null, memory);
        var identity = WorkflowExecutionIdentity.fromAgent("default", 7L, "demoqa", "1");
        var input = Map.<String, Object>of("message", "lookup", "sessionId", "knowledge-persistent");
        var request = new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool), input,
                null, null, null, identity,
                List.of(), null, List.of(), List.of(), null, null, null, null);

        var first = runtime.execute(request);
        assertTrue(first.success(), first.code() + " " + first.metadata());
        assertEquals("当前未找到可用资料。", first.answer());
        assertEquals(true, first.metadata().get("sessionMemoryPersisted"));
        var key = memory.resolve(agent(), "knowledge-persistent", identity,
                com.enterprise.ai.runtime.agent.RuntimeAgentMemoryPolicy.DEFAULT);
        assertTrue(memory.history(key).stream().anyMatch(msg -> first.answer().equals(msg.getTextContent())));

        var second = runtime.execute(request.withInput(Map.of("message", "继续", "sessionId", "knowledge-persistent")));
        assertTrue(second.success(), second.code());
        assertTrue(nextTurnContext.get().contains(first.answer()), nextTurnContext.get());
        assertFalse(nextTurnContext.get().contains("fabricated manual"));
        assertEquals(3, rounds.get());
    }

    @Test
    void realGraphNoEvidenceFlowsThroughSupervisorWithoutRewriting() throws Exception {
        var tool = tool("wf-knowledge-real-graph", "knowledge_lookup");
        stubWorkflow(tool);
        workflowVersions.get(tool.getWorkflowVersionId()).setGraphSpecSnapshotJson("""
                {"entryNodeId":"kr","exitNodeIds":["yes","none"],"nodes":[
                  {"id":"kr","type":"KNOWLEDGE_RETRIEVAL","config":{"knowledgeBaseCodes":["kb"],
                   "query":"{{ params.question }}","evidencePolicy":"REQUIRED"}},
                  {"id":"yes","type":"ANSWER","config":{"template":"found"}},
                  {"id":"none","type":"ANSWER","config":{"template":"当前未找到可用资料。"}}
                 ],"edges":[{"from":"kr","to":"yes","condition":"route:evidence"},
                             {"from":"kr","to":"none","condition":"route:no_evidence"}]}
                """);
        var knowledge = mock(com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.class);
        when(knowledge.retrieve(any())).thenReturn(new com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeRetrievalResult(
                200, "ok", new com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeRetrievalData(
                        "question", List.of(), 0, "NO_EVIDENCE", true, Map.of())));
        var realGraph = new RuntimeGraphSpecExecutor(objectMapper, mock(RuntimeModelServiceClient.class),
                mock(com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), knowledge, null, null);
        AtomicReference<RuntimeGraphSpecExecutionResult> observed = new AtomicReference<>();
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
            var execution = realGraph.execute(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument(3), inv.getArgument(4), inv.getArgument(5));
            observed.set(execution);
            return execution;
        });
        var sequence = List.of(calls(call("plan", "record_supervisor_plan", Map.of("summary", "lookup",
                        "steps", List.of("lookup"), "workflowToolNames", List.of("knowledge_lookup")))),
                calls(call("knowledge", "knowledge_lookup", Map.of("question", "question"))),
                calls(call("final", "begin_final_answer", Map.of())), text("fabricated manual"));
        AtomicInteger rounds = new AtomicInteger();
        var runtime = adapter(request -> new ModelChatResult(200, "success", sequence.get(rounds.getAndIncrement())));
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool),
                Map.of("message", "lookup", "sessionId", "real-graph-no-evidence"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code() + " / " + result.answer() + " / " + result.metadata());
        assertEquals("当前未找到可用资料。", result.answer(), () -> "graph result: " + observed.get());
        assertEquals(2, rounds.get());
        verify(knowledge).retrieve(any());
    }

    @Test
    void knowledgeNoEvidenceDoesNotSuppressOtherPlannedToolResults() throws Exception {
        var knowledge = tool("wf-knowledge", "knowledge_lookup");
        var orders = tool("wf-orders", "order_lookup");
        stubWorkflow(knowledge); stubWorkflow(orders);
        workflowVersions.get(knowledge.getWorkflowVersionId()).setGraphSpecSnapshotJson(SupervisorKnowledgeTerminalAnswerTest.REQUIRED_GRAPH);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any()))
                .thenReturn(SupervisorKnowledgeTerminalAnswerTest.noEvidence(), success("订单 3 条"));
        var sequence = List.of(
                calls(call("plan", "record_supervisor_plan", Map.of("summary", "lookup", "steps", List.of("knowledge", "orders"),
                        "workflowToolNames", List.of("knowledge_lookup", "order_lookup")))),
                calls(call("knowledge", "knowledge_lookup", Map.of())),
                calls(call("orders", "order_lookup", Map.of())),
                calls(call("final", "begin_final_answer", Map.of())),
                text("资料未找到；订单 3 条。"));
        AtomicInteger rounds = new AtomicInteger();
        var runtime = adapter(request -> new ModelChatResult(200, "success", sequence.get(rounds.getAndIncrement())));
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false),
                List.of(knowledge, orders), Map.of("message", "lookup", "sessionId", "knowledge-and-orders"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code());
        assertEquals("资料未找到；订单 3 条。", result.answer());
        assertEquals(2, result.metadata().get("workflowCallCount"));
        assertEquals(5, rounds.get());
    }

    @Test
    void abandonedKnowledgeFailureReturnsUnavailableWithoutInventingAnAnswer() throws Exception {
        var tool = tool("wf-knowledge-unavailable", "knowledge_lookup");
        stubWorkflow(tool);
        workflowVersions.get(tool.getWorkflowVersionId()).setGraphSpecSnapshotJson("""
                {"entryNodeId":"kr","exitNodeIds":["none"],"nodes":[
                  {"id":"kr","type":"KNOWLEDGE_RETRIEVAL","config":{
                    "knowledgeBaseCodes":["kb"],"query":"input","evidencePolicy":"REQUIRED"}},
                  {"id":"none","type":"ANSWER","config":{"template":"no evidence"}}
                ],"edges":[{"from":"kr","to":"none","condition":"route:no_evidence"}]}
                """);
        var knowledge = mock(com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.class);
        when(knowledge.retrieve(any())).thenReturn(new com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeRetrievalResult(
                500, "upstream error", null));
        var realGraph = new RuntimeGraphSpecExecutor(objectMapper, mock(RuntimeModelServiceClient.class),
                mock(com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), knowledge, null, null);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenAnswer(inv ->
                realGraph.execute(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument(3), inv.getArgument(4), inv.getArgument(5)));
        var sequence = List.of(
                calls(call("plan", "record_supervisor_plan", Map.of("summary", "lookup", "steps", List.of("lookup"),
                        "workflowToolNames", List.of("knowledge_lookup")))),
                calls(call("knowledge", "knowledge_lookup", Map.of())),
                calls(call("abandon", "record_supervisor_plan", Map.of("summary", "unavailable", "steps", List.of("explain"),
                        "workflowToolNames", List.of()))),
                text("no evidence, invented manual"));
        AtomicInteger rounds = new AtomicInteger();
        var runtime = adapter(request -> new ModelChatResult(200, "success", sequence.get(rounds.getAndIncrement())));
        List<String> deltas = new ArrayList<>();
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool),
                Map.of("message", "lookup", "sessionId", "knowledge-unavailable"), null,
                (event, data) -> { if ("message.delta".equals(event)) deltas.add(String.valueOf(((Map<?, ?>) data).get("text"))); },
                null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code());
        assertEquals("知识检索暂时不可用，请稍后重试。", result.answer());
        assertEquals(List.of(result.answer()), deltas);
        assertEquals(3, rounds.get());
        verify(knowledge).retrieve(any());
    }

    @Test
    void knowledgeFailureCanStillRecoverThroughASecondTool() throws Exception {
        var knowledge = tool("wf-knowledge-fails", "knowledge_lookup");
        var alternative = tool("wf-knowledge-alternative", "alternative_lookup");
        stubWorkflow(knowledge); stubWorkflow(alternative);
        var failed = new RuntimeGraphSpecExecutionResult(false, "RUNTIME_KNOWLEDGE_FAILED", "upstream error",
                "kr", "KNOWLEDGE_RETRIEVAL", List.of(), Map.of("workflowNodeTraces", List.of(
                        Map.of("nodeId", "kr", "nodeType", "KNOWLEDGE_RETRIEVAL", "status", "FAILED"))));
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(failed, success("备选来源有资料"));
        var sequence = List.of(
                calls(call("plan", "record_supervisor_plan", Map.of("summary", "lookup", "steps", List.of("lookup"),
                        "workflowToolNames", List.of("knowledge_lookup")))),
                calls(call("knowledge", "knowledge_lookup", Map.of())),
                calls(call("replan", "record_supervisor_plan", Map.of("summary", "alternative", "steps", List.of("lookup"),
                        "workflowToolNames", List.of("alternative_lookup")))),
                calls(call("alternative", "alternative_lookup", Map.of())),
                calls(call("final", "begin_final_answer", Map.of())), text("备选来源有资料"));
        AtomicInteger rounds = new AtomicInteger();
        var runtime = adapter(request -> new ModelChatResult(200, "success", sequence.get(rounds.getAndIncrement())));
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false),
                List.of(knowledge, alternative), Map.of("message", "lookup", "sessionId", "knowledge-recovery"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code());
        assertEquals("备选来源有资料", result.answer());
        assertEquals(2, result.metadata().get("workflowCallCount"));
        assertEquals(6, rounds.get());
    }

    @Test
    void returnsConfirmationWithoutAnotherModelRoundAfterCreatingTheCard() throws Exception {
        var tool = tool("wf-confirm", "confirm_inventory").toBuilder().riskLevel("WRITE").readOnly(false).build();
        stubWorkflow(tool);
        when(approvalService.create(any(), any(), any(), any(RuntimeAgentWorkflowToolSnapshot.class), any(), any(), any(), any()))
                .thenReturn(new SupervisorApprovalInteractionService.ApprovalRequest("spv-pause", Map.of("type", "CONFIRM")));
        var responses = List.of(calls(call("plan", "record_supervisor_plan", Map.of(
                        "summary", "inventory", "steps", List.of("inventory"), "workflowToolNames", List.of("confirm_inventory")))),
                calls(call("inventory", "confirm_inventory", Map.of("sku", "SKU-001"))));
        AtomicInteger rounds = new AtomicInteger();
        var runtime = adapter(request -> {
            int round = rounds.getAndIncrement();
            return new ModelChatResult(200, "success", round < responses.size() ? responses.get(round) : text("Please confirm"));
        });
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool),
                Map.of("message", "inventory", "sessionId", "confirmation-pause"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertEquals("SUPERVISOR_CONFIRMATION_REQUIRED", result.code());
        assertEquals(2, rounds.get(), "A durable confirmation must pause without another model request");
        assertEquals(2, result.metadata().get("modelRoundCount"), "A paused turn must retain its actual model diagnostics");
        assertEquals(Map.of("type", "CONFIRM"), result.uiRequest());
        verifyNoInteractions(graphExecutor);
    }

    @Test
    void trustedDraftNaturalRequestPausesAndPinsReviewedWorkflowBeforeExecution() throws Exception {
        var tool = pageActionTool("wf-profile-draft", "fill_profile");
        stubWorkflow(tool);
        workflowTargets.get(tool.getWorkflowId()).setProjectCode("demoqa");
        Map<String, Object> schema = Map.of("type", "object", "properties", Map.of(
                "nickname", Map.of("type", "string", "title", "昵称"), "address", Map.of("type", "string", "title", "地址")));
        var version = workflowVersions.get(tool.getWorkflowVersionId());
        version.setGraphSpecSnapshotJson(objectMapper.writeValueAsString(Map.of(
                "entryNodeId", "input", "exitNodeIds", List.of("fill"), "inputSchema", schema,
                "env", Map.of("reachaiTrustedPageDraft", true),
                "nodes", List.of(Map.of("id", "input", "type", "USER_INPUT", "config", Map.of(
                                "outputAlias", "params", "fields", List.of(
                                        Map.of("name", "nickname", "type", "string", "required", false, "source", "input.nickname"),
                                        Map.of("name", "address", "type", "string", "required", false, "source", "input.address")))),
                        Map.of("id", "fill", "type", "PAGE_ACTION", "config", Map.of(
                        "pageKey", "profile", "actionKey", "fill", "routePattern", "/profile",
                        "inputMapping", Map.of("nickname", "params.nickname", "address", "params.address")))),
                "edges", List.of(Map.of("from", "input", "to", "fill")))));
        var control = mock(RuntimeControlCatalogClient.class);
        when(control.resolvePageEffect(any())).thenReturn(new RuntimeControlCatalogClient.TrustedPageEffectApproval(
                7L, 3L, 1L, 2L, "demoqa", "profile", "fill", "PAGE_LOCAL_DRAFT", "a".repeat(64),
                "build-1", "个人信息", "填写资料", "填写指定资料字段", "/profile", schema,
                Map.of("nickname", "昵称", "address", "地址"), true));
        when(approvalService.createTrustedPageDraft(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new SupervisorApprovalInteractionService.ApprovalRequest("spv-draft", Map.of("type", "CONFIRM")));
        var responses = List.of(calls(call("plan", "record_supervisor_plan", Map.of(
                        "summary", "资料", "steps", List.of("填写"), "workflowToolNames", List.of("fill_profile")))),
                calls(call("draft", "fill_profile", Map.of("nickname", "小黑"))));
        var runtime = adapter(model(responses), control);
        var identity = WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 7L, "demoqa", "user-a");
        var request = new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool),
                Map.of("message", "帮我改一下个人信息，昵称小黑", "sessionId", "s-draft"), null, null, null, identity,
                List.of(), null, List.of(), List.of(), null, null, null, null);
        var pending = runtime.execute(request);
        assertEquals("SUPERVISOR_CONFIRMATION_REQUIRED", pending.code());
        verifyNoInteractions(graphExecutor);
        @SuppressWarnings("unchecked") var pin = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(approvalService).createTrustedPageDraft(any(), any(), any(), any(), any(), any(), any(), any(), pin.capture());
        assertEquals(7L, ((Number) ((Map<?, ?>) pin.getValue().get("declaration")).get("approvalId")).longValue());

        String verifiedResult = "页面动作已执行；本次请求填写的字段：昵称。未列出的内容未处理；业务方声明此动作不会主动提交，但业务页面可能自动保存，请检查。";
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success(verifiedResult));
        var grant = new com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv-draft", tool.getPermissionKey(), tool.getToolName(), Map.of("nickname", "小黑"), "user-a", pin.getValue());
        var resumedInput = pendingApproval(Map.of("message", "帮我改一下个人信息，昵称小黑，电话17888888008",
                "sessionId", "s-draft"), "fill_profile");
        var resumed = adapter(model(List.of(text("全部资料和电话都已保存"))), control).execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool), resumedInput, grant, null, null, identity,
                List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(resumed.success(), resumed.code());
        assertEquals(verifiedResult, resumed.answer());
        assertFalse(resumed.answer().contains("电话都已保存"));

        // A revoked review must not become an ordinary legacy page action, even when the
        // user's wording explicitly mentions a page (which legacy policy could otherwise allow).
        org.mockito.Mockito.reset(approvalService, control, graphExecutor);
        var explicit = new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool),
                Map.of("message", "帮我在页面上修改个人信息，昵称小黑", "sessionId", "s-revoked"), null, null, null, identity,
                List.of(), null, List.of(), List.of(), null, null, null, null);
        var revokedResponses = new ArrayList<>(responses);
        revokedResponses.add(calls(call("replan", "record_supervisor_plan", Map.of("summary", "审核已失效", "steps", List.of("说明未执行"),
                "workflowToolNames", List.of(), "reason", "审核不可用"))));
        revokedResponses.add(calls(call("final", "begin_final_answer", Map.of())));
        revokedResponses.add(text("页面操作未执行，请联系管理员检查审核。"));
        revokedResponses.add(text("页面操作未执行，请联系管理员检查审核。"));
        var rejected = adapter(model(revokedResponses), control).execute(explicit);
        assertEquals(1, rejected.metadata().get("guardDenyCount"));
        verifyNoInteractions(graphExecutor);
        verifyNoInteractions(approvalService);
    }

    @Test
    void persistentTurnNeverLoadsAnonymousDefaultAgentState() {
        var memoryService = mock(RuntimeSessionMemoryService.class);
        var key = new com.enterprise.ai.runtime.memory.RuntimeSessionMemoryKey(
                true, "default", "1", "agent-1", "public-session", "trusted-user-key", "trusted-session-key", "AGENT");
        when(memoryService.resolve(any(), any(), any(), any())).thenReturn(key);
        when(memoryService.acquireTurn(any(), any(), any())).thenReturn("lease");
        var store = mock(io.agentscope.core.state.AgentStateStore.class);
        var saved = io.agentscope.core.state.AgentState.builder()
                .userId(key.stateUserKey()).sessionId(key.stateSessionKey()).build();
        saved.setShutdownInterrupted(true);
        List<String> invalid = new ArrayList<>();
        org.mockito.Mockito.doAnswer(invocation -> {
            String user = invocation.getArgument(0), session = invocation.getArgument(1);
            if (!key.stateUserKey().equals(user) || !key.stateSessionKey().equals(session)) {
                invalid.add(user + "/" + session + " via " + StackWalker.getInstance().walk(frames -> frames
                        .filter(f -> f.getClassName().startsWith("io.agentscope"))
                        .limit(8).map(f -> f.getClassName() + "." + f.getMethodName()).toList()));
                throw new com.enterprise.ai.runtime.memory.RuntimeSessionOwnershipException("AgentScope state access escaped the leased session slot");
            }
            return java.util.Optional.of(saved);
        }).when(store).get(org.mockito.ArgumentMatchers.nullable(String.class), any(), any(), any());
        when(memoryService.stateStoreForTurn(key, "lease")).thenReturn(store);
        var result = adapter(model(List.of(text("Hello"))), null, memoryService).execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(), Map.of("message", "Hello"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code());
        assertTrue(invalid.isEmpty(), "Unexpected anonymous state access: " + invalid);
        assertFalse(saved.isShutdownInterrupted(), "The shutdown check must consume the active owned state's marker");
    }

    @Test
    @SuppressWarnings("unchecked")
    void approvalPersistsPlanAndResumesExactArgumentsWithoutRepeatingCompletedSteps() throws Exception {
        var first = tool("wf-first", "first_query");
        var approved = tool("wf-write", "write_inventory").toBuilder().riskLevel("WRITE").readOnly(false).build();
        var last = tool("wf-last", "last_query");
        List.of(first, approved, last).forEach(this::stubWorkflow);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("done"));
        AtomicReference<Map<String, Object>> savedInput = new AtomicReference<>();
        when(approvalService.create(any(), any(), any(), any(RuntimeAgentWorkflowToolSnapshot.class), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    savedInput.set(objectMapper.convertValue(invocation.getArgument(4), Map.class));
                    return new SupervisorApprovalInteractionService.ApprovalRequest("spv-multi", Map.of("type", "CONFIRM"));
                });
        var initial = adapter(model(List.of(
                calls(call("plan", "record_supervisor_plan", Map.of("summary", "three steps", "steps", List.of("read", "write", "read"),
                        "workflowToolNames", List.of("first_query", "write_inventory", "last_query")))),
                calls(call("out-of-order-write", "write_inventory", Map.of("sku", "FORGED"))),
                calls(call("first", "first_query", Map.of())),
                calls(call("write", "write_inventory", Map.of("sku", "SKU-001"))), text("Please confirm"))));
        var waiting = initial.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(first, approved, last), Map.of("message", "Update inventory"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertEquals("SUPERVISOR_CONFIRMATION_REQUIRED", waiting.code());
        assertEquals(1, waiting.metadata().get("workflowCallCount"));
        var continuation = (Map<?, ?>) savedInput.get().get("__supervisorContinuation");
        assertEquals(1, continuation.get("plannedWorkflowCursor"));
        assertEquals(List.of("first_query"), continuation.get("completedWorkflowToolNames"));
        var grant = new com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv-multi", approved.getPermissionKey(), approved.getToolName(), Map.of("sku", "SKU-001"), "1", Map.of());
        var resumed = adapter(model(List.of(
                calls(call("repeat-first", "first_query", Map.of())),
                calls(call("change-approved", "write_inventory", Map.of("sku", "FORGED"))),
                calls(call("last", "last_query", Map.of())),
                calls(call("final", "begin_final_answer", Map.of())), text("done"))));
        var result = resumed.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(first, approved, last), savedInput.get(), grant,
                null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code() + " " + result.metadata());
        assertEquals(3, result.metadata().get("workflowCallCount"));
        assertEquals(1, result.metadata().get("planCount"));
        var inputs = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(graphExecutor, org.mockito.Mockito.times(3)).execute(any(), inputs.capture(), any(), any(), any(), any());
        assertEquals("SKU-001", inputs.getAllValues().get(1).get("sku"));
        verify(approvalService).create(any(), any(), any(), any(RuntimeAgentWorkflowToolSnapshot.class), any(), any(), any(), any());
    }

    @Test
    void repeatedReadPositionsSurviveApprovalWithoutReplayingWrite() throws Exception {
        var query = tool("wf-query-repeat", "query_stock");
        var write = tool("wf-write-repeat", "write_stock").toBuilder().riskLevel("WRITE").readOnly(false).build();
        List.of(query, write).forEach(this::stubWorkflow);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("done"));
        var saved = new AtomicReference<Map<String, Object>>();
        when(approvalService.create(any(), any(), any(), any(RuntimeAgentWorkflowToolSnapshot.class), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    saved.set(objectMapper.convertValue(invocation.getArgument(4), Map.class));
                    return new SupervisorApprovalInteractionService.ApprovalRequest("spv-repeat", Map.of("type", "CONFIRM"));
                });
        var policy = mock(SupervisorRepeatableReadPolicy.class);
        when(policy.isRepeatable(any(), any())).thenAnswer(invocation ->
                "query_stock".equals(((RuntimeAgentWorkflowToolSnapshot) invocation.getArgument(0)).getToolName()));
        var initial = adapter(model(List.of(
                calls(call("plan", "record_supervisor_plan", Map.of("summary", "stock", "steps", List.of("read one", "read two", "write"),
                        "workflowToolNames", List.of("query_stock", "query_stock", "write_stock")))),
                calls(call("read1", "query_stock", Map.of("warehouse", 1))),
                calls(call("read2", "query_stock", Map.of("warehouse", 2))),
                calls(call("write", "write_stock", Map.of("sku", "SKU-001"))), text("Confirm"))));
        initial.setRepeatableReadPolicy(policy);
        var waiting = initial.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(query, write), Map.of("message", "Update stock"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertEquals("SUPERVISOR_CONFIRMATION_REQUIRED", waiting.code());
        var continuation = (Map<?, ?>) saved.get().get("__supervisorContinuation");
        assertEquals(List.of(0, 1), continuation.get("completedPlanPositions"));
        var grant = new com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv-repeat", write.getPermissionKey(), write.getToolName(), Map.of("sku", "SKU-001"), "1", Map.of());
        var resumed = adapter(model(List.of(
                calls(call("replay", "write_stock", Map.of("sku", "FORGED"))),
                calls(call("final", "begin_final_answer", Map.of())), text("done"))));
        resumed.setRepeatableReadPolicy(policy);
        var result = resumed.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(query, write), saved.get(), grant,
                null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code() + " " + result.metadata());
        var inputs = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(graphExecutor, org.mockito.Mockito.times(3)).execute(any(), inputs.capture(), any(), any(), any(), any());
        assertEquals(1, inputs.getAllValues().get(0).get("warehouse"));
        assertEquals(2, inputs.getAllValues().get(1).get("warehouse"));
        assertEquals("SKU-001", inputs.getAllValues().get(2).get("sku"));
    }

    @Test
    void repeatedReadDoesNotExecuteWhenOwnerRiskChangesDuringTheRun() throws Exception {
        var query = tool("wf-risk-drift", "query_stock");
        stubWorkflow(query);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("done"));
        var policy = mock(SupervisorRepeatableReadPolicy.class);
        when(policy.isRepeatable(any(), any())).thenReturn(true, false);
        var adapter = adapter(model(List.of(
                calls(call("plan", "record_supervisor_plan", Map.of("summary", "stock", "steps", List.of("read one", "read two"),
                        "workflowToolNames", List.of("query_stock", "query_stock")))),
                calls(call("read1", "query_stock", Map.of("warehouse", 1))),
                calls(call("read2", "query_stock", Map.of("warehouse", 2))),
                calls(call("final", "begin_final_answer", Map.of())), text("done"), text("done"))));
        adapter.setRepeatableReadPolicy(policy);
        var result = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(query), Map.of("message", "Check stock"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertFalse(result.success());
        verify(graphExecutor).execute(any(), any(), any(), any(), any(), any());
    }

    @Test
    void confirmedWorkflowExecutesBeforeModelCanSkipTheApprovedAction() {
        var tool = tool("wf-confirm", "confirm_inventory").toBuilder()
                .riskLevel("WRITE").readOnly(false).build();
        stubWorkflow(tool);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("Inventory: 12"));
        var input = pendingApproval(Map.of("message", "Check inventory"), "confirm_inventory");
        var grant = new com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv-confirm", tool.getPermissionKey(), tool.getToolName(), Map.of("sku", "SKU-001"), "1", Map.of());
        var runtime = adapter(model(List.of(text("Please confirm"), text("Inventory: 12"))));

        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(tool), input, grant,
                null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        verify(graphExecutor).execute(any(), any(), any(), any(), any(), any());
        assertTrue(result.success(), result.code());
        assertEquals(1, result.metadata().get("workflowCallCount"));
    }

    @Test
    void confirmationWithoutSavedPlanCannotReportCompletionWithoutBusinessExecution() {
        var tool = tool("wf-confirm", "confirm_inventory");
        stubWorkflow(tool);
        var grant = new com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv-confirm", tool.getPermissionKey(), tool.getToolName(), Map.of(), "1", Map.of());
        var runtime = adapter(model(List.of(text("Please confirm"))));

        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(tool), Map.of("message", "Check inventory"), grant,
                null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertFalse(result.success(), "An approval must never turn a skipped business action into success");
        verifyNoInteractions(graphExecutor);
    }

    @Test
    void confirmedRemoteAgentExecutesOnceBeforeModelFinalAnswer() {
        var remote = new SupervisorRuntimeAdapter.RemoteAgentBinding(1L, 2L, 3L, 4L,
                "remote-orders", "send_orders", "Send order", "[\"orders\"]", "[]", "WRITE", "orders:write", true);
        var delegation = mock(com.enterprise.ai.runtime.a2a.RuntimeA2aDelegationService.class);
        when(delegation.send(any(), org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong(), any()))
                .thenReturn(new com.enterprise.ai.runtime.client.control.RuntimeA2aControlClient.SendResponse(
                        "test", "task-1", "context-1", "remote-task-1", "remote-context-1", "TASK_STATE_COMPLETED",
                        "Order accepted", null, false, List.of("done"), List.of()));
        var input = pendingApproval(Map.of("message", "Send order"), "send_orders");
        var grant = new com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv-remote", "orders:write", "send_orders", Map.of("text", "Order 42", "protocolSkillId", "orders"), "1", Map.of());
        var runtime = adapter(model(List.of(text("Please confirm"), text("Order accepted"))));
        runtime.setA2aDelegationService(delegation);
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(),
                input, grant, null, null, null, List.of(), null, List.of(), List.of(remote),
                null, null, null, null));
        assertTrue(result.success(), result.code());
        var sent = org.mockito.ArgumentCaptor.forClass(com.enterprise.ai.runtime.a2a.RuntimeA2aDelegationService.DelegationRequest.class);
        verify(delegation).send(org.mockito.ArgumentMatchers.eq("agent-1"), org.mockito.ArgumentMatchers.eq(7L),
                org.mockito.ArgumentMatchers.eq(1L), sent.capture());
        assertEquals("Order 42", sent.getValue().text());
        assertEquals("orders", sent.getValue().protocolSkillId());
        verifyNoInteractions(graphExecutor);
    }

    @Test
    void approvalPermissionMismatchFailsBeforeAnyBusinessOrModelCall() {
        var tool = tool("wf-confirm", "confirm_inventory");
        stubWorkflow(tool);
        var input = pendingApproval(Map.of("message", "Check inventory"), "confirm_inventory");
        var grant = new com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv-confirm", "wrong-permission", tool.getToolName(), Map.of(), "1", Map.of());
        var modelClient = mock(RuntimeModelServiceClient.class);
        var result = adapter(modelClient).execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(tool), input, grant,
                null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertFalse(result.success());
        assertEquals("SUPERVISOR_APPROVAL_CONTINUATION_INVALID", result.code());
        verifyNoInteractions(graphExecutor, modelClient);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("invalidContinuationNumbers")
    void rejectsLossyContinuationNumbersBeforeCompletingTheTurn(String field, Number value) {
        var query = tool("wf-query", "query_team");
        stubWorkflow(query);
        var continuation = waitingWorkflow(List.of("query_team"), 0, List.of(), List.of());
        continuation.put(field, value);
        var result = adapter(model(List.of())).continueAfterWorkflowInteraction(continuation,
                Map.of("success", true, "status", "COMPLETED", "answer", "ok"),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(query), Map.of("traceId", "trace-1"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertFalse(result.success());
        assertEquals("RUNTIME_INTERACTION_CONTINUATION_INVALID", result.code());
        verifyNoInteractions(graphExecutor);
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> invalidContinuationNumbers() {
        return java.util.stream.Stream.of(
                org.junit.jupiter.params.provider.Arguments.of("continuationSchemaVersion", 3),
                org.junit.jupiter.params.provider.Arguments.of("continuationSchemaVersion", 4.5),
                org.junit.jupiter.params.provider.Arguments.of("continuationSchemaVersion", 4294967300L),
                org.junit.jupiter.params.provider.Arguments.of("plannedWorkflowCursor", 0.5),
                org.junit.jupiter.params.provider.Arguments.of("plannedWorkflowCursor", -0.5),
                org.junit.jupiter.params.provider.Arguments.of("plannedWorkflowCursor", 4294967296L),
                org.junit.jupiter.params.provider.Arguments.of("plannedWorkflowCursor", Double.NaN));
    }

    @Test
    void concurrentInitialPlansAcceptOnlyOneExecutionSequence() throws Exception {
        RuntimeAgentWorkflowToolSnapshot tool = org.mockito.Mockito.spy(tool("wf-team", "query_team"));
        var planning = new java.util.concurrent.atomic.AtomicBoolean();
        var observations = new AtomicInteger();
        var bothPlanningCalls = new java.util.concurrent.CountDownLatch(2);
        org.mockito.Mockito.doAnswer(invocation -> {
            // Force overlap only at the old admission lookup, never at prompt rendering or tool registration.
            // The extracted state receives this immutable allowlist before model execution starts.
            boolean admissionLookup = StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                    frame.getMethodName().equals("recordPlan")
                            && frame.getClassName().equals(SupervisorRunState.class.getName())));
            if (planning.get() && admissionLookup && observations.getAndIncrement() < 2) {
                bothPlanningCalls.countDown();
                assertTrue(bothPlanningCalls.await(3, java.util.concurrent.TimeUnit.SECONDS),
                        "Both concurrent plans must reach admission before either one is committed");
            }
            return "query_team";
        }).when(tool).getToolName();
        stubWorkflow(tool);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("查询成功"));
        var sequence = List.of(
                calls(call("first-plan", "record_supervisor_plan", Map.of(
                                "summary", "第一次规划", "steps", List.of("查询"), "workflowToolNames", List.of("query_team"))),
                        call("second-plan", "record_supervisor_plan", Map.of(
                                "summary", "重复规划", "steps", List.of("查询"), "workflowToolNames", List.of("query_team")))),
                calls(call("query", "query_team", Map.of())), text("查询成功"), text("查询成功"));
        AtomicInteger modelRound = new AtomicInteger();
        AgentScopeSupervisorRuntimeAdapter runtime = adapter(request -> {
            int index = modelRound.getAndIncrement();
            planning.set(index == 0);
            return new ModelChatResult(200, "success", sequence.get(index));
        });

        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(true), List.of(tool), Map.of("message", "查询班组", "sessionId", "parallel-plan-state"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        assertEquals(1, result.metadata().get("planCount"), "Concurrent plan submission must accept only one initial plan");
        assertEquals(1, result.metadata().get("workflowCallCount"));
    }

    @Test
    void repeatedToolCallsBeforePlanningStopWithoutPublishingSuccess() throws Exception {
        RuntimeAgentWorkflowToolSnapshot workflowTool = tool("wf-unplanned", "query_team");
        stubWorkflow(workflowTool);
        AtomicInteger modelCalls = new AtomicInteger();
        List<ModelChatData> unplannedCalls = List.of(
                calls(call("unplanned-1", "query_team", Map.of())),
                calls(call("unplanned-2", "query_team", Map.of())),
                calls(call("unplanned-3", "query_team", Map.of())));
        AgentScopeSupervisorRuntimeAdapter runtime = adapter(request -> {
            int round = modelCalls.getAndIncrement();
            return new ModelChatResult(200, "success", unplannedCalls.get(Math.min(round, 2)));
        });
        List<String> publicText = new java.util.concurrent.CopyOnWriteArrayList<>();

        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(workflowTool),
                Map.of("message", "查询班组", "sessionId", "unplanned-loop"), null,
                (event, data) -> { if ("message.delta".equals(event)) publicText.add(String.valueOf(data)); },
                null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertFalse(result.success());
        assertEquals("SUPERVISOR_PLAN_REQUIRED", result.code());
        assertEquals(3, result.metadata().get("unplannedToolAttemptCount"));
        assertEquals(3, modelCalls.get());
        assertEquals(0, result.metadata().get("workflowCallCount"));
        assertTrue(publicText.isEmpty());
        verify(graphExecutor, never()).execute(any(), any(), any(), any(), any(), any());
    }

    @Test
    void toolCallBeforePlanningCanRecoverWithAValidPlan() throws Exception {
        RuntimeAgentWorkflowToolSnapshot workflowTool = tool("wf-recovery", "query_team");
        stubWorkflow(workflowTool);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("查询成功"));
        AgentScopeSupervisorRuntimeAdapter runtime = adapter(model(List.of(
                calls(call("unplanned", "query_team", Map.of())),
                calls(call("plan", "record_supervisor_plan", Map.of(
                        "summary", "查询班组", "steps", List.of("查询"), "workflowToolNames", List.of("query_team")))),
                calls(call("query", "query_team", Map.of())), text("查询成功"), text("查询成功"))));

        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(workflowTool),
                Map.of("message", "查询班组", "sessionId", "unplanned-recovery"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        assertEquals(1, result.metadata().get("unplannedToolAttemptCount"));
        assertEquals(1, result.metadata().get("workflowCallCount"));
        verify(graphExecutor).execute(any(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectedPlanDoesNotIncrementPlanCount() throws Exception {
        RuntimeAgentWorkflowToolSnapshot tool = tool("wf-team", "query_team");
        stubWorkflow(tool);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("查询成功"));
        Map<String, Object> invalid = new LinkedHashMap<>();
        invalid.put("summary", null);
        invalid.put("steps", List.of("查询班组"));
        invalid.put("workflowToolNames", List.of("query_team"));
        AgentScopeSupervisorRuntimeAdapter runtime = adapter(model(List.of(
                calls(call("invalid-plan", "record_supervisor_plan", invalid)),
                calls(call("valid-plan", "record_supervisor_plan", Map.of(
                        "summary", "查询班组", "steps", List.of("查询"), "workflowToolNames", List.of("query_team")))),
                calls(call("query", "query_team", Map.of())), text("查询成功"), text("查询成功"))));

        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(tool), Map.of("message", "查询班组", "sessionId", "invalid-plan-state"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        assertEquals(1, result.metadata().get("planCount"), "A rejected plan must not consume a plan number");
        assertEquals(0, result.metadata().get("replanCount"));
        assertEquals(1, result.metadata().get("workflowCallCount"));
    }

    @Test
    void rejectedReplanDoesNotPreventValidRecovery() throws Exception {
        RuntimeAgentWorkflowToolSnapshot tool = tool("wf-team", "query_team");
        stubWorkflow(tool);
        AtomicInteger calls = new AtomicInteger();
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> calls.incrementAndGet() == 1
                ? new RuntimeGraphSpecExecutionResult(false, "UPSTREAM_FAILED", "临时失败", null, null, List.of(), Map.of())
                : success("重试成功"));
        Map<String, Object> invalid = new LinkedHashMap<>();
        invalid.put("reason", null);
        invalid.put("steps", List.of("重试"));
        invalid.put("workflowToolNames", List.of("query_team"));
        AgentScopeSupervisorRuntimeAdapter runtime = adapter(model(List.of(
                calls(call("plan", "record_supervisor_plan", Map.of(
                        "summary", "查询", "steps", List.of("查询"), "workflowToolNames", List.of("query_team")))),
                calls(call("first-query", "query_team", Map.of())),
                calls(call("invalid-replan", "record_supervisor_plan", invalid)),
                calls(call("valid-replan", "record_supervisor_plan", Map.of(
                        "summary", "重试", "steps", List.of("重试"), "workflowToolNames", List.of("query_team")))),
                calls(call("second-query", "query_team", Map.of())), text("重试成功"), text("重试成功"))));

        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(tool), Map.of("message", "查询班组", "sessionId", "invalid-replan-state"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        assertEquals(2, result.metadata().get("planCount"));
        assertEquals(1, result.metadata().get("replanCount"));
        assertEquals(2, calls.get(), "A rejected replan must leave the legitimate retry available");
    }

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RuntimeWorkflowDefinitionMapper workflowMapper = mock(RuntimeWorkflowDefinitionMapper.class);
    private final RuntimeWorkflowVersionMapper versionMapper = mock(RuntimeWorkflowVersionMapper.class);
    private final RuntimeGraphSpecExecutor graphExecutor = mock(RuntimeGraphSpecExecutor.class);
    private final SupervisorExecutionTraceService traceService = mock(SupervisorExecutionTraceService.class);
    private final SupervisorApprovalInteractionService approvalService = mock(SupervisorApprovalInteractionService.class);
    private final Map<String, RuntimeWorkflowDefinitionEntity> workflowTargets = new LinkedHashMap<>();
    private final Map<Long, RuntimeWorkflowVersionEntity> workflowVersions = new LinkedHashMap<>();

    @Test
    void answersDirectlyWithAnImplicitZeroToolPlan() {
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(text("你好，我是班组助手"))));
        List<String> events = new ArrayList<>();

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(), Map.of(
                        "message", "你好", "sessionId", "s-zero", "projectCode", "demoqa"),
                null, (event, data) -> {
                    events.add(event);
                },
                null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        assertEquals("你好，我是班组助手", result.answer());
        assertTrue(events.contains("message.delta"));
        assertEquals(0, result.metadata().get("planCount"),
                "implicit direct decision must not inflate AgentScope planCount");
        assertEquals("DIRECT", result.metadata().get("decisionMode"));
        assertEquals(1, result.metadata().get("modelRoundCount"));
        assertEquals("buffered_direct", result.metadata().get("streamMode"));
        assertEquals(false, result.metadata().get("workflowSelected"));
        assertEquals(0, result.metadata().get("workflowCallCount"));
        assertEquals("s-zero", result.metadata().get("sessionId"));
        assertTrue(events.stream().noneMatch("message.delta"::equals)
                        || "buffered_direct".equals(result.metadata().get("streamMode")),
                "DIRECT response must not depend on a forced PUBLIC_FINAL stream");
    }

    @Test
    void directPageRequestCannotClaimExecutionWithoutAnyToolEvenWhenAskingAQuestion() {
        for (String falseClaim : List.of(
                "个人中心资料的填写流程已经在页面上启动，目前处于等待你操作的步骤。请确认。",
                "页面操作正在执行，请提供昵称？")) {
            var runtime = adapter(model(List.of(text(falseClaim))));
            List<String> emitted = new ArrayList<>();
            var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                    agent(), config(false), List.of(), Map.of(
                    "message", "请在商城个人中心页面填写昵称虚构演示用户，只填写，不要保存。",
                    "sessionId", "s-direct-false-claim", "projectCode", "demoqa"), null,
                    (event, data) -> emitted.add(event + ":" + data),
                null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
            assertFalse(result.success(), String.valueOf(result.metadata()));
            assertEquals("SUPERVISOR_PAGE_ACTION_NOT_EXECUTED", result.code());
            assertFalse(String.valueOf(result.answer()).contains(falseClaim));
            assertTrue(emitted.stream().noneMatch(event -> event.contains(falseClaim)));
        }
    }

    @Test
    void naturalBusinessChangeCannotBeClaimedWithoutExecutingAnyTool() {
        for (String request : List.of("帮我改一下个人信息，昵称小黑", "请更新客户名称为示例")) {
            var runtime = adapter(model(List.of(text("已成功修改并保存。"))));
            var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                    agent(), config(false), List.of(), Map.of("message", request, "sessionId", "s-false-change"),
                    null, null, null, WorkflowExecutionIdentity.fromEmbedSession("default", 7L, "demoqa", "user-a"),
                List.of(), null, List.of(), List.of(), null, null, null, null));
            assertFalse(result.success(), request);
            assertEquals("SUPERVISOR_PAGE_ACTION_NOT_EXECUTED", result.code());
            assertFalse(result.answer().contains("成功修改"));
        }
        var advice = adapter(model(List.of(text("可以在个人中心找到修改入口。")))).execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(), Map.of("message", "请问如何修改个人信息", "sessionId", "s-change-advice"),
                null, null, null, WorkflowExecutionIdentity.fromEmbedSession("default", 7L, "demoqa", "user-a"),
                List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(advice.success());
    }

    @Test
    void finalAnswerToolCannotStreamAnUnexecutedPageActionAsSuccess() throws Exception {
        var runtime = adapter(model(List.of(
                calls(call("final", "begin_final_answer", Map.of())),
                text("个人资料页面操作已经启动，请按提示确认。"))));
        List<String> emitted = new ArrayList<>();
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(), Map.of(
                "message", "请打开个人资料页面并填写昵称", "sessionId", "s-final-page-no-tool",
                "projectCode", "demoqa"), null,
                (event, data) -> emitted.add(event + ":" + data),
                null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertFalse(result.success(), String.valueOf(result.metadata()));
        assertFalse(String.valueOf(result.answer()).contains("已经启动"));
        assertTrue(emitted.stream().noneMatch(event -> event.contains("已经启动")));
    }

    @Test
    void directPageClarificationAndNonActionQuestionsRemainAvailable() {
        List<Map<String, String>> examples = List.of(
                Map.of("input", "请打开个人资料页面", "answer", "请提供需要填写的昵称？"),
                Map.of("input", "请告诉我怎么填写个人资料", "answer", "打开个人中心后填写表单。"),
                Map.of("input", "你能解释如何操作页面吗", "answer", "可以先选择页面上的表单。"),
                Map.of("input", "不要打开个人资料页面", "answer", "好的，我不会打开。"),
                Map.of("input", "如果我打开个人资料页面会怎样", "answer", "可以查看资料。"),
                Map.of("input", "你好", "answer", "你好，有什么可以帮你？"));
        for (Map<String, String> example : examples) {
            var runtime = adapter(model(List.of(text(example.get("answer")))));
            var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                    agent(), config(false), List.of(), Map.of("message", example.get("input"),
                    "sessionId", "s-direct-question", "projectCode", "demoqa"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
            assertTrue(result.success(), example.get("input") + ": " + result.code());
            assertEquals(example.get("answer"), result.answer());
        }
    }

    @Test
    void middlewareDeniedWorkflowIsAbsentFromBothPromptAndToolDefinitions() {
        var hidden = tool("wf-hidden", "restricted_workflow");
        var visible = tool("wf-visible", "visible_workflow");
        stubWorkflow(hidden);
        stubWorkflow(visible);
        var config = config(false).toBuilder()
                .configJson("{\"middleware\":{\"deniedTools\":[\"restricted_workflow\"]}}").build();
        AtomicReference<RuntimeModelServiceClient.ModelChatRequest> first = new AtomicReference<>();
        RuntimeModelServiceClient responses = model(List.of(text("你好")));
        var runtime = adapter(request -> {
            first.compareAndSet(null, request);
            return responses.chat(request);
        });
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config, List.of(hidden, visible), Map.of("message", "你好", "sessionId", "s-filter"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), String.valueOf(result.metadata()));
        String prompt = first.get().getMessages().stream().filter(m -> "system".equals(m.getRole()))
                .map(RuntimeModelServiceClient.ModelChatRequest.ChatMessage::getContent).findFirst().orElseThrow();
        assertFalse(prompt.contains(hidden.getToolName()));
        assertTrue(prompt.contains(visible.getToolName()));
        assertFalse(first.get().getTools().toString().contains(hidden.getToolName()));
        assertTrue(first.get().getTools().toString().contains(visible.getToolName()));
    }

    @Test
    void advertisesCallableToolNameWhenPublishedWorkflowUsesADifferentKey() throws Exception {
        RuntimeAgentWorkflowToolSnapshot workflowTool = tool("wf-published-check", "run_published_check");
        stubWorkflow(workflowTool);
        workflowTargets.get(workflowTool.getWorkflowId()).setKeySlug("published-check-workflow");
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any()))
                .thenReturn(success("published result"));
        AtomicReference<RuntimeModelServiceClient.ModelChatRequest> firstRequest = new AtomicReference<>();
        RuntimeModelServiceClient responses = model(List.of(
                calls(call("plan-1", "record_supervisor_plan", Map.of(
                        "summary", "run the published check", "steps", List.of("run the check"),
                        "workflowToolNames", List.of(workflowTool.getToolName())))),
                calls(call("workflow-1", workflowTool.getToolName(), Map.of())),
                text("published result"),
                text("published result")));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(request -> {
            firstRequest.compareAndSet(null, request);
            return responses.chat(request);
        });

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(workflowTool),
                        Map.of("message", "run the published check", "sessionId", "s-tool-alias"), null, null,
                null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        assertEquals(1, result.metadata().get("workflowCallCount"));
        String systemPrompt = firstRequest.get().getMessages().stream()
                .filter(message -> "system".equals(message.getRole()))
                .map(RuntimeModelServiceClient.ModelChatRequest.ChatMessage::getContent)
                .findFirst().orElseThrow();
        assertTrue(systemPrompt.contains("Do not infer that the business system lacks the feature"));
        assertTrue(systemPrompt.contains("do not suggest that this assistant can perform other specific business queries"));
        String workflowSection = systemPrompt.split("Permitted published Workflow tools:\\n", 2)[1]
                .split("Permitted fixed A2A remote-Agent tools:", 2)[0];
        List<String> advertisedNames = workflowSection.lines()
                .filter(line -> line.startsWith("- "))
                .map(line -> line.substring(2).split("\\s", 2)[0]).toList();
        List<String> registeredNames = new ArrayList<>();
        firstRequest.get().getTools().forEach(toolDefinition ->
                registeredNames.add(toolDefinition.path("function").path("name").asText()));
        assertEquals(List.of(workflowTool.getToolName()), advertisedNames,
                "the planning allowlist must use the callable binding name even when the Workflow key differs");
        assertTrue(registeredNames.containsAll(advertisedNames),
                "every advertised name must be a registered execution tool");
        verify(graphExecutor).execute(any(), any(), any(), any(), any(), any());
    }

    @Test
    void incompletePlanDoesNotPublishAForcedFinalAnswer() throws Exception {
        assertIncompletePlanDoesNotPublish(false);
    }

    @Test
    void rejectedExplicitFinalAnswerCannotBeBypassedByForcedFinalPass() throws Exception {
        assertIncompletePlanDoesNotPublish(true);
    }

    private void assertIncompletePlanDoesNotPublish(boolean explicitFinalAttempt) throws Exception {
        RuntimeAgentWorkflowToolSnapshot workflowTool = tool("wf-unfinished", "unfinished_query");
        stubWorkflow(workflowTool);
        List<ModelChatData> responses = new ArrayList<>();
        responses.add(calls(call("unfinished-plan", "record_supervisor_plan", Map.of(
                "summary", "run the requested query", "steps", List.of("run unfinished_query"),
                "workflowToolNames", List.of("unfinished_query")))));
        if (explicitFinalAttempt) responses.add(calls(call("blocked-final", "begin_final_answer", Map.of())));
        responses.add(text("internal draft that claims the work completed"));
        responses.add(text("The requested query has completed successfully."));
        AtomicInteger modelCalls = new AtomicInteger();
        RuntimeModelServiceClient script = model(responses);
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(request -> {
            modelCalls.incrementAndGet();
            return script.chat(request);
        });
        List<String> publicText = new java.util.concurrent.CopyOnWriteArrayList<>();

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(workflowTool),
                        Map.of("message", "run the requested query", "sessionId", "s-unfinished-plan"),
                        null, (event, data) -> {
                            if ("message.delta".equals(event)) publicText.add(String.valueOf(data));
                        },
                null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertFalse(result.success());
        assertEquals("SUPERVISOR_PLAN_INCOMPLETE", result.code());
        assertTrue(publicText.isEmpty(), "unfinished work must not publish a model-generated completion answer");
        assertEquals(explicitFinalAttempt ? 3 : 2, modelCalls.get(), "no forced model pass is allowed for an incomplete plan");
        assertEquals("FAILED", result.metadata().get("answerPhase"));
        assertEquals(false, result.metadata().get("contentStreamed"));
        assertTrue(result.steps().stream().noneMatch(step -> "final_answer".equals(step.get("name"))
                && "completed".equals(step.get("state"))));
        verify(graphExecutor, never()).execute(any(), any(), any(), any(), any(), any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void forcedPublicFinalPassRecoversOnceFromContextOverflowWithoutRepeatingWorkflow(boolean slowFinal)
            throws Exception {
        RuntimeAgentWorkflowToolSnapshot workflowTool = tool("wf-query", "query_team");
        stubWorkflow(workflowTool);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any()))
                .thenReturn(success("workflow completed once"));
        AtomicInteger toolEnabledCalls = new AtomicInteger();
        AtomicInteger noToolCalls = new AtomicInteger();
        AtomicInteger compactionCalls = new AtomicInteger();
        ModelChatData planResponse = calls(call(
                "plan-1",
                "record_supervisor_plan",
                Map.of(
                        "summary", "query the team",
                        "steps", List.of("run query_team"),
                        "workflowToolNames", List.of("query_team"))));
        ModelChatData workflowResponse = calls(call(
                "workflow-1", "query_team", Map.of()));
        RuntimeModelServiceClient modelClient = request -> {
            if (request.getTools() != null) {
                return switch (toolEnabledCalls.incrementAndGet()) {
                    case 1 -> new ModelChatResult(200, "success", planResponse);
                    case 2 -> new ModelChatResult(200, "success", workflowResponse);
                    case 3 -> new ModelChatResult(200, "success", text("internal answer draft"));
                    default -> throw new IllegalStateException("Unexpected tool-enabled model call");
                };
            }
            return switch (noToolCalls.incrementAndGet()) {
                case 1 -> new ModelChatResult(
                        400,
                        "context_length_exceeded: maximum context length reached",
                        null);
                case 2 -> {
                    compactionCalls.incrementAndGet();
                    yield new ModelChatResult(200, "success", text(
                            "INTENT: answer the query\n"
                                    + "VERIFIED STATE: workflow returned successfully\n"
                                    + "COMPLETED ACTIONS: query_team completed once\n"
                                    + "PENDING: provide the final answer"));
                }
                case 3 -> {
                    if (slowFinal) java.util.concurrent.locks.LockSupport.parkNanos(java.time.Duration.ofSeconds(4).toNanos());
                    yield new ModelChatResult(200, "success", text("final answer after compaction"));
                }
                default -> throw new IllegalStateException("Unexpected no-tool model call");
            };
        };
        RuntimeSessionMemoryService memoryService = RuntimeSessionMemoryService.transientOnly();
        RuntimeContextEngineeringProperties properties = new RuntimeContextEngineeringProperties(
                true,
                false,
                true,
                24,
                24_000,
                10,
                2,
                60_000,
                false,
                80_000,
                2_000,
                16_777_216,
                12_000,
                24,
                200,
                60_000,
                "test-key",
                "");
        @SuppressWarnings("unchecked")
        ObjectProvider<RuntimeToolResultArtifactService> artifactProvider = mock(ObjectProvider.class);
        when(artifactProvider.getIfAvailable()).thenReturn(null);
        RuntimeContextEngineeringService contextEngineeringService =
                new RuntimeContextEngineeringService(
                        properties,
                        modelClient,
                        null,
                        objectMapper,
                        memoryService,
                        artifactProvider);
        AgentScopeSupervisorRuntimeAdapter adapter = adapterWithContextEngineering(
                modelClient, memoryService, contextEngineeringService);

        // AgentScope 2.0.5 ConversationCompactor rejects summaries that do not shrink token count;
        // provide a realistic multi-detail prompt so emergency compaction genuinely reduces context.
        String longPrompt = "query the team with detailed context: " + "member-record-detail ".repeat(80);
        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(),
                        config(false).toBuilder().totalTimeoutMs(slowFinal ? 3000 : 10_000).build(),
                        List.of(workflowTool),
                        Map.of("message", longPrompt, "sessionId", "s-final-overflow"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        if (slowFinal) {
            assertFalse(result.success());
            assertEquals("SUPERVISOR_TOTAL_TIMEOUT", result.code());
            assertEquals(1, compactionCalls.get());
            assertEquals(3, noToolCalls.get());
            verify(graphExecutor).execute(any(), any(), any(), any(), any(), any());
            return;
        }
        assertTrue(result.success(), result.code() + " " + result.answer() + " " + result.metadata());
        assertEquals("final answer after compaction", result.answer());
        assertEquals(3, toolEnabledCalls.get());
        assertEquals(3, noToolCalls.get());
        assertEquals(1, compactionCalls.get());
        verify(graphExecutor).execute(any(), any(), any(), any(), any(), any());
        @SuppressWarnings("unchecked")
        Map<String, Object> modelMetadata =
                (Map<String, Object>) result.metadata().get("model");
        assertEquals(1, modelMetadata.get("contextOverflowRecoveryCount"));
    }

    @Test
    void ruleFirstPageQueryUsesNaturalLanguageAndPublishedPageSchema() throws Exception {
        RuntimeAgentWorkflowToolSnapshot pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query").toBuilder()
                .inputSchemaOverrideJson("""
                {
                  "type":"object",
                  "properties":{
                    "status":{"type":"integer","description":"订单状态：0待付款，1待发货，4已关闭"},
                    "pageNum":{"type":"integer"},
                    "pageSize":{"type":"integer"}
                  }
                }
                """)
                .build();
        stubWorkflow(pageQuery);
        setPageActionGraph(pageQuery, "orders", "query", "status", "pageNum", "pageSize");
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        when(catalogClient.getPageAction("demoqa", "orders", "query")).thenReturn(pageAction(
                "demoqa", "orders", "query", "READ", false,
                Map.of("type", "object", "properties", Map.of(
                        "status", Map.of("type", "integer", "description", "订单状态：0待付款，1待发货，4已关闭"),
                        "pageNum", Map.of("type", "integer"),
                        "pageSize", Map.of("type", "integer"))), "ACTIVE"));
        List<Map<String, Object>> workflowInputs = new ArrayList<>();
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            workflowInputs.add(invocation.getArgument(1));
            return success("当前页面符合条件的订单共有 13 条");
        });
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of()), catalogClient);
        List<String> events = new ArrayList<>();

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "请帮我查一下已关闭的订单一共有多少条？只读查询，不要修改数据。",
                        "sessionId", "s-rule-first-page", "projectCode", "demoqa", "pageKey", "orders"),
                        null, (event, data) -> events.add(event),
                null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        assertEquals("当前页面符合条件的订单共有 13 条", result.answer());
        @SuppressWarnings("unchecked")
        Map<String, Object> modelMetadata = (Map<String, Object>) result.metadata().get("model");
        assertEquals("RULE_FIRST_PAGE_QUERY", modelMetadata.get("route"));
        assertEquals(1, result.metadata().get("workflowCallCount"));
        assertTrue(events.stream().noneMatch("message.delta"::equals),
                "rule-first result is returned once as the final response");
        assertEquals(1, workflowInputs.size());
        assertEquals(4, workflowInputs.get(0).get("status"));
        assertEquals(1, workflowInputs.get(0).get("pageNum"));
        assertEquals(10, workflowInputs.get(0).get("pageSize"));
        assertEquals(Map.of("status", 4, "pageNum", 1, "pageSize", 10), workflowInputs.get(0).get("params"));
        assertFalse(workflowInputs.get(0).containsKey("input"));
    }

    @Test
    void ruleFirstPageQueryCannotExecuteAToolDeniedForThisTurn() {
        var pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query");
        stubWorkflow(pageQuery);
        setPageActionGraph(pageQuery, "orders", "query", "pageNum", "pageSize");
        var catalog = mock(RuntimeControlCatalogClient.class);
        when(catalog.getPageAction("demoqa", "orders", "query")).thenReturn(pageAction(
                "demoqa", "orders", "query", "READ", false,
                Map.of("type", "object", "properties", Map.of(
                        "pageNum", Map.of("type", "integer"), "pageSize", Map.of("type", "integer"))), "ACTIVE"));
        var config = config(false).toBuilder()
                .configJson("{\"middleware\":{\"deniedTools\":[\"mall_order_page_query\"]}}").build();
        var runtime = adapter(model(List.of(text("当前没有查询权限。"))), catalog);
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config, List.of(pageQuery), Map.of("message", "查询第 2 页订单，每页 25 条",
                "sessionId", "s-page-denied", "projectCode", "demoqa", "pageKey", "orders"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertEquals(0, result.metadata().get("workflowCallCount"));
        verify(graphExecutor, never()).execute(any(), any(), any(), any(), any(), any());
    }

    @Test
    void ruleFirstPageQueryPreservesExplicitPagination() {
        RuntimeAgentWorkflowToolSnapshot pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query");
        stubWorkflow(pageQuery);
        setPageActionGraph(pageQuery, "orders", "query", "pageNum", "pageSize");
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        when(catalogClient.getPageAction("demoqa", "orders", "query")).thenReturn(pageAction(
                "demoqa", "orders", "query", "READ", false,
                Map.of("type", "object", "properties", Map.of(
                        "pageNum", Map.of("type", "integer"),
                        "pageSize", Map.of("type", "integer"))), "ACTIVE"));
        List<Map<String, Object>> workflowInputs = new ArrayList<>();
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            workflowInputs.add(invocation.getArgument(1));
            return success("分页查询完成");
        });
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of()), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询第 2 页订单，每页 25 条",
                        "sessionId", "s-page-two", "projectCode", "demoqa", "pageKey", "orders"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), result.code() + " " + result.answer() + " " + result.metadata());
        assertEquals(2, workflowInputs.get(0).get("pageNum"));
        assertEquals(25, workflowInputs.get(0).get("pageSize"));
    }

    @Test
    void ruleFirstPageQueryKeepsNaturalLanguageSeparateWhenNoStructuredArgumentsExist() {
        RuntimeAgentWorkflowToolSnapshot pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query");
        stubWorkflow(pageQuery);
        setPageActionGraph(pageQuery, "orders", "query");
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        when(catalogClient.getPageAction("demoqa", "orders", "query")).thenReturn(pageAction(
                "demoqa", "orders", "query", "READ", false,
                Map.of("type", "object", "properties", Map.of()), "ACTIVE"));
        List<Map<String, Object>> workflowInputs = new ArrayList<>();
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            workflowInputs.add(invocation.getArgument(1));
            return success("查询完成");
        });
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of()), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询当前页面的记录", "sessionId", "s-natural-input",
                        "projectCode", "demoqa", "pageKey", "orders"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), result.code() + " " + result.answer() + " " + result.metadata());
        assertEquals(1, workflowInputs.size());
        assertEquals("查询当前页面的记录", workflowInputs.get(0).get("userInput"));
        assertEquals("查询当前页面的记录", workflowInputs.get(0).get("message"));
        assertFalse(workflowInputs.get(0).containsKey("input"));
        assertEquals(Map.of(), workflowInputs.get(0).get("params"));
    }

    @Test
    void ruleFirstPageQueryDoesNotRunAWorkflowForAnotherCurrentPage() {
        RuntimeAgentWorkflowToolSnapshot pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query");
        stubWorkflow(pageQuery);
        setPageActionGraph(pageQuery, "orders", "query");
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(text("当前页面没有可直接执行的查询动作"))), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询当前页面有多少条记录", "sessionId", "s-wrong-page",
                        "projectCode", "demoqa", "pageKey", "customers"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success());
        assertEquals("当前页面没有可直接执行的查询动作", result.answer());
        assertEquals(0, result.metadata().get("workflowCallCount"));
        verifyNoInteractions(catalogClient, graphExecutor);
    }

    @Test
    void ruleFirstPageQueryDoesNotSilentlyDropUnsupportedFilters() {
        RuntimeAgentWorkflowToolSnapshot pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query");
        stubWorkflow(pageQuery);
        setPageActionGraph(pageQuery, "orders", "query");
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        when(catalogClient.getPageAction("demoqa", "orders", "query")).thenReturn(pageAction(
                "demoqa", "orders", "query", "READ", false,
                Map.of("type", "object", "properties", Map.of(
                        "orderSn", Map.of("type", "string", "description", "订单编号"),
                        "pageNum", Map.of("type", "integer"),
                        "pageSize", Map.of("type", "integer"))), "ACTIVE"));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(text("请确认完整订单编号后再查询"))), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询订单号 A001", "sessionId", "s-filter",
                        "projectCode", "demoqa", "pageKey", "orders"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success());
        assertEquals("请确认完整订单编号后再查询", result.answer());
        assertEquals(0, result.metadata().get("workflowCallCount"));
        verifyNoInteractions(graphExecutor);
    }

    @Test
    void ruleFirstPageQueryFallsBackForOverflowingIntegerFilterWithoutDescription() {
        RuntimeAgentWorkflowToolSnapshot pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query");
        stubWorkflow(pageQuery);
        setPageActionGraph(pageQuery, "orders", "query", "status", "pageNum", "pageSize");
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        when(catalogClient.getPageAction("demoqa", "orders", "query")).thenReturn(pageAction(
                "demoqa", "orders", "query", "READ", false,
                Map.of("type", "object", "properties", Map.of(
                        "status", Map.of("type", "integer"),
                        "pageNum", Map.of("type", "integer"),
                        "pageSize", Map.of("type", "integer"))), "ACTIVE"));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(
                model(List.of(text("状态值超出可直接解析范围，请重新确认"))), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询状态 999999999999999999999999999999 的订单",
                        "sessionId", "s-overflow-filter", "projectCode", "demoqa", "pageKey", "orders"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success());
        assertEquals("状态值超出可直接解析范围，请重新确认", result.answer());
        assertEquals(0, result.metadata().get("workflowCallCount"));
        verifyNoInteractions(graphExecutor);
    }

    @Test
    void ruleFirstPageQueryDoesNotTreatOneNegatedWriteAsAReadOnlyCompoundRequest() {
        RuntimeAgentWorkflowToolSnapshot pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query");
        stubWorkflow(pageQuery);
        setPageActionGraph(pageQuery, "orders", "query", "pageNum", "pageSize");
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(
                model(List.of(text("复合写操作未走只读快捷路径"))), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询订单，不要删除 A，但删除 B",
                        "sessionId", "s-compound-write", "projectCode", "demoqa", "pageKey", "orders"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success());
        assertEquals("复合写操作未走只读快捷路径", result.answer());
        assertEquals(0, result.metadata().get("workflowCallCount"));
        verifyNoInteractions(catalogClient, graphExecutor);
    }

    @Test
    void ruleFirstPageQueryDoesNotDropEnglishWriteIntent() {
        RuntimeAgentWorkflowToolSnapshot pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query");
        stubWorkflow(pageQuery);
        setPageActionGraph(pageQuery, "orders", "query", "pageNum", "pageSize");
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(
                model(List.of(text("English compound request used Supervisor"))), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "query the orders and then delete one",
                        "sessionId", "s-english-write", "projectCode", "demoqa", "pageKey", "orders"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success());
        assertEquals("English compound request used Supervisor", result.answer());
        assertEquals(0, result.metadata().get("workflowCallCount"));
        verifyNoInteractions(catalogClient, graphExecutor);
    }

    @Test
    void ruleFirstPageQueryRejectsUnsafeCatalogAction() {
        RuntimeAgentWorkflowToolSnapshot pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query");
        stubWorkflow(pageQuery);
        setPageActionGraph(pageQuery, "orders", "query");
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        when(catalogClient.getPageAction("demoqa", "orders", "query")).thenReturn(pageAction(
                "demoqa", "orders", "query", "WRITE", true,
                Map.of("type", "object", "properties", Map.of()), "ACTIVE"));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(text("该动作需要确认，未自动执行"))), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询当前页面有多少条记录", "sessionId", "s-unsafe",
                        "projectCode", "demoqa", "pageKey", "orders"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success());
        assertEquals("该动作需要确认，未自动执行", result.answer());
        assertEquals(0, result.metadata().get("workflowCallCount"));
        verifyNoInteractions(graphExecutor);
    }

    @Test
    void ruleFirstPageQueryRejectsMisdeclaredReadActionWithWriteSemantics() {
        RuntimeAgentWorkflowToolSnapshot pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query");
        stubWorkflow(pageQuery);
        setPageActionGraph(pageQuery, "orders", "queryAndDelete");
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        when(catalogClient.getPageAction("demoqa", "orders", "queryAndDelete")).thenReturn(pageAction(
                "demoqa", "orders", "queryAndDelete", "READ", false,
                Map.of("type", "object", "properties", Map.of()), "ACTIVE"));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(
                model(List.of(text("写语义动作未走只读快捷路径"))), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询当前页面有多少条记录", "sessionId", "s-misdeclared-write",
                        "projectCode", "demoqa", "pageKey", "orders"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success());
        assertEquals("写语义动作未走只读快捷路径", result.answer());
        assertEquals(0, result.metadata().get("workflowCallCount"));
        verifyNoInteractions(graphExecutor);
    }

    @Test
    void ruleFirstPageQuerySummarizesOnlySafeStructuredCount() {
        RuntimeAgentWorkflowToolSnapshot pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query");
        stubWorkflow(pageQuery);
        setPageActionGraph(pageQuery, "orders", "query", "pageNum", "pageSize");
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        when(catalogClient.getPageAction("demoqa", "orders", "query")).thenReturn(pageAction(
                "demoqa", "orders", "query", "READ", false,
                Map.of("type", "object", "properties", Map.of(
                        "pageNum", Map.of("type", "integer"),
                        "pageSize", Map.of("type", "integer"))), "ACTIVE"));
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(successWithStructuredCount(13));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of()), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询当前页面有多少条记录", "sessionId", "s-summary",
                        "projectCode", "demoqa", "pageKey", "orders"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success());
        assertEquals("执行成功，共 13 条", result.answer());
    }

    @Test
    void ruleFirstPageQueryExplicitlyReportsNoMatchingRecords() {
        RuntimeAgentWorkflowToolSnapshot pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query");
        stubWorkflow(pageQuery);
        setPageActionGraph(pageQuery, "orders", "query", "pageNum", "pageSize");
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        when(catalogClient.getPageAction("demoqa", "orders", "query")).thenReturn(pageAction(
                "demoqa", "orders", "query", "READ", false,
                Map.of("type", "object", "properties", Map.of(
                        "pageNum", Map.of("type", "integer"),
                        "pageSize", Map.of("type", "integer"))), "ACTIVE"));
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(successWithPageActionSummary(0));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of()), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询当前页面有多少条记录", "sessionId", "s-empty-summary",
                        "projectCode", "demoqa", "pageKey", "orders"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success());
        assertEquals("页面查询已完成，未查询到匹配记录。", result.answer());
    }

    @Test
    void ruleFirstPageQueryRejectsCompositeWorkflowWithAnotherExecutableNode() {
        RuntimeAgentWorkflowToolSnapshot pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query");
        stubWorkflow(pageQuery);
        RuntimeWorkflowVersionEntity version = workflowVersions.get(pageQuery.getWorkflowVersionId());
        version.setGraphSpecSnapshotJson("""
                {"nodes":[
                  {"id":"page-action","type":"PAGE_ACTION","config":{"pageKey":"orders","actionKey":"query","inputMapping":{}}},
                  {"id":"write-api","type":"TOOL","ref":{"qualifiedName":"orders:update"}},
                  {"id":"answer","type":"ANSWER","config":{"template":"done"}}
                ],"edges":[]}
                """);
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(text("复合工作流未自动执行"))), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询当前页面有多少条记录", "sessionId", "s-composite",
                        "projectCode", "demoqa", "pageKey", "orders"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success());
        assertEquals("复合工作流未自动执行", result.answer());
        assertEquals(0, result.metadata().get("workflowCallCount"));
        verifyNoInteractions(catalogClient, graphExecutor);
    }

    @Test
    void executesMultipleReadOnlyWorkflowCallsInParallelAndAggregatesAnswer() throws Exception {
        RuntimeAgentWorkflowToolSnapshot teamTool = tool("wf-team", "query_team");
        RuntimeAgentWorkflowToolSnapshot ownerTool = tool("wf-owner", "query_owner");
        stubWorkflow(teamTool);
        stubWorkflow(ownerTool);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            int current = active.incrementAndGet();
            maxActive.accumulateAndGet(current, Math::max);
            Thread.sleep(150);
            active.decrementAndGet();
            Map<String, Object> input = invocation.getArgument(1);
            return success(String.valueOf(input.get("kind")));
        });
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(
                calls(call("plan-1", "record_supervisor_plan", Map.of(
                        "summary", "查询班组与负责人", "steps", List.of("查询班组", "查询负责人"),
                        "workflowToolNames", List.of("query_team", "query_owner")))),
                calls(
                        call("team-1", "query_team", Map.of("kind", "team")),
                        call("owner-1", "query_owner", Map.of("kind", "owner"))),
                text("班组与负责人信息已汇总"),
                text("班组与负责人信息已汇总"))));

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(true), List.of(teamTool, ownerTool), Map.of(
                        "message", "查询班组及负责人", "sessionId", "s-multi", "projectCode", "demoqa"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success());
        assertEquals(2, result.metadata().get("workflowCallCount"));
        assertEquals(2, maxActive.get());
        assertEquals("班组与负责人信息已汇总", result.answer());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> steps = (List<Map<String, Object>>) result.metadata().get("steps");
        assertTrue(steps.stream().anyMatch(s ->
                "workflow".equals(s.get("name")) && "completed".equals(s.get("state"))));
        assertEquals(java.util.Set.of("query_team", "query_owner"), steps.stream()
                .filter(s -> "workflow".equals(s.get("name"))).map(s -> s.get("toolName"))
                .collect(java.util.stream.Collectors.toSet()));
        assertTrue(steps.stream().filter(s -> "workflow".equals(s.get("name")))
                .allMatch(s -> s.get("detail") instanceof String));
        assertEquals(2, steps.stream().filter(s -> "policy".equals(s.get("name"))
                && "ALLOW".equals(s.get("decision"))).count());
    }

    @Test
    void modelToolArgumentsCannotOverrideSignedExecutionContext() throws Exception {
        RuntimeAgentWorkflowToolSnapshot teamTool = tool("wf-team", "query_team");
        stubWorkflow(teamTool);
        List<Map<String, Object>> workflowInputs = new ArrayList<>();
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            workflowInputs.add(invocation.getArgument(1));
            return success("ok");
        });
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(
                calls(call("plan-secure", "record_supervisor_plan", Map.of(
                        "summary", "查询班组", "steps", List.of("查询班组"),
                        "workflowToolNames", List.of("query_team")))),
                calls(call("workflow-secure", "query_team", Map.of(
                        "kind", "team",
                        "projectCode", "attacker-project",
                        "tenantId", "attacker-tenant",
                        "roles", List.of("admin"),
                        "sessionId", "attacker-session",
                        "pageInstanceId", "attacker-page",
                        "origin", "https://attacker.example",
                        "metadata", Map.of("roles", List.of("admin"))))),
                text("查询完成"),
                text("查询完成"))));

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(teamTool), Map.of(
                        "message", "查询班组", "sessionId", "trusted-session",
                        "projectCode", "demoqa", "tenantId", "tenant-a",
                        "roles", List.of("reader"), "pageInstanceId", "trusted-page",
                        "origin", "https://mall.example"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success());
        assertEquals(1, workflowInputs.size());
        Map<String, Object> workflowInput = workflowInputs.get(0);
        assertEquals("demoqa", workflowInput.get("projectCode"));
        assertEquals("tenant-a", workflowInput.get("tenantId"));
        assertEquals(List.of("reader"), workflowInput.get("roles"));
        assertEquals("trusted-session", workflowInput.get("sessionId"));
        assertEquals("trusted-page", workflowInput.get("pageInstanceId"));
        assertEquals("https://mall.example", workflowInput.get("origin"));
        assertEquals("team", workflowInput.get("kind"));
        @SuppressWarnings("unchecked")
        Map<String, Object> structuredArgs = (Map<String, Object>) workflowInput.get("params");
        assertEquals(Map.of("kind", "team"), structuredArgs);
        assertFalse(workflowInput.containsKey("input"));
    }

    @Test
    void surfacesNonBlockingWorkflowPresentationWithFinalAgentAnswer() throws Exception {
        RuntimeAgentWorkflowToolSnapshot tool = tool("wf-team", "query_team");
        stubWorkflow(tool);
        Map<String, Object> uiRequest = Map.of(
                "schemaVersion", "1.0",
                "type", "PRESENT_OUTPUT",
                "component", "list_card",
                "presentation", Map.of("mode", "card_only"),
                "data", Map.of("records", List.of(Map.of("name", "一班"))));
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(
                new RuntimeGraphSpecExecutionResult(
                        true,
                        "RUNTIME_GRAPH_EXECUTED",
                        "已展示查询结果",
                        "answer",
                        "ANSWER",
                        List.of(),
                        Map.of("uiRequest", uiRequest, "displayOnly", true)));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(
                calls(call("plan-list", "record_supervisor_plan", Map.of(
                        "summary", "查询并展示班组", "steps", List.of("查询班组"),
                        "workflowToolNames", List.of("query_team")))),
                calls(call("workflow-list", "query_team", Map.of("teamName", "一班"))),
                text("已展示班组查询结果"),
                text("已展示班组查询结果"))));

        List<String> events = new ArrayList<>();
        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(tool), Map.of(
                        "message", "查询一班", "sessionId", "s-list-card", "projectCode", "demoqa"),
                        null, (event, data) -> events.add(event),
                null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        assertEquals(uiRequest, result.uiRequest());
        assertEquals("已展示班组查询结果", result.answer());
        assertFalse(events.contains("message.delta"));
        assertEquals("card_only", result.metadata().get("presentationMode"));
        assertEquals(true, result.metadata().get("answerTextSuppressed"));
    }

    @Test
    void serializesPageActionsEvenWhenParallelToolExecutionIsEnabled() throws Exception {
        RuntimeAgentWorkflowToolSnapshot firstPageAction = pageActionTool("wf-page-team", "open_team_page");
        RuntimeAgentWorkflowToolSnapshot secondPageAction = pageActionTool("wf-page-owner", "query_owner_on_page");
        stubWorkflow(firstPageAction);
        stubWorkflow(secondPageAction);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maxActive = new AtomicInteger();
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            int current = active.incrementAndGet();
            maxActive.accumulateAndGet(current, Math::max);
            Thread.sleep(120);
            active.decrementAndGet();
            return success("page action completed");
        });
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(
                calls(call("plan-page", "record_supervisor_plan", Map.of(
                        "summary", "打开班组页面并在页面查询负责人",
                        "steps", List.of("打开班组页面", "在页面查询负责人"),
                        "workflowToolNames", List.of("open_team_page", "query_owner_on_page")))),
                calls(
                        call("page-1", "open_team_page", Map.of()),
                        call("page-2", "query_owner_on_page", Map.of())),
                text("页面操作已完成"),
                text("页面操作已完成"))));

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(true), List.of(firstPageAction, secondPageAction), Map.of(
                        "message", "请打开班组页面，并在页面上查询负责人",
                        "sessionId", "s-page", "projectCode", "demoqa"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success());
        assertEquals(2, result.metadata().get("workflowCallCount"));
        assertEquals(1, maxActive.get());
    }

    @Test
    void requiresBoundedReplanAfterFailureBeforeRetryingWorkflow() throws Exception {
        RuntimeAgentWorkflowToolSnapshot tool = tool("wf-team", "query_team");
        stubWorkflow(tool);
        AtomicInteger execution = new AtomicInteger();
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> execution.incrementAndGet() == 1
                ? new RuntimeGraphSpecExecutionResult(false, "UPSTREAM_FAILED", "第一次失败",
                null, null, List.of(), Map.of())
                : success("第二次成功"));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(
                calls(call("plan-1", "record_supervisor_plan", Map.of(
                        "summary", "先查询", "steps", List.of("查询班组"),
                        "workflowToolNames", List.of("query_team")))),
                calls(call("team-1", "query_team", Map.of())),
                calls(call("replan-1", "record_supervisor_plan", Map.of(
                        "summary", "失败后重试", "steps", List.of("调整参数后重试"),
                        "workflowToolNames", List.of("query_team"), "reason", "上游暂时失败"))),
                calls(call("team-2", "query_team", Map.of())),
                text("重规划后查询成功"),
                text("重规划后查询成功"))));

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(tool), Map.of(
                        "message", "查询班组", "sessionId", "s-replan", "projectCode", "demoqa"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        assertEquals(2, result.metadata().get("planCount"));
        assertEquals(1, result.metadata().get("replanCount"));
        assertEquals(2, result.metadata().get("workflowCallCount"));
        assertEquals(2, execution.get());
    }

    @Test
    void doesNotInvokeAnotherWorkflowAfterAnUnconfirmedPageAction() throws Exception {
        RuntimeAgentWorkflowToolSnapshot tool = pageActionTool("wf-team-toggle", "toggle_team_on_page");
        RuntimeAgentWorkflowToolSnapshot alternative = pageActionTool("wf-team-toggle-alternate", "toggle_team_alternate");
        stubWorkflow(tool);
        stubWorkflow(alternative);
        AtomicInteger execution = new AtomicInteger();
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            execution.incrementAndGet();
            return new RuntimeGraphSpecExecutionResult(
                    false,
                    "PAGE_BRIDGE_RESULT_UNCONFIRMED",
                    "Page Bridge action execution timed out after it was claimed",
                    null,
                    "PAGE_ACTION",
                    List.of(),
                    Map.of("pageBridgeStatus", "TIMEOUT"));
        });
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(
                calls(call("plan-write", "record_supervisor_plan", Map.of(
                        "summary", "Disable the team from the page",
                        "steps", List.of("Run the page action"),
                        "workflowToolNames", List.of("toggle_team_on_page")))),
                calls(call("write-1", "toggle_team_on_page", Map.of("enabled", false))),
                calls(call("retry-plan", "record_supervisor_plan", Map.of(
                        "summary", "Retry the timed out page action",
                        "steps", List.of("Retry the page action"),
                        "workflowToolNames", List.of("toggle_team_alternate"),
                        "reason", "timeout"))),
                calls(call("alternative-write", "toggle_team_alternate", Map.of("enabled", false))),
                text("The page action timed out and was not retried automatically."),
                text("The page action timed out and was not retried automatically."))));

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(tool, alternative), Map.of(
                        "message", "请打开当前页面并停用班组",
                        "sessionId", "s-side-effect-timeout",
                        "projectCode", "demoqa"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertFalse(result.success(), String.valueOf(result.metadata()));
        assertEquals("PAGE_BRIDGE_RESULT_UNCONFIRMED", result.code());
        assertEquals(1, execution.get());
        assertEquals(1, result.metadata().get("workflowCallCount"));
    }

    @Test
    void pageActionPreconditionFailureStopsBeforeModelCanClaimSuccessOrCallAnotherTool() throws Exception {
        RuntimeAgentWorkflowToolSnapshot tool = pageActionTool("wf-page-first", "fill_profile_on_page");
        RuntimeAgentWorkflowToolSnapshot alternative = pageActionTool("wf-page-second", "fill_profile_alternate");
        stubWorkflow(tool);
        stubWorkflow(alternative);
        AtomicInteger execution = new AtomicInteger();
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            execution.incrementAndGet();
            return new RuntimeGraphSpecExecutionResult(false, "PAGE_BRIDGE_PRECONDITION_FAILED",
                    "页面操作未执行，请核对输入后重试。", null, "PAGE_ACTION", List.of(), Map.of());
        });
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(
                calls(call("plan", "record_supervisor_plan", Map.of(
                        "summary", "填写页面资料", "steps", List.of("填写表单"),
                        "workflowToolNames", List.of("fill_profile_on_page")))),
                calls(call("first", "fill_profile_on_page", Map.of())),
                calls(call("retry-plan", "record_supervisor_plan", Map.of(
                        "summary", "重试", "steps", List.of("再次填写"),
                        "workflowToolNames", List.of("fill_profile_alternate"), "reason", "失败"))),
                calls(call("alternate", "fill_profile_alternate", Map.of())),
                text("个人信息已填写成功"))));
        List<String> emitted = new ArrayList<>();

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool, alternative),
                        Map.of("message", "请在当前个人页面填写资料", "sessionId", "s-page-precondition",
                                "projectCode", "demoqa"), null,
                        (event, data) -> emitted.add(event + ":" + String.valueOf(data)),
                null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertFalse(result.success(), String.valueOf(result.metadata()));
        assertEquals("PAGE_BRIDGE_PRECONDITION_FAILED", result.code());
        assertEquals(1, execution.get());
        assertFalse(String.valueOf(result.answer()).contains("已填写成功"));
        assertTrue(emitted.stream().noneMatch(event -> event.contains("个人信息已填写成功")));
    }

    @Test
    void replansToReadOnlyWorkflowAfterPageActionPolicyDenial() throws Exception {
        RuntimeAgentWorkflowToolSnapshot pageTool = pageActionTool("wf-page-team", "query_team_on_page");
        RuntimeAgentWorkflowToolSnapshot apiTool = tool("wf-api-team", "query_team_by_api");
        stubWorkflow(pageTool);
        stubWorkflow(apiTool);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any()))
                .thenReturn(success("找到建设一工班"));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(
                calls(call("plan-page", "record_supervisor_plan", Map.of(
                        "summary", "尝试在页面查询", "steps", List.of("在页面查询班组"),
                        "workflowToolNames", List.of("query_team_on_page")))),
                calls(call("page-denied", "query_team_on_page", Map.of("teamName", "建设一工班"))),
                calls(call("replan-api", "record_supervisor_plan", Map.of(
                        "summary", "改用只读接口查询", "steps", List.of("调用接口查询班组"),
                        "workflowToolNames", List.of("query_team_by_api"), "reason", "页面操作未获授权"))),
                calls(call("api-query", "query_team_by_api", Map.of("teamName", "建设一工班"))),
                text("已通过接口找到建设一工班"),
                text("已通过接口找到建设一工班"))));

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageTool, apiTool), Map.of(
                        "message", "再查询一下建设一工班", "sessionId", "s-policy-replan",
                        "projectCode", "demoqa"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        assertEquals("已通过接口找到建设一工班", result.answer());
        assertEquals(2, result.metadata().get("planCount"));
        assertEquals(1, result.metadata().get("replanCount"));
        assertEquals(1, result.metadata().get("workflowCallCount"));
        assertEquals(1, result.metadata().get("guardDenyCount"));
    }

    @Test
    void abandonsFailedWorkflowPlanBeforeReturningAUserFacingExplanation() throws Exception {
        RuntimeAgentWorkflowToolSnapshot pageTool = pageActionTool("wf-page-team", "query_team_on_page");
        stubWorkflow(pageTool);
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(
                calls(call("plan-page", "record_supervisor_plan", Map.of(
                        "summary", "尝试在页面查询", "steps", List.of("在页面查询班组"),
                        "workflowToolNames", List.of("query_team_on_page")))),
                calls(call("page-denied", "query_team_on_page", Map.of("teamName", "建设一工班"))),
                calls(call("replan-abandon", "record_supervisor_plan", Map.of(
                        "summary", "页面操作未获授权，安全结束",
                        "steps", List.of("向用户说明未执行"),
                        "workflowToolNames", List.of(), "reason", "没有可安全继续的 Workflow"))),
                calls(call("final-after-denial", "begin_final_answer", Map.of())),
                text("页面操作未执行；请明确要求在页面上操作后重试。"),
                text("页面操作未执行；请明确要求在页面上操作后重试。"))));

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageTool), Map.of(
                        "message", "再查询一下建设一工班", "sessionId", "s-policy-abandon",
                        "projectCode", "demoqa"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        assertEquals("页面操作未执行；请明确要求在页面上操作后重试。", result.answer());
        assertEquals(2, result.metadata().get("planCount"));
        assertEquals(1, result.metadata().get("replanCount"));
        assertEquals(0, result.metadata().get("workflowCallCount"));
        assertEquals(1, result.metadata().get("guardDenyCount"));
        assertEquals(List.of(), result.metadata().get("plannedWorkflowToolNames"));
    }

    @Test
    void executesPublishedWorkflowWithModelDefaultFromPinnedVersionSnapshot() throws Exception {
        RuntimeAgentWorkflowToolSnapshot tool = tool("wf-model", "classify_intent");
        stubWorkflow(tool, "published-model", "newer-draft-model");
        List<Map<String, Object>> workflowInputs = new ArrayList<>();
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            workflowInputs.add(invocation.getArgument(1));
            return success("classified");
        });
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(
                calls(call("plan-model", "record_supervisor_plan", Map.of(
                        "summary", "识别意图", "steps", List.of("执行分类 Workflow"),
                        "workflowToolNames", List.of("classify_intent")))),
                calls(call("workflow-model", "classify_intent", Map.of())),
                text("分类完成"),
                text("分类完成"))));

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(tool), Map.of(
                        "message", "我要重置条件", "sessionId", "s-model", "projectCode", "demoqa",
                        "modelInstanceId", "untrusted-input-model"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success());
        assertEquals(1, workflowInputs.size());
        assertEquals("published-model", workflowInputs.get(0).get("workflowDefaultModelInstanceId"));
    }

    @Test
    void resumesTheExactNextStructuredWorkflowAfterInteraction() throws Exception {
        RuntimeAgentWorkflowToolSnapshot queryTool = tool("wf-query", "query_team");
        RuntimeAgentWorkflowToolSnapshot disableTool = tool("wf-disable", "disable_team");
        stubWorkflow(queryTool);
        stubWorkflow(disableTool);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("已停用"));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(
                calls(call("disable-1", "disable_team", Map.of("teamId", "team-1"))),
                calls(call("final-1", "begin_final_answer", Map.of())),
                text("班组已停用"),
                text("班组已停用"))));
        var continuation = waitingWorkflow(List.of("query_team", "disable_team"), 0, List.of(), List.of());
        continuation.put("originalInput", Map.of(
                "message", "停用一班", "sessionId", "s-resume", "userId", "u-1",
                "appId", "demoqa", "projectCode", "demoqa"));

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.continueAfterWorkflowInteraction(
                continuation,
                Map.of("success", true, "status", "COMPLETED", "code", "OK", "answer", "找到一班"),
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(queryTool, disableTool), Map.of(
                        "message", "确认", "sessionId", "s-resume", "userId", "u-1",
                        "appId", "demoqa", "projectCode", "demoqa", "traceId", "trace-1"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        assertEquals("班组已停用", result.answer());
        assertEquals(2, result.metadata().get("workflowCallCount"));
        assertEquals(2, result.metadata().get("plannedWorkflowCursor"));
    }

    @Test
    void rememberedDirectFlowRunsWithoutTheToolChoosingModelRound() throws Exception {
        var flow = tool("wf-order-flow", "order_flow");
        stubWorkflow(flow);
        workflowVersions.get(flow.getWorkflowVersionId()).setGraphSpecSnapshotJson(
                "{\"inputSchema\":{\"type\":\"object\",\"properties\":{\"question\":{\"type\":\"string\"}},\"required\":[\"question\"],\"additionalProperties\":false},"
                        + "\"nodes\":[{\"id\":\"answer\",\"type\":\"ANSWER\",\"config\":{\"directAnswer\":true}}],\"edges\":[]}");
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(
                new RuntimeGraphSpecExecutionResult(true, "RUNTIME_GRAPH_EXECUTED", "共 2 张订单",
                        "answer", "ANSWER", new ArrayList<>(), Map.of(), Map.of()));
        var policy = mock(SupervisorRepeatableReadPolicy.class);
        when(policy.isRepeatable(any(), any())).thenReturn(true);
        AtomicInteger modelCalls = new AtomicInteger();
        var scripted = model(List.of(calls(call("flow-1", "order_flow", Map.of("question", "查一下最近的销售订单")))));
        RuntimeModelServiceClient counting = request -> {
            modelCalls.incrementAndGet();
            return scripted.chat(request);
        };
        var adapter = adapter(counting);
        adapter.setRepeatableReadPolicy(policy);
        adapter.setDirectFlowRouteMemory(new SupervisorDirectFlowRouteMemory());

        var identity = WorkflowExecutionIdentity.fromAgent("default", 7L, "demoqa", "user-1");
        var stateless = config(false).toBuilder().sessionMemoryEnabled(false).build();
        var first = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                Map.of("message", "查一下最近的销售订单", "sessionId", "s-flow-1"), null, null, null, identity,
                List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(first.success(), first.code() + " " + first.metadata());
        assertEquals("共 2 张订单", first.answer());
        assertEquals(true, first.metadata().get("directFlowDelivered"));
        int modelCallsAfterFirst = modelCalls.get();

        var second = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                Map.of("message", "查一下最近的销售订单", "sessionId", "s-flow-1"), null, null, null, identity,
                List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(second.success(), second.code() + " " + second.metadata());
        assertEquals("共 2 张订单", second.answer());
        assertEquals("REMEMBERED_DIRECT_FLOW", ((Map<?, ?>) second.metadata().get("model")).get("route"));
        assertEquals(true, second.metadata().get("directFlowDelivered"));
        assertEquals(modelCallsAfterFirst, modelCalls.get());
        verify(graphExecutor, org.mockito.Mockito.times(2)).execute(any(), any(), any(), any(), any(), any());

        // a different question still goes to the model (no scripted reply left, so it cannot succeed as a flow)
        var third = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                Map.of("message", "华东科技有哪些销售订单", "sessionId", "s-flow-1"), null, null, null, identity,
                List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(modelCalls.get() > modelCallsAfterFirst);
        assertTrue(!(third.metadata().get("model") instanceof Map<?, ?> model3)
                || !"REMEMBERED_DIRECT_FLOW".equals(model3.get("route")));
    }

    @Test
    void rememberedFlowWithOptionalBusinessInputStillUsesModelToFillIt() throws Exception {
        var flow = tool("wf-customer-flow", "customer_flow");
        stubWorkflow(flow);
        workflowVersions.get(flow.getWorkflowVersionId()).setGraphSpecSnapshotJson("""
                {"inputSchema":{"type":"object","properties":{"question":{"type":"string"},
                  "customerId":{"type":"integer"}},"required":["question"],"additionalProperties":false},
                 "nodes":[{"id":"answer","type":"ANSWER","config":{"directAnswer":true}}],"edges":[]}
                """);
        List<Map<String, Object>> workflowInputs = new ArrayList<>();
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            workflowInputs.add(invocation.getArgument(1));
            return new RuntimeGraphSpecExecutionResult(true, "RUNTIME_GRAPH_EXECUTED", "found",
                    "answer", "ANSWER", new ArrayList<>(), Map.of(), Map.of());
        });
        var policy = mock(SupervisorRepeatableReadPolicy.class);
        when(policy.isRepeatable(any(), any())).thenReturn(true);
        var scripted = model(List.of(
                calls(call("first", "customer_flow", Map.of("question", "customer 10", "customerId", 10))),
                calls(call("second", "customer_flow", Map.of("question", "customer 10", "customerId", 10)))));
        AtomicInteger modelCalls = new AtomicInteger();
        var adapter = adapter(request -> {
            modelCalls.incrementAndGet();
            return scripted.chat(request);
        });
        adapter.setRepeatableReadPolicy(policy);
        adapter.setDirectFlowRouteMemory(new SupervisorDirectFlowRouteMemory());
        var identity = WorkflowExecutionIdentity.fromAgent("default", 7L, "demoqa", "user-1");
        var stateless = config(false).toBuilder().sessionMemoryEnabled(false).build();
        var request = new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                Map.of("message", "customer 10", "sessionId", "customer-session"), null, null, null, identity,
                List.of(), null, List.of(), List.of(), null, null, null, null);
        assertTrue(adapter.execute(request).success());
        assertTrue(adapter.execute(request).success());
        assertEquals(2, modelCalls.get());
        assertEquals(2, workflowInputs.size());
        assertEquals(10, ((Map<?, ?>) workflowInputs.get(1).get("params")).get("customerId"));
    }

    @Test
    void rememberedFlowIsIsolatedByUserSessionAndRequestContext() throws Exception {
        var flow = tool("wf-isolated-flow", "isolated_flow");
        stubWorkflow(flow);
        workflowVersions.get(flow.getWorkflowVersionId()).setGraphSpecSnapshotJson("""
                {"inputSchema":{"type":"object","properties":{"question":{"type":"string"}},
                  "required":["question"],"additionalProperties":false},
                 "nodes":[{"id":"answer","type":"ANSWER","config":{"directAnswer":true}}],"edges":[]}
                """);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(
                new RuntimeGraphSpecExecutionResult(true, "RUNTIME_GRAPH_EXECUTED", "found",
                        "answer", "ANSWER", new ArrayList<>(), Map.of(), Map.of()));
        var policy = mock(SupervisorRepeatableReadPolicy.class);
        when(policy.isRepeatable(any(), any())).thenReturn(true);
        var scripted = model(List.of(
                calls(call("one", "isolated_flow", Map.of("question", "查询销售订单"))),
                calls(call("two", "isolated_flow", Map.of("question", "查询销售订单"))),
                calls(call("three", "isolated_flow", Map.of("question", "查询销售订单"))),
                calls(call("four", "isolated_flow", Map.of("question", "查询销售订单"))),
                calls(call("five", "isolated_flow", Map.of("question", "查询这个"))),
                calls(call("six", "isolated_flow", Map.of("question", "查询这个")))));
        AtomicInteger modelCalls = new AtomicInteger();
        var adapter = adapter(request -> { modelCalls.incrementAndGet(); return scripted.chat(request); });
        adapter.setRepeatableReadPolicy(policy);
        adapter.setDirectFlowRouteMemory(new SupervisorDirectFlowRouteMemory());
        var user1 = WorkflowExecutionIdentity.fromAgent("default", 7L, "demoqa", "user-1");
        var user2 = WorkflowExecutionIdentity.fromAgent("default", 7L, "demoqa", "user-2");
        var stateless = config(false).toBuilder().sessionMemoryEnabled(false).build();
        var requests = List.of(
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                        Map.of("message", "查询销售订单", "sessionId", "s1"), null, null, null, user1,
                List.of(), null, List.of(), List.of(), null, null, null, null),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                        Map.of("message", "查询销售订单", "sessionId", "s1"), null, null, null, user2,
                List.of(), null, List.of(), List.of(), null, null, null, null),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                        Map.of("message", "查询销售订单", "sessionId", "s2"), null, null, null, user1,
                List.of(), null, List.of(), List.of(), null, null, null, null),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                        Map.of("message", "查询销售订单", "sessionId", "s1", "pageKey", "other"), null, null, null, user1,
                List.of(), null, List.of(), List.of(), null, null, null, null),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                        Map.of("message", "查询这个", "sessionId", "s1"), null, null, null, user1,
                List.of(), null, List.of(), List.of(), null, null, null, null),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                        Map.of("message", "查询这个", "sessionId", "s1"), null, null, null, user1,
                List.of(), null, List.of(), List.of(), null, null, null, null));
        for (var request : requests) assertTrue(adapter.execute(request).success());
        assertEquals(requests.size(), modelCalls.get());
    }

    @Test
    void interactionResumeExecutesLaterOccurrenceOfTheSameRead() throws Exception {
        var read = tool("wf-repeat-stock", "query_stock");
        var wait = tool("wf-wait", "wait_form");
        List.of(read, wait).forEach(this::stubWorkflow);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("stock"));
        var policy = mock(SupervisorRepeatableReadPolicy.class);
        when(policy.isRepeatable(any(), any())).thenAnswer(invocation ->
                "query_stock".equals(((RuntimeAgentWorkflowToolSnapshot) invocation.getArgument(0)).getToolName()));
        var adapter = adapter(model(List.of(
                calls(call("read-next", "query_stock", Map.of("warehouse", 2))),
                calls(call("final", "begin_final_answer", Map.of())), text("done"))));
        adapter.setRepeatableReadPolicy(policy);
        var plan = List.of("query_stock", "wait_form", "query_stock");
        var continuation = waitingWorkflow(plan, 1, List.of("query_stock"), List.of(0));
        continuation.put("continuationSchemaVersion", 4L);
        var result = adapter.continueAfterWorkflowInteraction(continuation,
                Map.of("success", true, "status", "COMPLETED", "answer", "confirmed"),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(read, wait),
                        Map.of("message", "confirm", "sessionId", "s-resume", "traceId", "trace-1"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code() + " " + result.metadata());
        assertEquals(3, result.metadata().get("workflowCallCount"));
        verify(graphExecutor).execute(any(), any(), any(), any(), any(), any());
    }

    @Test
    void interactionResumeDoesNotRepeatAReadThatCompletedOutOfOrder() {
        var read = tool("wf-parallel-stock", "query_stock");
        var wait = tool("wf-parallel-wait", "wait_form");
        List.of(read, wait).forEach(this::stubWorkflow);
        var policy = mock(SupervisorRepeatableReadPolicy.class);
        when(policy.isRepeatable(any(), any())).thenAnswer(invocation ->
                "query_stock".equals(((RuntimeAgentWorkflowToolSnapshot) invocation.getArgument(0)).getToolName()));
        var adapter = adapter(model(List.of()));
        adapter.setRepeatableReadPolicy(policy);
        var plan = List.of("wait_form", "query_stock");
        var continuation = waitingWorkflow(plan, 0, List.of("query_stock"), List.of(1));
        continuation.put("continuationSchemaVersion", 4L);
        var result = adapter.continueAfterWorkflowInteraction(continuation,
                Map.of("success", true, "status", "COMPLETED", "answer", "confirmed"),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(read, wait),
                        Map.of("message", "confirm", "sessionId", "s-resume", "traceId", "trace-1"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code() + " " + result.metadata());
        verifyNoInteractions(graphExecutor);
    }

    @Test
    void interactionResumeNeverReplaysAnAlreadyCompletedWrite() {
        var wait = tool("wf-wait", "wait_form");
        var write = tool("wf-update", "update_stock").toBuilder().readOnly(false).riskLevel("WRITE").build();
        var tools = List.of(wait, write);
        tools.forEach(this::stubWorkflow);
        var modelClient = mock(RuntimeModelServiceClient.class);
        var runtime = adapter(modelClient);
        var request = new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), tools,
                Map.of("message", "confirm", "sessionId", "s-resume", "traceId", "trace-1"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null);
        var saved = waitingWorkflow(List.of("wait_form", "update_stock"), 0, List.of("update_stock"), List.of(1));
        saved.put("blockedWorkflowToolNames", List.of("update_stock"));
        var receipt = Map.<String,Object>of("success", true, "status", "COMPLETED", "answer", "confirmed");
        assertTrue(runtime.continueAfterWorkflowInteraction(saved, receipt, request).success());
        saved.put("completedPlanPositions", List.of());
        assertEquals("RUNTIME_INTERACTION_CONTINUATION_INVALID",
                runtime.continueAfterWorkflowInteraction(saved, receipt, request).code());
        verifyNoInteractions(graphExecutor, modelClient);
    }

    @Test
    void supervisedResumeUsesPinnedReviewerAndDoesNotDispatchACompletedWorkflow() {
        var tool = tool("wf-team","query_team");
        stubWorkflow(tool);
        var engines = mock(DecisionEngines.class);
        var route = new DecisionEngines.Option("test","test","CODEX_CLI","pin",5,5000,1000,1000);
        var session = mock(DecisionEngines.Session.class);
        when(engines.open(any(),any(),any(),any(),any())).thenReturn(session);
        when(session.option()).thenReturn(route);
        when(session.usage()).thenReturn(Map.of("inputTokens", 10, "outputTokens", 2));
        when(session.decide(any(),any(),any(),any())).thenReturn(new DecisionEngines.Decision("CHECK_SOURCE",Map.of(),""));
        var host = standalonePlatform(engines);
        when(traceService.resume("trace-1")).thenReturn(
                new SupervisorExecutionTraceService.TraceHandle("trace-1","span-1",1L,LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("demoqa", "default", "demoqa", "AGENTSCOPE")));
        var saved = new LinkedHashMap<>(twoStepContinuation());
        var names = List.of("query_team");
        saved.put("waitingToolName","query_team");
        saved.put("plannedWorkflowToolNames",names);
        saved.put("recordedPlan",Map.of("steps",names,"workflowToolNames",names,"planNo",1,"kind","PLAN"));
        saved.put("engine",route.engine());
        saved.put("engineBinding",route.binding());
        saved.put("workflowId","wf-team");
        saved.put("plannerUsage",Map.of("inputTokens",7,"outputTokens",3));
        saved.put("sopRuns",List.of(Map.of("mode","SUPERVISED","routing","AUTO","workflowId","wf-team",
                "workflowVersionId",1,"toolName","query_team")));
        var config = config(false).toBuilder().configJson("""
                {"engineProfile":"test","engineBinding":"pin","workflowPolicies":{"wf-team":{"mode":"SUPERVISED"}}}
                """).build();
        var result = host.continueAfterWorkflowInteraction(saved,
                Map.of("success", true, "status","COMPLETED","answer","原始回执","code","OK",
                        "metadata",Map.of("workflowNodeTraces",List.of(Map.of("nodeId","fetch","errorPolicy","FALLBACK")))),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config, List.of(tool),
                        Map.of("message","核实班组","sessionId","s-resume","traceId","trace-1"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertEquals("OK", result.code());
        assertEquals("CODEX_CLI", result.metadata().get("runtimeType"));
        assertEquals(22, result.metadata().get("tokenCost"));
        assertTrue(result.answer().startsWith("原始回执"));
        assertTrue(result.answer().contains("备用路径"));
        assertTrue(result.answer().contains("智能复核"));
        verifyNoInteractions(graphExecutor);
        verify(session).close();
    }

    @Test
    void workflowContinuationCannotResetAnAlreadyConsumedCallBudget() throws Exception {
        var first = tool("wf-first", "first_query");
        var next = tool("wf-next", "next_query");
        stubWorkflow(first); stubWorkflow(next);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("unexpected call"));
        var continuation = new LinkedHashMap<>(twoStepContinuation());
        continuation.put("executionCallCounts", Map.of("workflow",2,"a2a",0,"managed",0, "handoff", 0));
        var result = adapter(model(List.of(calls(call("next", "next_query", Map.of())),
                calls(call("final", "begin_final_answer", Map.of())), text("done"))))
                .continueAfterWorkflowInteraction(continuation,
                        Map.of("success",true,"status","COMPLETED","answer","first done"),
                        new SupervisorRuntimeAdapter.SupervisorRequest(agent(),config(false).toBuilder().maxWorkflowCalls(2).build(),
                                List.of(first,next),Map.of("sessionId","budget-resume"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertFalse(result.success(), "the prior consumed budget must constrain the resumed plan");
        verify(graphExecutor, never()).execute(any(),any(),any(),any(),any(), any());
    }

    @Test
    void continuationKeepsPublishedBindingsWithoutReusingAPreviousMemoryGrant() throws Exception {
        RuntimeAgentWorkflowToolSnapshot first = tool("wf-first", "first_query");
        RuntimeAgentWorkflowToolSnapshot next = tool("wf-next", "next_query");
        stubWorkflow(first);
        stubWorkflow(next);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("next query complete"));
        AtomicReference<RuntimeModelServiceClient.ModelChatRequest> modelRequest = new AtomicReference<>();
        RuntimeModelServiceClient script = model(List.of(
                calls(call("next", "next_query", Map.of())),
                calls(call("final", "begin_final_answer", Map.of())), text("query complete")));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(request -> {
            modelRequest.compareAndSet(null, request);
            return script.chat(request);
        });
        var memory = new com.enterprise.ai.runtime.execution.TrustedPersonalMemoryContext(
                "reachai-personal-memory-context-v1", List.of(
                new com.enterprise.ai.runtime.execution.TrustedPersonalMemoryContext.MemorySnippet(
                        1L, "PREFERENCE", "format", "trusted-continuation-memory", null, "USER", 1D, null, null)), 0, false);
        var skill = com.enterprise.ai.runtime.agent.RuntimeAgentSkillBindingSnapshot.builder()
                .id(1L).agentId("agent-1").agentConfigVersionId(7L).skillId(2L).skillVersionId(3L)
                .publisher("test").standardName("query-format").version("1").sourceSha256("fixed").enabled(true).build();
        var remote = new SupervisorRuntimeAdapter.RemoteAgentBinding(
                1L, 2L, 3L, 4L, "remote-query", "remote_query", "Published remote query",
                "[\"query\"]", "[\"text/plain\"]", "READ", null, true);
        SupervisorRuntimeAdapter.SupervisorResult result = adapter.continueAfterWorkflowInteraction(
                twoStepContinuation(), Map.of("success", true, "status", "COMPLETED", "answer", "first complete"),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(first, next),
                        Map.of("sessionId", "s-context", "personalMemory", "spoofed-input-memory"), null, null,
                        null, null, List.of(), memory, List.of(skill), List.of(remote), RuntimeEvalExecutionContext.none(),
                null, null, null));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        String prompt = modelRequest.get().getMessages().stream()
                .filter(message -> "system".equals(message.getRole()))
                .map(RuntimeModelServiceClient.ModelChatRequest.ChatMessage::getContent).findFirst().orElseThrow();
        List<String> registeredTools = new ArrayList<>();
        modelRequest.get().getTools().forEach(tool -> registeredTools.add(tool.path("function").path("name").asText()));
        Map<?, ?> modelMetadata = (Map<?, ?>) result.metadata().get("model");
        org.junit.jupiter.api.Assertions.assertAll(
                () -> assertEquals(1, modelMetadata.get("skillBindingCount")),
                () -> assertEquals(1, modelMetadata.get("a2aRemoteAgentBindingCount")),
                () -> assertTrue(registeredTools.contains("remote_query")),
                () -> assertFalse(prompt.contains("trusted-continuation-memory")),
                () -> assertFalse(prompt.contains("spoofed-input-memory")));
        verify(graphExecutor).execute(any(), any(), any(), any(), any(), any());
    }

    @Test
    void continuationPreservesReadOnlyEvaluationPolicy() throws Exception {
        RuntimeAgentWorkflowToolSnapshot first = tool("wf-first", "first_query");
        RuntimeAgentWorkflowToolSnapshot next = tool("wf-next", "next_query");
        stubWorkflow(first);
        stubWorkflow(next);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("next query complete"));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(
                calls(call("next", "next_query", Map.of())),
                calls(call("final", "begin_final_answer", Map.of())), text("query complete"))));
        var toolbox = mock(SupervisorProjectCapabilityToolbox.class);
        adapter.setCapabilityToolbox(toolbox);
        var employee = WorkflowExecutionIdentity.fromEmbedSession("default", 7L, agent().projectCode(), "employee");
        RuntimeEvalExecutionContext policy = RuntimeEvalExecutionContext.readOnly("exp-context", "item-context", "fixed-target");
        SupervisorRuntimeAdapter.SupervisorResult result = adapter.continueAfterWorkflowInteraction(
                twoStepContinuation(), Map.of("success", true, "status", "COMPLETED", "answer", "first complete"),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false).toBuilder()
                        .toolCatalogMode("PROJECT_CAPABILITIES").build(), List.of(first, next),
                        Map.of("sessionId", "s-eval-context"), null, null, null, employee, List.of(), null,
                        List.of(), List.of(), policy,
                null, null, null));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        verifyNoInteractions(toolbox);
        var executedPolicy = org.mockito.ArgumentCaptor.forClass(RuntimeEvalExecutionContext.class);
        verify(graphExecutor).execute(any(), any(), any(), any(), any(), executedPolicy.capture());
        assertEquals(policy, executedPolicy.getValue(), "the next GraphSpec execution must retain the server-owned evaluation policy");
    }

    private Map<String, Object> pendingApproval(Map<String, Object> input, String name) {
        var state = new SupervisorExecutionPlanState(java.util.Set.of(name), 1, 4, 4);
        assertNull(state.record(Map.of("workflowToolNames", List.of(name), "steps", List.of(name)), 0).error());
        return state.approvalInput(input, new SupervisorExecutionCallCounts(0, 0, 0, 0).snapshot());
    }

    private Map<String, Object> waitingWorkflow(List<String> names, int cursor, List<String> completed, List<Integer> positions) {
        var saved = new LinkedHashMap<String, Object>();
        var plan = Map.<String, Object>of("steps", names, "workflowToolNames", names, "planNo", 1, "kind", "PLAN");
        new SupervisorExecutionPlanState.Snapshot(1, cursor, names, completed, positions, List.of(), plan).writeTo(saved);
        saved.put("agentId", "agent-1");
        saved.put("agentConfigVersionId", 7L);
        saved.put("traceId", "trace-1");
        saved.put("waitingToolName", names.get(cursor));
        saved.put("executionCallCounts", new SupervisorExecutionCallCounts(positions.size() + 1, 0, 0, 0).snapshot());
        return saved;
    }

    private Map<String, Object> twoStepContinuation() {
        return waitingWorkflow(List.of("first_query", "next_query"), 0, List.of(), List.of());
    }

    @Test
    void rejectsLegacyOrUnstructuredInteractionContinuation() {
        RuntimeAgentWorkflowToolSnapshot queryTool = tool("wf-query", "query_team");
        stubWorkflow(queryTool);
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of()));

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.continueAfterWorkflowInteraction(
                Map.of(
                        "traceId", "trace-1",
                        "waitingToolName", "query_team",
                        "recordedPlan", Map.of("steps", List.of("query_team"))),
                Map.of("success", true, "status", "COMPLETED", "answer", "ok"),
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(queryTool), Map.of("traceId", "trace-1"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertFalse(result.success());
        assertEquals("RUNTIME_INTERACTION_CONTINUATION_INVALID", result.code());
    }

    @Test
    void unexpectedFailureDoesNotExposeRootCauseInAnswerStepsOrMetadata() {
        var memory = org.mockito.Mockito.spy(RuntimeSessionMemoryService.transientOnly());
        org.mockito.Mockito.doThrow(new IllegalStateException("internal-wrapper",
                new IllegalArgumentException("private-downstream-description")))
                .when(memory).acquireTurn(any(), any(), any());
        var result = adapter(model(List.of()), null, memory).execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(), Map.of("message", "查询进度"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertFalse(result.success());
        assertEquals("SUPERVISOR_EXECUTION_FAILED", result.code());
        assertEquals("trace-1", result.traceId());
        assertFalse(result.toString().contains("private-downstream-description"));
        assertFalse(result.toString().contains("internal-wrapper"));
        assertFalse(result.metadata().containsKey("model"));
    }

    @Test
    void persistsLastStepContinuationAsItsOwnTurn() {
        RuntimeSessionMemoryService memoryService = mock(RuntimeSessionMemoryService.class);
        com.enterprise.ai.runtime.memory.RuntimeSessionMemoryKey memoryKey =
                new com.enterprise.ai.runtime.memory.RuntimeSessionMemoryKey(
                        false, "default", null, "agent-1", "s-resume",
                        null, null, "UNTRUSTED");
        org.mockito.Mockito.doReturn("lease-1").when(memoryService)
                .acquireTurn(any(), any(), any());
        when(memoryService.resolve(any(), any(), any(), any())).thenReturn(memoryKey);
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of()), null, memoryService);
        var continuation = waitingWorkflow(List.of("query_team"), 0, List.of(), List.of());
        RuntimeAgentWorkflowToolSnapshot queryTool = tool("wf-query", "query_team");
        stubWorkflow(queryTool);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.continueAfterWorkflowInteraction(
                continuation,
                Map.of("success", true, "status", "COMPLETED", "code", "OK", "answer", "完成"),
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(queryTool), Map.of(
                        "sessionId", "s-resume", "interactionId", "wfi_1",
                        "uiSubmit", Map.of("action", "confirm")),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), result.code() + " " + result.answer() + " " + result.metadata());
        verify(memoryService).recordTurn(any(), any(), any(),
                org.mockito.ArgumentMatchers.eq("trace-1"),
                org.mockito.ArgumentMatchers.eq("wfi_1"),
                org.mockito.ArgumentMatchers.eq("Interaction response: confirm"),
                org.mockito.ArgumentMatchers.eq("完成"),
                org.mockito.ArgumentMatchers.eq("SUPERVISOR_COMPLETED"),
                org.mockito.ArgumentMatchers.eq(true),
                org.mockito.ArgumentMatchers.eq(false),
                org.mockito.ArgumentMatchers.eq(false),
                org.mockito.ArgumentMatchers.eq("lease-1"));
    }

    @Test
    void activeAgentConsidersDelegationButCanAnswerDirectlyWithoutCreatingAJob() {
        var config = config(false).toBuilder().status("ACTIVE").configJson("""
                {"managedExecutor":{"enabled":true,"executorProvider":"CODEX","autoRouteEnabled":true,
                  "allowedTools":["managed_executor.start"],"sandboxProfile":"ANALYZE_READONLY",
                  "acceptanceProfile":"PROJECT_DEFAULT","maxWallTimeSeconds":600,"approvalTimeoutSeconds":120}}
                """).build();
        var executions = mock(ManagedExecutionService.class);
        var delegation = new ManagedExecutorAgentDelegationService(executions, mock(ManagedArtifactReadService.class),
                new ManagedExecutorProperties(true, true, "demoqa", "ANALYZE_READONLY", "CODEX",
                        10, 14400, 90, 65535, 100, 262144, 1048576), objectMapper);
        AtomicReference<RuntimeModelServiceClient.ModelChatRequest> captured = new AtomicReference<>();
        var adapter = adapter(request -> {
            captured.set(request);
            return new ModelChatResult(200, "success", text("你好！"));
        });
        adapter.setManagedExecutorDelegationService(delegation);
        var result = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config, List.of(), Map.of("message", "你好", "sessionId", "s-auto-direct"),
                null, RuntimeAgentExecutionEventSink.NOOP, RuntimeAgentExecutionCancellation.NOOP,
                WorkflowExecutionIdentity.fromAgent("tenant-a", null, null, "user-a"),
                List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), String.valueOf(result.metadata()));
        assertEquals("AUTO", result.metadata().get("managedExecutorMode"));
        assertEquals(true, result.metadata().get("managedExecutorStartAvailable"));
        assertEquals(0, result.metadata().get("managedExecutorCallCount"));
        String system = captured.get().getMessages().stream().filter(m -> "system".equals(m.getRole()))
                .map(RuntimeModelServiceClient.ModelChatRequest.ChatMessage::getContent).findFirst().orElseThrow();
        assertTrue(system.contains("managed_executor.start"));
        assertTrue(system.contains("ANALYZE_READONLY"));
        assertTrue(system.toLowerCase(java.util.Locale.ROOT).contains("cost"));
        verifyNoInteractions(executions);
    }

    @Test
    void delegatesToManagedExecutorAsAnImmediateAsyncToolAndNeverInvokesGraphSpec() throws Exception {
        RuntimeAgentConfigSnapshot config = config(false).toBuilder()
                .status("ACTIVE")
                .build();
        ManagedExecutorAgentDelegationService delegation = mock(ManagedExecutorAgentDelegationService.class);
        var managedPolicy = new ManagedExecutorAgentDelegationService.DelegationPolicy(
                true,
                false,
                ManagedExecutorAgentDelegationService.TOOL_NAMES,
                "CODEX",
                "ANALYZE_READONLY",
                "codex-reviewed",
                "PROJECT_DEFAULT",
                0,
                900,
                300,
                1);
        when(delegation.resolvePolicy(any(), any())).thenReturn(managedPolicy);
        when(delegation.availableTools(any(), any()))
                .thenReturn(ManagedExecutorAgentDelegationService.TOOL_NAMES);
        when(delegation.invoke(
                org.mockito.ArgumentMatchers.eq(ManagedExecutorAgentDelegationService.START_TOOL),
                any(), any(), any(), any(), any(), any()))
                .thenReturn(Map.of(
                        "schema", "reachai.managed-executor.delegation-card.v1",
                        "kind", "MANAGED_EXECUTION",
                        "executionId", "mex_1",
                        "status", "QUEUED",
                        "async", true,
                        "productionMutationApplied", false));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(
                calls(call("plan-managed", "record_supervisor_plan", Map.of(
                        "summary", "Use the selected managed sandbox",
                        "steps", List.of("Create the asynchronous coding execution"),
                        "workflowToolNames", List.of(ManagedExecutorAgentDelegationService.START_TOOL)))),
                calls(call("start-managed", ManagedExecutorAgentDelegationService.START_TOOL,
                        Map.of("objective", "Inspect the repository and run its governed checks"))),
                calls(call("final-managed", "begin_final_answer", Map.of())),
                text("托管执行 mex_1 已进入队列，当前状态为 QUEUED。"),
                text("托管执行 mex_1 已进入队列，当前状态为 QUEUED。"))));
        adapter.setManagedExecutorDelegationService(delegation);
        WorkflowExecutionIdentity identity = WorkflowExecutionIdentity.fromAgent(
                "tenant-a", 7L, "demoqa", "user-a");

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(),
                        config,
                        List.of(),
                        Map.of(
                                "message", "请用平台托管执行检查这个复杂代码问题",
                                "sessionId", "s-managed",
                                "managedExecutorRequested", true),
                        null,
                        RuntimeAgentExecutionEventSink.NOOP,
                        RuntimeAgentExecutionCancellation.NOOP,
                        identity,
                List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success(), result.code() + " " + result.answer() + " " + result.metadata());
        assertEquals(1, result.metadata().get("managedExecutorCallCount"));
        assertEquals(0, result.metadata().get("workflowCallCount"));
        assertEquals("MANAGED_EXECUTOR", result.metadata().get("decisionMode"));
        assertEquals(true, result.metadata().get("managedExecutorSelected"));
        assertTrue(result.answer().contains("mex_1"));
        verify(delegation).invoke(
                org.mockito.ArgumentMatchers.eq(ManagedExecutorAgentDelegationService.START_TOOL),
                org.mockito.ArgumentMatchers.eq(managedPolicy),
                org.mockito.ArgumentMatchers.eq(config),
                org.mockito.ArgumentMatchers.argThat(value -> value != null
                        && value.projectTrusted() && value.userTrusted()
                        && "demoqa".equals(value.projectCode()) && "user-a".equals(value.userId())),
                any(),
                org.mockito.ArgumentMatchers.eq(Map.of(
                        "objective", "Inspect the repository and run its governed checks")),
                org.mockito.ArgumentMatchers.eq("trace-1"));
        verifyNoInteractions(graphExecutor);
    }

    @Test
    void registersOnlyManagedToolsExposedByTheFailClosedPerRunPolicy() {
        RuntimeAgentConfigSnapshot config = config(false).toBuilder()
                .status("ACTIVE")
                .build();
        ManagedExecutorAgentDelegationService delegation = mock(ManagedExecutorAgentDelegationService.class);
        var managedPolicy = new ManagedExecutorAgentDelegationService.DelegationPolicy(
                true,
                false,
                ManagedExecutorAgentDelegationService.TOOL_NAMES,
                "CODEX",
                "ANALYZE_READONLY",
                null,
                "PROJECT_DEFAULT",
                0,
                900,
                300,
                1);
        when(delegation.resolvePolicy(any(), any())).thenReturn(managedPolicy);
        when(delegation.availableTools(any(), any())).thenReturn(Set.of(
                ManagedExecutorAgentDelegationService.STATUS_TOOL,
                ManagedExecutorAgentDelegationService.READ_RESULT_TOOL));
        AtomicReference<Set<String>> registered = new AtomicReference<>(Set.of());
        RuntimeModelServiceClient modelClient = request -> {
            Set<String> names = new java.util.LinkedHashSet<>();
            if (request.getTools() != null) {
                request.getTools().forEach(tool -> names.add(tool.path("function").path("name").asText()));
            }
            registered.set(Set.copyOf(names));
            return new ModelChatResult(200, "success", text("请先显式选择平台托管执行模式。"));
        };
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(modelClient);
        adapter.setManagedExecutorDelegationService(delegation);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(),
                        config,
                        List.of(),
                        Map.of("message", "分析一下复杂问题", "sessionId", "s-no-auto-route"),
                        null,
                        RuntimeAgentExecutionEventSink.NOOP,
                        RuntimeAgentExecutionCancellation.NOOP,
                        WorkflowExecutionIdentity.fromAgent(
                                "tenant-a", 7L, "demoqa", "user-a"),
                List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(result.success());
        assertFalse(registered.get().contains(ManagedExecutorAgentDelegationService.START_TOOL));
        assertTrue(registered.get().contains(ManagedExecutorAgentDelegationService.STATUS_TOOL));
        assertTrue(registered.get().contains(ManagedExecutorAgentDelegationService.READ_RESULT_TOOL));
        assertEquals(0, result.metadata().get("managedExecutorCallCount"));
        verify(delegation, never()).invoke(any(), any(), any(), any(), any(), any(), any());
    }

    private AgentScopeSupervisorRuntimeAdapter adapter(RuntimeModelServiceClient modelClient) {
        return adapter(modelClient, null);
    }

    private AgentScopeSupervisorRuntimeAdapter adapter(RuntimeModelServiceClient modelClient,
                                                       RuntimeControlCatalogClient controlCatalogClient) {
        return adapter(modelClient, controlCatalogClient, null);
    }

    private AgentScopeSupervisorRuntimeAdapter adapter(RuntimeModelServiceClient modelClient,
                                                       RuntimeControlCatalogClient controlCatalogClient,
                                                       RuntimeSessionMemoryService memoryService) {
        SupervisorExecutionTraceService.TraceHandle handle =
                new SupervisorExecutionTraceService.TraceHandle("trace-1", "span-1", 1L, LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("demoqa", "default", "demoqa", "AGENTSCOPE"));
        when(traceService.begin(any(), any(), any(), any(), any())).thenReturn(handle);
        when(traceService.beginOrResume(any(), any(), any(), any(), any())).thenReturn(handle);
        when(traceService.resume(any())).thenReturn(handle);
        SupervisorToolPolicyService policy = new SupervisorToolPolicyService(
                org.mockito.Mockito.mock(com.enterprise.ai.runtime.runops.RuntimeGuardDecisionWriter.class), approvalService, objectMapper);
        if (memoryService != null) {
            return withRiskGuard(new AgentScopeSupervisorRuntimeAdapter(
                    modelClient,
                    null,
                    controlCatalogClient,
                    new com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionReader(workflowMapper, versionMapper),
                    graphExecutor,
                    mock(com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService.class),
                    memoryService,
                    policy,
                    traceService,
                    objectMapper, null, null,
                new SupervisorMiddlewarePipeline(objectMapper, null),
                new SupervisorWorkspaceToolbox(objectMapper)));
        }
        return withRiskGuard(new AgentScopeSupervisorRuntimeAdapter(
                modelClient,
                null,
                controlCatalogClient,
                new com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionReader(workflowMapper, versionMapper),
                graphExecutor,
                mock(com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService.class),
                RuntimeSessionMemoryService.transientOnly(),
                policy,
                traceService,
                objectMapper, null, null,
            new SupervisorMiddlewarePipeline(objectMapper, null),
            new SupervisorWorkspaceToolbox(objectMapper)));
    }

    private AgentScopeSupervisorRuntimeAdapter adapterWithContextEngineering(
            RuntimeModelServiceClient modelClient,
            RuntimeSessionMemoryService memoryService,
            RuntimeContextEngineeringService contextEngineeringService) {
        SupervisorExecutionTraceService.TraceHandle handle =
                new SupervisorExecutionTraceService.TraceHandle(
                        "trace-1", "span-1", 1L, LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("demoqa", "default", "demoqa", "AGENTSCOPE"));
        when(traceService.begin(any(), any(), any(), any(), any())).thenReturn(handle);
        when(traceService.beginOrResume(any(), any(), any(), any(), any())).thenReturn(handle);
        when(traceService.resume(any())).thenReturn(handle);
        SupervisorToolPolicyService policy = new SupervisorToolPolicyService(
                org.mockito.Mockito.mock(com.enterprise.ai.runtime.runops.RuntimeGuardDecisionWriter.class), mock(SupervisorApprovalInteractionService.class), objectMapper);
        return withRiskGuard(new AgentScopeSupervisorRuntimeAdapter(
                modelClient,
                null,
                null,
                new com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionReader(workflowMapper, versionMapper),
                graphExecutor,
                mock(com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService.class),
                memoryService,
                policy,
                traceService,
                objectMapper,
                contextEngineeringService, null,
            new SupervisorMiddlewarePipeline(objectMapper, null),
            new SupervisorWorkspaceToolbox(objectMapper)));
    }

    private AgentScopeSupervisorRuntimeAdapter withRiskGuard(AgentScopeSupervisorRuntimeAdapter adapter) {
        adapter.setBusinessMethodRiskGuard(mock(SupervisorBusinessMethodRiskGuard.class));
        return adapter;
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void aDraftForAnotherMonthIsReviewedWithoutPublishingOrCallingAgain(boolean corrected) throws Exception {
        var client = mock(RuntimeAssistantCapabilityClient.class);
        var tool = Map.<String,Object>of("name","capacity", "revision","9","riskLevel","READ",
                "sourceKind","CAPABILITY","sourceRef","erp.capacity","inputSchema",
                Map.of("type","object","properties", Map.of("period",Map.of("type","string","format","month"))));
        when(client.search(any())).thenReturn(new RuntimeAssistantCapabilityClient.SearchResult(true, null, 1, List.of(tool)));
        when(client.call(any())).thenReturn(new RuntimeAssistantCapabilityClient.CallResult(true, false,
                Map.of("total", 15), null, null, "run", "trace", "READ", "CAPABILITY", "erp.capacity", Map.of(), List.of()));
        var config = config(false).toBuilder().status("ACTIVE").configJson(pinnedBusinessScope())
                .toolCatalogMode("PROJECT_CAPABILITIES").totalTimeoutMs(30_000).build();
        var actor = WorkflowExecutionIdentity.fromEmbedSession("tenant", 7L, agent().projectCode(), "staff");
        var input = Map.<String,Object>of("message", "2025年3月房间总数是多少？", "sessionId", "s-month", "entryType", "EMBED");
        String full = "2025年3月共有 15 间。";
        String wrong = "2025年2月共有 15 间。";
        var replies = new ArrayList<>(List.of(
                calls(call("search", "find_business_capabilities", Map.of("query", "房间"))),
                calls(call("query", "call_business_capability", Map.of("name", "capacity", "arguments", Map.of("period","2025-03")))),
                calls(call("done", "begin_final_answer", Map.of())),
                text(wrong), text(corrected ? full : wrong)));
        var runtime = adapter(req -> new ModelChatResult(200, "success", replies.remove(0)));
        runtime.setCapabilityToolbox(new SupervisorProjectCapabilityToolbox(client, objectMapper));
        var deltas = new ArrayList<Object>();
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config, List.of(), input,
                null, (event, data) -> { if ("message.delta".equals(event)) deltas.add(data); },
                null, actor, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code() + result.answer());
        assertTrue(replies.isEmpty(), result.answer());
        var modelMeta = (Map<?,?>) result.metadata().get("model");
        assertEquals(true, ((Map<?,?>) modelMeta.get("businessAnswerCheck")).get("monthFilterVerified"));
        if (corrected) assertEquals(full, result.answer());
        else {
            assertTrue(result.answer().contains("未能核实"));
            assertFalse(result.answer().contains("15"));
        }
        assertEquals(List.of(Map.of("text", result.answer())), deltas);
        verify(client).call(any());
        verifyNoInteractions(graphExecutor);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"COMPLETE", "CORRECT", "INCOMPLETE", "UNAVAILABLE", "FORCED"})
    void metricReviewNeverDispatchesAnotherReadOrExposesAnIncompleteDraft(String scenario) throws Exception {
        var client = mock(RuntimeAssistantCapabilityClient.class);
        when(client.search(any())).thenReturn(new RuntimeAssistantCapabilityClient.SearchResult(true, null, 1,
                List.of(Map.of("name", "capacity", "revision", "9", "riskLevel", "READ"))));
        when(client.call(any())).thenReturn(new RuntimeAssistantCapabilityClient.CallResult(true, false,
                Map.of("total", 15, "percentageChange", 25), null, null, null, null,
                        "READ", "CAPABILITY", "capacity", null, List.of()));
        var config = config(false).toBuilder().status("ACTIVE").configJson(pinnedBusinessScope())
                .toolCatalogMode("PROJECT_CAPABILITIES").totalTimeoutMs(30_000).build();
        var actor = WorkflowExecutionIdentity.fromEmbedSession("tenant", 7L, agent().projectCode(), "staff");
        var input = Map.<String,Object>of("message", "请给出总数和同比。", "sessionId", "s-results", "entryType", "EMBED");
        String full = "共有 15 间，同比增加 25%。";
        String partial = "共有 15 间。";
        var replies = new ArrayList<>(List.of(
                calls(call("search", "find_business_capabilities", Map.of("query", "房间"))),
                calls(call("query", "call_business_capability", Map.of("name", "capacity", "arguments", Map.of()))),
                "FORCED".equals(scenario) ? text("internal") : calls(call("done", "begin_final_answer", Map.of())),
                text("COMPLETE".equals(scenario) ? full : partial)));
        if (!"UNAVAILABLE".equals(scenario)) replies.add(text("INCOMPLETE".equals(scenario) ? partial : full));
        var sent = new ArrayList<RuntimeModelServiceClient.ModelChatRequest>();
        var runtime = adapter(req -> {
            sent.add(req);
            if (replies.isEmpty()) throw new IllegalStateException("Unavailable");
            return new ModelChatResult(200, "success", replies.remove(0));
        });
        runtime.setCapabilityToolbox(new SupervisorProjectCapabilityToolbox(client, objectMapper));
        var deltas = new ArrayList<Object>();
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config, List.of(), input,
                null, (event, data) -> { if ("message.delta".equals(event)) deltas.add(data); },
                null, actor, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.success(), result.code() + result.answer());
        assertEquals("COMPLETE".equals(scenario) ? 4 : 5, sent.size(), result.answer() + result.metadata().get("businessAnswerCheck"));
        if ("INCOMPLETE".equals(scenario) || "UNAVAILABLE".equals(scenario)) assertTrue(result.answer().contains("未能完整核实"));
        else assertEquals(full, result.answer());
        assertEquals(List.of(Map.of("text", result.answer())), deltas);
        assertEquals("none", sent.get(sent.size()-1).getToolChoice().textValue());
        assertNull(sent.get(sent.size()-1).getTools());
        assertEquals("COMPLETE".equals(scenario) || "UNAVAILABLE".equals(scenario) ? 8L : 10L, ((Number) result.metadata().get("tokenCost")).longValue());
        verify(client).call(any());
        verifyNoInteractions(graphExecutor);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {1, 2})
    void directCapabilitiesUseTheChosenBusinessValueWithoutAWorkflow(int choiceNumber) throws Exception {
        var client = mock(RuntimeAssistantCapabilityClient.class);
        var toolbox = new SupervisorProjectCapabilityToolbox(client, objectMapper);
        when(client.search(any())).thenReturn(new RuntimeAssistantCapabilityClient.SearchResult(true, null, 2, List.of(
                Map.of("name", "findVenues", "revision", "9", "riskLevel", "READ"),
                Map.of("name", "freeRooms", "revision", "15", "riskLevel", "READ",
                        "inputSchema", Map.of("type", "object", "properties", Map.of("building", Map.of("type", "string")))))));
        when(client.call(any())).thenReturn(new RuntimeAssistantCapabilityClient.CallResult(true, false,
                Map.of("locations", List.of(Map.of("area", "西区", "ref", "space-a"),
                        Map.of("area", "东区", "ref", "space-b"))), null, null, null, null,
                        "READ", "CAPABILITY", "findVenues", null, List.of()))
                .thenReturn(new RuntimeAssistantCapabilityClient.CallResult(true, false,
                        Map.of("available", 7, "internal", "not-for-display"), null, null, null, null,
                        "READ", "CAPABILITY", "freeRooms", null, List.of()));
        var config = config(true).toBuilder().status("ACTIVE").configJson(pinnedBusinessScope()).toolCatalogMode("PROJECT_CAPABILITIES").build();
        var sessions = mock(AgentInputSessionService.class);
        var saved = new java.util.concurrent.atomic.AtomicReference<Map<String, Object>>();
        org.mockito.Mockito.doAnswer(inv -> { saved.set(inv.getArgument(3)); return null; })
                .when(sessions).create(any(), any(), any(), any());
        var actor = WorkflowExecutionIdentity.fromEmbedSession("tenant", 7L, agent().projectCode(), "staff");
        var owner = new AgentInputSessionService.Owner(agent().id(), 7L, "s-rooms", actor, agent().projectId(), agent().projectCode());
        var input = Map.<String, Object>of("message","选个区域查空闲会议室","sessionId","s-rooms","entryType","EMBED");
        var first = adapter(model(List.of(
                calls(call("discover", "find_business_capabilities", Map.of("query","会议室"))),
                calls(call("list", "call_business_capability", Map.of("name","findVenues", "arguments", Map.of()))),
                calls(call("ask", "reachai_ui_ask", Map.of("title","选择区域","itemsPath","/locations",
                        "labelPath","/area","valuePath","/ref","valueKey","building","nextTool","freeRooms"))))));
        first.setCapabilityToolbox(toolbox);
        var waiting = first.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config, List.of(), input,
                null, null, null, actor, List.of(), null, List.of(), List.of(), null, null,
                new AgentUiTurn(sessions, owner, null, null, null, false), null));
        assertEquals("AGENT_INPUT_REQUIRED", waiting.code(), waiting.answer());
        var nodes = objectMapper.valueToTree(waiting.uiRequest()).at("/extension/a2ui/messages/0/createSurface/components");
        assertFalse(nodes.toString().contains("space-"));
        var choice = java.util.stream.StreamSupport.stream(nodes.spliterator(), false)
                .filter(n -> ("choice" + choiceNumber).equals(n.path("id").asText())).findFirst().orElseThrow();
        var query = AgentUiTurn.restore(saved.get(), Map.of("choiceRef", choice.at("/action/event/context/choiceRef").textValue()));
        var second = adapter(model(List.of(
                calls(call("show", "reachai_ui_present", Map.of("title","空闲会议室",
                        "columns",List.of(Map.of("label","间数","path","/available"))))),
                text("7 间"), text("7 间"))));
        second.setCapabilityToolbox(toolbox);
        var done = second.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config, List.of(), input,
                null, null, null, actor, List.of(), null, List.of(), List.of(), null, null,
                new AgentUiTurn(sessions, owner, query, null, null, false), null));
        assertTrue(done.success(), done.code() + " " + done.answer());
        assertTrue(String.valueOf(done.uiRequest()).contains("间数　7"), String.valueOf(done.uiRequest()));
        assertFalse(String.valueOf(done.uiRequest()).contains("not-for-display"));
        var calls = org.mockito.ArgumentCaptor.forClass(RuntimeAssistantCapabilityClient.CallRequest.class);
        org.mockito.Mockito.verify(client, org.mockito.Mockito.times(2)).call(calls.capture());
        assertEquals("findVenues", calls.getAllValues().get(0).toolName());
        assertEquals("freeRooms", calls.getValue().toolName());
        assertEquals("15", calls.getValue().revision());
        assertEquals(Boolean.TRUE, calls.getValue().readOnly());
        assertEquals(Map.of("building", choiceNumber == 1 ? "space-a" : "space-b"), calls.getValue().arguments());
        org.mockito.Mockito.verifyNoInteractions(graphExecutor);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,false", "true,false", "true,true"})
    void a2uiSelectionBindsOneAuthorizedReadAndProjectsItsRealRows(boolean planBothReads, boolean mixedUnits) throws Exception {
        var lookup = tool("wf-routes", "lookup_routes");
        var detail = tool("wf-times", "service_times").toBuilder()
                .inputSchemaOverrideJson("""
                        {"type":"object","properties":{"stopId":{"type":"integer"}}}
                        """).build();
        stubWorkflow(lookup);
        stubWorkflow(detail);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any()))
                .thenReturn(success("{\"routes\":[{\"routeNo\":27,\"stop\":\"北门\"},{\"routeNo\":41,\"stop\":\"东门\"}]}"))
                .thenReturn(success("""
                        {"trips":[{"departure":"08:35","seats":9.0,"unit":"座","internal":"not-visible"},
                                  {"departure":"08:55","seats":3,"unit":"%s"}]}
                        """.formatted(mixedUnits ? "排" : "座")));
        var policy = mock(SupervisorRepeatableReadPolicy.class);
        when(policy.isRepeatable(any(), any())).thenReturn(true);
        var turn = adapter(model(List.of(
                calls(call("plan", "record_supervisor_plan", Map.of("summary", "路线查询",
                        "steps", planBothReads ? List.of("查询路线", "查发车时间") : List.of("查询路线"),
                        "workflowToolNames", planBothReads ? List.of("lookup_routes", "service_times") : List.of("lookup_routes")))),
                calls(call("find", "lookup_routes", Map.of())),
                calls(call("select", "reachai_ui_ask", Map.of("title", "选择站点", "itemsPath", "/routes",
                        "labelPath", "/stop", "valuePath", "/routeNo", "valueKey", "stopId", "nextTool", "service_times"))))));
        turn.setRepeatableReadPolicy(policy);
        var sessions = mock(AgentInputSessionService.class);
        var who = WorkflowExecutionIdentity.fromAgent("default", 7L, agent().projectCode(), "u-1");
        var owner = new AgentInputSessionService.Owner(agent().id(), 7L, "t-route", who, agent().projectId(), agent().projectCode());
        var tools = List.of(lookup, detail);
        Map<String, Object> input = Map.of("message", "选一个站点查发车时间和余座合计", "sessionId", "t-route");
        var saved = new java.util.concurrent.atomic.AtomicReference<Map<String, Object>>();
        org.mockito.Mockito.doAnswer(inv -> {saved.set(inv.getArgument(3)); return null;})
                .when(sessions).create(any(), any(), any(), any());
        var first = turn.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), tools, input,
                null, null, null, who, List.of(), null, List.of(), List.of(), null, null,
                new AgentUiTurn(sessions, owner, null, null, null, false), null));
        assertEquals("AGENT_INPUT_REQUIRED", first.code(), first.answer());
        assertEquals("已提供可选项。", first.answer());
        org.mockito.Mockito.verify(graphExecutor).execute(any(), any(), any(), any(), any(), any());
        var ui = objectMapper.valueToTree(first.uiRequest());
        var items = ui.at("/extension/a2ui/messages/0/createSurface/components");
        assertTrue(items.toString().contains("东门"));
        assertFalse(items.toString().contains("routeNo"));
        var choice = java.util.stream.StreamSupport.stream(items.spliterator(), false)
                .filter(n -> "choice2".equals(n.path("id").asText())).findFirst().orElseThrow();
        var query = AgentUiTurn.restore(saved.get(), Map.of("choiceRef", choice.at("/action/event/context/choiceRef").textValue()));
        assertEquals(Map.of("stopId", 41), query.parameters());
        var resumed = adapter(model(List.of(
                calls(call("show", "reachai_ui_present", Map.of("title", "发车时刻", "itemsPath", "/trips",
                        "sumPath", "/seats", "unitPath", "/unit", "columns", List.of(
                                Map.of("label", "时间", "path", "/departure"),
                                Map.of("label", "余座", "path", "/seats"))))))));
        resumed.setRepeatableReadPolicy(policy);
        var result = resumed.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), tools, input,
                null, null, null, who, List.of(), null, List.of(), List.of(), null, null,
                new AgentUiTurn(sessions, owner, query, null, null, false), null));
        assertTrue(result.success(), result.code() + " " + result.answer());
        assertTrue(String.valueOf(result.uiRequest()).contains("08:35"), String.valueOf(result.uiRequest()));
        assertEquals(1, result.metadata().get("modelRoundCount"), "A verified card ends planning");
        if (mixedUnits) {
            assertFalse(String.valueOf(result.uiRequest()).contains("tableTotal"));
            assertFalse(result.answer().contains("12 座"));
            assertTrue(result.answer().contains("明细"), result.answer());
            assertEquals("MEASURE", result.metadata().get("presentationLimit"));
            assertEquals("PARTIAL", result.metadata().get("businessOutcome"));
        } else {
            assertTrue(String.valueOf(result.uiRequest()).contains("所示合计　12 座"), String.valueOf(result.uiRequest()));
        }
        assertFalse(String.valueOf(result.uiRequest()).contains("not-visible"));
        org.mockito.Mockito.verify(graphExecutor, org.mockito.Mockito.times(2)).execute(any(), any(), any(), any(), any(), any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void a2uiFilteredAggregateCanFinishWithoutShowingUnrelatedRows(boolean attemptedCard) throws Exception {
        var detail = tool("wf-times", "service_times");
        stubWorkflow(detail);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("""
                {"trips":[{"departure":"08:35","seats":9,"unit":"座"},
                          {"departure":"08:55","seats":3,"unit":"座"}]}
                """));
        var policy = mock(SupervisorRepeatableReadPolicy.class);
        when(policy.isRepeatable(any(), any())).thenReturn(true);
        var plan = calls(call("plan", "record_supervisor_plan", Map.of("summary", "查余座",
                "steps", List.of("查余座"), "workflowToolNames", List.of("service_times"))));
        var read = calls(call("read", "service_times", Map.of()));
        var card = calls(call("show", "reachai_ui_present", Map.of("title", "只看早班", "itemsPath", "/trips",
                "matchingRows", 1, "sumPath", "/seats", "unitPath", "/unit", "columns", List.of(
                        Map.of("label", "时间", "path", "/departure"),
                        Map.of("label", "余座", "path", "/seats")))));
        var begin = calls(call("final", "begin_final_answer", Map.of()));
        var answer = text("08:40 前合计 9 座。");
        var turn = adapter(model(attemptedCard ? List.of(plan, read, card, begin, answer)
                : List.of(plan, read, begin, answer)));
        turn.setRepeatableReadPolicy(policy);
        var who = WorkflowExecutionIdentity.fromAgent("default", 7L, agent().projectCode(), "u-1");
        var owner = new AgentInputSessionService.Owner(agent().id(), 7L, "t-subset", who, agent().projectId(), agent().projectCode());
        var result = turn.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(detail),
                Map.of("message", "只看 08:40 前的班次，余座合计多少？", "sessionId", "t-subset"),
                null, (event, data) -> {}, null, who, List.of(), null, List.of(), List.of(), null, null,
                new AgentUiTurn(mock(AgentInputSessionService.class), owner, null, null, null, false), null));
        assertTrue(result.success(), result.code() + " " + result.answer());
        assertTrue(result.answer().contains("9 座"));
        assertNull(result.uiRequest());
        if (attemptedCard) assertEquals("ROW_SCOPE_MISMATCH", result.metadata().get("uiValidation"));
    }

    @Test
    void a2uiSingleTurnPresentationLimitShortCircuitsExtraModelRoundAndPreservesStreamFallback() throws Exception {
        var detail = tool("wf-times", "service_times");
        stubWorkflow(detail);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("""
                {"trips":[{"departure":"08:35","seats":9.0,"unit":"座"},
                          {"departure":"08:55","seats":3,"unit":"排"}]}
                """));
        var policy = mock(SupervisorRepeatableReadPolicy.class);
        when(policy.isRepeatable(any(), any())).thenReturn(true);
        var turn = adapter(model(List.of(
                calls(call("plan", "record_supervisor_plan", Map.of("summary", "查发车时间与余座合计",
                        "steps", List.of("查发车时间"), "workflowToolNames", List.of("service_times")))),
                calls(call("read", "service_times", Map.of())),
                calls(call("show", "reachai_ui_present", Map.of("title", "发车时刻", "itemsPath", "/trips",
                        "sumPath", "/seats", "unitPath", "/unit", "columns", List.of(
                                Map.of("label", "时间", "path", "/departure"),
                                Map.of("label", "余座", "path", "/seats"))))),
                calls(call("final", "begin_final_answer", Map.of())),
                text("余座合计 12 座"))));
        turn.setRepeatableReadPolicy(policy);
        var sessions = mock(AgentInputSessionService.class);
        var who = WorkflowExecutionIdentity.fromAgent("default", 7L, agent().projectCode(), "u-1");
        var owner = new AgentInputSessionService.Owner(agent().id(), 7L, "t-single-limit", who, agent().projectId(), agent().projectCode());
        var events = new ArrayList<String>();
        var result = turn.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(detail),
                Map.of("message", "查发车时间和余座合计", "sessionId", "t-single-limit"),
                null, (event, data) -> events.add(event), null, who, List.of(), null, List.of(), List.of(), null, null,
                new AgentUiTurn(sessions, owner, null, null, null, false), null));
        assertTrue(result.success(), result.code() + " " + result.answer());
        assertEquals(3, result.metadata().get("modelRoundCount"), "PresentationLimit stops before an extra final model round");
        assertEquals("MEASURE", result.metadata().get("presentationLimit"));
        assertEquals("PARTIAL", result.metadata().get("businessOutcome"));
        assertFalse(result.answer().contains("12 座"), result.answer());
        assertTrue(result.answer().contains("明细"), result.answer());
        assertFalse(events.contains("message.delta"), "Adapter leaves single fallback delta to SSE controller");
        assertEquals(false, result.metadata().get("contentStreamed"));
        assertEquals(false, ((Map<?, ?>) result.metadata().get("model")).get("contentStreamed"));
    }

    private static final Map<String, Object> VENUE_LIST = Map.of("venues", List.of(
            Map.of("venueId", 27, "name", "北区会场"), Map.of("venueId", 41, "name", "东区会场")));
    private static final Map<String, Object> SEATS_BY_TIME = Map.of("sessions", List.of(
            Map.of("time", "08:35", "seats", 9, "unit", "座"),
            Map.of("time", "08:55", "seats", 3, "unit", "座")));
    private static final Map<String, Object> VENUE_INPUT = Map.of("type", "object", "additionalProperties", false,
            "properties", Map.of("venueId", Map.of("type", "integer")), "required", List.of("venueId"));
    private static final Map<String, Object> NO_INPUT = Map.of("type", "object",
            "properties", Map.of(), "additionalProperties", false);

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"PLATFORM_MODEL", "CODEX_CLI", "CLAUDE_CODE",
            "DENIED", "ROLE", "CHOICE", "CHART", "PARTIAL", "SOURCE_CHANGED", "FORGED_FIELD", "GAP"})
    void readPlannerSelectsFieldsButCannotSeeOrSupplyObservations(String scenario) throws Exception {
        boolean success = List.of("PLATFORM_MODEL","CODEX_CLI","CLAUDE_CODE").contains(scenario);
        String engineName = success ? scenario : "CODEX_CLI";
        var platform = adapter(model(List.of()));
        var client = mock(RuntimeAssistantCapabilityClient.class);
        platform.setCapabilityToolbox(new SupervisorProjectCapabilityToolbox(client, objectMapper));
        when(client.search(any())).thenReturn(new RuntimeAssistantCapabilityClient.SearchResult(true, null, 1, List.of(
                Map.of("name","monthly_visits","description","月度客流","revision","9","riskLevel","READ",
                        "sourceKind","CAPABILITY","sourceRef","private-source","inputSchema",NO_INPUT))));
        var observations = List.of(Map.of("date","2026-01","value",900123,"extra","secret-row-one"),
                Map.of("date","GAP".equals(scenario) ? "2026-03" : "2026-02","value",900127,"extra","secret-row-two"));
        when(client.call(any())).thenReturn(new RuntimeAssistantCapabilityClient.CallResult(true, false,
                Map.of("items",observations,"total","PARTIAL".equals(scenario) ? 7 : 2),
                null,null,null,null,"READ","CAPABILITY","SOURCE_CHANGED".equals(scenario) ? "other" : "private-source",
                Map.of("semanticRevision",9,"metricTerms",List.of(Map.of("key","visits","unit","人次","measureKind","FLOW",
                                "changeMode","ABSOLUTE","polarity","HIGHER_BETTER")),
                        "fieldSemantics",List.of(Map.of("termKey","visits","path","items[].value","timePath","date",
                                "timeGrain","MONTH","timeScope","PERIOD"))), List.of()));
        var actor = WorkflowExecutionIdentity.fromEmbedSession("tenant", 7L, agent().projectCode(), "staff");
        var owner = new AgentInputSessionService.Owner(agent().id(), 7L, "s-visits", actor, agent().projectId(), agent().projectCode());
        var steps = new java.util.ArrayDeque<ReadPlanner.Reply>();
        steps.add(codexDecision("read", Map.of("name","monthly_visits","arguments",Map.of()), ""));
        steps.add(codexDecision("analyze", Map.of("operation","TREND","current",Map.of("path",
                "FORGED_FIELD".equals(scenario) ? "items[].extra" : "items[].value")), "invented-answer"));
        var engine = new ConfiguredReadAdapter(platform, engineName, "bound", "test", ctx -> (prompt, timeout, cancellation) -> {
            assertFalse(prompt.contains("private-source") || prompt.contains("secret-row") || prompt.contains("90012")
                    || prompt.contains("2026-0") || prompt.contains("_resultRef") || prompt.contains("metrics-1"));
            boolean offer = steps.size() == 1 && (success || "FORGED_FIELD".equals(scenario) || "GAP".equals(scenario));
            assertEquals(offer, prompt.contains("\"analyze\""));
            assertEquals(offer, prompt.contains("items[].value"));
            return steps.remove();
        }, new PlannerGate(PlannerSettings.Limits.defaults()));
        when(traceService.beginOrResume(any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.eq(engineName)))
                .thenReturn(new SupervisorExecutionTraceService.TraceHandle("trace", "span", 7L, LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("demoqa", "default", "demoqa", "AGENTSCOPE")));
        String scope = pinnedBusinessScope();
        if ("DENIED".equals(scenario))
            scope = "{\"middleware\":{\"deniedTools\":[\"analyze_business_metrics\"]}," + scope.substring(1);
        if ("ROLE".equals(scenario))
            scope = "{\"middleware\":{\"allowedToolsByRole\":{\"*\":[\"find_business_capabilities\","
                    + "\"call_business_capability\",\"reachai_ui_present\",\"monthly_visits\"]}}," + scope.substring(1);
        String question = switch (scenario) {
            case "CHOICE" -> "月度客流，让我选择";
            case "CHART" -> "月度客流折线图";
            default -> "分析月度客流趋势";
        };
        var result = engine.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(),
                config(false).toBuilder().status("ACTIVE").configJson(scope).toolCatalogMode("PROJECT_CAPABILITIES").build(),
                List.of(), Map.of("message",question,"sessionId",owner.sessionId()), null,null,null,actor,
                List.of(),null,List.of(),List.of(),null,null,new AgentUiTurn(mock(AgentInputSessionService.class),owner,null, null, null, false), null));
        assertEquals(success, result.success(), result.code() + " " + result.answer());
        assertTrue(steps.isEmpty());
        assertFalse(result.answer().contains("invented-answer") || result.answer().contains("secret-row"));
        if (success) {
            assertTrue(result.answer().contains("算术平均 900125人次"), result.answer());
            assertTrue(result.answer().contains("首尾变化 4人次"), result.answer());
        } else if ("GAP".equals(scenario)) {
            assertEquals("METRIC_ANALYSIS_UNAVAILABLE", result.code());
            assertFalse(result.answer().contains("90012"));
        } else assertEquals("INTERACTIVE_DECISION_REJECTED", result.code());
        verify(client).call(any());
        verifyNoInteractions(graphExecutor);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"ANNUAL","MOM","REUSE","WRONG_SCOPE","UNRELATED","PROJECT",
            "UNDECLARED","APPROVAL","DENIED","CHOICE","ORDINARY","STALE_SOURCE","STALE_SEMANTICS","REFUSED","PARTIAL","RECONFIRM"})
    void readPlannerBindsOnlyAuthorizedMetricCounterparts(String scenario) throws Exception {
        boolean mom = "MOM".equals(scenario);
        boolean reuse = "REUSE".equals(scenario);
        boolean project = "PROJECT".equals(scenario);
        String engineName = mom ? "CLAUDE_CODE" : reuse ? "PLATFORM_MODEL" : "CODEX_CLI";
        var platform = adapter(model(List.of()));
        var client = mock(RuntimeAssistantCapabilityClient.class);
        platform.setCapabilityToolbox(new SupervisorProjectCapabilityToolbox(client, objectMapper));
        var actual = project ? Map.of("termKey","actual-secret","path","items[].value","timePath","month",
                "timeGrain","MONTH","timeScope","PERIOD") : Map.of("termKey","actual-secret","path","value","timeArg","month",
                "timeGrain","MONTH","timeScope",mom || reuse ? "PERIOD" : "CUMULATIVE");
        var target = Map.of("termKey","goal-secret","path","plan",project ? "timePath" : "timeArg",reuse ? "month" : "year",
                "timeGrain",reuse ? "MONTH" : "YEAR","timeScope","PERIOD");
        var actualFields = reuse ? List.of(actual,target) : List.of(actual);
        var goalFields = "UNDECLARED".equals(scenario) ? List.of() : List.of(target);
        var other = Map.of("path","plan","termKey","other-secret","timeArg","year");
        var terms = List.of(Map.of("key","actual-secret","targetTermKey","goal-secret","unit","人次","measureKind","FLOW",
                        "changeMode","RELATIVE_PERCENT","polarity","HIGHER_BETTER"),
                Map.of("key","goal-secret","unit","人次","measureKind","FLOW"));
        when(client.search(any())).thenReturn(new RuntimeAssistantCapabilityClient.SearchResult(true,null,3,List.of(
                metricRead("visits",project ? "year" : "month",actualFields,false),
                metricRead("annual","year",goalFields,"APPROVAL".equals(scenario)),
                metricRead("unrelated","year",List.of(other),false))));
        var first = new RuntimeAssistantCapabilityClient.CallResult(true,false,
                project ? Map.of("items",List.of(Map.of("value",350035,"month","2026-01"),
                        Map.of("value",420042,"month","2026-02")),"total",2)
                        : reuse ? Map.of("value",420042,"plan",1000100) : Map.of("value",420042),null,null,null,null,
                "READ","CAPABILITY","secret-visits",Map.of("semanticRevision",9,"metricTerms",terms,"fieldSemantics",actualFields), List.of());
        var second = new RuntimeAssistantCapabilityClient.CallResult(!List.of("REFUSED","RECONFIRM").contains(scenario),false,
                mom ? Map.of("value",350035) : Map.of("plan",1000100,"year","2026","partial","PARTIAL".equals(scenario)),
                "RECONFIRM".equals(scenario) ? "INPUT_DEFAULT_RECONFIRM" : null,null,null,null,"READ","CAPABILITY",
                mom ? "secret-visits" : "STALE_SOURCE".equals(scenario) ? "other" : "secret-annual",
                Map.of("semanticRevision","STALE_SEMANTICS".equals(scenario) ? 8 : 9,
                        "metricTerms",terms,"fieldSemantics",mom ? actualFields : goalFields), List.of());
        when(client.call(any())).thenReturn(first,second);
        var actor = WorkflowExecutionIdentity.fromEmbedSession("tenant",7L,agent().projectCode(),"staff");
        var owner = new AgentInputSessionService.Owner(agent().id(),7L,"s-pair",actor,agent().projectId(),agent().projectCode());
        var steps = new java.util.ArrayDeque<ReadPlanner.Reply>();
        var params = project ? Map.of("scope","west","year","2026") : Map.of("scope","west","month","2026-02");
        var secondArgs = reuse || project ? params : mom ? Map.of("scope","west","month","2026-01")
                : Map.of("scope","WRONG_SCOPE".equals(scenario) ? "east" : "west","year","2026");
        String secondName = mom || reuse ? "visits" : "UNRELATED".equals(scenario) ? "unrelated" : "annual";
        steps.add(codexDecision("read",Map.of("name","visits","arguments",params),""));
        steps.add(codexDecision("readBaseline",Map.of("operation",mom ? "MOM" : project ? "PROJECT" : "PROGRESS",
                "current",Map.of("path",actual.get("path")), "baseline",Map.of("name",secondName,"path",mom ? "value" : "plan",
                        "arguments",secondArgs)), "fabricated-response"));
        var engine = new ConfiguredReadAdapter(platform,engineName,"bound","test", ctx -> (prompt,timeout,cancellation) -> {
            for (String secret : List.of("secret-","-secret","420042","350035","1000100","_resultRef","metrics-1","metrics-2"))
                assertFalse(prompt.contains(secret), secret);
            assertEquals(steps.size() == 1 && !List.of("CHOICE","ORDINARY","DENIED","APPROVAL","UNDECLARED").contains(scenario),
                    prompt.contains("\"readBaseline\""));
            return steps.remove();
        },new PlannerGate(PlannerSettings.Limits.defaults()));
        when(traceService.beginOrResume(any(),any(),any(),any(),any(),org.mockito.ArgumentMatchers.eq(engineName)))
                .thenReturn(new SupervisorExecutionTraceService.TraceHandle("trace","span",7L,LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("demoqa", "default", "demoqa", "AGENTSCOPE")));
        String question = project ? "根据2026年西区客流预测年底能否达标" : mom ? "2026-02 西区客流环比"
                : "CHOICE".equals(scenario) ? "让我选择年度目标完成率"
                : "ORDINARY".equals(scenario) ? "查西区客流" : "2026-02 西区客流目标完成率";
        String scope = pinnedBusinessScope();
        if ("DENIED".equals(scenario)) scope = "{\"middleware\":{\"deniedTools\":[\"annual\"]}," + scope.substring(1);
        var result = engine.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(),
                config(false).toBuilder().status("ACTIVE").configJson(scope).toolCatalogMode("PROJECT_CAPABILITIES").build(),
                List.of(),Map.of("message",question,"sessionId",owner.sessionId()),null,null,null,actor,List.of(),null,
                List.of(),List.of(),null,null,new AgentUiTurn(mock(AgentInputSessionService.class),owner,null, null, null, false), null));
        boolean success = List.of("ANNUAL","MOM","REUSE","PROJECT").contains(scenario);
        assertEquals(success,result.success(),result.code()+" "+result.answer());
        assertTrue(steps.isEmpty());
        assertFalse(result.answer().contains("fabricated-response"));
        if (success) assertTrue(result.answer().contains(mom ? "环比变化 20%" : project ? "年度目标 1000100人次"
                : "实际占目标 42%"),result.answer());
        else assertFalse(result.answer().contains("420042") || result.answer().contains("1000100"));
        int count = List.of("ANNUAL","MOM","PROJECT","STALE_SOURCE","STALE_SEMANTICS","REFUSED","RECONFIRM","PARTIAL")
                .contains(scenario) ? 2 : 1;
        var calls = org.mockito.ArgumentCaptor.forClass(RuntimeAssistantCapabilityClient.CallRequest.class);
        verify(client,org.mockito.Mockito.times(count)).call(calls.capture());
        if (count == 2) {
            assertEquals(secondName,calls.getValue().toolName());
            assertEquals(secondArgs,calls.getValue().arguments());
            assertEquals("staff",calls.getValue().externalUserId());
            assertEquals(Boolean.TRUE,calls.getValue().readOnly());
            assertEquals("rev-"+secondName,calls.getValue().revision());
        }
        verifyNoInteractions(graphExecutor);
    }

    private Map<String,Object> metricRead(String name, String time, List<?> fields, boolean approval) {
        return Map.of("name",name,"description","客流数据","revision","rev-"+name,"riskLevel","READ",
                "sourceKind","CAPABILITY","sourceRef","secret-"+name,"requiresApproval",approval,
                "semanticCard",Map.of("fieldSemantics",fields),"inputSchema",Map.of("type","object",
                        "additionalProperties",false,"properties",Map.of("scope",Map.of("type","string"),
                                time,Map.of("type","string")),"required",List.of("scope",time)));
    }

    @Test
    void codexRejectsUndiscoveredWritesAndDoesNotSendDefaultsOrResults() throws Exception {
        var platform = adapter(model(List.of()));
        var client = mock(RuntimeAssistantCapabilityClient.class);
        platform.setCapabilityToolbox(new SupervisorProjectCapabilityToolbox(client, objectMapper));
        when(client.search(any())).thenReturn(new RuntimeAssistantCapabilityClient.SearchResult(true, null, 2, List.of(
                Map.of("name", "list_venues", "description", "可见会场", "revision", "9", "riskLevel", "READ",
                        "inputSchema", Map.of("type", "object", "properties", Map.of("area", Map.of(
                                "type", "string", "example", "private-example", "default", "private-default")))),
                Map.of("name", "remove_venue", "description", "hidden-write", "revision", "15", "riskLevel", "WRITE"))));
        var actor = WorkflowExecutionIdentity.fromEmbedSession("tenant", 7L, agent().projectCode(), "staff");
        var owner = new AgentInputSessionService.Owner(agent().id(), 7L, "s-venues", actor, agent().projectId(), agent().projectCode());
        var steps = new java.util.ArrayDeque<ReadPlanner.Reply>();
        steps.add(codexDecision("read", Map.of("name", "remove_venue", "arguments", Map.of()), ""));
        var engine = new ConfiguredReadAdapter(platform, "CODEX_CLI", "bound", "test", ctx -> (prompt, timeout, cancellation) -> {
            assertFalse(prompt.contains("private-default") || prompt.contains("private-example")
                    || prompt.contains("remove_venue") || prompt.contains("hidden-write"));
            if (steps.size() == 1) assertTrue(prompt.contains("list_venues"));
            return steps.remove();
        }, new PlannerGate(PlannerSettings.Limits.defaults()));
        when(traceService.beginOrResume(any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.eq("CODEX_CLI")))
                .thenReturn(new SupervisorExecutionTraceService.TraceHandle("trace", "span", 7L, LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("demoqa", "default", "demoqa", "AGENTSCOPE")));
        var result = engine.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(),
                config(false).toBuilder().status("ACTIVE").configJson(pinnedBusinessScope()).toolCatalogMode("PROJECT_CAPABILITIES").build(), List.of(),
                Map.of("message", "查看会场", "sessionId", owner.sessionId()), null, null, null,
                actor, List.of(), null, List.of(), List.of(), null, null,
                new AgentUiTurn(mock(AgentInputSessionService.class), owner, null, null, null, false), null));
        assertFalse(result.success());
        assertEquals("INTERACTIVE_DECISION_REJECTED", result.code());
        assertTrue(steps.isEmpty());
        verify(client, never()).call(any());
        verifyNoInteractions(graphExecutor);
    }

    @Test
    void codexSearchesAndResumesOnlyTheChosenReadCapability() throws Exception {
        verifyReadPlannerSelections("CODEX_CLI");
    }

    @Test
    void platformModelConsultsDefaultsOnFirstReadOnly() throws Exception {
        verifyReadPlannerSelections("PLATFORM_MODEL");
    }

    private void verifyReadPlannerSelections(String engine) throws Exception {
        var platform = adapter(model(List.of()));
        var client = mock(RuntimeAssistantCapabilityClient.class);
        platform.setCapabilityToolbox(new SupervisorProjectCapabilityToolbox(client, objectMapper));
        when(client.search(any())).thenReturn(new RuntimeAssistantCapabilityClient.SearchResult(true, null, 2, List.of(
                Map.of("name", "list_venues", "description", "列出全部会场名称和编号", "revision", "9",
                        "riskLevel", "READ", "inputSchema", NO_INPUT),
                Map.of("name", "query_venue_seats", "description", "按会场编号查询各时段余座", "revision", "15",
                        "riskLevel", "READ", "inputSchema", VENUE_INPUT))));
        when(client.call(any()))
                .thenReturn(new RuntimeAssistantCapabilityClient.CallResult(true, false, VENUE_LIST,
                        null, null, null, null, "READ", null, null, null, List.of("范围")))
                .thenReturn(new RuntimeAssistantCapabilityClient.CallResult(true, false, SEATS_BY_TIME,
                        null, null, null, null, "READ", null, null, null, List.of()));

        runPlannerSelection(platform, List.of(), "15", engine, PlannerCase.SELECTION);

        var search = org.mockito.ArgumentCaptor.forClass(RuntimeAssistantCapabilityClient.SearchRequest.class);
        verify(client).search(search.capture());
        assertEquals(Boolean.TRUE, search.getValue().readOnly());
        assertEquals("staff", search.getValue().externalUserId());
        var reads = org.mockito.ArgumentCaptor.forClass(RuntimeAssistantCapabilityClient.CallRequest.class);
        verify(client, org.mockito.Mockito.times(2)).call(reads.capture());
        assertEquals(List.of("list_venues", "query_venue_seats"),
                reads.getAllValues().stream().map(RuntimeAssistantCapabilityClient.CallRequest::toolName).toList());
        assertEquals(List.of("9", "15"),
                reads.getAllValues().stream().map(RuntimeAssistantCapabilityClient.CallRequest::revision).toList());
        for (var read : reads.getAllValues()) {
            assertEquals(Boolean.TRUE, read.readOnly());
            assertEquals("staff", read.externalUserId());
        }
        assertEquals(Map.of(), reads.getAllValues().get(0).arguments());
        var options = reads.getAllValues().get(0).inputDefaults();
        assertEquals(1, options.version());
        assertTrue(options.memoryRead());
        assertEquals("EMBED_SESSION", options.identitySource());
        assertEquals("s-venues", options.sessionId());
        assertEquals(agent().id(), options.agentId());
        assertFalse(options.turnId().isBlank());
        assertNull(reads.getValue().inputDefaults());
        assertEquals(Map.of("venueId", 41), reads.getValue().arguments());
        verifyNoInteractions(graphExecutor);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"PLATFORM_MODEL", "CODEX_CLI"})
    void failedMemoryContextStopsTheInitialReadOnMissingScope(String engine) throws Exception {
        var platform = adapter(model(List.of()));
        var client = mock(RuntimeAssistantCapabilityClient.class);
        platform.setCapabilityToolbox(new SupervisorProjectCapabilityToolbox(client, objectMapper));
        when(client.search(any())).thenReturn(new RuntimeAssistantCapabilityClient.SearchResult(true, null, 1, List.of(
                Map.of("name", "list_venues", "description", "列出会场", "revision", "9", "riskLevel", "READ",
                        "inputSchema", NO_INPUT))));
        when(client.call(any())).thenReturn(new RuntimeAssistantCapabilityClient.CallResult(false, false, Map.of(),
                "INPUT_DEFAULT_RECONFIRM", "untrusted details", null, null, "READ", null, null, null, List.of()));
        runPlannerSelection(platform, List.of(), "9", engine, PlannerCase.UNAVAILABLE);
        var reads = org.mockito.ArgumentCaptor.forClass(RuntimeAssistantCapabilityClient.CallRequest.class);
        verify(client).call(reads.capture());
        var read = reads.getValue();
        assertEquals("9", read.revision());
        assertEquals(Boolean.TRUE, read.readOnly());
        assertEquals(2, read.inputDefaults().version());
        assertFalse(read.inputDefaults().memoryRead());
        verifyNoInteractions(graphExecutor);
    }

    @Test
    void codexResumesThePinnedWorkflowWithoutRepeatingTheLookup() throws Exception {
        var platform = adapter(model(List.of()));
        var list = tool("wf-venues", "list_venues").toBuilder().descriptionOverride("列出全部会场名称和编号")
                .inputSchemaOverrideJson(objectMapper.writeValueAsString(NO_INPUT)).build();
        var detail = tool("wf-seats", "query_venue_seats").toBuilder().descriptionOverride("按会场编号查询各时段余座")
                .inputSchemaOverrideJson(objectMapper.writeValueAsString(VENUE_INPUT)).build();
        stubWorkflow(list);
        stubWorkflow(detail);
        var policy = mock(SupervisorRepeatableReadPolicy.class);
        when(policy.isRepeatable(any(), any())).thenReturn(true);
        platform.setRepeatableReadPolicy(policy);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any()))
                .thenReturn(success(objectMapper.writeValueAsString(VENUE_LIST)))
                .thenReturn(success(objectMapper.writeValueAsString(SEATS_BY_TIME)));

        runPlannerSelection(platform, List.of(list, detail), String.valueOf(detail.getWorkflowVersionId()), "CODEX_CLI", PlannerCase.SELECTION);

        var inputs = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(graphExecutor, org.mockito.Mockito.times(2)).execute(any(), inputs.capture(), any(), any(), any(), any());
        assertEquals(Map.of(), inputs.getAllValues().get(0).get("params"));
        assertEquals(Map.of("venueId", 41), inputs.getValue().get("params"));
        assertEquals(7L, inputs.getValue().get("agentConfigVersionId"));
    }

    // Optional CLI acceptance sends only synthetic data. Business systems stay mocked in both modes.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "PLATFORM_MODEL,SINGLE_OBJECT", "CODEX_CLI,SINGLE_OBJECT",
            "PLATFORM_MODEL,SINGLE_REPAIR", "CODEX_CLI,SINGLE_REPEAT",
            "PLATFORM_MODEL,SINGLE_REREAD", "CODEX_CLI,SINGLE_FIELDS"})
    void oneSdkRowAllowsOneUiRepairOrRealInputButNeverRepeatsTheRead(String engine, PlannerCase scenario) throws Exception {
        var platform = adapter(model(List.of()));
        var client = mock(RuntimeAssistantCapabilityClient.class);
        platform.setCapabilityToolbox(new SupervisorProjectCapabilityToolbox(client, objectMapper));
        when(client.search(any())).thenReturn(new RuntimeAssistantCapabilityClient.SearchResult(true, null, 2, List.of(
                Map.of("name", "list_venues", "description", "统计会场范围和数量", "revision", "9", "riskLevel", "READ",
                        "inputSchema", NO_INPUT),
                Map.of("name", "query_venue_seats", "description", "按编号查询余座", "revision", "15", "riskLevel", "READ",
                        "inputSchema", VENUE_INPUT))));
        when(client.call(any())).thenReturn(new RuntimeAssistantCapabilityClient.CallResult(true, false,
                Map.of("data", Map.of("scope", "仅东区开放场地", "total", 73129, "secret", "private-marker")),
                null, null, null, null, "READ", null, null, null, List.of("区域")));
        runPlannerSelection(platform, List.of(), "9", engine, scenario);
        var reads = org.mockito.ArgumentCaptor.forClass(RuntimeAssistantCapabilityClient.CallRequest.class);
        verify(client).call(reads.capture());
        assertEquals(Boolean.TRUE, reads.getValue().readOnly());
        assertEquals("9", reads.getValue().revision());
        assertTrue(reads.getValue().arguments().isEmpty());
        verifyNoInteractions(graphExecutor);
    }

    private enum PlannerCase { SELECTION, UNAVAILABLE, SINGLE_OBJECT, SINGLE_REPAIR, SINGLE_REPEAT, SINGLE_REREAD, SINGLE_FIELDS }

    private void runPlannerSelection(AgentScopeSupervisorRuntimeAdapter platform,
                                     List<RuntimeAgentWorkflowToolSnapshot> tools, String revision,
                                     String selectedEngine, PlannerCase scenario) throws Exception {
        boolean unavailable = scenario == PlannerCase.UNAVAILABLE;
        boolean single = scenario != PlannerCase.SELECTION && !unavailable;
        boolean repair = single && scenario != PlannerCase.SINGLE_OBJECT && scenario != PlannerCase.SINGLE_FIELDS;
        boolean direct = tools.isEmpty();
        var steps = new java.util.ArrayDeque<ReadPlanner.Reply>();
        var read = codexDecision("read", Map.of("name", "list_venues", "arguments", Map.of()), "");
        steps.add(read);
        if (repair) {
            var invalidChoice = codexDecision("ask", Map.of("title", "选择会场", "itemsPath", "/data",
                    "labelPath", "/scope", "valuePath", "/total", "valueKey", "venueId", "nextTool", "query_venue_seats"), "");
            steps.add(invalidChoice);
            if (scenario == PlannerCase.SINGLE_REPEAT) steps.add(invalidChoice);
            if (scenario == PlannerCase.SINGLE_REREAD) steps.add(read);
        }
        if (scenario == PlannerCase.SINGLE_FIELDS) steps.add(codexDecision("ask", Map.of("title", "请输入会场编号",
                "nextTool", "query_venue_seats", "fields", List.of(Map.of("label", "编号", "type", "integer", "key", "venueId"))), ""));
        if (single) steps.add(codexDecision("present", Map.of("title", "会场统计", "itemsPath", "/data", "columns",
                List.of(Map.of("label", "范围", "path", "/scope"), Map.of("label", "数量", "path", "/total"))), ""));
        steps.add(codexDecision("ask", Map.of("title", "选择会场", "itemsPath", "/venues",
                "labelPath", "/name", "valuePath", "/venueId", "valueKey", "venueId", "nextTool", "query_venue_seats"), ""));
        steps.add(codexDecision("present", Map.of("title", "分时余座", "itemsPath", "/sessions",
                "chart", "bar", "labelPath", "/time", "valuePath", "/seats", "sumPath", "/seats", "unitPath", "/unit",
                "columns", List.of(Map.of("label", "时间", "path", "/time"), Map.of("label", "余座", "path", "/seats"))),
                "两个时段合计 12 座。"));
        boolean smoke = scenario == PlannerCase.SELECTION && "CODEX_CLI".equals(selectedEngine) && Boolean.getBoolean("reachai.codex.a2ui.smoke");
        var transport = System.getProperty("reachai.codex.transport", "app-server");
        ReadPlanner factory = smoke ? new CodexReadPlannerProvider(objectMapper).create(Map.of(
                "executable", System.getProperty("reachai.codex.executable"), "home", System.getProperty("reachai.codex.home"),
                "model", System.getProperty("reachai.codex.model", ""), "transport", transport,
                "allow-unknown-config", System.getProperty("reachai.codex.allowUnknownConfig", "false")))
                : ctx -> (prompt, timeout, cancellation) -> steps.remove();
        var starts = new java.util.concurrent.atomic.AtomicInteger();
        ReadPlanner planner = ctx -> new ReadPlanner.Session() {
            private final ReadPlanner.Session delegate = factory.open(ctx);
            @Override public boolean incremental() { return delegate.incremental(); }
            @Override public int processStarts() { return delegate.processStarts(); }
            @Override public void close() {
                starts.addAndGet(processStarts());
                delegate.close();
            }
            @Override public ReadPlanner.Reply decide(String prompt, java.time.Duration timeout,
                    com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation cancellation) {
                assertFalse(prompt.contains("北区会场") || prompt.contains("东区会场") || prompt.contains("08:35"));
                if (single) assertFalse(prompt.contains("仅东区开放场地") || prompt.contains("73129") || prompt.contains("private-marker"));
                if (single && prompt.contains("\"lastRead\":\"list_venues\"")) {
                    assertTrue(prompt.contains("2–12 candidate rows"));
                    assertTrue(prompt.contains("Never sum an aggregate again"));
                    assertTrue(prompt.contains("Only one row is available. Prefer present"));
                    if (prompt.contains("\"correction\"")) {
                        assertTrue(prompt.contains("ROW_LIMIT. Only one row"));
                        assertTrue(prompt.contains("\"allowedActions\":[\"ask\",\"present\"]"));
                    }
                }
                if (!single) assertFalse(prompt.contains("\"rowGuidance\""));
                assertFalse(prompt.contains("PERSONAL_NOTE") || prompt.contains("reachai_memory_")
                        || prompt.contains("inputDefaults") || prompt.contains("memoryRead"));
                var reply = delegate.decide(prompt, timeout, cancellation);
                if (smoke) {
                    assertTrue(reply.inputTokens() > 0 && reply.outputTokens() > 0);
                    System.out.printf("Codex %s action=%s input=%d output=%d cached=%d promptBytes=%d%n", direct ? "direct" : "workflow",
                            ReadPlannerProtocol.parse(reply).action(), reply.inputTokens(), reply.outputTokens(),
                            reply.cachedInputTokens(), prompt.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
                }
                return reply;
            }
        };
        var provider = new ReadPlanner.Provider() {
            public String type() { return "test"; }
            public String engine() { return selectedEngine; }
            public ReadPlanner create(Map<String,String> options) { return planner; }
        };
        var preset = new PlannerSettings.Profile("test", "测试方案", List.of(agent().projectCode() + "/" + agent().keySlug()),
                false, Map.of(), PlannerSettings.Limits.defaults());
        var routes = new InteractiveSupervisorRoutes(platform, objectMapper, List.of(provider),
                new PlannerSettings(Map.of("test-plan", preset)));
        var scope = new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope(
                agent().projectCode(), "tenant", agent().projectCode(), selectedEngine);
        when(traceService.beginOrResume(any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.eq(selectedEngine)))
                .thenReturn(new SupervisorExecutionTraceService.TraceHandle("trace-codex", "span-1", 1L, LocalDateTime.now(), scope));
        var snapshot = config(false).toBuilder().totalTimeoutMs(180_000)
                .personalMemoryRead(direct).personalMemoryWrite("EXPLICIT")
                .status("ACTIVE").configJson(direct ? pinnedBusinessScope() : "{\"interactivePlanner\":\"test-plan\"}")
                .toolCatalogMode(direct ? "PROJECT_CAPABILITIES" : "ALLOW_LIST").build();
        var actor = WorkflowExecutionIdentity.fromEmbedSession("tenant", 7L, agent().projectCode(), "staff");
        var owner = new AgentInputSessionService.Owner(agent().id(), snapshot.getId(), "s-venues", actor,
                agent().projectId(), agent().projectCode());
        try (var db = new RuntimeQueryTestDatabase(List.of("runtime_interaction_session", "runtime_interaction_event"),
                RuntimeInteractionSessionMapper.class, RuntimeInteractionEventMapper.class)) {
            var rows = db.mapper(RuntimeInteractionSessionMapper.class);
            var records = new RuntimeWorkflowInteractionSessionService(rows, db.mapper(RuntimeInteractionEventMapper.class), objectMapper);
            var sessions = new AgentInputSessionService(rows, records, mock(RuntimeInteractionExpiryProcessor.class),
                    new DataSourceTransactionManager(db.jdbc().getDataSource()), 210);
            var resolver = mock(RuntimeAgentExecutionContextResolver.class);
            var view = new RuntimeAgentExecutionView(agent().id(), agent().projectId(), agent().projectCode(),
                    agent().keySlug(), "场地助手", null, "PROJECT", null, true, snapshot.getId(), null, null, "STUDIO");
            when(resolver.resolve(agent().keySlug())).thenReturn(java.util.Optional.of(
                    new RuntimeAgentExecutionContext(view, snapshot, tools, List.of(), List.of(), List.of(), null)));
            var service = new RuntimeAgentExecutionService(resolver, platform, null, null, null,
                    mock(com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService.class));
            service.setAgentInputs(sessions);
            service.setAgentInputTrace(traceService);
            service.setInteractiveRoutes(routes);
            var memory = mock(RuntimePersonalMemoryClient.class);
            if (unavailable) {
                when(memory.execute(any())).thenThrow(new IllegalStateException("timeout"));
            } else if (direct) {
                when(memory.execute(any())).thenReturn(new RuntimePersonalMemoryClient.ToolResponse(true,
                        "CONTEXT", null, null, null, null, null, null, null, List.of(), false, null,
                        Map.of("schema", "reachai-personal-memory-context-v1", "memories", List.of(
                                Map.of("id", 4, "type", "NOTE", "content", "PERSONAL_NOTE"))), true, true, null, null));
            }
            service.setMemoryAccess(new RuntimeMemoryAccess(memory, objectMapper));
            Map<String, Object> input = Map.of("sessionId", owner.sessionId(), "entryType", "EMBED",
                    "agentId", agent().keySlug(), AgentUiTurn.KEY, AgentUiTurn.Capability.BASIC_V1,
                    "message", scenario == PlannerCase.SINGLE_FIELDS ? "查询会场统计后让我填写编号查余座。"
                            : single ? "查询会场统计并展示范围和数量。" : "请先列出会场名称让我点选一个，选好后展示该会场各时段的余座，用柱状图比较各时段并显示余座合计。");
            var waiting = service.execute(input, false, null, null, actor);
            var meta = objectMapper.valueToTree(waiting.get("metadata"));
            assertEquals(selectedEngine, meta.path("runtimeType").asText());
            if (single) {
                assertEquals(repair ? 3 : 2, meta.at("/model/usage/requests").asInt(), waiting.toString());
                assertEquals(repair ? 1 : 0, meta.at("/model/usage/corrections").asInt());
                if (repair) assertEquals("ROW_LIMIT", meta.get("uiValidation").asText());
                if (scenario == PlannerCase.SINGLE_REPEAT || scenario == PlannerCase.SINGLE_REREAD) {
                    assertEquals(false, waiting.get("success"));
                    assertEquals(scenario == PlannerCase.SINGLE_REPEAT ? "INTERACTIVE_PRESENTATION_INCOMPLETE"
                            : "INTERACTIVE_DECISION_REJECTED", meta.path("code").asText());
                    assertFalse(waiting.toString().contains("73129"));
                    return;
                }
                if (scenario == PlannerCase.SINGLE_FIELDS) {
                    assertEquals("AGENT_INPUT_REQUIRED", meta.path("code").asText());
                    assertTrue(waiting.get("uiRequest").toString().contains("TextField"));
                    return;
                }
                assertEquals(true, waiting.get("success"), waiting.toString());
                assertEquals("SUPERVISOR_COMPLETED", meta.path("code").asText());
                assertEquals("APPLIED", meta.at("/personalMemoryActions/0/action").asText());
                assertTrue(waiting.get("answer").toString().contains("仅东区开放场地"));
                assertTrue(waiting.get("answer").toString().contains("73129"));
                assertFalse(waiting.toString().contains("private-marker"));
                return;
            }
            if (unavailable) {
                assertEquals(true, waiting.get("success"), "Embed must receive the clarification");
                assertEquals("REFUSED", meta.path("businessOutcome").asText());
                assertEquals("INPUT_DEFAULT_RECONFIRM", meta.path("code").asText(), waiting.toString());
                assertTrue(waiting.get("answer").toString().contains("尚未查询"));
                assertFalse(waiting.get("answer").toString().contains("untrusted details"));
                assertFalse(meta.has("personalMemoryActions"));
                return;
            }
            assertEquals("AGENT_INPUT_REQUIRED", meta.path("code").asText(), waiting.toString());
            if (direct) assertEquals("APPLIED", meta.at("/personalMemoryActions/0/action").asText());
            assertFalse(meta.has("agentScopeVersion"));
            var surface = objectMapper.valueToTree(waiting.get("uiRequest")).at("/extension/a2ui/messages/0/createSurface");
            var nodes = surface.path("components");
            assertTrue(nodes.toString().contains("北区会场") && nodes.toString().contains("东区会场"));
            var choice = java.util.stream.StreamSupport.stream(nodes.spliterator(), false)
                    .filter(n -> "choice2".equals(n.path("id").asText())).findFirst().orElseThrow();
            String id = surface.path("surfaceId").textValue();
            var saved = objectMapper.readTree(rows.selectById(id).getContinuationJson()).path("state");
            assertEquals(selectedEngine, saved.path("engine").textValue());
            assertEquals(64, saved.path("plannerBinding").asText().length());
            assertEquals(meta.at("/model/usage/requests").asInt(), saved.at("/plannerUsage/requests").intValue());
            if (!smoke) assertEquals(2, saved.at("/plannerUsage/requests").intValue());
            assertEquals(direct ? "CAPABILITY" : "WORKFLOW", saved.path("kind").textValue());
            assertEquals("query_venue_seats", saved.path("name").textValue());
            assertEquals(revision, saved.path("revision").textValue());
            assertEquals(direct ? 0 : 1, saved.path("workflowCalls").intValue());
            assertFalse(sessions.activeUiRequest(owner, id).isEmpty());
            var action = Map.of("name", "submit", "surfaceId", id, "sourceComponentId", "choice2",
                    "timestamp", java.time.Instant.now().toString(),
                    "context", Map.of("choiceRef", choice.at("/action/event/context/choiceRef").textValue()));
            var submit = new LinkedHashMap<>(input);
            submit.put("interactionId", id);
            submit.put("idempotencyKey", "selected");
            submit.put("runtimeType", "AGENTSCOPE");
            submit.put("arguments", Map.of("venueId", 99));
            submit.put("uiSubmit", Map.of("action", "submit",
                    "values", Map.of("a2ui", Map.of("version", "1.0", "action", action))));
            var result = service.execute(submit, false, null, null, actor);
            assertEquals(true, result.get("success"), result.toString());
            assertEquals("COMPLETED", rows.selectById(id).getStatus());
            assertEquals(meta.get("traceId"), objectMapper.valueToTree(result).at("/metadata/traceId"));
            // HTTP uses JSON numbers, while the database reader can rehydrate a small Long as Integer.
            var replay = service.execute(submit, false, null, null, actor);
            assertEquals(objectMapper.readTree(objectMapper.writeValueAsBytes(result)),
                    objectMapper.readTree(objectMapper.writeValueAsBytes(replay)));
            assertEquals(selectedEngine, objectMapper.valueToTree(replay).at("/metadata/runtimeType").asText());
            if (direct) {
                verify(memory).execute(org.mockito.ArgumentMatchers.argThat(req -> "CONTEXT".equals(req.operation())
                        && "permissions".equals(req.scope()) && !req.allowWrite() && req.userMessage() == null));
                assertFalse(objectMapper.valueToTree(replay).path("metadata").has("personalMemoryActions"));
            }
            var traces = org.mockito.ArgumentCaptor.forClass(Map.class);
            verify(traceService, org.mockito.Mockito.times(2)).finish(any(), any(Boolean.class), any(), any(), traces.capture(), any());
            var finalMeta = objectMapper.valueToTree(traces.getValue());
            var usage = finalMeta.at("/model/usage");
            assertEquals(2, usage.path("phases").intValue());
            assertEquals(starts.get(), usage.path("processStarts").intValue());
            assertEquals("test-plan", finalMeta.at("/model/plannerProfile").asText());
            assertEquals(usage.path("inputTokens").intValue() + usage.path("outputTokens").intValue(),
                    com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService.resolveTokenCost(traces.getValue()));
            if (!smoke) {
                assertEquals(3, usage.path("requests").intValue());
                assertEquals(36L, usage.path("inputTokens").longValue());
            } else {
                System.out.printf("Codex %s usage=%s%n", direct ? "direct" : "workflow", usage);
            }
            assertTrue(result.get("answer").toString().contains("12 座"));
            var display = objectMapper.valueToTree(result.get("uiRequest")).path("extension");
            assertEquals("bar", display.at("/resultView/type").textValue());
            assertEquals(id, display.at("/surfaceDelta/surfaceId").textValue());
            var output = display.at("/a2ui/messages/0/createSurface");
            var data = output.path("dataModel");
            int label = display.at("/resultView/labelIndex").intValue();
            int value = display.at("/resultView/valueIndex").intValue();
            assertEquals("08:35", data.path("cell0_" + label).textValue());
            assertEquals("9", data.path("cell0_" + value).textValue());
            assertEquals("08:55", data.path("cell1_" + label).textValue());
            assertEquals("3", data.path("cell1_" + value).textValue());
            assertTrue(java.util.stream.StreamSupport.stream(output.path("components").spliterator(), false)
                    .anyMatch(n -> "tableTotal".equals(n.path("id").asText()) && n.path("text").asText().contains("12 座")));
            if (!smoke) assertTrue(steps.isEmpty());
            if (smoke) {
                System.out.printf("Codex %s processes=%d transport=%s%n", direct ? "direct" : "workflow", starts.get(), transport);
                if ("app-server".equals(transport)) assertEquals(2, starts.get());
                var evidence = Map.of("choice", waiting.get("uiRequest"), "display", result.get("uiRequest"));
                objectMapper.writeValue(Path.of("target", direct ? "codex-direct.json" : "codex-workflow.json").toFile(), evidence);
            }
        }
    }

    private ReadPlanner.Reply codexDecision(String action, Map<String, Object> arguments, String answer) throws Exception {
        return new ReadPlanner.Reply(objectMapper.writeValueAsString(Map.of("action", action,
                "arguments", objectMapper.writeValueAsString(arguments), "answer", answer)), 12L, 4L);
    }

    private RuntimeModelServiceClient model(List<ModelChatData> responses) {
        AtomicInteger index = new AtomicInteger();
        return request -> {
            int responseIndex = index.getAndIncrement();
            if (responseIndex >= responses.size()) throw new IllegalStateException("Unexpected model call");
            return new ModelChatResult(200, "success", responses.get(responseIndex));
        };
    }

    private ModelChatData text(String content) {
        return new ModelChatData(content, "test", "test", new ModelUsage(1, 1, 2),
                null, null, "stop");
    }

    @SafeVarargs
    private final ModelChatData calls(Map<String, Object>... calls) {
        return new ModelChatData(null, "test", "test", new ModelUsage(1, 1, 2),
                null, objectMapper.valueToTree(List.of(calls)), "tool_calls");
    }

    private Map<String, Object> call(String id, String name, Map<String, Object> args) throws Exception {
        return Map.of(
                "id", id,
                "type", "function",
                "function", Map.of("name", name, "arguments", objectMapper.writeValueAsString(args)));
    }

    private static String pinnedBusinessScope() {
        return """
                {"interactivePlanner":"test-plan","businessDiscovery":{"scope":{"projectCode":"demoqa","mode":"ALL",
                    "pins":{"CAPABILITY:demoqa:venues":["%s"]}}}}
                """.formatted("a".repeat(64));
    }


    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void strictWorkflowIsTerminalIncludingFailure(boolean success) throws Exception {
        var tool = tool("wf-team","query_team");
        stubWorkflow(tool);
        var config = config(false).toBuilder().configJson("""
                {"workflowPolicies":{"wf-team":{"mode":"STRICT","routing":"REQUIRED"}}}
                """).build();
        when(graphExecutor.execute(any(),any(),any(),any(),any(), any())).thenReturn(
                new RuntimeGraphSpecExecutionResult(success, success ? "OK" : "UPSTREAM_FAILED",
                        "原始业务回执", "receipt", "ANSWER", List.of(), Map.of()));
        var adapter = adapter(model(List.of(
                calls(call("plan","record_supervisor_plan",Map.of("summary","查询","steps",List.of("查询"),"workflowToolNames",List.of("query_team")))),
                calls(call("run","query_team",Map.of())), text("不应改写"))));
        var result = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(),config,List.of(tool),
                Map.of("message","查询班组","sessionId","s-strict","projectCode","demoqa"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertEquals("原始业务回执",result.answer(),String.valueOf(result.metadata()));
        assertEquals(success,result.success());
        assertEquals(success ? "OK" : "UPSTREAM_FAILED",result.code());
        assertEquals("STRICT",((Map<?,?>)((List<?>)result.metadata().get("sopRuns")).get(0)).get("mode"));
        verify(graphExecutor).execute(any(),any(),any(),any(),any(), any());
    }

    @Test
    void supervisedWorkflowRetainsPartialEvidenceAndDoesNotDispatchAgain() throws Exception {
        var tool = tool("wf-team","query_team");
        stubWorkflow(tool);
        var config = config(false).toBuilder().configJson("""
                {"workflowPolicies":{"wf-team":{"mode":"SUPERVISED"}}}
                """).build();
        when(graphExecutor.execute(any(),any(),any(),any(),any(), any())).thenReturn(
                new RuntimeGraphSpecExecutionResult(true,"OK","9 个班组","receipt","ANSWER", List.of(),
                        Map.of("workflowNodeTraces",List.of(Map.of("nodeId","loop","status","SUCCESS",
                                "traceSummary",Map.of("failedIndexes",List.of(7)))))));
        var adapter = adapter(model(List.of(
                calls(call("plan","record_supervisor_plan",Map.of("summary","查询","steps",List.of("查询"),"workflowToolNames",List.of("query_team")))),
                calls(call("run","query_team",Map.of())), text("不应改写"))));
        var result = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(),config,List.of(tool),
                Map.of("message","查询班组","sessionId","s-supervised","projectCode","demoqa"),
                null, null, null, null, List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(result.answer().contains("1 项未完成"),result.answer());
        assertEquals("PARTIAL",result.metadata().get("businessOutcome"));
        verify(graphExecutor).execute(any(),any(),any(),any(),any(), any());
    }

    private SupervisorPlatform standalonePlatform(DecisionEngines engines) {
        var host = new SupervisorPlatform(null,null,null,
                new com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionReader(workflowMapper,versionMapper),
                graphExecutor, mock(com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService.class),
                RuntimeSessionMemoryService.transientOnly(), new SupervisorToolPolicyService(
                    mock(com.enterprise.ai.runtime.runops.RuntimeGuardDecisionWriter.class),approvalService,objectMapper),
                traceService,objectMapper,null,null,
            new SupervisorMiddlewarePipeline(objectMapper, null),
            new SupervisorWorkspaceToolbox(objectMapper));
        host.setBusinessMethodRiskGuard(mock(SupervisorBusinessMethodRiskGuard.class));
        when(traceService.beginOrResume(any(),any(),any(),any(),any(),any())).thenReturn(
                new SupervisorExecutionTraceService.TraceHandle("trace-sop","span-1",1L,LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("demoqa", "default", "demoqa", "AGENTSCOPE")));
        host.engines = engines;
        return host;
    }

    private SupervisorRuntimeAdapter.SupervisorRequest decisionRequest(DecisionEngines.Option route, RuntimeAgentWorkflowToolSnapshot tool) {
        String json = """
                {"engineProfile":"test","engineBinding":"%s","workflowPolicies":{"wf-team":{"mode":"STRICT","routing":"REQUIRED"}}}
                """.formatted(route.binding());
        var config = config(false).toBuilder().totalTimeoutMs(120000).configJson(json).build();
        return new SupervisorRuntimeAdapter.SupervisorRequest(agent(),config,List.of(tool),
                Map.of("message","请直接调用 query_team 查询所有班组，无需额外参数","sessionId","s-cli","projectCode","demoqa","tenantId","tenant"),
                null,null,null,WorkflowExecutionIdentity.fromEmbedSession("tenant",7L,"demoqa","employee"),
                List.of(), null, List.of(), List.of(), null, null, null, null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void independentEngineOnlyExecutesApprovedArgumentsAndNeverReplansConfirmation() {
        var tool = tool("wf-team","update_team").toBuilder().riskLevel("WRITE").readOnly(false).build();
        stubWorkflow(tool);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("已处理"));
        var saved = new AtomicReference<Map<String,Object>>();
        when(approvalService.create(any(), any(), any(), any(RuntimeAgentWorkflowToolSnapshot.class), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    saved.set(objectMapper.convertValue(invocation.getArgument(4), Map.class));
                    return new SupervisorApprovalInteractionService.ApprovalRequest("spv-engine", Map.of("type", "CONFIRM"));
                });
        var route = new DecisionEngines.Option("test","test","CODEX_CLI","pin",5,5000,1000,1000);
        var engines = mock(DecisionEngines.class);
        when(engines.require(any(),any(),any())).thenReturn(route);
        var plan = mock(DecisionEngines.Session.class);
        var resumed = mock(DecisionEngines.Session.class);
        when(plan.option()).thenReturn(route);
        when(resumed.option()).thenReturn(route);
        when(plan.usage()).thenReturn(Map.of("inputTokens", 20, "outputTokens", 4));
        when(engines.open(any(),any(),any(),any(),any())).thenReturn(plan, resumed);
        when(plan.decide(any(),any(),any(),any())).thenReturn(new DecisionEngines.Decision("workflow",
                Map.of("steps",List.of(Map.of("name","update_team","values",Map.of("sku","SKU-001")))),""));
        var host = standalonePlatform(engines);
        var request = decisionRequest(route, tool);
        var waiting = host.execute(request);
        assertEquals("SUPERVISOR_CONFIRMATION_REQUIRED", waiting.code());
        verifyNoInteractions(graphExecutor);
        var grant = new com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv-engine", tool.getPermissionKey(), tool.getToolName(), Map.of("sku","SKU-001"), "1", Map.of());
        var complete = host.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                request.agent(), request.config(), request.workflowTools(), saved.get(), grant, null, null, request.identity(),
                List.of(), null, List.of(), List.of(), null, null, null, null));
        assertTrue(complete.success(), complete.code());
        assertEquals("已处理", complete.answer());
        assertEquals(24, complete.metadata().get("tokenCost"));
        verify(resumed, org.mockito.Mockito.never()).decide(any(),any(),any(),any());
        verify(engines, org.mockito.Mockito.never()).openPlatform(any(),any(),any(),any());
        verify(graphExecutor).execute(any(), org.mockito.ArgumentMatchers.argThat(input ->
                "SKU-001".equals(input.get("sku"))), any(), any(), any(), any());
    }

    @Test
    void independentEngineCanCollectFieldsAndResumeOnlyThePinnedRead() throws Exception {
        var tool = tool("wf-team", "query_team").toBuilder()
                .inputSchemaOverrideJson(objectMapper.writeValueAsString(VENUE_INPUT)).build();
        stubWorkflow(tool);
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any())).thenReturn(success("场馆 31 的班组"));
        var route = new DecisionEngines.Option("test","test","CODEX_CLI","pin",5,5000,1000,1000);
        var engines = mock(DecisionEngines.class);
        var plan = mock(DecisionEngines.Session.class);
        var resumed = mock(DecisionEngines.Session.class);
        when(engines.require(any(),any(),any())).thenReturn(route);
        when(plan.option()).thenReturn(route);
        when(resumed.option()).thenReturn(route);
        when(engines.open(any(),any(),any(),any(),any())).thenReturn(plan, resumed);
        when(plan.decide(any(),any(),any(),any())).thenReturn(new DecisionEngines.Decision("form",
                Map.of("nextTool","query_team","title","补充查询信息","fields",
                        List.of(Map.of("key","venueId","label","场馆编号","type","integer"))),""));
        var host = standalonePlatform(engines);
        var repeatable = mock(SupervisorRepeatableReadPolicy.class);
        when(repeatable.isRepeatable(any(), any())).thenReturn(true);
        host.setRepeatableReadPolicy(repeatable);
        var request = decisionRequest(route, tool);
        var actor = request.identity();
        var sessions = mock(AgentInputSessionService.class);
        var owner = new AgentInputSessionService.Owner(agent().id(), 7L, "s-cli", actor, agent().projectId(), agent().projectCode());
        var saved = new AtomicReference<Map<String, Object>>();
        org.mockito.Mockito.doAnswer(inv -> {saved.set(inv.getArgument(3)); return null;})
                .when(sessions).create(any(), any(), any(), any());
        var input = Map.<String,Object>of("message","查询场馆班组","sessionId","s-cli","tenantId","tenant","projectCode","demoqa");
        java.util.function.Function<AgentUiTurn, SupervisorRuntimeAdapter.SupervisorRequest> turn = ui ->
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), request.config(), List.of(tool), input,
                        null, null, null, actor, List.of(), null, List.of(), List.of(), null, null, ui, null);
        var policy = com.enterprise.ai.runtime.agent.AgentExecutionPolicies.parse(objectMapper, request.config().getConfigJson());
        var runtime = host.forInteractiveProfile(agent(), policy);
        var first = runtime.execute(turn.apply(new AgentUiTurn(sessions, owner, null, null, null, false)));
        assertEquals("AGENT_INPUT_REQUIRED", first.code(), first.answer());
        verifyNoInteractions(graphExecutor);
        assertTrue(ConfiguredReadAdapter.matches(runtime,saved.get()));
        assertFalse(ConfiguredReadAdapter.matches(runtime,Map.of("engine",route.engine(),"plannerBinding","other")));
        var query = AgentUiTurn.restore(saved.get(), Map.of("venueId", "31"));
        var complete = runtime.execute(turn.apply(new AgentUiTurn(sessions,owner,query, null, null, false)));
        assertTrue(complete.success(),complete.code());
        assertEquals("场馆 31 的班组",complete.answer());
        verify(resumed, org.mockito.Mockito.never()).decide(any(),any(),any(),any());
        verify(graphExecutor).execute(any(), org.mockito.ArgumentMatchers.argThat(args ->
                "31".equals(String.valueOf(args.get("venueId")))), any(), any(), any(), any());
    }

    @Test
    void independentEngineExecutesPinnedWorkflowAndRejectsRouteDrift() throws Exception {
        var tool = tool("wf-team","query_team");
        stubWorkflow(tool);
        when(graphExecutor.execute(any(),any(),any(),any(),any(), any())).thenReturn(success("已完成"));
        var engines = mock(DecisionEngines.class);
        var route = new DecisionEngines.Option("test","test","CODEX_CLI","pin",5,5000,1000,1000);
        when(engines.require(any(),any(),any())).thenReturn(route);
        var session = mock(DecisionEngines.Session.class);
        when(session.option()).thenReturn(route);
        when(engines.open(any(),any(),any(),any(),any())).thenReturn(session);
        when(session.decide(any(),any(),any(),any())).thenReturn(new DecisionEngines.Decision("workflow",
                Map.of("steps",List.of(Map.of("name","query_team","values",Map.of()))),""));
        var host = standalonePlatform(engines);
        var request = decisionRequest(route,tool);
        var result = host.execute(request);
        assertTrue(result.success(),result.code());
        assertEquals("已完成",result.answer());
        assertEquals("CODEX_CLI",result.metadata().get("runtimeType"));
        verify(session).close();
        when(engines.require(any(),any(),any())).thenReturn(new DecisionEngines.Option("test","test","CODEX_CLI","changed",5,5000,1000,1000));
        assertEquals("AGENT_ENGINE_UNAVAILABLE",host.execute(request).code());
        verify(graphExecutor).execute(any(),any(),any(),any(),any(), any());
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named="reachai.codex.workflow.smoke",matches="true")
    void codexChoosesAWorkflowWithoutStartingAgentScope() throws Exception {
        var tool = tool("wf-team","query_team");
        stubWorkflow(tool);
        when(graphExecutor.execute(any(),any(),any(),any(),any(), any())).thenReturn(success("已完成"));
        var profile = new DecisionSettings.Profile("codex","test",List.of("demoqa/team-assistant"),
                Map.of("executable", System.getProperty("reachai.codex.executable"),
                        "home", System.getProperty("reachai.codex.home"), "transport","exec",
                        "model", System.getProperty("reachai.codex.model",""),
                        "allow-unknown-config", System.getProperty("reachai.codex.allowUnknownConfig","false")),
                PlannerSettings.Limits.defaults());
        var engines = new DecisionEngines(List.of(new CodexReadPlannerProvider(objectMapper)),
                new DecisionSettings(Map.of("test",profile)),new PlannerSettings(Map.of()));
        var result = standalonePlatform(engines).execute(decisionRequest(
                engines.require("test","demoqa","team-assistant"),tool));
        assertEquals("已完成",result.answer(),result.code());
        assertEquals("CODEX_CLI",result.metadata().get("runtimeType"));
        verify(graphExecutor).execute(any(),any(),any(),any(),any(), any());
    }

    private RuntimeAgentConfigSnapshot config(boolean parallelReadOnly) {
        RuntimeAgentConfigSnapshot config = RuntimeAgentConfigSnapshot.builder()
                .id(7L)
                .agentId("agent-1")
                .versionNo(1)
                .systemPrompt("你是班组助手")
                .modelInstanceId("model-1")
                .maxPlanSteps(6)
                .maxWorkflowCalls(4)
                .maxReplans(1)
                .totalTimeoutMs(10_000)
                .workflowTimeoutMs(5_000)
                .pageBridgeTimeoutMs(2_000)
                .parallelReadOnly(parallelReadOnly)
                .policyProfile("DEV_ALLOW_ALL")
                .toolCatalogMode("ALLOW_LIST")
                .configJson("{}")
                .build();
        return config;
    }

    private RuntimeAgentView agent() {
        return new RuntimeAgentView(
                "agent-1", 7L, "demoqa", "team-assistant", "班组助手", null,
                "PROJECT", null, true,
                7L, 7L, 1, "ACTIVE", "AGENTSCOPE", 2, null, null, null, null, null, null, null);
    }

    private RuntimeAgentWorkflowToolSnapshot tool(String workflowId, String toolName) {
        RuntimeAgentWorkflowToolSnapshot tool = RuntimeAgentWorkflowToolSnapshot.builder()
                .agentId("agent-1")
                .agentConfigVersionId(7L)
                .workflowId(workflowId)
                .workflowVersionId((long) Math.abs(workflowId.hashCode()))
                .toolName(toolName)
                .riskLevel("READ")
                .permissionKey(toolName + ":read")
                .readOnly(true)
                .enabled(true)
                .build();
        return tool;
    }

    private RuntimeAgentWorkflowToolSnapshot pageActionTool(String workflowId, String toolName) {
        RuntimeAgentWorkflowToolSnapshot tool = tool(workflowId, toolName).toBuilder()
                .riskLevel("PAGE_ACTION")
                .permissionKey(toolName + ":page")
                .readOnly(false)
                .build();
        return tool;
    }

    private void stubWorkflow(RuntimeAgentWorkflowToolSnapshot tool) {
        stubWorkflow(tool, null, null);
    }

    private void stubWorkflow(RuntimeAgentWorkflowToolSnapshot tool,
                              String publishedModelInstanceId,
                              String currentDraftModelInstanceId) {
        RuntimeWorkflowDefinitionEntity workflow = new RuntimeWorkflowDefinitionEntity();
        workflow.setId(tool.getWorkflowId());
        workflow.setKeySlug(tool.getToolName());
        workflow.setName(tool.getToolName());
        workflow.setDescription(tool.getToolName());
        workflow.setInputSchemaJson("{\"type\":\"object\",\"additionalProperties\":true}");
        workflow.setStatus("ACTIVE");
        workflow.setDefaultModelInstanceId(currentDraftModelInstanceId);
        RuntimeWorkflowVersionEntity version = new RuntimeWorkflowVersionEntity();
        version.setId((long) Math.abs(tool.getWorkflowId().hashCode()));
        version.setWorkflowId(tool.getWorkflowId());
        version.setVersion("1.0.0");
        version.setStatus("ACTIVE");
        version.setGraphSpecSnapshotJson("{\"nodes\":[],\"edges\":[]}");
        if (publishedModelInstanceId != null) {
            version.setSnapshotJson("{\"id\":\"" + version.getWorkflowId() + "\",\"defaultModelInstanceId\":\"" + publishedModelInstanceId + "\"}");
        } else {
            version.setSnapshotJson("{\"id\":\"" + version.getWorkflowId() + "\",\"defaultModelInstanceId\":null}");
        }
        when(workflowMapper.selectById(tool.getWorkflowId())).thenReturn(workflow);
        when(versionMapper.selectById(version.getId())).thenReturn(version);
        workflowTargets.put(workflow.getId(), workflow);
        workflowVersions.put(version.getId(), version);
        when(workflowMapper.selectBatchIds(any())).thenAnswer(invocation -> {
            List<?> ids = invocation.getArgument(0);
            if (ids == null) return List.copyOf(workflowTargets.values());
            return ids.stream().map(String::valueOf).map(workflowTargets::get)
                    .filter(java.util.Objects::nonNull).toList();
        });
        when(versionMapper.selectBatchIds(any())).thenAnswer(invocation -> {
            List<?> ids = invocation.getArgument(0);
            if (ids == null) return List.copyOf(workflowVersions.values());
            return ids.stream().filter(Number.class::isInstance).map(Number.class::cast)
                    .map(Number::longValue).map(workflowVersions::get)
                    .filter(java.util.Objects::nonNull).toList();
        });
    }

    private void setPageActionGraph(RuntimeAgentWorkflowToolSnapshot tool,
                                    String pageKey,
                                    String actionKey,
                                    String... inputNames) {
        RuntimeWorkflowVersionEntity version = workflowVersions.get(tool.getWorkflowVersionId());
        Map<String, Object> inputMapping = new LinkedHashMap<>();
        for (String inputName : inputNames) {
            inputMapping.put(inputName, "params." + inputName);
        }
        try {
            version.setGraphSpecSnapshotJson(objectMapper.writeValueAsString(Map.of(
                    "nodes", List.of(Map.of(
                            "id", "page-action",
                            "type", "PAGE_ACTION",
                            "config", Map.of(
                                    "pageKey", pageKey,
                                    "actionKey", actionKey,
                                    "inputMapping", inputMapping))),
                    "edges", List.of())));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private RuntimeControlCatalogClient.PageActionCatalogEntry pageAction(
            String projectCode,
            String pageKey,
            String actionKey,
            String riskLevel,
            boolean confirmRequired,
            Object inputSchema,
            String status) {
        return new RuntimeControlCatalogClient.PageActionCatalogEntry(
                1L, projectCode, pageKey, actionKey, "Query", "Read page data",
                riskLevel, confirmRequired, null, inputSchema, Map.of(), Map.of(),
                List.of(), null, Map.of(), status);
    }

    private RuntimeGraphSpecExecutionResult success(String answer) {
        return new RuntimeGraphSpecExecutionResult(true, "OK", answer,
                null, null, new ArrayList<>(), Map.of());
    }

    private RuntimeGraphSpecExecutionResult successWithStructuredCount(int total) {
        return new RuntimeGraphSpecExecutionResult(true, "OK", "{message=执行成功, data={total=" + total + "}}",
                null, null, new ArrayList<>(), Map.of(), Map.of(
                "previousOutput", Map.of("message", "执行成功", "data", Map.of("total", total))));
    }

    private RuntimeGraphSpecExecutionResult successWithPageActionSummary(int total) {
        return new RuntimeGraphSpecExecutionResult(true, "OK", "页面动作已完成",
                null, null, new ArrayList<>(), Map.of(), Map.of(
                "pageActionResults", List.of(Map.of(
                        "actionKey", "query", "success", true, "status", "SUCCESS",
                        "total", total, "empty", total == 0))));
    }
}
