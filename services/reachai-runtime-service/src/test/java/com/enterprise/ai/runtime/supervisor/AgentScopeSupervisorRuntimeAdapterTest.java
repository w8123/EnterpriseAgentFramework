package com.enterprise.ai.runtime.supervisor;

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
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryService;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AgentScopeSupervisorRuntimeAdapterTest {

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
                Map.of("message", "装箱 4 箱", "sessionId", "plugin-test")));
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
                Map.of("message", "你好", "sessionId", "plugin-hidden")));
        assertTrue(first.success(), first.code());
        assertFalse(sent.get().getTools().toString().contains("plugin_calc"));
        var active = adapter(model(List.of(calls(call("t", "plugin_calc", Map.of("n", 7))),
                text("当前不可用"), text("当前不可用"))), catalog);
        active.setPluginTools(engine);
        var open = config.toBuilder().configJson(objectMapper.writeValueAsString(Map.of("pluginBindings", refs))).build();
        var second = active.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), open, List.of(),
                Map.of("message", "装箱", "sessionId", "plugin-changed")));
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
                Map.of("message", "你好", "sessionId", "plugin-stale", "pluginBindings", List.of(Map.of("code", "ignored")))));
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
                agent(), snapshot, List.of(), Map.of("message", "你好", "sessionId", "s-prompt", "projectId", 99)));
        assertTrue(result.success(), result.code());
        assertTrue(sent.get().getMessages().stream().anyMatch(message ->
                "system".equals(message.getRole()) && message.getContent().contains("规则 不编造，简洁")));
        assertTrue(snapshot.getSystemPrompt().contains("{{prompt:tone}}"));
    }

    @Test
    void workflowTraceMarkerComesFromSupervisorNotRequestOrModelArguments() throws Exception {
        var workflowTool = tool("wf-trace", "query_team");
        stubWorkflow(workflowTool);
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(success("done"));
        var runtime = adapter(model(List.of(
                calls(call("plan", "record_supervisor_plan", Map.of("summary", "query", "steps", List.of("query"),
                        "workflowToolNames", List.of("query_team")))),
                calls(call("query", "query_team", Map.of("__trustedSupervisorTrace", "forged-model-value"))),
                text("done"), text("done"))));
        String trace = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        var handle = new SupervisorExecutionTraceService.TraceHandle(trace, "span-1", 1L, LocalDateTime.now());
        when(traceService.beginOrResume(any(), any(), any(), any(), any())).thenReturn(handle);
        var input = new LinkedHashMap<String, Object>();
        input.put("message", "query team"); input.put("sessionId", "s1");
        input.put("__trustedSupervisorTrace", Map.of("traceId", "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"));
        assertTrue(runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(workflowTool), input)).success());
        var captured = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(graphExecutor).execute(any(), captured.capture(), any(), any(), any());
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
                Map.of("message", "create customer", "sessionId", "risk-test")));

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
            when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(
                    new com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult(false, code, message,
                            "lookup", "TOOL", List.of(), Map.of("workflowNodeTraces", traces, "publicReadRefusal", message)));
            var sequence = List.of(calls(call("plan", "record_supervisor_plan", Map.of("summary", "lookup",
                            "steps", List.of("lookup"), "workflowToolNames", List.of("order_lookup")))),
                    calls(call("lookup", "order_lookup", Map.of())), text("unverified reply"));
            AtomicInteger rounds = new AtomicInteger();
            var runtime = adapter(request -> new ModelChatResult(200, "success",
                    sequence.get(Math.min(2, rounds.getAndIncrement()))));
            var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool),
                    Map.of("message", "lookup", "sessionId", "refusal-" + previousOperation)));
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
        when(graphExecutor.execute(any(), any(), any(), any(), any()))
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
                (event, data) -> { if ("message.delta".equals(event)) deltas.add(String.valueOf(((Map<?, ?>) data).get("text"))); }));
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
        when(graphExecutor.execute(any(), any(), any(), any(), any()))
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
                (event, data) -> { if ("message.delta".equals(event)) deltas.add(String.valueOf(((Map<?, ?>) data).get("text"))); }));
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
        when(graphExecutor.execute(any(), any(), any(), any(), any()))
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
                        true, "in-memory", "", "", "", false, 40, 65535, 600));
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
        var identity = WorkflowExecutionIdentity.fromAgent("default", 7L, "qmssmp", "1");
        var input = Map.<String, Object>of("message", "lookup", "sessionId", "knowledge-persistent");
        var request = new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool), input,
                null, null, null, identity);

        var first = runtime.execute(request);
        assertTrue(first.success(), first.code() + " " + first.metadata());
        assertEquals("当前未找到可用资料。", first.answer());
        assertEquals(true, first.metadata().get("sessionMemoryPersisted"));
        var key = memory.resolve(agent(), "knowledge-persistent", identity);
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
                mock(RuntimeControlCatalogClient.class), knowledge, null);
        AtomicReference<RuntimeGraphSpecExecutionResult> observed = new AtomicReference<>();
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenAnswer(inv -> {
            var execution = realGraph.execute(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument(3), inv.getArgument(4));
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
                Map.of("message", "lookup", "sessionId", "real-graph-no-evidence")));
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
        when(graphExecutor.execute(any(), any(), any(), any(), any()))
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
                List.of(knowledge, orders), Map.of("message", "lookup", "sessionId", "knowledge-and-orders")));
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
                mock(RuntimeControlCatalogClient.class), knowledge, null);
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenAnswer(inv ->
                realGraph.execute(inv.getArgument(0), inv.getArgument(1), inv.getArgument(2), inv.getArgument(3), inv.getArgument(4)));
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
                (event, data) -> { if ("message.delta".equals(event)) deltas.add(String.valueOf(((Map<?, ?>) data).get("text"))); }));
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
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(failed, success("备选来源有资料"));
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
                List.of(knowledge, alternative), Map.of("message", "lookup", "sessionId", "knowledge-recovery")));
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
                Map.of("message", "inventory", "sessionId", "confirmation-pause")));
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
        workflowTargets.get(tool.getWorkflowId()).setProjectCode("qmssmp");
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
                        "pageKey", "profile", "actionKey", "fill", "route", "/profile",
                        "inputMapping", Map.of("nickname", "params.nickname", "address", "params.address")))),
                "edges", List.of(Map.of("from", "input", "to", "fill")))));
        var control = mock(RuntimeControlCatalogClient.class);
        when(control.resolvePageEffect(any())).thenReturn(new RuntimeControlCatalogClient.TrustedPageEffectApproval(
                7L, 3L, 1L, 2L, "qmssmp", "profile", "fill", "PAGE_LOCAL_DRAFT", "a".repeat(64),
                "build-1", "个人信息", "填写资料", "填写指定资料字段", "/profile", schema,
                Map.of("nickname", "昵称", "address", "地址"), true));
        when(approvalService.createTrustedPageDraft(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new SupervisorApprovalInteractionService.ApprovalRequest("spv-draft", Map.of("type", "CONFIRM")));
        var responses = List.of(calls(call("plan", "record_supervisor_plan", Map.of(
                        "summary", "资料", "steps", List.of("填写"), "workflowToolNames", List.of("fill_profile")))),
                calls(call("draft", "fill_profile", Map.of("nickname", "小黑"))));
        var runtime = adapter(model(responses), control);
        var identity = WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 7L, "qmssmp", "user-a");
        var request = new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool),
                Map.of("message", "帮我改一下个人信息，昵称小黑", "sessionId", "s-draft"), null, null, null, identity);
        var pending = runtime.execute(request);
        assertEquals("SUPERVISOR_CONFIRMATION_REQUIRED", pending.code());
        verifyNoInteractions(graphExecutor);
        @SuppressWarnings("unchecked") var pin = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(approvalService).createTrustedPageDraft(any(), any(), any(), any(), any(), any(), any(), any(), pin.capture());
        assertEquals(7L, ((Number) ((Map<?, ?>) pin.getValue().get("declaration")).get("approvalId")).longValue());

        String verifiedResult = "页面动作已执行；本次请求填写的字段：昵称。未列出的内容未处理；业务方声明此动作不会主动提交，但业务页面可能自动保存，请检查。";
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(success(verifiedResult));
        var grant = new com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv-draft", tool.getPermissionKey(), tool.getToolName(), Map.of("nickname", "小黑"), "user-a", pin.getValue());
        var resumedInput = Map.<String, Object>of("message", "帮我改一下个人信息，昵称小黑，电话17888888008", "sessionId", "s-draft",
                "__supervisorContinuation", Map.of("planNo", 1, "recordedPlan", Map.of("workflowToolNames", List.of("fill_profile")),
                        "plannedWorkflowToolNames", List.of("fill_profile"), "plannedWorkflowCursor", 0, "completedWorkflowToolNames", List.of()));
        var resumed = adapter(model(List.of(text("全部资料和电话都已保存"))), control).execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool), resumedInput, grant, null, null, identity));
        assertTrue(resumed.success(), resumed.code());
        assertEquals(verifiedResult, resumed.answer());
        assertFalse(resumed.answer().contains("电话都已保存"));

        // A revoked review must not become an ordinary legacy page action, even when the
        // user's wording explicitly mentions a page (which legacy policy could otherwise allow).
        org.mockito.Mockito.reset(approvalService, control, graphExecutor);
        var explicit = new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(tool),
                Map.of("message", "帮我在页面上修改个人信息，昵称小黑", "sessionId", "s-revoked"), null, null, null, identity);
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
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(), Map.of("message", "Hello")));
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
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(success("done"));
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
                agent(), config(false), List.of(first, approved, last), Map.of("message", "Update inventory")));
        assertEquals("SUPERVISOR_CONFIRMATION_REQUIRED", waiting.code());
        assertEquals(1, waiting.metadata().get("workflowCallCount"));
        var continuation = (Map<?, ?>) savedInput.get().get("__supervisorContinuation");
        assertEquals(1, continuation.get("plannedWorkflowCursor"));
        assertEquals(List.of("first_query"), continuation.get("completedWorkflowToolNames"));
        var grant = new com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv-multi", approved.getPermissionKey(), approved.getToolName(), Map.of("sku", "SKU-001"), "1");
        var resumed = adapter(model(List.of(
                calls(call("repeat-first", "first_query", Map.of())),
                calls(call("change-approved", "write_inventory", Map.of("sku", "FORGED"))),
                calls(call("last", "last_query", Map.of())),
                calls(call("final", "begin_final_answer", Map.of())), text("done"))));
        var result = resumed.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(first, approved, last), savedInput.get(), grant));
        assertTrue(result.success(), result.code() + " " + result.metadata());
        assertEquals(3, result.metadata().get("workflowCallCount"));
        assertEquals(1, result.metadata().get("planCount"));
        var inputs = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(graphExecutor, org.mockito.Mockito.times(3)).execute(any(), inputs.capture(), any(), any(), any());
        assertEquals("SKU-001", inputs.getAllValues().get(1).get("sku"));
        verify(approvalService).create(any(), any(), any(), any(RuntimeAgentWorkflowToolSnapshot.class), any(), any(), any(), any());
    }

    @Test
    void repeatedReadPositionsSurviveApprovalWithoutReplayingWrite() throws Exception {
        var query = tool("wf-query-repeat", "query_stock");
        var write = tool("wf-write-repeat", "write_stock").toBuilder().riskLevel("WRITE").readOnly(false).build();
        List.of(query, write).forEach(this::stubWorkflow);
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(success("done"));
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
                agent(), config(false), List.of(query, write), Map.of("message", "Update stock")));
        assertEquals("SUPERVISOR_CONFIRMATION_REQUIRED", waiting.code());
        var continuation = (Map<?, ?>) saved.get().get("__supervisorContinuation");
        assertEquals(List.of(0, 1), continuation.get("completedPlanPositions"));
        var grant = new com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv-repeat", write.getPermissionKey(), write.getToolName(), Map.of("sku", "SKU-001"), "1");
        var resumed = adapter(model(List.of(
                calls(call("replay", "write_stock", Map.of("sku", "FORGED"))),
                calls(call("final", "begin_final_answer", Map.of())), text("done"))));
        resumed.setRepeatableReadPolicy(policy);
        var result = resumed.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(query, write), saved.get(), grant));
        assertTrue(result.success(), result.code() + " " + result.metadata());
        var inputs = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(graphExecutor, org.mockito.Mockito.times(3)).execute(any(), inputs.capture(), any(), any(), any());
        assertEquals(1, inputs.getAllValues().get(0).get("warehouse"));
        assertEquals(2, inputs.getAllValues().get(1).get("warehouse"));
        assertEquals("SKU-001", inputs.getAllValues().get(2).get("sku"));
    }

    @Test
    void repeatedReadDoesNotExecuteWhenOwnerRiskChangesDuringTheRun() throws Exception {
        var query = tool("wf-risk-drift", "query_stock");
        stubWorkflow(query);
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(success("done"));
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
                agent(), config(false), List.of(query), Map.of("message", "Check stock")));
        assertFalse(result.success());
        verify(graphExecutor).execute(any(), any(), any(), any(), any());
    }

    @Test
    void confirmedWorkflowExecutesBeforeModelCanSkipTheApprovedAction() {
        var tool = tool("wf-confirm", "confirm_inventory").toBuilder()
                .riskLevel("WRITE").readOnly(false).build();
        stubWorkflow(tool);
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(success("Inventory: 12"));
        var input = Map.<String, Object>of("message", "Check inventory", "__supervisorContinuation", Map.of(
                "planNo", 1,
                "recordedPlan", Map.of("workflowToolNames", List.of("confirm_inventory")),
                "plannedWorkflowToolNames", List.of("confirm_inventory"),
                "plannedWorkflowCursor", 0,
                "completedWorkflowToolNames", List.of()));
        var grant = new com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv-confirm", tool.getPermissionKey(), tool.getToolName(), Map.of("sku", "SKU-001"), "1");
        var runtime = adapter(model(List.of(text("Please confirm"), text("Inventory: 12"))));

        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(tool), input, grant));

        verify(graphExecutor).execute(any(), any(), any(), any(), any());
        assertTrue(result.success(), result.code());
        assertEquals(1, result.metadata().get("workflowCallCount"));
    }

    @Test
    void confirmationWithoutSavedPlanCannotReportCompletionWithoutBusinessExecution() {
        var tool = tool("wf-confirm", "confirm_inventory");
        stubWorkflow(tool);
        var grant = new com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv-confirm", tool.getPermissionKey(), tool.getToolName(), Map.of(), "1");
        var runtime = adapter(model(List.of(text("Please confirm"))));

        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(tool), Map.of("message", "Check inventory"), grant));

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
        var input = Map.<String, Object>of("message", "Send order", "__supervisorContinuation", Map.of(
                "planNo", 1, "recordedPlan", Map.of("workflowToolNames", List.of("send_orders")),
                "plannedWorkflowToolNames", List.of("send_orders"), "plannedWorkflowCursor", 0,
                "completedWorkflowToolNames", List.of()));
        var grant = new com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv-remote", "orders:write", "send_orders", Map.of("text", "Order 42", "protocolSkillId", "orders"), "1");
        var runtime = adapter(model(List.of(text("Please confirm"), text("Order accepted"))));
        runtime.setA2aDelegationService(delegation);
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(),
                input, grant, null, null, null, List.of(), null, List.of(), List.of(remote)));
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
        var input = Map.<String, Object>of("message", "Check inventory", "__supervisorContinuation", Map.of(
                "planNo", 1, "recordedPlan", Map.of("workflowToolNames", List.of("confirm_inventory")),
                "plannedWorkflowToolNames", List.of("confirm_inventory"), "plannedWorkflowCursor", 0,
                "completedWorkflowToolNames", List.of()));
        var grant = new com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalPort.PolicyApprovalGrant(
                "spv-confirm", "wrong-permission", tool.getToolName(), Map.of(), "1");
        var modelClient = mock(RuntimeModelServiceClient.class);
        var result = adapter(modelClient).execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(tool), input, grant));
        assertFalse(result.success());
        assertEquals("SUPERVISOR_APPROVAL_CONTINUATION_INVALID", result.code());
        verifyNoInteractions(graphExecutor, modelClient);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("invalidContinuationNumbers")
    void rejectsLossyContinuationNumbersBeforeCompletingTheTurn(String field, Number value) {
        var query = tool("wf-query", "query_team");
        stubWorkflow(query);
        var continuation = new LinkedHashMap<String, Object>();
        continuation.put("traceId", "trace-1");
        continuation.put("continuationSchemaVersion", 3);
        continuation.put("executionCallCounts", Map.of("workflow",1,"a2a",0,"managed",0, "handoff", 0));
        continuation.put("plannedWorkflowCursor", 0);
        continuation.put("waitingToolName", "query_team");
        continuation.put("plannedWorkflowToolNames", List.of("query_team"));
        continuation.put("completedWorkflowToolNames", List.of());
        continuation.put("recordedPlan", Map.of("workflowToolNames", List.of("query_team")));
        continuation.put(field, value);
        var result = adapter(model(List.of())).continueAfterWorkflowInteraction(continuation,
                Map.of("success", true, "status", "COMPLETED", "answer", "ok"),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(query), Map.of("traceId", "trace-1")));
        assertFalse(result.success());
        assertEquals("RUNTIME_INTERACTION_CONTINUATION_INVALID", result.code());
        verifyNoInteractions(graphExecutor);
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> invalidContinuationNumbers() {
        return java.util.stream.Stream.of(
                org.junit.jupiter.params.provider.Arguments.of("continuationSchemaVersion", 3.5),
                org.junit.jupiter.params.provider.Arguments.of("continuationSchemaVersion", 4294967299L),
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
                            && frame.getClassName().equals(AgentScopeSupervisorRuntimeAdapter.class.getName() + "$RunState")));
            if (planning.get() && admissionLookup && observations.getAndIncrement() < 2) {
                bothPlanningCalls.countDown();
                assertTrue(bothPlanningCalls.await(3, java.util.concurrent.TimeUnit.SECONDS),
                        "Both concurrent plans must reach admission before either one is committed");
            }
            return "query_team";
        }).when(tool).getToolName();
        stubWorkflow(tool);
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(success("查询成功"));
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
                agent(), config(true), List.of(tool), Map.of("message", "查询班组", "sessionId", "parallel-plan-state")));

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
                (event, data) -> { if ("message.delta".equals(event)) publicText.add(String.valueOf(data)); }));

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
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(success("查询成功"));
        AgentScopeSupervisorRuntimeAdapter runtime = adapter(model(List.of(
                calls(call("unplanned", "query_team", Map.of())),
                calls(call("plan", "record_supervisor_plan", Map.of(
                        "summary", "查询班组", "steps", List.of("查询"), "workflowToolNames", List.of("query_team")))),
                calls(call("query", "query_team", Map.of())), text("查询成功"), text("查询成功"))));

        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(workflowTool),
                Map.of("message", "查询班组", "sessionId", "unplanned-recovery")));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        assertEquals(1, result.metadata().get("unplannedToolAttemptCount"));
        assertEquals(1, result.metadata().get("workflowCallCount"));
        verify(graphExecutor).execute(any(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectedPlanDoesNotIncrementPlanCount() throws Exception {
        RuntimeAgentWorkflowToolSnapshot tool = tool("wf-team", "query_team");
        stubWorkflow(tool);
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(success("查询成功"));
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
                agent(), config(false), List.of(tool), Map.of("message", "查询班组", "sessionId", "invalid-plan-state")));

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
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenAnswer(invocation -> calls.incrementAndGet() == 1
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
                agent(), config(false), List.of(tool), Map.of("message", "查询班组", "sessionId", "invalid-replan-state")));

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

    AgentScopeSupervisorRuntimeAdapterTest() {
        // These tests exercise ordinary Supervisor execution and intentionally keep their
        // per-case behavior on the legacy overload. Eval-specific tests cover propagation of
        // RuntimeEvalExecutionContext; delegate the new overload so existing workflow stubs do
        // not silently return Mockito's null default after the Eval execution path is introduced.
        when(graphExecutor.execute(any(), any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> graphExecutor.execute(
                        invocation.getArgument(0),
                        invocation.getArgument(1),
                        invocation.getArgument(2),
                        invocation.getArgument(3),
                        invocation.getArgument(4)));
    }

    @Test
    void answersDirectlyWithAnImplicitZeroToolPlan() {
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(text("你好，我是班组助手"))));
        List<String> events = new ArrayList<>();

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(), Map.of(
                        "message", "你好", "sessionId", "s-zero", "projectCode", "qmssmp"),
                null, (event, data) -> {
                    events.add(event);
                }));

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
                    "sessionId", "s-direct-false-claim", "projectCode", "qmssmp"), null,
                    (event, data) -> emitted.add(event + ":" + data)));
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
                    null, null, null, WorkflowExecutionIdentity.fromEmbedSession(7L, "qmssmp", "user-a")));
            assertFalse(result.success(), request);
            assertEquals("SUPERVISOR_PAGE_ACTION_NOT_EXECUTED", result.code());
            assertFalse(result.answer().contains("成功修改"));
        }
        var advice = adapter(model(List.of(text("可以在个人中心找到修改入口。")))).execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config(false), List.of(), Map.of("message", "请问如何修改个人信息", "sessionId", "s-change-advice"),
                null, null, null, WorkflowExecutionIdentity.fromEmbedSession(7L, "qmssmp", "user-a")));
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
                "projectCode", "qmssmp"), null,
                (event, data) -> emitted.add(event + ":" + data)));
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
                    "sessionId", "s-direct-question", "projectCode", "qmssmp")));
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
                agent(), config, List.of(hidden, visible), Map.of("message", "你好", "sessionId", "s-filter")));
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
        when(graphExecutor.execute(any(), any(), any(), any(), any()))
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
                        Map.of("message", "run the published check", "sessionId", "s-tool-alias"), null, null));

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
                        }));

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
        when(graphExecutor.execute(any(), any(), any(), any(), any()))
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
                        Map.of("message", longPrompt, "sessionId", "s-final-overflow")));

        if (slowFinal) {
            assertFalse(result.success());
            assertEquals("SUPERVISOR_TOTAL_TIMEOUT", result.code());
            assertEquals(1, compactionCalls.get());
            assertEquals(3, noToolCalls.get());
            verify(graphExecutor).execute(any(), any(), any(), any(), any());
            return;
        }
        assertTrue(result.success(), result.code() + " " + result.answer() + " " + result.metadata());
        assertEquals("final answer after compaction", result.answer());
        assertEquals(3, toolEnabledCalls.get());
        assertEquals(3, noToolCalls.get());
        assertEquals(1, compactionCalls.get());
        verify(graphExecutor).execute(any(), any(), any(), any(), any());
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
        when(catalogClient.getPageAction("qmssmp", "orders", "query")).thenReturn(pageAction(
                "qmssmp", "orders", "query", "READ", false,
                Map.of("type", "object", "properties", Map.of(
                        "status", Map.of("type", "integer", "description", "订单状态：0待付款，1待发货，4已关闭"),
                        "pageNum", Map.of("type", "integer"),
                        "pageSize", Map.of("type", "integer"))), "ACTIVE"));
        List<Map<String, Object>> workflowInputs = new ArrayList<>();
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            workflowInputs.add(invocation.getArgument(1));
            return success("当前页面符合条件的订单共有 13 条");
        });
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of()), catalogClient);
        List<String> events = new ArrayList<>();

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "请帮我查一下已关闭的订单一共有多少条？只读查询，不要修改数据。",
                        "sessionId", "s-rule-first-page", "projectCode", "qmssmp", "pageKey", "orders"),
                        null, (event, data) -> events.add(event)));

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
        when(catalog.getPageAction("qmssmp", "orders", "query")).thenReturn(pageAction(
                "qmssmp", "orders", "query", "READ", false,
                Map.of("type", "object", "properties", Map.of(
                        "pageNum", Map.of("type", "integer"), "pageSize", Map.of("type", "integer"))), "ACTIVE"));
        var config = config(false).toBuilder()
                .configJson("{\"middleware\":{\"deniedTools\":[\"mall_order_page_query\"]}}").build();
        var runtime = adapter(model(List.of(text("当前没有查询权限。"))), catalog);
        var result = runtime.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(), config, List.of(pageQuery), Map.of("message", "查询第 2 页订单，每页 25 条",
                "sessionId", "s-page-denied", "projectCode", "qmssmp", "pageKey", "orders")));
        assertEquals(0, result.metadata().get("workflowCallCount"));
        verify(graphExecutor, never()).execute(any(), any(), any(), any(), any(), any());
    }

    @Test
    void ruleFirstPageQueryPreservesExplicitPagination() {
        RuntimeAgentWorkflowToolSnapshot pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query");
        stubWorkflow(pageQuery);
        setPageActionGraph(pageQuery, "orders", "query", "pageNum", "pageSize");
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        when(catalogClient.getPageAction("qmssmp", "orders", "query")).thenReturn(pageAction(
                "qmssmp", "orders", "query", "READ", false,
                Map.of("type", "object", "properties", Map.of(
                        "pageNum", Map.of("type", "integer"),
                        "pageSize", Map.of("type", "integer"))), "ACTIVE"));
        List<Map<String, Object>> workflowInputs = new ArrayList<>();
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            workflowInputs.add(invocation.getArgument(1));
            return success("分页查询完成");
        });
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of()), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询第 2 页订单，每页 25 条",
                        "sessionId", "s-page-two", "projectCode", "qmssmp", "pageKey", "orders")));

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
        when(catalogClient.getPageAction("qmssmp", "orders", "query")).thenReturn(pageAction(
                "qmssmp", "orders", "query", "READ", false,
                Map.of("type", "object", "properties", Map.of()), "ACTIVE"));
        List<Map<String, Object>> workflowInputs = new ArrayList<>();
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            workflowInputs.add(invocation.getArgument(1));
            return success("查询完成");
        });
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of()), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询当前页面的记录", "sessionId", "s-natural-input",
                        "projectCode", "qmssmp", "pageKey", "orders")));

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
                        "projectCode", "qmssmp", "pageKey", "customers")));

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
        when(catalogClient.getPageAction("qmssmp", "orders", "query")).thenReturn(pageAction(
                "qmssmp", "orders", "query", "READ", false,
                Map.of("type", "object", "properties", Map.of(
                        "orderSn", Map.of("type", "string", "description", "订单编号"),
                        "pageNum", Map.of("type", "integer"),
                        "pageSize", Map.of("type", "integer"))), "ACTIVE"));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(text("请确认完整订单编号后再查询"))), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询订单号 A001", "sessionId", "s-filter",
                        "projectCode", "qmssmp", "pageKey", "orders")));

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
        when(catalogClient.getPageAction("qmssmp", "orders", "query")).thenReturn(pageAction(
                "qmssmp", "orders", "query", "READ", false,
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
                        "sessionId", "s-overflow-filter", "projectCode", "qmssmp", "pageKey", "orders")));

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
                        "sessionId", "s-compound-write", "projectCode", "qmssmp", "pageKey", "orders")));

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
                        "sessionId", "s-english-write", "projectCode", "qmssmp", "pageKey", "orders")));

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
        when(catalogClient.getPageAction("qmssmp", "orders", "query")).thenReturn(pageAction(
                "qmssmp", "orders", "query", "WRITE", true,
                Map.of("type", "object", "properties", Map.of()), "ACTIVE"));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(text("该动作需要确认，未自动执行"))), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询当前页面有多少条记录", "sessionId", "s-unsafe",
                        "projectCode", "qmssmp", "pageKey", "orders")));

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
        when(catalogClient.getPageAction("qmssmp", "orders", "queryAndDelete")).thenReturn(pageAction(
                "qmssmp", "orders", "queryAndDelete", "READ", false,
                Map.of("type", "object", "properties", Map.of()), "ACTIVE"));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(
                model(List.of(text("写语义动作未走只读快捷路径"))), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询当前页面有多少条记录", "sessionId", "s-misdeclared-write",
                        "projectCode", "qmssmp", "pageKey", "orders")));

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
        when(catalogClient.getPageAction("qmssmp", "orders", "query")).thenReturn(pageAction(
                "qmssmp", "orders", "query", "READ", false,
                Map.of("type", "object", "properties", Map.of(
                        "pageNum", Map.of("type", "integer"),
                        "pageSize", Map.of("type", "integer"))), "ACTIVE"));
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(successWithStructuredCount(13));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of()), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询当前页面有多少条记录", "sessionId", "s-summary",
                        "projectCode", "qmssmp", "pageKey", "orders")));

        assertTrue(result.success());
        assertEquals("执行成功，共 13 条", result.answer());
    }

    @Test
    void ruleFirstPageQueryExplicitlyReportsNoMatchingRecords() {
        RuntimeAgentWorkflowToolSnapshot pageQuery = pageActionTool("wf-page-orders", "mall_order_page_query");
        stubWorkflow(pageQuery);
        setPageActionGraph(pageQuery, "orders", "query", "pageNum", "pageSize");
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        when(catalogClient.getPageAction("qmssmp", "orders", "query")).thenReturn(pageAction(
                "qmssmp", "orders", "query", "READ", false,
                Map.of("type", "object", "properties", Map.of(
                        "pageNum", Map.of("type", "integer"),
                        "pageSize", Map.of("type", "integer"))), "ACTIVE"));
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(successWithPageActionSummary(0));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of()), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询当前页面有多少条记录", "sessionId", "s-empty-summary",
                        "projectCode", "qmssmp", "pageKey", "orders")));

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
                  {"id":"write-api","type":"TOOL","config":{"qualifiedName":"orders:update"}},
                  {"id":"answer","type":"ANSWER","config":{"template":"done"}}
                ],"edges":[]}
                """);
        RuntimeControlCatalogClient catalogClient = mock(RuntimeControlCatalogClient.class);
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(text("复合工作流未自动执行"))), catalogClient);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(pageQuery), Map.of(
                        "message", "查询当前页面有多少条记录", "sessionId", "s-composite",
                        "projectCode", "qmssmp", "pageKey", "orders")));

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
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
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
                        "message", "查询班组及负责人", "sessionId", "s-multi", "projectCode", "qmssmp")));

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
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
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
                        "projectCode", "qmssmp", "tenantId", "tenant-a",
                        "roles", List.of("reader"), "pageInstanceId", "trusted-page",
                        "origin", "https://mall.example")));

        assertTrue(result.success());
        assertEquals(1, workflowInputs.size());
        Map<String, Object> workflowInput = workflowInputs.get(0);
        assertEquals("qmssmp", workflowInput.get("projectCode"));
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
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(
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
                        "message", "查询一班", "sessionId", "s-list-card", "projectCode", "qmssmp"),
                        null, (event, data) -> events.add(event)));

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
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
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
                        "sessionId", "s-page", "projectCode", "qmssmp")));

        assertTrue(result.success());
        assertEquals(2, result.metadata().get("workflowCallCount"));
        assertEquals(1, maxActive.get());
    }

    @Test
    void requiresBoundedReplanAfterFailureBeforeRetryingWorkflow() throws Exception {
        RuntimeAgentWorkflowToolSnapshot tool = tool("wf-team", "query_team");
        stubWorkflow(tool);
        AtomicInteger execution = new AtomicInteger();
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenAnswer(invocation -> execution.incrementAndGet() == 1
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
                        "message", "查询班组", "sessionId", "s-replan", "projectCode", "qmssmp")));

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
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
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
                        "projectCode", "qmssmp")));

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
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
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
                                "projectCode", "qmssmp"), null,
                        (event, data) -> emitted.add(event + ":" + String.valueOf(data))));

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
        when(graphExecutor.execute(any(), any(), any(), any(), any()))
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
                        "projectCode", "qmssmp")));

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
                        "projectCode", "qmssmp")));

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
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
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
                        "message", "我要重置条件", "sessionId", "s-model", "projectCode", "qmssmp",
                        "modelInstanceId", "untrusted-input-model")));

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
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(success("已停用"));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(
                calls(call("disable-1", "disable_team", Map.of("teamId", "team-1"))),
                calls(call("final-1", "begin_final_answer", Map.of())),
                text("班组已停用"),
                text("班组已停用"))));
        Map<String, Object> recordedPlan = Map.of(
                "summary", "查询并停用班组",
                "steps", List.of("查询班组", "停用班组"),
                "workflowToolNames", List.of("query_team", "disable_team"),
                "planNo", 1);
        Map<String, Object> continuation = new LinkedHashMap<>();
        continuation.put("continuationSchemaVersion", 3);
        continuation.put("executionCallCounts", Map.of("workflow", 1, "a2a", 0, "managed", 0, "handoff", 0));
        continuation.put("agentId", "agent-1");
        continuation.put("agentConfigVersionId", 7L);
        continuation.put("traceId", "trace-1");
        continuation.put("planNo", 1);
        continuation.put("waitingToolName", "query_team");
        continuation.put("plannedWorkflowToolNames", List.of("query_team", "disable_team"));
        continuation.put("plannedWorkflowCursor", 0);
        continuation.put("completedWorkflowToolNames", List.of());
        continuation.put("recordedPlan", recordedPlan);
        continuation.put("originalInput", Map.of(
                "message", "停用一班", "sessionId", "s-resume", "userId", "u-1",
                "appId", "qmssmp", "projectCode", "qmssmp"));

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.continueAfterWorkflowInteraction(
                continuation,
                Map.of("success", true, "status", "COMPLETED", "code", "OK", "answer", "找到一班"),
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(queryTool, disableTool), Map.of(
                        "message", "确认", "sessionId", "s-resume", "userId", "u-1",
                        "appId", "qmssmp", "projectCode", "qmssmp", "traceId", "trace-1")));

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
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(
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

        var identity = WorkflowExecutionIdentity.fromAgent(7L, "qmssmp", "user-1");
        var stateless = config(false).toBuilder().sessionMemoryEnabled(false).build();
        var first = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                Map.of("message", "查一下最近的销售订单", "sessionId", "s-flow-1"), null, null, null, identity));
        assertTrue(first.success(), first.code() + " " + first.metadata());
        assertEquals("共 2 张订单", first.answer());
        assertEquals(true, first.metadata().get("directFlowDelivered"));
        int modelCallsAfterFirst = modelCalls.get();

        var second = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                Map.of("message", "查一下最近的销售订单", "sessionId", "s-flow-1"), null, null, null, identity));
        assertTrue(second.success(), second.code() + " " + second.metadata());
        assertEquals("共 2 张订单", second.answer());
        assertEquals("REMEMBERED_DIRECT_FLOW", ((Map<?, ?>) second.metadata().get("model")).get("route"));
        assertEquals(true, second.metadata().get("directFlowDelivered"));
        assertEquals(modelCallsAfterFirst, modelCalls.get());
        verify(graphExecutor, org.mockito.Mockito.times(2)).execute(any(), any(), any(), any(), any());

        // a different question still goes to the model (no scripted reply left, so it cannot succeed as a flow)
        var third = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                Map.of("message", "华东科技有哪些销售订单", "sessionId", "s-flow-1"), null, null, null, identity));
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
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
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
        var identity = WorkflowExecutionIdentity.fromAgent(7L, "qmssmp", "user-1");
        var stateless = config(false).toBuilder().sessionMemoryEnabled(false).build();
        var request = new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                Map.of("message", "customer 10", "sessionId", "customer-session"), null, null, null, identity);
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
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(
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
        var user1 = WorkflowExecutionIdentity.fromAgent(7L, "qmssmp", "user-1");
        var user2 = WorkflowExecutionIdentity.fromAgent(7L, "qmssmp", "user-2");
        var stateless = config(false).toBuilder().sessionMemoryEnabled(false).build();
        var requests = List.of(
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                        Map.of("message", "查询销售订单", "sessionId", "s1"), null, null, null, user1),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                        Map.of("message", "查询销售订单", "sessionId", "s1"), null, null, null, user2),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                        Map.of("message", "查询销售订单", "sessionId", "s2"), null, null, null, user1),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                        Map.of("message", "查询销售订单", "sessionId", "s1", "pageKey", "other"), null, null, null, user1),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                        Map.of("message", "查询这个", "sessionId", "s1"), null, null, null, user1),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), stateless, List.of(flow),
                        Map.of("message", "查询这个", "sessionId", "s1"), null, null, null, user1));
        for (var request : requests) assertTrue(adapter.execute(request).success());
        assertEquals(requests.size(), modelCalls.get());
    }

    @Test
    void interactionResumeExecutesLaterOccurrenceOfTheSameRead() throws Exception {
        var read = tool("wf-repeat-stock", "query_stock");
        var wait = tool("wf-wait", "wait_form");
        List.of(read, wait).forEach(this::stubWorkflow);
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(success("stock"));
        var policy = mock(SupervisorRepeatableReadPolicy.class);
        when(policy.isRepeatable(any(), any())).thenAnswer(invocation ->
                "query_stock".equals(((RuntimeAgentWorkflowToolSnapshot) invocation.getArgument(0)).getToolName()));
        var adapter = adapter(model(List.of(
                calls(call("read-next", "query_stock", Map.of("warehouse", 2))),
                calls(call("final", "begin_final_answer", Map.of())), text("done"))));
        adapter.setRepeatableReadPolicy(policy);
        var plan = List.of("query_stock", "wait_form", "query_stock");
        var continuation = new LinkedHashMap<String, Object>();
        continuation.put("continuationSchemaVersion", 4);
        continuation.put("traceId", "trace-1");
        continuation.put("planNo", 1);
        continuation.put("executionCallCounts", Map.of("workflow", 2, "a2a", 0, "managed", 0, "handoff", 0));
        continuation.put("waitingToolName", "wait_form");
        continuation.put("plannedWorkflowToolNames", plan);
        continuation.put("plannedWorkflowCursor", 1);
        continuation.put("completedWorkflowToolNames", List.of("query_stock"));
        continuation.put("completedPlanPositions", List.of(0));
        continuation.put("blockedWorkflowToolNames", List.of());
        continuation.put("recordedPlan", Map.of("workflowToolNames", plan));
        var result = adapter.continueAfterWorkflowInteraction(continuation,
                Map.of("success", true, "status", "COMPLETED", "answer", "confirmed"),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(read, wait),
                        Map.of("message", "confirm", "sessionId", "s-resume", "traceId", "trace-1")));
        assertTrue(result.success(), result.code() + " " + result.metadata());
        assertEquals(3, result.metadata().get("workflowCallCount"));
        verify(graphExecutor).execute(any(), any(), any(), any(), any());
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
        var continuation = new LinkedHashMap<String, Object>();
        continuation.put("continuationSchemaVersion", 4);
        continuation.put("traceId", "trace-1");
        continuation.put("executionCallCounts", Map.of("workflow", 2, "a2a", 0, "managed", 0, "handoff", 0));
        continuation.put("waitingToolName", "wait_form");
        continuation.put("plannedWorkflowToolNames", plan);
        continuation.put("plannedWorkflowCursor", 0);
        continuation.put("completedWorkflowToolNames", List.of("query_stock"));
        continuation.put("completedPlanPositions", List.of(1));
        continuation.put("blockedWorkflowToolNames", List.of());
        continuation.put("recordedPlan", Map.of("workflowToolNames", plan));
        var result = adapter.continueAfterWorkflowInteraction(continuation,
                Map.of("success", true, "status", "COMPLETED", "answer", "confirmed"),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(read, wait),
                        Map.of("message", "confirm", "sessionId", "s-resume", "traceId", "trace-1")));
        assertTrue(result.success(), result.code() + " " + result.metadata());
        verifyNoInteractions(graphExecutor);
    }

    @Test
    void workflowContinuationCannotResetAnAlreadyConsumedCallBudget() throws Exception {
        var first = tool("wf-first", "first_query");
        var next = tool("wf-next", "next_query");
        stubWorkflow(first); stubWorkflow(next);
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(success("unexpected call"));
        var continuation = new LinkedHashMap<>(twoStepContinuation());
        continuation.put("executionCallCounts", Map.of("workflow",2,"a2a",0,"managed",0, "handoff", 0));
        var result = adapter(model(List.of(calls(call("next", "next_query", Map.of())),
                calls(call("final", "begin_final_answer", Map.of())), text("done"))))
                .continueAfterWorkflowInteraction(continuation,
                        Map.of("success",true,"status","COMPLETED","answer","first done"),
                        new SupervisorRuntimeAdapter.SupervisorRequest(agent(),config(false).toBuilder().maxWorkflowCalls(2).build(),
                                List.of(first,next),Map.of("sessionId","budget-resume")));
        assertFalse(result.success(), "the prior consumed budget must constrain the resumed plan");
        verify(graphExecutor, never()).execute(any(),any(),any(),any(),any());
    }

    @Test
    void continuationKeepsPublishedBindingsAndTrustedMemory() throws Exception {
        RuntimeAgentWorkflowToolSnapshot first = tool("wf-first", "first_query");
        RuntimeAgentWorkflowToolSnapshot next = tool("wf-next", "next_query");
        stubWorkflow(first);
        stubWorkflow(next);
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(success("next query complete"));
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
                        1L, "PREFERENCE", "format", "trusted-continuation-memory", null, "USER", 1D)), 0, false);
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
                        null, null, List.of(), memory, List.of(skill), List.of(remote), RuntimeEvalExecutionContext.none()));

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
                () -> assertTrue(prompt.contains("trusted-continuation-memory")),
                () -> assertFalse(prompt.contains("spoofed-input-memory")));
        verify(graphExecutor).execute(any(), any(), any(), any(), any(), any());
    }

    @Test
    void continuationPreservesReadOnlyEvaluationPolicy() throws Exception {
        RuntimeAgentWorkflowToolSnapshot first = tool("wf-first", "first_query");
        RuntimeAgentWorkflowToolSnapshot next = tool("wf-next", "next_query");
        stubWorkflow(first);
        stubWorkflow(next);
        when(graphExecutor.execute(any(), any(), any(), any(), any())).thenReturn(success("next query complete"));
        AgentScopeSupervisorRuntimeAdapter adapter = adapter(model(List.of(
                calls(call("next", "next_query", Map.of())),
                calls(call("final", "begin_final_answer", Map.of())), text("query complete"))));
        RuntimeEvalExecutionContext policy = RuntimeEvalExecutionContext.readOnly("exp-context", "item-context", "fixed-target");
        SupervisorRuntimeAdapter.SupervisorResult result = adapter.continueAfterWorkflowInteraction(
                twoStepContinuation(), Map.of("success", true, "status", "COMPLETED", "answer", "first complete"),
                new SupervisorRuntimeAdapter.SupervisorRequest(agent(), config(false), List.of(first, next),
                        Map.of("sessionId", "s-eval-context"), null, null, null, null, List.of(), null,
                        List.of(), List.of(), policy));

        assertTrue(result.success(), String.valueOf(result.metadata()));
        var executedPolicy = org.mockito.ArgumentCaptor.forClass(RuntimeEvalExecutionContext.class);
        verify(graphExecutor).execute(any(), any(), any(), any(), any(), executedPolicy.capture());
        assertEquals(policy, executedPolicy.getValue(), "the next GraphSpec execution must retain the server-owned evaluation policy");
    }

    private Map<String, Object> twoStepContinuation() {
        List<String> tools = List.of("first_query", "next_query");
        return Map.of("continuationSchemaVersion", 3, "agentId", "agent-1", "agentConfigVersionId", 7L,
                "executionCallCounts", Map.of("workflow",1,"a2a",0,"managed",0, "handoff", 0),
                "traceId", "trace-1", "waitingToolName", "first_query", "plannedWorkflowToolNames", tools,
                "plannedWorkflowCursor", 0, "completedWorkflowToolNames", List.of(),
                "recordedPlan", Map.of("summary", "two queries", "steps", tools, "workflowToolNames", tools, "planNo", 1));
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
                        agent(), config(false), List.of(queryTool), Map.of("traceId", "trace-1")));

        assertFalse(result.success());
        assertEquals("RUNTIME_INTERACTION_CONTINUATION_INVALID", result.code());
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
        Map<String, Object> continuation = new LinkedHashMap<>();
        continuation.put("continuationSchemaVersion", 3);
        continuation.put("executionCallCounts", Map.of("workflow",1,"a2a",0,"managed",0, "handoff", 0));
        continuation.put("agentId", "agent-1");
        continuation.put("agentConfigVersionId", 7L);
        continuation.put("traceId", "trace-1");
        continuation.put("waitingToolName", "query_team");
        continuation.put("plannedWorkflowToolNames", List.of("query_team"));
        continuation.put("plannedWorkflowCursor", 0);
        continuation.put("completedWorkflowToolNames", List.of());
        continuation.put("recordedPlan", Map.of(
                "summary", "query",
                "steps", List.of("query"),
                "workflowToolNames", List.of("query_team"),
                "planNo", 1));
        RuntimeAgentWorkflowToolSnapshot queryTool = tool("wf-query", "query_team");
        stubWorkflow(queryTool);

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.continueAfterWorkflowInteraction(
                continuation,
                Map.of("success", true, "status", "COMPLETED", "code", "OK", "answer", "完成"),
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), config(false), List.of(queryTool), Map.of(
                        "sessionId", "s-resume", "interactionId", "wfi_1",
                        "uiSubmit", Map.of("action", "confirm"))));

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
                new ManagedExecutorProperties(true, true, "qmssmp", "ANALYZE_READONLY",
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
                WorkflowExecutionIdentity.fromAgent("tenant-a", null, null, "user-a")));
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
                .status("PUBLISHED")
                .build();
        ManagedExecutorAgentDelegationService delegation = mock(ManagedExecutorAgentDelegationService.class);
        var managedPolicy = new ManagedExecutorAgentDelegationService.DelegationPolicy(
                true,
                false,
                ManagedExecutorAgentDelegationService.TOOL_NAMES,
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
                "tenant-a", 7L, "qmssmp", "user-a");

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
                        identity));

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
                        && "qmssmp".equals(value.projectCode()) && "user-a".equals(value.userId())),
                any(),
                org.mockito.ArgumentMatchers.eq(Map.of(
                        "objective", "Inspect the repository and run its governed checks")),
                org.mockito.ArgumentMatchers.eq("trace-1"));
        verifyNoInteractions(graphExecutor);
    }

    @Test
    void registersOnlyManagedToolsExposedByTheFailClosedPerRunPolicy() {
        RuntimeAgentConfigSnapshot config = config(false).toBuilder()
                .status("PUBLISHED")
                .build();
        ManagedExecutorAgentDelegationService delegation = mock(ManagedExecutorAgentDelegationService.class);
        var managedPolicy = new ManagedExecutorAgentDelegationService.DelegationPolicy(
                true,
                false,
                ManagedExecutorAgentDelegationService.TOOL_NAMES,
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
                                "tenant-a", 7L, "qmssmp", "user-a")));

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
                new SupervisorExecutionTraceService.TraceHandle("trace-1", "span-1", 1L, LocalDateTime.now());
        when(traceService.begin(any(), any(), any(), any())).thenReturn(handle);
        when(traceService.begin(any(), any(), any(), any(), any())).thenReturn(handle);
        when(traceService.beginOrResume(any(), any(), any(), any())).thenReturn(handle);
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
                    objectMapper, null, null));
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
                objectMapper, null, null));
    }

    private AgentScopeSupervisorRuntimeAdapter adapterWithContextEngineering(
            RuntimeModelServiceClient modelClient,
            RuntimeSessionMemoryService memoryService,
            RuntimeContextEngineeringService contextEngineeringService) {
        SupervisorExecutionTraceService.TraceHandle handle =
                new SupervisorExecutionTraceService.TraceHandle(
                        "trace-1", "span-1", 1L, LocalDateTime.now());
        when(traceService.begin(any(), any(), any(), any())).thenReturn(handle);
        when(traceService.begin(any(), any(), any(), any(), any())).thenReturn(handle);
        when(traceService.beginOrResume(any(), any(), any(), any())).thenReturn(handle);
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
                contextEngineeringService, null));
    }

    private AgentScopeSupervisorRuntimeAdapter withRiskGuard(AgentScopeSupervisorRuntimeAdapter adapter) {
        adapter.setBusinessMethodRiskGuard(mock(SupervisorBusinessMethodRiskGuard.class));
        return adapter;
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
                "agent-1", 7L, "qmssmp", "team-assistant", "班组助手", null,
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
            version.setSnapshotJson("{\"defaultModelInstanceId\":\"" + publishedModelInstanceId + "\"}");
        } else {
            version.setSnapshotJson("{\"defaultModelInstanceId\":null}");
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
