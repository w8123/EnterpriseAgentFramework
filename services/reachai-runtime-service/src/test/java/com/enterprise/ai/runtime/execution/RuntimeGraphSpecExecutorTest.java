package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.client.capability.CapabilityResponses;
import com.enterprise.ai.common.capability.CapabilityInvocationFailureCategory;
import com.enterprise.ai.common.capability.CapabilityInvocationRequest;
import com.enterprise.ai.common.capability.CapabilityInvocationResponse;
import com.enterprise.ai.common.capability.CapabilityInvocationStatus;
import com.enterprise.ai.common.capability.ConsoleCapabilityInvocationContracts;
import com.enterprise.ai.common.capability.HttpApiConsoleContracts;
import com.enterprise.ai.common.capability.WorkflowReadOnlyTrialPolicy;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeHit;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeRetrievalData;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient.KnowledgeRetrievalResult;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.checkpoint.WorkflowCheckpointCodec;
import com.enterprise.ai.runtime.registry.RuntimeAgentGraphSyncContracts.AgentGraphRegistration;
import com.enterprise.ai.runtime.workflow.RuntimeSdkWorkflowHotTuneSupport;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest.ChatMessage;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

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

class RuntimeGraphSpecExecutorTest {

    @Test
    void retiredNodeConfigAndInferredExtractionFailBeforeAnEarlierToolRuns() throws Exception {
        var mapper = new ObjectMapper();
        for (var test : List.of(
                List.of("TEMPLATE", "content", "template"),
                List.of("VARIABLE_AGGREGATOR", "mode", "aggregateMode"),
                List.of("IF_ELSE", "groups", "conditionGroups"),
                List.of("IF_ELSE", "cases", "conditionGroups"),
                List.of("PARAMETER_EXTRACT", "mode", "extractMode"),
                List.of("PARAMETER_EXTRACT", "parameters", "fields"),
                List.of("PARAMETER_EXTRACT", "input", "inputExpression"),
                List.of("INTENT_CLASSIFIER", "categories", "classes"),
                List.of("INTENT_CLASSIFIER", "input", "inputExpression"))) {
            var field = test.get(1);
            Object value = switch (field) {
                case "mode" -> "PARAMETER_EXTRACT".equals(test.get(0)) ? "expression" : "object";
                case "content", "input" -> "message";
                default -> List.of(Map.of("id", "a", "name", "item"));
            };
            for (boolean mixed : List.of(false, true)) {
                var config = new java.util.LinkedHashMap<String, Object>();
                config.put(field, value);
                if (mixed) config.put(test.get(2), value);
                if ("PARAMETER_EXTRACT".equals(test.get(0)) && !"mode".equals(field)) {
                    config.put("extractMode", "expression");
                }
                assertInvalidAfterTool(mapper, test.get(0), config, field);
            }
        }
        assertInvalidAfterTool(mapper, "KNOWLEDGE_WRITE", Map.of("mode", "append"), "mode");
        assertInvalidAfterTool(mapper, "KNOWLEDGE_WRITE", Map.of("tags", List.of()), "tags");
        assertInvalidAfterTool(mapper, "HUMAN_APPROVAL", Map.of("approvers", List.of()), "approvers");
        assertInvalidAfterTool(mapper, "VARIABLE_AGGREGATOR",
                Map.of("items", List.of(Map.of("source", "current", "expression", "old"))), "items.expression");
        assertInvalidAfterTool(mapper, "IF_ELSE", Map.of("conditionGroups", List.of(Map.of("conditions",
                List.of(Map.of("left", "current", "variable", "old"))))), "conditions.variable");
        for (var config : List.<Map<String, Object>>of(Map.of(), Map.of("extractMode", "unknown"),
                Map.of("extractMode", "LLM"), Map.of("extractMode", 1), Map.of("modelInstanceId", "model"),
                Map.of("instruction", "extract"), Map.of("fields", List.of(Map.of("name", "name"))))) {
            assertInvalidAfterTool(mapper, "PARAMETER_EXTRACT", config, "extractMode");
        }
        assertTrue(modelClient.requests.isEmpty());
        assertTrue(capabilityClient.requests.isEmpty());
    }

    private void assertInvalidAfterTool(ObjectMapper mapper, String kind, Map<String, Object> config,
                                        String field) throws Exception {
        var graph = mapper.writeValueAsString(Map.of("entryNodeId", "tool", "exitNodeIds", List.of("bad"),
                "nodes", List.of(Map.of("id", "tool", "type", "TOOL", "ref", Map.of("qualifiedName", "orders:query")),
                        Map.of("id", "bad", "type", kind, "config", config)),
                "edges", List.of(Map.of("from", "tool", "to", "bad"))));
        var result = executor.execute(graph, Map.of());
        assertEquals("RUNTIME_GRAPH_NODE_CONFIG_UNSUPPORTED", result.code(), graph);
        assertTrue(result.answer().contains(field), result.answer());
        assertEquals("bad", result.nodeId());
    }

    @Test
    void knowledgeRetrievalRejectsLegacyOrAmbiguousScopeBeforeDispatch() throws Exception {
        var knowledge = mock(RuntimeKnowledgeRetrievalClient.class);
        var mapper = new ObjectMapper();
        var runtime = new RuntimeGraphSpecExecutor(mapper, null, null, null, knowledge, null, null);
        for (var bad : List.<Map<String, Object>>of(Map.of("knowledgeBaseCode", "one"),
                Map.of("knowledgeBaseCodes", "one"), Map.of("knowledgeBaseCodes", List.of("one", 2)),
                Map.of("knowledgeBaseCodes", List.of("one"), "knowledgeBaseCode", "two"),
                Map.of("knowledgeBaseCodes", List.of("one"), "minScore", 0.8),
                Map.of("knowledgeBaseCodes", List.of("one"), "minScore", 0.8, "similarityThreshold", 0.2),
                Map.of("knowledgeBaseCodes", List.of("one"), "similarityThreshold", "NaN"))) {
            var config = new java.util.LinkedHashMap<>(bad);
            config.put("query", "input");
            config.put("evidencePolicy", "REQUIRED");
            var graph = mapper.writeValueAsString(Map.of("entryNodeId", "kb", "exitNodeIds", List.of("kb"),
                    "nodes", List.of(Map.of("id", "kb", "type", "KNOWLEDGE_RETRIEVAL", "config", config))));
            var result = runtime.execute(graph, Map.of("message", "question"));
            assertFalse(result.success(), bad.toString());
            assertTrue(result.code().contains("KNOWLEDGE"), result.code());
        }
        verifyNoInteractions(knowledge);
    }

    @Test
    void refusesMissingEvidencePolicyBeforeRetrieval() {
        var knowledge = mock(RuntimeKnowledgeRetrievalClient.class);
        var runner = new RuntimeGraphSpecExecutor(new ObjectMapper(), modelClient, capabilityClient,
                mock(RuntimeControlCatalogClient.class), knowledge, null, null);
        var result = runner.execute("""
                {"entryNodeId":"kb","exitNodeIds":["kb"],"nodes":[{"id":"kb","type":"KNOWLEDGE_RETRIEVAL",
                 "config":{"knowledgeBaseCodes":["kb1"],"query":"input"}}]}
                """, Map.of("message", "query"));
        assertFalse(result.success());
        assertEquals("GRAPH_KNOWLEDGE_EVIDENCE_POLICY_INVALID", result.code());
        verifyNoInteractions(knowledge);
    }

    @Test
    void requiredEvidenceUsesTheKnowledgeServicesCombinedHitsForAllRequestedBases() throws Exception {
        var mapper = new ObjectMapper();
        for (var sample : mapper.readTree(new java.io.File("../../scripts/fixtures/workflow-evidence.json"))) {
            var codes = new ArrayList<String>();
            var hits = new ArrayList<KnowledgeHit>();
            for (var result : sample.get("results")) {
                String code = "kb_" + codes.size();
                codes.add(code);
                for (var hit : result.isArray() ? result : result.path("hits")) {
                    hits.add(KnowledgeHit.builder().knowledgeBaseCode(code).content(hit.path("text").asText()).build());
                }
            }
            var knowledge = mock(RuntimeKnowledgeRetrievalClient.class);
            when(knowledge.retrieve(any())).thenReturn(new KnowledgeRetrievalResult(200, "ok",
                    new KnowledgeRetrievalData("question", hits, hits.size(),
                        hits.isEmpty() ? "NO_EVIDENCE" : "HIT", hits.isEmpty(), Map.of())));
            var runner = new RuntimeGraphSpecExecutor(mapper, modelClient, capabilityClient,
                    mock(RuntimeControlCatalogClient.class), knowledge, null, null);
            var graph = """
                    {"entryNodeId":"kb","exitNodeIds":["hit","miss"],"nodes":[
                      {"id":"kb","type":"KNOWLEDGE_RETRIEVAL","config":{
                        "knowledgeBaseCodes":%s,"query":"input","evidencePolicy":"REQUIRED"}},
                      {"id":"hit","type":"ANSWER","config":{"template":"HIT"}},
                      {"id":"miss","type":"ANSWER","config":{"template":"MISS"}}],
                     "edges":[{"from":"kb","to":"hit","condition":"route:evidence"},
                              {"from":"kb","to":"miss","condition":"route:no_evidence"}]}
                    """.formatted(mapper.writeValueAsString(codes));
            var actual = runner.execute(graph, Map.of("message", "question"));
            assertTrue(actual.success(), actual::answer);
            assertEquals(sample.get("expected").asText(), actual.answer(), sample.get("name").asText());
            var request = ArgumentCaptor.forClass(RuntimeKnowledgeRetrievalClient.KnowledgeRetrievalRequest.class);
            verify(knowledge).retrieve(request.capture());
            assertEquals(codes, request.getValue().getKnowledgeBaseCodes());
        }
    }

    @Test
    void executesSharedWorkflowContractThroughEvidenceAndAllApprovalRoutes() throws Exception {
        var mapper = new ObjectMapper();
        var registration = mapper.readValue(new java.io.File("../../scripts/fixtures/workflow-contract.json"),
                AgentGraphRegistration.class);
        assertEquals(3L, registration.sourceRevision());
        String graph = mapper.writeValueAsString(registration.graphSpec());
        var knowledge = mock(RuntimeKnowledgeRetrievalClient.class);
        var runner = new RuntimeGraphSpecExecutor(mapper, modelClient, capabilityClient,
                mock(RuntimeControlCatalogClient.class), knowledge, null, null);
        var identity = WorkflowExecutionIdentity.fromAgent("default", 1L, "demo", "u1");
        var input = Map.<String, Object>of("params", Map.of("query", "refund"),
                "workflowDefaultModelInstanceId", "test-model");
        var hit = KnowledgeHit.builder().id("1").chunkId("1").knowledgeBaseCode("faq")
                .content("within 7 days").score(0.9f).build();
        when(knowledge.retrieve(any())).thenReturn(
                new KnowledgeRetrievalResult(200, "ok", new KnowledgeRetrievalData("refund", List.of(), 0, "NO_EVIDENCE", true, Map.of())),
                new KnowledgeRetrievalResult(200, "ok", new KnowledgeRetrievalData("refund", List.of(hit), 1, "HIT", false, Map.of())));

        var miss = runner.execute(graph, input, identity);
        assertTrue(miss.success(), miss.code());
        assertEquals("stop", miss.answer());
        assertTrue(modelClient.requests.isEmpty());
        assertTrue(capabilityClient.requests.isEmpty());

        for (String action : List.of("timeout", "reject", "approve")) {
            var wait = runner.execute(graph, input, identity);
            assertTrue(wait.isWaitingUser(), wait.code());
            assertEquals(125, ((Map<?, ?>) wait.uiRequest()).get("ttlSeconds"));
            assertEquals("route_timeout", ((Map<?, ?>) wait.metadata().get("approvalPolicy")).get("onTimeout"));
            var state = new java.util.LinkedHashMap<>(wait.resumeCheckpoint());
            state.put("__pendingInteractionId", wait.interactionId());
            state.put("__pendingInteractionNodeId", "review");
            state.put("__interactionResume", Map.of("nodeId", "review", "interactionId", wait.interactionId(),
                    "action", action, "values", Map.of()));
            var resumed = runner.executeFromCheckpoint(graph, state, "review",
                    WorkflowCheckpointCodec.SCHEMA_VERSION, WorkflowCheckpointCodec.ENGINE_VERSION, identity);
            assertTrue(resumed.success(), action + ": " + resumed.code() + " " + resumed.answer());
            if (!"approve".equals(action)) {
                assertEquals("stop", resumed.answer());
                assertTrue(capabilityClient.requests.isEmpty());
            }
        }
        assertEquals(3, modelClient.requests.size());
        var request = modelClient.requests.get(0);
        assertEquals(2, request.getMessages().size());
        assertMessage(request.getMessages().get(0), "system", "one");
        assertMessage(request.getMessages().get(1), "user", "question");
        assertEquals(Map.of("temperature", 0.2, "top_p", 0.8, "max_tokens", 128), request.getOptions());
        assertEquals(List.of("demo:lookup"), capabilityClient.qualifiedNames);
        assertEquals(Map.of("id", 42, "active", false, "info", Map.of("flag", true), "values", List.of(1, 2)),
                capabilityClient.requests.get(0).get("input"));
    }

    @Test
    void classifierHotTuneReachesTheModelAndClearingRestoresTheBase() {
        String graph = """
                {"entryNodeId":"cls","exitNodeIds":["answer"],"nodes":[
                   {"id":"cls","type":"INTENT_CLASSIFIER","config":{
                      "strategy":"LLM","modelInstanceId":"m1","llmPrompt":"original",
                      "classes":[{"id":"a","label":"Alpha"}]}},
                   {"id":"answer","type":"ANSWER","config":{"template":"done"}}],
                   "edges":[{"from":"cls","to":"answer","condition":"route:a"}]}
                """;
        var model = new CapturingModelClient("{\"route\":\"a\",\"confidence\":1.0}");
        var mapper = new ObjectMapper();
        var runner = new RuntimeGraphSpecExecutor(mapper, model, capabilityClient, mock(RuntimeControlCatalogClient.class), null, null, null);
        String tuned = RuntimeSdkWorkflowHotTuneSupport.validateAndApply(graph,
                Map.of("cls", Map.of("llmPrompt", "updated")), mapper);
        String cleared = RuntimeSdkWorkflowHotTuneSupport.validateAndApply(graph, Map.of(), mapper);
        assertTrue(runner.execute(tuned, Map.of("message", "question")).success());
        assertTrue(runner.execute(cleared, Map.of("message", "question")).success());
        assertMessage(model.requests.get(0).getMessages().get(1), "user", "updated");
        assertMessage(model.requests.get(1).getMessages().get(1), "user", "original");
    }

    @Test
    void hotTuneChangesOnlyActiveMessagesAndSendsProviderOptions() {
        String graph = """
                {"entryNodeId":"llm","exitNodeIds":["llm"],"nodes":[{"id":"llm","type":"LLM",
                "config":{"modelInstanceId":"model-1","modelParams":{"temperature":0.9,"seed":123},"messages":[
                  {"role":"system","enabled":false,"content":"off"},{"role":"system","content":"first"},
                  {"role":"system","content":"fixed"},{"role":"user","content":"question 1"},
                  {"role":"assistant","content":"reply"},{"role":"user","content":"question 2"},
                  {"role":"user","enabled":false,"content":"off"}]}}],"edges":[]}
                """;
        String tuned = RuntimeSdkWorkflowHotTuneSupport.validateAndApply(graph, Map.of("llm",
                Map.of("systemPrompt", "instructions", "userPrompt", "new question",
                        "temperature", 0.2, "topP", 0.8, "maxTokens", 120)), new ObjectMapper());
        var result = executor.execute(tuned, Map.of("message", "fallback"));
        assertTrue(result.success(), result.answer());
        var request = modelClient.requests.get(0);
        assertEquals(Map.of("seed", 123, "temperature", 0.2, "top_p", 0.8, "max_tokens", 120), request.getOptions());
        var messages = request.getMessages();
        assertEquals(5, messages.size());
        assertMessage(messages.get(0), "system", "instructions");
        assertMessage(messages.get(1), "system", "fixed");
        assertMessage(messages.get(2), "user", "question 1");
        assertMessage(messages.get(3), "assistant", "reply");
        assertMessage(messages.get(4), "user", "new question");
    }

    @Test
    void llmExpandsOnlyAuthoredReferencesAndUsesTrustedProject() {
        var control = mock(RuntimeControlCatalogClient.class);
        var request = new RuntimeControlCatalogClient.PromptRequest(7L, List.of(
                new RuntimeControlCatalogClient.PromptReference("rules", 2),
                new RuntimeControlCatalogClient.PromptReference("style", null)));
        when(control.resolvePrompts(request)).thenReturn(List.of(
                new RuntimeControlCatalogClient.PromptFragment("rules", 2, "固定规则"),
                new RuntimeControlCatalogClient.PromptFragment("style", 5, "简明")));
        var runner = new RuntimeGraphSpecExecutor(new ObjectMapper(), modelClient, capabilityClient, control, null, null, null);
        String graph = """
                {"entryNodeId":"llm","exitNodeIds":["llm"],"nodes":[{"id":"llm","type":"LLM",
                 "config":{"modelInstanceId":"model-1","messages":[{"role":"system","content":"遵守{{prompt:rules@v2}}"},
                                {"role":"user","content":"{{prompt:style@production}} {{input}}"},
                                {"role":"assistant","enabled":false,"content":"{{prompt:skipped}}"}]}}]}
                """;
        var input = Map.<String, Object>of("message", "{{prompt:spoof}}", "projectId", 77L);
        assertEquals("RUNTIME_GRAPH_PROMPT_REFERENCE_INVALID", runner.execute(graph, input).code());
        verifyNoInteractions(control);
        assertTrue(modelClient.requests.isEmpty());
        var result = runner.execute(graph, input, WorkflowExecutionIdentity.fromAgent(7L, "orders"));
        assertTrue(result.success(), result.code());
        verify(control).resolvePrompts(request);
        var messages = modelClient.requests.get(0).getMessages();
        assertMessage(messages.get(0), "system", "遵守固定规则");
        assertMessage(messages.get(1), "user", "简明 {{prompt:spoof}}");
    }

    @Test
    void sdkModelChecksCurrentGrantOnEveryRunBeforeTheModelReceivesAnyRequest() {
        var guard = mock(com.enterprise.ai.runtime.client.control.RuntimeSdkResourceGuard.class);
        var executor = new RuntimeGraphSpecExecutor(new ObjectMapper(), modelClient, capabilityClient, mock(RuntimeControlCatalogClient.class), null, null, null);
        executor.setSdkResourceGuard(guard);
        var binding = com.enterprise.ai.common.resources.SdkResourceBinding.model("chat", "model-a");
        String graph = """
                {"entryNodeId":"ask","exitNodeIds":["ask"],"nodes":[{"id":"ask","type":"LLM","config":{
                 "modelInstanceId":"model-a","messages":[{"role":"user","content":"Hello"}],"sdkResourceAccess":{"projectId":7,"projectCode":"orders",
                 "bindings":[{"kind":"MODEL","alias":"chat","target":"model-a"}]}}}],"edges":[]}
                """;
        assertTrue(executor.execute(graph, Map.of("message", "hello")).success());
        assertEquals(1, modelClient.requests.size());
        org.mockito.Mockito.doThrow(new IllegalStateException("grant withdrawn")).when(guard).require(7L, "orders", List.of(binding));
        assertEquals("SDK_PROJECT_RESOURCE_ACCESS_DENIED", executor.execute(graph, Map.of("modelInstanceId", "other")).code());
        assertEquals(1, modelClient.requests.size());
    }

    @Test
    void trustedDraftSendsOnlyConfirmedOptionalValuesAndIgnoresFlattenedSpoof() throws Exception {
        var control = mock(RuntimeControlCatalogClient.class);
        when(control.executePageBridge(any())).thenReturn(new RuntimeControlCatalogClient.PageBridgeExecutionResponse(
                true, "PAGE_BRIDGE_COMPLETED", "SUCCESS", Map.of(), List.of()));
        var executor = new RuntimeGraphSpecExecutor(new ObjectMapper(), modelClient, capabilityClient, control, null, null, null);
        String graph = """
                {"env":{"reachaiTrustedPageDraft":true},"entryNodeId":"input","exitNodeIds":["action"],"nodes":[
                 {"id":"input","type":"USER_INPUT","config":{"outputAlias":"params","fields":[
                   {"name":"nickname","type":"string","required":false,"source":"input.nickname"},
                   {"name":"address","type":"string","required":false,"source":"input.address"}]}},
                 {"id":"action","type":"PAGE_ACTION",
                 "config":{"pageKey":"personal","actionKey":"fill","inputMapping":{
                   "nickname":"params.nickname","address":"params.address"}}}],"edges":[{"from":"input","to":"action"}]}
                """;
        var declaration = Map.<String, Object>of("approvalId", 7L, "revision", 3L,
                "catalogHash", "a".repeat(64), "projectCode", "mall", "pageKey", "personal", "actionKey", "fill",
                "fieldLabels", Map.of("nickname", "昵称", "address", "地址"));
        var marker = com.enterprise.ai.runtime.execution.context.TrustedPageDraftExecution.fromRuntime(
                Map.of("declaration", declaration, "graphHash", java.util.HexFormat.of().formatHex(
                        java.security.MessageDigest.getInstance("SHA-256").digest(graph.getBytes(java.nio.charset.StandardCharsets.UTF_8)))), Map.of("nickname", "Alice"), List.of("电话"));
        var incomplete = new java.util.LinkedHashMap<>(marker.checkpoint());
        incomplete.remove("unhandledItemLabels");
        org.junit.jupiter.api.Assertions.assertNull(
                com.enterprise.ai.runtime.execution.context.TrustedPageDraftExecution.fromCheckpoint(incomplete));
        marker = com.enterprise.ai.runtime.execution.context.TrustedPageDraftExecution.fromCheckpoint(marker.checkpoint());
        var input = new java.util.LinkedHashMap<String, Object>();
        input.put("sessionId", "s1"); input.put("agentId", "bot"); input.put("projectCode", "mall");
        input.put("message", "帮我改资料，昵称 Alice，电话 17888888008");
        input.put("params.nickname", "attacker"); input.put("params", Map.of("nickname", "attacker", "address", "injected"));
        input.put(com.enterprise.ai.runtime.execution.context.TrustedPageDraftExecution.CONTEXT_KEY, marker);
        var result = executor.execute(graph, input, WorkflowExecutionIdentity.fromEmbedSession("default", 7L, "mall", "user"));
        assertTrue(result.success());
        assertTrue(result.answer().contains("昵称"));
        assertTrue(result.answer().contains("未列出的内容未处理"));
        assertTrue(result.answer().contains("这些条目未处理：电话"));
        assertFalse(result.answer().contains("17888888008"));
        assertFalse(result.answer().contains("电话已"));
        var captured = ArgumentCaptor.forClass(RuntimeControlCatalogClient.PageBridgeExecutionRequest.class);
        verify(control).executePageBridge(captured.capture());
        assertEquals(Map.of("nickname", "Alice"), captured.getValue().args());
        assertTrue(captured.getValue().confirmRequired());
        assertEquals(7L, captured.getValue().effectApprovalId());
        assertEquals(3L, captured.getValue().effectApprovalRevision());
    }

    @Test
    void markedGraphCannotExecuteThroughDirectOrForgedContext() {
        var control = mock(RuntimeControlCatalogClient.class);
        var executor = new RuntimeGraphSpecExecutor(new ObjectMapper(), modelClient, capabilityClient, control, null, null, null);
        String graph = "{\"env\":{\"reachaiTrustedPageDraft\":true},\"entryNodeId\":\"action\",\"exitNodeIds\":[\"action\"],\"nodes\":[{\"id\":\"action\",\"type\":\"PAGE_ACTION\",\"config\":{\"pageKey\":\"page\",\"actionKey\":\"fill\"}}]}";
        var direct = executor.execute(graph, Map.of("sessionId", "s", "projectCode", "p"));
        assertFalse(direct.success()); assertEquals("RUNTIME_PAGE_DRAFT_AUTH_REQUIRED", direct.code());
        var forged = executor.execute(graph, Map.of("sessionId", "s", "projectCode", "p",
                com.enterprise.ai.runtime.execution.context.TrustedPageDraftExecution.CONTEXT_KEY, Map.of("graphHash", "a".repeat(64))));
        assertFalse(forged.success()); assertEquals("RUNTIME_PAGE_DRAFT_AUTH_REQUIRED", forged.code());
        verifyNoInteractions(control);
    }

    @Test
    void documentNavigationSuspendsAndResumesTheSamePageActionWithoutReplayingEarlierNodes() {
        var control = mock(RuntimeControlCatalogClient.class);
        when(control.executePageBridge(any())).thenReturn(
                new RuntimeControlCatalogClient.PageBridgeExecutionResponse(false,
                        "PAGE_BRIDGE_DOCUMENT_NAVIGATION_REQUIRED", "WAITING",
                        Map.of("navigationRequestId", "nav-1", "pageKey", "personal", "route", "/personal"), List.of()),
                new RuntimeControlCatalogClient.PageBridgeExecutionResponse(true,
                        "PAGE_BRIDGE_COMPLETED", "SUCCESS", Map.of(), List.of()));
        var target = new RuntimeGraphSpecExecutor(new ObjectMapper(), mock(RuntimeModelServiceClient.class), capabilityClient, control, null, null, null);
        String graph = """
                {"entryNodeId":"lookup","exitNodeIds":["action"],"nodes":[
                  {"id":"lookup","type":"TOOL","ref":{"qualifiedName":"orders:query"}},
                  {"id":"action","type":"PAGE_ACTION","config":{"pageKey":"personal","actionKey":"fill","routePattern":"/personal"}}
                ],"edges":[{"from":"lookup","to":"action"}]}
                """;
        var input = Map.<String, Object>of("sessionId", "s1", "agentId", "bot", "projectCode", "mall");
        var waiting = target.execute(graph, input);
        assertTrue(waiting.isWaitingUser());
        assertEquals(1, capabilityClient.requests.size());
        assertTrue(waiting.uiRequest() instanceof Map<?, ?>);
        assertEquals(1800, ((Map<?, ?>) waiting.uiRequest()).get("ttlSeconds"));
        assertEquals(Boolean.TRUE, ((Map<?, ?>) ((Map<?, ?>) waiting.uiRequest()).get("behavior")).get("readonly"));
        assertEquals(Boolean.TRUE, ((Map<?, ?>) ((Map<?, ?>) waiting.uiRequest()).get("behavior")).get("blocking"));
        var resumedState = new java.util.LinkedHashMap<String, Object>(waiting.resumeCheckpoint());
        resumedState.put(com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes.RESUME_CONTEXT_KEY,
                Map.of("nodeId", "action", "interactionId", waiting.interactionId(), "action", "confirm", "values", Map.of()));
        var resumed = target.executeFromNode(graph, resumedState, "action");
        assertTrue(resumed.success());
        assertEquals(1, capabilityClient.requests.size());
        var requests = ArgumentCaptor.forClass(RuntimeControlCatalogClient.PageBridgeExecutionRequest.class);
        verify(control, org.mockito.Mockito.times(2)).executePageBridge(requests.capture());
        assertEquals(null, requests.getAllValues().get(0).resumeNavigationRequestId());
        assertEquals(waiting.interactionId(), requests.getAllValues().get(0).navigationInteractionId());
        assertEquals("nav-1", requests.getAllValues().get(1).resumeNavigationRequestId());
        assertEquals(waiting.interactionId(), requests.getAllValues().get(1).navigationInteractionId());
    }

    @Test
    void pageActionOptionalExtractDefaultsDoNotSupplyAbsentFields() {
        var control = mock(RuntimeControlCatalogClient.class);
        when(control.executePageBridge(any())).thenReturn(new RuntimeControlCatalogClient.PageBridgeExecutionResponse(
                true, "PAGE_BRIDGE_COMPLETED", "SUCCESS", Map.of(), List.of()));
        var model = new CapturingModelClient("{\"nickName\":\"Alice\",\"address\":null,\"explicitBlank\":\"\"}");
        var target = new RuntimeGraphSpecExecutor(new ObjectMapper(), model, capabilityClient, control, null, null, null);
        String graph = """
                {"entryNodeId":"extract","exitNodeIds":["action"],"nodes":[
                  {"id":"extract","type":"PARAMETER_EXTRACT","config":{"extractMode":"llm","fields":[
                    {"name":"nickName","type":"string","required":false,"defaultValue":""},
                    {"name":"address","type":"string","required":false,"defaultValue":""},
                    {"name":"signature","type":"string","required":false,"defaultValue":""},
                    {"name":"explicitBlank","type":"string","required":false,"defaultValue":""},
                    {"name":"fallback","type":"string","required":false,"defaultValue":"keep"},
                    {"name":"count","type":"integer","required":false,"defaultValue":0},
                    {"name":"enabled","type":"boolean","required":false,"defaultValue":false}
                  ]}},
                  {"id":"action","type":"PAGE_ACTION","config":{"pageKey":"personal","actionKey":"fill",
                    "inputMapping":{"nickName":"nodeOutput.extract.nickName","address":"nodeOutput.extract.address",
                      "signature":"nodeOutput.extract.signature",
                      "explicitBlank":"nodeOutput.extract.explicitBlank","fallback":"nodeOutput.extract.fallback",
                      "count":"nodeOutput.extract.count","enabled":"nodeOutput.extract.enabled"}}}
                ],"edges":[{"from":"extract","to":"action"}]}
                """;
        var input = Map.<String, Object>of("sessionId", "s1", "agentId", "bot", "projectCode", "mall",
                "message", "Update nickname", "workflowDefaultModelInstanceId", "model");
        assertTrue(target.execute(graph, input).success());
        var request = ArgumentCaptor.forClass(RuntimeControlCatalogClient.PageBridgeExecutionRequest.class);
        verify(control).executePageBridge(request.capture());
        var args = request.getValue().args();
        assertEquals("Alice", args.get("nickName"));
        assertTrue(args.containsKey("address"));
        assertEquals(null, args.get("address"));
        assertFalse(args.containsKey("signature"));
        assertEquals("", args.get("explicitBlank"));
        assertEquals("keep", args.get("fallback"));
        assertEquals(0, args.get("count"));
        assertEquals(false, args.get("enabled"));
    }

    @Test
    void expressionExtractOmitsOptionalBlankDefaultButRequiredBlankStillFails() {
        String graph = """
                {"entryNodeId":"extract","exitNodeIds":["tool"],"nodes":[
                  {"id":"extract","type":"PARAMETER_EXTRACT","config":{"extractMode":"expression","fields":[
                    {"name":"nickname","type":"string","source":"params.nickname","required":false,"defaultValue":""},
                    {"name":"fallback","type":"string","source":"params.absent","required":false,"defaultValue":"ok"}
                  ]}},
                  {"id":"tool","type":"TOOL","ref":{"qualifiedName":"orders:query"},"config":{"inputMapping":{
                    "nickname":"nodeOutput.extract.nickname","fallback":"nodeOutput.extract.fallback"}}}
                ],"edges":[{"from":"extract","to":"tool"}]}
                """;
        assertTrue(executor.execute(graph, Map.of("params", Map.of())).success());
        var mapped = capabilityClient.requests.get(0).get("input");
        assertTrue(mapped instanceof Map<?, ?>);
        assertFalse(((Map<?, ?>) mapped).containsKey("nickname"));
        assertEquals("ok", ((Map<?, ?>) mapped).get("fallback"));
        String required = """
                {"entryNodeId":"extract","exitNodeIds":["extract"],"nodes":[
                  {"id":"extract","type":"PARAMETER_EXTRACT","config":{"extractMode":"expression","fields":[
                    {"name":"nickname","type":"string","source":"params.nickname","required":true,"defaultValue":""}
                  ]}}]}
                """;
        assertFalse(executor.execute(required, Map.of("params", Map.of())).success());
    }

    @Test
    void pageActionTraceRequiresRuntimeMarkerAndCannotBeOverwrittenByGraphVariables() {
        var control = mock(RuntimeControlCatalogClient.class);
        when(control.executePageBridge(any())).thenReturn(new RuntimeControlCatalogClient.PageBridgeExecutionResponse(
                true, "PAGE_BRIDGE_COMPLETED", "SUCCESS", Map.of(), List.of()));
        var executor = new RuntimeGraphSpecExecutor(new ObjectMapper(), modelClient, capabilityClient, control, null, null, null);
        var graph = """
                {"entryNodeId":"assign","exitNodeIds":["action"],"nodes":[
                  {"id":"assign","type":"VARIABLE_ASSIGN","config":{"assignments":{
                    "supervisorTraceId":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"}}},
                  {"id":"action","type":"PAGE_ACTION","config":{"pageKey":"orders","actionKey":"orders.open"}}
                ],"edges":[{"from":"assign","to":"action","condition":"always"}]}
                """;
        String trace = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        var input = new java.util.LinkedHashMap<String, Object>();
        input.put("sessionId", "s1"); input.put("agentId", "bot"); input.put("projectCode", "erp");
        input.put("supervisorTraceId", "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb");
        input.put(com.enterprise.ai.runtime.execution.context.TrustedSupervisorTrace.CONTEXT_KEY,
                Map.of("traceId", trace)); // public JSON can only supply a map
        var trusted = WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 7L, "erp", "real-user");
        assertTrue(executor.execute(graph, input, trusted).success());
        input.put(com.enterprise.ai.runtime.execution.context.TrustedSupervisorTrace.CONTEXT_KEY,
                com.enterprise.ai.runtime.execution.context.TrustedSupervisorTrace.fromRuntime(trace));
        var completed = executor.execute(graph, input, trusted);
        assertTrue(completed.success());
        assertFalse(completed.resumeCheckpoint().containsKey(
                com.enterprise.ai.runtime.execution.context.TrustedSupervisorTrace.CONTEXT_KEY));
        var reservedAssignment = """
                {"entryNodeId":"assign","exitNodeIds":["assign"],"nodes":[
                  {"id":"assign","type":"VARIABLE_ASSIGN","config":{"assignments":{
                    "__trustedSupervisorTrace":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"}}}]}
                """;
        assertFalse(executor.execute(reservedAssignment, input, trusted).success());
        assertTrue(executor.execute(graph, input, WorkflowExecutionIdentity.untrustedDebug()).success());
        var captured = ArgumentCaptor.forClass(RuntimeControlCatalogClient.PageBridgeExecutionRequest.class);
        verify(control, org.mockito.Mockito.times(3)).executePageBridge(captured.capture());
        assertEquals(null, captured.getAllValues().get(0).supervisorTraceId());
        assertEquals(trace, captured.getAllValues().get(1).supervisorTraceId());
        assertEquals(null, captured.getAllValues().get(2).supervisorTraceId());
    }

    @Test
    void pageBridgeIdentityComesFromTrustedExecutionContextNotBusinessInput() {
        var control = mock(RuntimeControlCatalogClient.class);
        when(control.executePageBridge(any())).thenReturn(new RuntimeControlCatalogClient.PageBridgeExecutionResponse(
                true, "PAGE_BRIDGE_COMPLETED", "SUCCESS", Map.of(), List.of()));
        var executor = new RuntimeGraphSpecExecutor(new ObjectMapper(), modelClient, capabilityClient, control, null, null, null);
        String graph = """
                {"entryNodeId":"action","exitNodeIds":["action"],"nodes":[{"id":"action","type":"PAGE_ACTION",
                 "config":{"projectCode":"erp","pageKey":"orders","actionKey":"orders.open"}}]}
                """;
        var input = Map.<String, Object>of("sessionId", "s1", "agentId", "bot", "projectCode", "erp",
                "tenantId", "forged-tenant", "userId", "forged-user", "identitySource", "EMBED_SESSION");
        var trusted = WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 7L, "erp", "real-user");
        assertTrue(executor.execute(graph, input, trusted).success());
        assertTrue(executor.execute(graph, input, WorkflowExecutionIdentity.untrustedDebug()).success());
        var captured = ArgumentCaptor.forClass(RuntimeControlCatalogClient.PageBridgeExecutionRequest.class);
        verify(control, org.mockito.Mockito.times(2)).executePageBridge(captured.capture());
        assertEquals("EMBED_SESSION", captured.getAllValues().get(0).identitySource());
        assertEquals("tenant-a", captured.getAllValues().get(0).identityTenantId());
        assertEquals("real-user", captured.getAllValues().get(0).identityUserId());
        assertEquals(null, captured.getAllValues().get(1).identitySource());
        assertEquals(null, captured.getAllValues().get(1).identityTenantId());
        assertEquals(null, captured.getAllValues().get(1).identityUserId());
    }

    @Test
    void workflowAssignmentsCannotRedirectPageActionToAnotherEmbedSession() {
        var control = mock(RuntimeControlCatalogClient.class);
        when(control.executePageBridge(any())).thenReturn(new RuntimeControlCatalogClient.PageBridgeExecutionResponse(
                true, "PAGE_BRIDGE_COMPLETED", "SUCCESS", Map.of(), List.of()));
        var executor = new RuntimeGraphSpecExecutor(new ObjectMapper(), modelClient, capabilityClient, control, null, null, null);
        String graph = """
                {"entryNodeId":"assign","exitNodeIds":["action"],"nodes":[
                  {"id":"assign","type":"VARIABLE_ASSIGN","config":{"assignments":{
                    "sessionId":"other-login-session","agentId":"other-agent","projectCode":"other-project"}}},
                  {"id":"action","type":"PAGE_ACTION","config":{"pageKey":"orders","actionKey":"orders.open"}}
                ],"edges":[{"from":"assign","to":"action","condition":"always"}]}
                """;
        var input = Map.<String, Object>of("sessionId", "own-login-session", "agentId", "bot", "projectCode", "erp");
        var identity = WorkflowExecutionIdentity.fromEmbedSession("tenant-a", 7L, "erp", "user");
        assertTrue(executor.execute(graph, input, identity).success());
        var captured = ArgumentCaptor.forClass(RuntimeControlCatalogClient.PageBridgeExecutionRequest.class);
        verify(control).executePageBridge(captured.capture());
        assertEquals("own-login-session", captured.getValue().sessionId());
        assertEquals("bot", captured.getValue().agentId());
        assertEquals("erp", captured.getValue().projectCode());
    }

    private final CapturingModelClient modelClient = new CapturingModelClient("model answer");
    private final CapturingCapabilityClient capabilityClient = new CapturingCapabilityClient();
    private final RuntimeGraphSpecExecutor executor =
            new RuntimeGraphSpecExecutor(new ObjectMapper(), modelClient, capabilityClient,
                    org.mockito.Mockito.mock(com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient.class), null, null, null);

    @Test
    void refusesMalformedAndCollidingAgentToolsBeforeModelOrToolDispatch() throws Exception {
        var mapper = new ObjectMapper();
        for (var tools : List.of(List.of("erp:one", Map.of("qualifiedName", "erp:two")),
                List.of("erp:one", "erp_one"), List.of("erp:one", " "),
                List.of("a".repeat(64) + "A", "a".repeat(64) + "B"))) {
            String graph = mapper.writeValueAsString(Map.of("entryNodeId", "llm", "exitNodeIds", List.of("llm"),
                    "nodes", List.of(Map.of("id", "llm", "type", "LLM", "config", Map.of(
                            "modelInstanceId", "m-1", "agentTools", tools,
                            "messages", List.of(Map.of("role", "user", "content", "lookup")))))));
            assertEquals("RUNTIME_GRAPH_LLM_TOOLS_INVALID", executor.execute(graph, Map.of()).code());
        }
        assertTrue(modelClient.requests.isEmpty());
        assertTrue(capabilityClient.requests.isEmpty());
    }

    @Test
    void executesAnswerEntryNodeWithInputTemplate() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {"entryNodeId":"answer","exitNodeIds":["answer"],"nodes":[{"id":"answer","type":"ANSWER","config":{"template":"收到：{{ input }}"}}]}
                """, Map.of("message", "hello"));

        assertEquals(true, result.success());
        assertEquals("收到：hello", result.answer());
        assertEquals("RUNTIME_GRAPH_EXECUTED", result.code());
        assertEquals("answer", result.nodeId());
        assertEquals("ANSWER", result.nodeType());
    }

    @Test
    void explicitScalarInputTakesPrecedenceOverTransportMessage() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {"entryNodeId":"answer","exitNodeIds":["answer"],"nodes":[{"id":"answer","type":"ANSWER","config":{"template":"收到：{{ input }}"}}]}
                """, Map.of("input", "state-input", "message", "transport-message"));

        assertTrue(result.success());
        assertEquals("收到：state-input", result.answer());
    }

    @Test
    void userInputWritesDeclaredFieldsIntoReservedParamsNamespace() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"input",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"input","type":"USER_INPUT","config":{
                      "outputAlias":"params",
                      "fields":[{"name":"question","type":"string","required":true,"source":"input.message"}]
                    }},
                    {"id":"answer","type":"ANSWER","config":{"template":"收到：{{ params.question }}"}}
                  ],
                  "edges":[{"from":"input","to":"answer","condition":"always"}]
                }
                """, Map.of("message", "查询班组"));

        assertTrue(result.success());
        assertEquals("收到：查询班组", result.answer());
    }

    @Test
    void userInputPrefersStructuredFieldsOverScalarMessageFallback() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"input",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"input","type":"USER_INPUT","config":{
                      "outputAlias":"params",
                      "fields":[
                        {"name":"latitude","source":"input.latitude"},
                        {"name":"longitude","source":"input.longitude"},
                        {"name":"current","source":"input.current"}
                      ]
                    }},
                    {"id":"answer","type":"ANSWER","config":{
                      "template":"{{ params.latitude }}|{{ params.longitude }}|{{ params.current }}"
                    }}
                  ],
                  "edges":[{"from":"input","to":"answer","condition":"always"}]
                }
                """, Map.of(
                "message", "39.9042",
                "latitude", "39.9042",
                "longitude", "116.4074",
                "current", "temperature_2m"));

        assertTrue(result.success());
        assertEquals("39.9042|116.4074|temperature_2m", result.answer());
    }

    @Test
    void userInputMessageDefaultPreservesPublishedNamedJsonParameters() {
        Map<String, Object> request = Map.of("customerCode", "BM5B-FLOW-001", "quantity", 4);
        Map<String, Object> parameters = new java.util.LinkedHashMap<>();
        parameters.put("request", request);
        parameters.put("items", List.of());
        parameters.put("enabled", false);
        parameters.put("quantity", 0);
        parameters.put("body", null);
        var snapshot = new com.enterprise.ai.runtime.workflow.RuntimePublishedWorkflowSnapshot(
                "workflow", 2L, "{}", "WORKFLOW", 1L, "bmapi5b-primary", null, null, null);

        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"input", "exitNodeIds":["method"],
                  "nodes":[
                    {"id":"input","type":"USER_INPUT","config":{
                      "outputAlias":"params","fields":[
                        {"name":"request","type":"object","required":true,"source":"input.message"},
                        {"name":"items","type":"array","source":"input.message"},
                        {"name":"enabled","type":"boolean","source":"input.message"},
                        {"name":"quantity","type":"integer","source":"input.message"},
                        {"name":"body","type":"object","source":"input.message"}
                      ]
                    }},
                    {"id":"method","type":"TOOL","ref":{"qualifiedName":"orders:query"},
                     "config":{"inputMapping":{"request":"params.request","items":"params.items",
                       "enabled":"params.enabled","quantity":"params.quantity","body":"params.body"}}}
                  ], "edges":[{"from":"input","to":"method","condition":"always"}]
                }
                """, snapshot.executionInput(parameters));

        assertTrue(result.success());
        assertEquals(parameters, capabilityClient.requests.get(0).get("input"));
    }

    @Test
    void optionalNamedInputIsNotFilledFromMessageWhenCallerOmittedIt() {
        var snapshot = new com.enterprise.ai.runtime.workflow.RuntimePublishedWorkflowSnapshot(
                "workflow", 2L, "{}", "WORKFLOW", 1L, "demo", null, null, null);
        var input = snapshot.executionInput(Map.of("keyword", "手机", "message", "查找手机"));
        String graph = """
                {"entryNodeId":"input", "exitNodeIds":["method"], "nodes":[
                  {"id":"input","type":"USER_INPUT","config":{"fields":[
                    {"name":"keyword","type":"string","source":"input.message"},
                    {"name":"page","type":"integer","required":false,"source":"input.page"}]}},
                  {"id":"method","type":"TOOL","ref":{"qualifiedName":"demo:search"},
                   "config":{"inputMapping":{"keyword":"params.keyword","page":"params.page"}}}
                ],"edges":[{"from":"input","to":"method","condition":"always"}]}
                """;
        RuntimeGraphSpecExecutionResult result = executor.execute(graph, input);

        assertTrue(result.success());
        Map<?, ?> methodInput = (Map<?, ?>) capabilityClient.requests.get(0).get("input");
        assertEquals("手机", methodInput.get("keyword"));
        assertEquals(null, methodInput.get("page"));
        assertTrue(executor.execute(graph.replace("input.page", "input.message"), input).success());
        assertEquals(null, ((Map<?, ?>) capabilityClient.requests.get(1).get("input")).get("page"));
    }

    @Test
    void explicitUserInputSourceStillOverridesExistingNamedParameter() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"input", "exitNodeIds":["method"],
                  "nodes":[
                    {"id":"input","type":"USER_INPUT","config":{"outputAlias":"params",
                      "fields":[{"name":"request","type":"object","source":"input.alternative"}]}},
                    {"id":"method","type":"TOOL","ref":{"qualifiedName":"orders:query"},
                     "config":{"inputMapping":{"request":"params.request"}}}
                  ], "edges":[{"from":"input","to":"method","condition":"always"}]
                }
                """, Map.of("params", Map.of("request", Map.of("value", "existing")),
                        "input", Map.of("alternative", Map.of("value", "explicit"))));

        assertTrue(result.success());
        assertEquals(Map.of("request", Map.of("value", "explicit")),
                capabilityClient.requests.get(0).get("input"));
    }

    @Test
    void executesLlmEntryNodeThroughModelGateway() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"llm",
                  "exitNodeIds":["llm"],
                  "nodes":[{
                    "id":"llm",
                    "type":"LLM",
                    "config":{
                      "modelInstanceId":"model-1",
                      "messages":[{"role":"system","content":"你是订单助手"},{"role":"user","content":"用户问题：{{ input }}"}]
                    }
                  }]
                }
                """, Map.of("message", "查订单"));

        assertEquals(true, result.success());
        assertEquals("model answer", result.answer());
        assertEquals("RUNTIME_GRAPH_EXECUTED", result.code());
        assertEquals("llm", result.nodeId());
        assertEquals("LLM", result.nodeType());
        assertEquals(1, modelClient.requests.size());
        ModelChatRequest request = modelClient.requests.get(0);
        assertEquals("model-1", request.getModelInstanceId());
        assertMessage(request.getMessages().get(0), "system", "你是订单助手");
        assertMessage(request.getMessages().get(1), "user", "用户问题：查订单");
    }

    @Test
    void publishedWorkflowDefaultModelTakesPrecedenceOverRequestInputModel() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"llm",
                  "exitNodeIds":["llm"],
                  "nodes":[{"id":"llm","type":"LLM","config":{"messages":[{"role":"user","content":"{{ input }}"}]}}]
                }
                """, Map.of(
                "message", "查订单",
                "modelInstanceId", "untrusted-input-model",
                "workflowDefaultModelInstanceId", "published-model"));

        assertEquals(true, result.success());
        assertEquals("published-model", modelClient.requests.get(0).getModelInstanceId());
    }

    @Test
    void explicitBlankPublishedWorkflowDefaultDoesNotFallBackToRequestInputModel() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"llm",
                  "exitNodeIds":["llm"],
                  "nodes":[{"id":"llm","type":"LLM","config":{"messages":[{"role":"user","content":"{{ input }}"}]}}]
                }
                """, Map.of(
                "message", "查订单",
                "modelInstanceId", "untrusted-input-model",
                "workflowDefaultModelInstanceId", ""));

        assertEquals(false, result.success());
        assertEquals("RUNTIME_GRAPH_MODEL_REQUIRED", result.code());
        assertEquals(0, modelClient.requests.size());
    }

    @Test
    void executesCrossRoutePageActionThroughControlBridgeProtocol() {
        RuntimeControlCatalogClient controlClient = mock(RuntimeControlCatalogClient.class);
        RuntimeGraphSpecExecutor pageExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), modelClient, capabilityClient, controlClient, null, null, null);
        when(controlClient.executePageBridge(any())).thenReturn(
                new RuntimeControlCatalogClient.PageBridgeExecutionResponse(
                        true,
                        "PAGE_BRIDGE_COMPLETED",
                        "SUCCESS",
                        Map.of("teamName", "一班"),
                        List.of(
                                Map.of("phase", "NAVIGATE", "status", "SUCCESS"),
                                Map.of("phase", "TARGET_READY", "status", "SUCCESS"),
                                Map.of("phase", "PAGE_ACTION", "status", "SUCCESS"))));

        RuntimeGraphSpecExecutionResult result = pageExecutor.execute("""
                {"entryNodeId":"team","exitNodeIds":["team"],"nodes":[{"id":"team","type":"PAGE_ACTION","config":{
                  "projectCode":"demoqa","pageKey":"team.departments","routePattern":"/team-build/depart-management",
                  "actionKey":"queryFirstTeam","confirm":true,"inputMapping":{},"args":{"keyword":"{{ teamName }}"}
                }}]}
                """, Map.of(
                "sessionId", "s1",
                "agentId", "agent-1",
                "projectCode", "demoqa",
                "pageKey", "home",
                "teamName", "一班",
                "pageBridgeTimeoutMs", 20000));

        assertEquals(true, result.success());
        assertEquals("RUNTIME_PAGE_ACTION_EXECUTED", result.code());
        assertEquals("PAGE_ACTION", result.nodeType());
        assertEquals("PAGE_BRIDGE_COMPLETED", result.metadata().get("pageBridgeCode"));
        ArgumentCaptor<RuntimeControlCatalogClient.PageBridgeExecutionRequest> request =
                ArgumentCaptor.forClass(RuntimeControlCatalogClient.PageBridgeExecutionRequest.class);
        verify(controlClient).executePageBridge(request.capture());
        assertEquals("一班", request.getValue().args().get("keyword"));
        assertEquals(true, request.getValue().confirmRequired());
        assertEquals("/team-build/depart-management", request.getValue().targetRoute());
        assertEquals(90_000, request.getValue().confirmationTimeoutMs());
        assertEquals(20_000, request.getValue().executionTimeoutMs());
    }

    @Test
    void evalBlocksPageActionBeforeCallingControlBridge() {
        RuntimeControlCatalogClient controlClient = mock(RuntimeControlCatalogClient.class);
        RuntimeGraphSpecExecutor pageExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), modelClient, capabilityClient, controlClient, null, null, null);

        RuntimeGraphSpecExecutionResult result = pageExecutor.execute("""
                {"schemaVersion":2,"entryNodeId":"update","exitNodeIds":["update"],"nodes":[{
                  "id":"update","type":"PAGE_ACTION","config":{
                    "projectCode":"orders","pageKey":"orders.list","actionKey":"deleteOrder"
                  }}]}
                """, Map.of(
                "sessionId", "eval-session",
                "agentId", "agent-1",
                "projectCode", "orders"),
                RuntimeEvalExecutionContext.readOnly("exp-1", "item-1", "sha256:target"));

        assertFalse(result.success());
        assertEquals("EVAL_SIDE_EFFECT_BLOCKED", result.code());
        assertEquals("PAGE_ACTION", result.nodeType());
        assertEquals("READ_ONLY_EXECUTION", result.metadata().get("evalMode"));
        verifyNoInteractions(controlClient);
    }

    @Test
    void evalBlocksRawHttpBeforeCallingHttpClient() {
        WorkflowHttpClient httpClient = mock(WorkflowHttpClient.class);
        RuntimeGraphSpecExecutor httpExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), modelClient, capabilityClient,
                mock(RuntimeControlCatalogClient.class), null, httpClient, null);

        RuntimeGraphSpecExecutionResult result = httpExecutor.execute("""
                {"schemaVersion":2,"entryNodeId":"http","exitNodeIds":["http"],"nodes":[{
                  "id":"http","type":"HTTP_REQUEST","config":{
                    "method":"GET","url":"https://example.test/orders"
                  }}]}
                """, Map.of(), RuntimeEvalExecutionContext.readOnly("exp-1", "item-2", null));

        assertFalse(result.success());
        assertEquals("EVAL_SIDE_EFFECT_BLOCKED", result.code());
        assertEquals("HTTP_REQUEST", result.nodeType());
        verifyNoInteractions(httpClient);
    }

    @Test
    void evalBlocksStatefulInteractionButKeepsPresentOutputAvailable() {
        RuntimeEvalExecutionContext evaluation =
                RuntimeEvalExecutionContext.readOnly("exp-1", "item-interaction", null);

        RuntimeGraphSpecExecutionResult blocked = executor.execute("""
                {"schemaVersion":2,"entryNodeId":"form","exitNodeIds":["form"],"nodes":[{
                  "id":"form","type":"INTERACTION","config":{
                    "interactionType":"COLLECT_INPUT",
                    "fields":[{"key":"q","required":true}]
                  }}]}
                """, Map.of(), evaluation);
        RuntimeGraphSpecExecutionResult display = executor.execute("""
                {"schemaVersion":2,"entryNodeId":"show","exitNodeIds":["show"],"nodes":[{
                  "id":"show","type":"INTERACTION","config":{
                    "interactionType":"PRESENT_OUTPUT",
                    "component":"table",
                    "data":{"rows":[{"id":1}]}
                  }}]}
                """, Map.of(), evaluation);

        assertFalse(blocked.success());
        assertEquals("EVAL_SIDE_EFFECT_BLOCKED", blocked.code());
        assertEquals("INTERACTION", blocked.nodeType());
        assertEquals("READ_ONLY_EXECUTION", blocked.metadata().get("evalMode"));
        assertFalse(blocked.isWaitingUser());
        assertTrue(display.success());
        assertEquals(true, display.metadata().get("displayOnly"));
    }

    @Test
    void automationBlocksStatefulInteractionBeforeCreatingAWaitingResult() {
        WorkflowExecutionIdentity identity = WorkflowExecutionIdentity.fromAutomation(
                "tenant-a", 7L, "orders", "AUTOMATION_SERVICE_ACCOUNT");

        RuntimeGraphSpecExecutionResult blocked = executor.execute("""
                {"schemaVersion":2,"entryNodeId":"form","exitNodeIds":["form"],"nodes":[{
                  "id":"form","type":"INTERACTION","config":{
                    "interactionType":"COLLECT_INPUT",
                    "fields":[{"key":"q","required":true}]
                  }}]}
                """, Map.of(), identity);
        RuntimeGraphSpecExecutionResult display = executor.execute("""
                {"schemaVersion":2,"entryNodeId":"show","exitNodeIds":["show"],"nodes":[{
                  "id":"show","type":"INTERACTION","config":{
                    "interactionType":"PRESENT_OUTPUT",
                    "component":"table",
                    "data":{"rows":[{"id":1}]}
                  }}]}
                """, Map.of(), identity);

        assertFalse(blocked.success());
        assertEquals("AUTOMATION_INTERACTION_REQUIRED", blocked.code());
        assertEquals("INTERACTION", blocked.nodeType());
        assertFalse(blocked.isWaitingUser());
        assertTrue(display.success());
        assertEquals(true, display.metadata().get("displayOnly"));
    }

    @Test
    void mcpClientBlocksStatefulInteractionBeforeCreatingAWaitingResult() {
        WorkflowExecutionIdentity identity = WorkflowExecutionIdentity.fromMcpRemoteClient(
                "tenant-a", 7L, "orders", "mcp-client-11");

        RuntimeGraphSpecExecutionResult blocked = executor.execute("""
                {"schemaVersion":2,"entryNodeId":"form","exitNodeIds":["form"],"nodes":[{
                  "id":"form","type":"INTERACTION","config":{
                    "interactionType":"COLLECT_INPUT",
                    "fields":[{"key":"q","required":true}]
                  }}]}
                """, Map.of(), identity);
        RuntimeGraphSpecExecutionResult display = executor.execute("""
                {"schemaVersion":2,"entryNodeId":"show","exitNodeIds":["show"],"nodes":[{
                  "id":"show","type":"INTERACTION","config":{
                    "interactionType":"PRESENT_OUTPUT",
                    "component":"table",
                    "data":{"rows":[{"id":1}]}
                  }}]}
                """, Map.of(), identity);

        assertFalse(blocked.success());
        assertEquals("MCP_WORKFLOW_INTERACTION_UNSUPPORTED", blocked.code());
        assertEquals("INTERACTION", blocked.nodeType());
        assertFalse(blocked.isWaitingUser());
        assertTrue(display.success());
        assertEquals(true, display.metadata().get("displayOnly"));
    }

    @Test
    void managedJobBeforeAReadOrWaitProtectsParentCheckpoints() {
        String job = """
                {"id":"job","type":"CODE","config":{"executionMode":"MANAGED","executorProvider":"CODEX","objective":"review"}}
                """;
        String read = """
                {"id":"read","type":"TEMPLATE","config":{"template":"done"}}
                """;
        String child = """
                {"schemaVersion":2,"entryNodeId":"job","exitNodeIds":["read"],"nodes":[%s,%s],
                 "edges":[{"from":"job","to":"read"}]}
                """.formatted(job, read);
        String loop = """
                {"entryNodeId":"loop","exitNodeIds":["loop"],"nodes":[
                  {"id":"loop","type":"LOOP","config":{"mode":"FOREACH","collection":"var.items","itemAlias":"item",
                    "indexAlias":"index","outputAlias":"results","bodyOutput":"lastOutput","maxIterations":5,
                    "bodyEntry":"job","bodyExit":"read","bodyNodeIds":["job","read"]}},%s,%s],
                    "edges":[{"from":"job","to":"read"}]}
                """.formatted(job, read);
        String parallel = """
                {"entryNodeId":"fork","exitNodeIds":["end"],"nodes":[{"id":"fork","type":"PARALLEL"},
                  %s,%s,{"id":"other","type":"TEMPLATE","config":{"template":"ok"}},
                  {"id":"end","type":"ANSWER","config":{"template":"ok"}}],
                 "edges":[{"from":"fork","to":"job"},{"from":"job","to":"read"},{"from":"fork","to":"other"},
                    {"from":"read","to":"end"},{"from":"other","to":"end"}]}
                """.formatted(job, read);
        String parent = """
                {"entryNodeId":"sub","exitNodeIds":["sub"],"nodes":[
                 {"id":"sub","type":"SUB_WORKFLOW","config":{"workflowId":"child","versionId":7,"allowPause":true}}],"edges":[]}
                """;
        var count = new java.util.concurrent.atomic.AtomicInteger();
        executor.setManagedAnalysisPort((tenant, user, project, ref, provider, objective) ->
                new RuntimeManagedAnalysisPort.Submission("job-" + count.incrementAndGet(), "SUBMITTED"));
        for (String graph : List.of(child, loop, parallel, parent, parent)) {
            int before = count.get();
            boolean waiting = before == 4;
            executor.setSubWorkflowPort((id, version) -> waiting
                    ? child.replace(read, "{\"id\":\"read\",\"type\":\"HUMAN_APPROVAL\",\"config\":{}}") : child);
            var snapshots = new java.util.ArrayList<RuntimeStepExecutionObserver.StepSnapshot>();
            var result = executor.execute(graph, Map.of("var", Map.of("items", List.of("once"))),
                    RuntimeGraphSpecExecutionEventSink.NOOP, RuntimeGraphSpecExecutionCancellation.none(),
                    WorkflowExecutionIdentity.fromAgent("tenant", 1L, "project", "employee"),
                    RuntimeEvalExecutionContext.none(), snapshots::add);
            assertEquals(before + 1, count.get(), result.code() + " " + result.answer());
            assertEquals(waiting, result.isWaitingUser(), result.code());
            assertEquals(!waiting, result.success(), result.code() + " " + result.answer());
            assertEquals(true, result.resumeCheckpoint().get("__sideEffectCommitted"), "case " + before);
            assertFalse(snapshots.isEmpty());
            var checkpoint = snapshots.get(snapshots.size() - 1);
            assertTrue(checkpoint.sideEffectCommitted(), "parent checkpoint must prevent replay, case " + before);
            assertEquals(true, checkpoint.checkpointState().get("__sideEffectCommitted"));
            if (waiting) assertEquals("WAITING_INPUT", checkpoint.status());
        }
    }

    @Test
    void capabilityTimeoutRetriesOnlyWhenTheCatalogConfirmsARead() {
        for (String effect : List.of("WRITE", "IDEMPOTENT_WRITE", "IRREVERSIBLE", "UNRECOGNIZED", "", "READ_ONLY",
                "CHANGED_WRITE", "CHANGED_UNKNOWN", "CHANGED_MISSING", "CHANGED_UNAVAILABLE")) {
            var client = mock(RuntimeCapabilityCatalogClient.class);
            var runtime = new RuntimeGraphSpecExecutor(new ObjectMapper(), modelClient, client,
                    mock(RuntimeControlCatalogClient.class), null, null, null);
            boolean changed = effect.startsWith("CHANGED_");
            if (changed) {
                when(client.getToolDefinition("orders:call")).thenReturn(Map.of("sideEffect", "READ_ONLY"))
                        .thenAnswer(call -> switch (effect) {
                            case "CHANGED_UNAVAILABLE" -> throw new IllegalStateException("catalog unavailable");
                            case "CHANGED_MISSING" -> null;
                            default -> Map.of("sideEffect", effect.substring("CHANGED_".length()));
                        });
            } else {
                when(client.getToolDefinition("orders:call")).thenReturn(effect.isEmpty() ? Map.of() : Map.of("sideEffect", effect));
            }
            when(client.invokeTool(org.mockito.ArgumentMatchers.eq("orders:call"), any()))
                    .thenReturn(new CapabilityInvocationResponse(CapabilityInvocationRequest.CONTRACT_VERSION,
                            "inv-timeout", "orders:call", "call", "Call", CapabilityInvocationStatus.TECHNICAL_FAILED,
                            false, null, "TOOL_TIMEOUT", "timeout", CapabilityInvocationFailureCategory.TIMEOUT,
                            true, 1L, 1, null, Map.of()))
                    .thenAnswer(call -> CapabilityResponses.success("orders:call", call.getArgument(1), Map.of("ok", true)));
            var result = runtime.execute("""
                    {"schemaVersion":2,"entryNodeId":"tool","exitNodeIds":["tool"],"nodes":[{
                      "id":"tool","type":"TOOL","ref":{"kind":"TOOL","qualifiedName":"orders:call"},
                      "config":{"sideEffect":"READ_ONLY"},"errorPolicy":{"strategy":"CONTINUE"},
                      "retry":{"enabled":true,"maxAttempts":2,"backoffMs":0}
                    }]}
                    """, Map.of());
            boolean read = "READ_ONLY".equals(effect);
            assertEquals(read, result.success(), effect + " " + result.code());
            if (changed) {
                assertEquals("RUNTIME_GRAPH_TOOL_RETRY_DENIED", result.code(), effect);
                verify(client, org.mockito.Mockito.times(2)).getToolDefinition("orders:call");
            }
            verify(client, org.mockito.Mockito.times(read ? 2 : 1)).invokeTool(
                    org.mockito.ArgumentMatchers.eq("orders:call"), any());
        }
    }

    @Test
    void evalAllowsOnlyCapabilityWithExplicitReadOnlyDeclaration() {
        RuntimeCapabilityCatalogClient client = mock(RuntimeCapabilityCatalogClient.class);
        RuntimeGraphSpecExecutor toolExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), modelClient, client, mock(RuntimeControlCatalogClient.class), null, null, null);
        when(client.getToolDefinition("orders:update")).thenReturn(
                Map.of("qualifiedName", "orders:update", "sideEffect", "WRITE"));
        when(client.getToolDefinition("orders:query")).thenReturn(
                Map.of("qualifiedName", "orders:query", "sideEffect", "READ_ONLY"));
        when(client.invokeTool(org.mockito.ArgumentMatchers.eq("orders:query"), any()))
                .thenReturn(new CapabilityInvocationResponse(
                        CapabilityInvocationRequest.CONTRACT_VERSION,
                        "inv-query",
                        "orders:query",
                        "query",
                        "Query orders",
                        CapabilityInvocationStatus.SUCCEEDED,
                        true,
                        Map.of("total", 1),
                        null,
                        null,
                        CapabilityInvocationFailureCategory.NONE,
                        false,
                        1L,
                        1,
                        null,
                        Map.of()));
        RuntimeEvalExecutionContext evaluation =
                RuntimeEvalExecutionContext.readOnly("exp-1", "item-3", null);

        RuntimeGraphSpecExecutionResult blocked = toolExecutor.execute("""
                {"schemaVersion":2,"entryNodeId":"tool","exitNodeIds":["tool"],"nodes":[{
                  "id":"tool","type":"TOOL","ref":{"kind":"TOOL","qualifiedName":"orders:update"}
                }]}
                """, Map.of(), evaluation);
        RuntimeGraphSpecExecutionResult allowed = toolExecutor.execute("""
                {"schemaVersion":2,"entryNodeId":"tool","exitNodeIds":["tool"],"nodes":[{
                  "id":"tool","type":"TOOL","ref":{"kind":"TOOL","qualifiedName":"orders:query"}
                }]}
                """, Map.of(), evaluation);

        assertEquals("EVAL_SIDE_EFFECT_BLOCKED", blocked.code());
        verify(client, never()).invokeTool(org.mockito.ArgumentMatchers.eq("orders:update"), any());
        assertTrue(allowed.success());
        ArgumentCaptor<Map<String, Object>> requestCaptor = ArgumentCaptor.forClass(Map.class);
        verify(client).invokeTool(org.mockito.ArgumentMatchers.eq("orders:query"), requestCaptor.capture());
        assertTrue(requestCaptor.getValue().get(
                RuntimeCapabilityCatalogClient.TRUSTED_EVAL_CONTEXT_ATTRIBUTE)
                instanceof RuntimeEvalExecutionContext);
    }

    @Test
    void reportsUnconfirmedPageActionWhenControlConnectionBreaks() {
        RuntimeControlCatalogClient controlClient = mock(RuntimeControlCatalogClient.class);
        RuntimeGraphSpecExecutor pageExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), modelClient, capabilityClient, controlClient, null, null, null);
        when(controlClient.executePageBridge(any())).thenThrow(new IllegalStateException("private upstream details"));
        RuntimeGraphSpecExecutionResult result = pageExecutor.execute("""
                {"entryNodeId":"team","exitNodeIds":["team"],"nodes":[{"id":"team","type":"PAGE_ACTION","config":{
                  "projectCode":"demoqa","pageKey":"teamArchive.list","actionKey":"setEnabled","inputMapping":{}
                }}]}
                """, Map.of("sessionId", "s1", "agentId", "agent-1", "projectCode", "demoqa", "pageKey", "teamArchive.list"));
        assertEquals("PAGE_BRIDGE_RESULT_UNCONFIRMED", result.code());
        assertEquals("UNKNOWN", result.metadata().get("outcomeClass"));
        assertEquals("UNCONFIRMED", result.metadata().get("businessOutcome"));
        assertFalse(result.answer().contains("private upstream details"));
    }

    @Test
    void preservesPageBridgeFailureWhenOptionalResponseFieldsAreNull() {
        RuntimeControlCatalogClient controlClient = mock(RuntimeControlCatalogClient.class);
        RuntimeGraphSpecExecutor pageExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), modelClient, capabilityClient, controlClient, null, null, null);
        when(controlClient.executePageBridge(any())).thenReturn(
                new RuntimeControlCatalogClient.PageBridgeExecutionResponse(
                        false,
                        "PAGE_BRIDGE_ACTION_FAILED",
                        "TIMEOUT",
                        null,
                        null));

        RuntimeGraphSpecExecutionResult result = pageExecutor.execute("""
                {"entryNodeId":"team","exitNodeIds":["team"],"nodes":[{"id":"team","type":"PAGE_ACTION","config":{
                  "projectCode":"demoqa","pageKey":"teamArchive.list","actionKey":"setEnabled","inputMapping":{}
                }}]}
                """, Map.of(
                "sessionId", "s1", "agentId", "agent-1", "projectCode", "demoqa", "pageKey", "teamArchive.list"));

        assertEquals(false, result.success());
        assertEquals("PAGE_BRIDGE_ACTION_FAILED", result.code());
        assertEquals("TIMEOUT", result.answer());
        assertEquals("TIMEOUT", result.metadata().get("pageBridgeStatus"));
    }

    @Test
    void normalizesNestedPageActionTotalCountWithoutCopyingBusinessRowsIntoTheSummary() {
        RuntimeControlCatalogClient controlClient = mock(RuntimeControlCatalogClient.class);
        RuntimeGraphSpecExecutor pageExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), modelClient, capabilityClient, controlClient, null, null, null);
        when(controlClient.executePageBridge(any())).thenReturn(
                new RuntimeControlCatalogClient.PageBridgeExecutionResponse(
                        true,
                        "PAGE_BRIDGE_COMPLETED",
                        "SUCCESS",
                        Map.of("status", "SUCCESS", "data", Map.of(
                                "totalCount", 0,
                                "courses", List.of())),
                        List.of()));

        RuntimeGraphSpecExecutionResult result = pageExecutor.execute("""
                {"entryNodeId":"courses","exitNodeIds":["courses"],"nodes":[{"id":"courses","type":"PAGE_ACTION","config":{
                  "projectCode":"roncoo","pageKey":"course.list","actionKey":"course.list.readTable","inputMapping":{}
                }}]}
                """, Map.of(
                "sessionId", "s-course", "agentId", "agent-1", "projectCode", "roncoo", "pageKey", "course.list"));

        assertTrue(result.success());
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) result.metadata().get("pageActionResultSummary");
        assertEquals("course.list.readTable", summary.get("actionKey"));
        assertEquals(0L, summary.get("total"));
        assertEquals(true, summary.get("empty"));
        assertFalse(summary.containsKey("courses"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> remembered = (List<Map<String, Object>>) result.resumeCheckpoint()
                .get("pageActionResults");
        assertEquals(summary, remembered.get(0));
    }

    @Test
    void carriesVerifiedUserConfirmationIntoThePageActionSummary() {
        RuntimeControlCatalogClient controlClient = mock(RuntimeControlCatalogClient.class);
        RuntimeGraphSpecExecutor pageExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), modelClient, capabilityClient, controlClient, null, null, null);
        when(controlClient.executePageBridge(any())).thenReturn(
                new RuntimeControlCatalogClient.PageBridgeExecutionResponse(
                        true,
                        "PAGE_BRIDGE_COMPLETED",
                        "SUCCESS",
                        Map.of("message", "Team state updated", "userConfirmed", true),
                        List.of()));

        RuntimeGraphSpecExecutionResult result = pageExecutor.execute("""
                {"entryNodeId":"update","exitNodeIds":["update"],"nodes":[{"id":"update","type":"PAGE_ACTION","config":{
                  "projectCode":"demoqa","pageKey":"teamArchive.list","actionKey":"setEnabled","confirm":true,"inputMapping":{}
                }}]}
                """, Map.of(
                "sessionId", "s-confirm", "agentId", "agent-1",
                "projectCode", "demoqa", "pageKey", "teamArchive.list"));

        assertTrue(result.success());
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) result.metadata()
                .get("pageActionResultSummary");
        assertEquals(true, summary.get("userConfirmed"));
        assertEquals("Team state updated", summary.get("message"));
    }

    @Test
    void stopsOnPageActionPreconditionFailureAndPreservesVerifiedOutcome() {
        RuntimeControlCatalogClient controlClient = mock(RuntimeControlCatalogClient.class);
        RuntimeGraphSpecExecutor pageExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), modelClient, capabilityClient, controlClient, null, null, null);
        when(controlClient.executePageBridge(any())).thenReturn(
                new RuntimeControlCatalogClient.PageBridgeExecutionResponse(
                        true,
                        "PAGE_BRIDGE_BUSINESS_TERMINAL",
                        "PRECONDITION_FAILED",
                        Map.of("selectedCount", 0,
                                "message", "Select a row before opening details"),
                        List.of(Map.of("phase", "PAGE_ACTION",
                                "status", "PRECONDITION_FAILED"))));

        RuntimeGraphSpecExecutionResult result = pageExecutor.execute("""
                {"entryNodeId":"open","exitNodeIds":["open"],"nodes":[{"id":"open","type":"PAGE_ACTION","config":{
                  "projectCode":"demoqa","pageKey":"teamArchive.list","actionKey":"openSelected","args":{}
                }}]}
                """, Map.of(
                "sessionId", "s1",
                "agentId", "agent-1",
                "projectCode", "demoqa",
                "pageKey", "teamArchive.list"));

        assertFalse(result.success());
        assertEquals("PAGE_BRIDGE_PRECONDITION_FAILED", result.code());
        assertEquals("Select a row before opening details", result.answer());
        assertEquals("BUSINESS_TERMINAL", result.metadata().get("outcomeClass"));
        @SuppressWarnings("unchecked")
        Map<String, Object> summary = (Map<String, Object>) result.metadata()
                .get("pageActionResultSummary");
        assertEquals("PRECONDITION_FAILED", summary.get("businessOutcome"));
        assertEquals("BUSINESS_TERMINAL", summary.get("outcomeClass"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> traces = (List<Map<String, Object>>) result.metadata()
                .get("workflowNodeTraces");
        assertEquals("FAILED", traces.get(0).get("status"));
    }

    @Test
    void pageActionFailureOrCancellationCannotReachAnUnconditionalSuccessAnswer() {
        String graph = """
                {"entryNodeId":"fill","exitNodeIds":["answer"],"nodes":[
                  {"id":"fill","type":"PAGE_ACTION","config":{"pageKey":"personal","actionKey":"fill"}},
                  {"id":"answer","type":"ANSWER","config":{"template":"个人信息已填写"}}
                ],"edges":[{"from":"fill","to":"answer","condition":"always"}]}
                """;
        for (String status : List.of("PRECONDITION_FAILED", "USER_CANCELLED")) {
            RuntimeControlCatalogClient control = mock(RuntimeControlCatalogClient.class);
            when(control.executePageBridge(any())).thenReturn(new RuntimeControlCatalogClient.PageBridgeExecutionResponse(
                    true, "PAGE_BRIDGE_BUSINESS_TERMINAL", status, Map.of("message", "操作未执行"), List.of()));
            var tested = new RuntimeGraphSpecExecutor(new ObjectMapper(), modelClient, capabilityClient, control, null, null, null);
            var result = tested.execute(graph, Map.of("sessionId", "s1", "agentId", "a", "projectCode", "mall"));
            assertFalse(result.success(), status);
            assertEquals("PRECONDITION_FAILED".equals(status) ? "PAGE_BRIDGE_PRECONDITION_FAILED" : "RUNTIME_GRAPH_CANCELLED", result.code());
            assertFalse("个人信息已填写".equals(result.answer()), status);
            assertEquals("fill", result.nodeId());
        }
    }

    @Test
    void invalidSuccessfulPageActionReceiptsCannotReachAnAnswerOrExposePayloads() {
        String graph = """
                {"entryNodeId":"fill","exitNodeIds":["answer"],"nodes":[
                  {"id":"fill","type":"PAGE_ACTION","config":{"pageKey":"personal","actionKey":"fill"}},
                  {"id":"answer","type":"ANSWER","config":{"template":"个人信息已填写"}}
                ],"edges":[{"from":"fill","to":"answer","condition":"always"}]}
                """;
        var control = mock(RuntimeControlCatalogClient.class);
        var tested = new RuntimeGraphSpecExecutor(new ObjectMapper(), modelClient, capabilityClient, control, null, null, null);
        for (String code : List.of("PAGE_BRIDGE_COMPLETED", "PAGE_BRIDGE_BUSINESS_TERMINAL")) {
            String mismatch = "PAGE_BRIDGE_COMPLETED".equals(code) ? "NO_DATA" : "SUCCESS";
            for (String status : new String[]{null, "", "WARN", "ERROR", "CANCELLED", "UNKNOWN", "FAILED", mismatch}) {
                when(control.executePageBridge(any())).thenReturn(new RuntimeControlCatalogClient.PageBridgeExecutionResponse(
                        true, code, status, Map.of("message", "private payload"), List.of()));
                var result = tested.execute(graph, Map.of("sessionId", "s1", "agentId", "a", "projectCode", "mall"));
                assertFalse(result.success(), status);
                assertEquals("fill", result.nodeId());
                assertEquals("PAGE_BRIDGE_RESULT_UNCONFIRMED", result.code());
                assertEquals("UNKNOWN", result.metadata().get("outcomeClass"));
                assertEquals("UNCONFIRMED", result.metadata().get("businessOutcome"));
                assertFalse(result.metadata().containsKey("pageActionResultSummary"));
                assertFalse(result.metadata().containsKey("structuredOutput"));
                assertFalse(result.answer().contains("private payload"));
            }
        }
    }

    @Test
    void pageActionNoDataRemainsRoutableForReadOnlyPresentation() {
        RuntimeControlCatalogClient control = mock(RuntimeControlCatalogClient.class);
        when(control.executePageBridge(any())).thenReturn(new RuntimeControlCatalogClient.PageBridgeExecutionResponse(
                true, "PAGE_BRIDGE_BUSINESS_TERMINAL", "NO_DATA", Map.of(), List.of()));
        var tested = new RuntimeGraphSpecExecutor(new ObjectMapper(), modelClient, capabilityClient, control, null, null, null);
        var result = tested.execute("""
                {"entryNodeId":"read","exitNodeIds":["answer"],"nodes":[
                  {"id":"read","type":"PAGE_ACTION","config":{"pageKey":"personal","actionKey":"read"}},
                  {"id":"answer","type":"ANSWER","config":{"template":"没有匹配数据"}}
                ],"edges":[{"from":"read","to":"answer","condition":"always"}]}
                """, Map.of("sessionId", "s1", "agentId", "a", "projectCode", "mall"));
        assertTrue(result.success());
        assertEquals("没有匹配数据", result.answer());
    }

    @Test
    void resolvesStructuredWorkflowInputForPageActionMappings() {
        RuntimeControlCatalogClient controlClient = mock(RuntimeControlCatalogClient.class);
        RuntimeGraphSpecExecutor pageExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), modelClient, capabilityClient, controlClient, null, null, null);
        when(controlClient.executePageBridge(any())).thenReturn(
                new RuntimeControlCatalogClient.PageBridgeExecutionResponse(
                        true,
                        "PAGE_BRIDGE_COMPLETED",
                        "SUCCESS",
                        Map.of("total", 3),
                        List.of()));

        RuntimeGraphSpecExecutionResult result = pageExecutor.execute("""
                {"entryNodeId":"query","exitNodeIds":["query"],"nodes":[{"id":"query","type":"PAGE_ACTION","config":{
                  "projectCode":"mall","pageKey":"mall.oms.order","routePattern":"/oms/order",
                  "actionKey":"query","inputMapping":{"orderSn":"input.orderSn","status":"input.status"}
                }}]}
                """, Map.of(
                "input", Map.of("orderSn", "201809150101000001", "status", 4),
                "message", "filter orders by status",
                "params", Map.of("orderSn", "201809150101000001", "status", 4),
                "sessionId", "s1",
                "agentId", "agent-1",
                "projectCode", "mall"));

        assertTrue(result.success());
        ArgumentCaptor<RuntimeControlCatalogClient.PageBridgeExecutionRequest> request =
                ArgumentCaptor.forClass(RuntimeControlCatalogClient.PageBridgeExecutionRequest.class);
        verify(controlClient).executePageBridge(request.capture());
        assertEquals("201809150101000001", request.getValue().args().get("orderSn"));
        assertEquals(4, request.getValue().args().get("status"));
    }

    @Test
    void preservesPageActionMapOutputForDownstreamConditionAndTemplate() {
        RuntimeControlCatalogClient controlClient = mock(RuntimeControlCatalogClient.class);
        RuntimeGraphSpecExecutor pageExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), modelClient, capabilityClient, controlClient, null, null, null);
        when(controlClient.executePageBridge(any())).thenReturn(
                new RuntimeControlCatalogClient.PageBridgeExecutionResponse(
                        true,
                        "PAGE_BRIDGE_COMPLETED",
                        "SUCCESS",
                        Map.of("status", "OPENED", "team", Map.of("name", "Team A")),
                        List.of()));

        RuntimeGraphSpecExecutionResult result = pageExecutor.execute("""
                {
                  "entryNodeId":"open",
                  "exitNodeIds":["answer","failed"],
                  "nodes":[
                    {"id":"open","type":"PAGE_ACTION","config":{
                      "projectCode":"demo","pageKey":"teams","actionKey":"openTeam"
                    }},
                    {"id":"judge","type":"IF_ELSE","config":{
                      "conditionGroups":[{"id":"opened","conditions":[
                        {"left":"nodeOutput.open.status","operator":"equals","right":"OPENED"}
                      ]}],
                      "defaultRoute":"failed"
                    }},
                    {"id":"answer","type":"ANSWER","config":{
                      "template":"{{ lastOutput.team.name }}"
                    }},
                    {"id":"failed","type":"ANSWER","config":{"template":"failed"}}
                  ],
                  "edges":[
                    {"from":"open","to":"judge"},
                    {"from":"judge","to":"answer","condition":"opened"},
                    {"from":"judge","to":"failed","condition":"failed"}
                  ]
                }
                """, Map.of(
                "sessionId", "s1",
                "agentId", "agent-1",
                "projectCode", "demo"));

        assertEquals(true, result.success());
        assertEquals("Team A", result.answer());
        assertEquals("opened", result.steps().get(1).get("route"));
    }

    @Test
    void preservesInteractionPayloadForDownstreamParameterExtraction() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"form",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"form","type":"INTERACTION","config":{"interactionType":"COLLECT_INPUT","fields":[
                      {"key":"approved","type":"boolean","required":true},
                      {"key":"user","type":"object","required":true}
                    ]}},
                    {"id":"extract","type":"PARAMETER_EXTRACT","config":{
                      "extractMode":"expression",
                      "fields":[
                        {"name":"approved","type":"boolean","source":"lastOutput.approved","required":true},
                        {"name":"userId","source":"nodeOutput.form.user.id","required":true}
                      ]
                    }},
                    {"id":"answer","type":"ANSWER","config":{
                      "template":"{{ nodeOutput.extract.approved }}:{{ nodeOutput.extract.userId }}"
                    }}
                  ],
                  "edges":[
                    {"from":"form","to":"extract"},
                    {"from":"extract","to":"answer"}
                  ]
                }
                """, Map.of(
                "__interactionResume", Map.of(
                        "interactionId", "wfi_test1",
                        "nodeId", "form",
                        "action", "submit",
                        "values", Map.of(
                                "approved", true,
                                "user", Map.of("id", "u-1")))));

        assertEquals(true, result.success());
        assertEquals("true:u-1", result.answer());
    }

    @Test
    void interactionWithoutPayloadSuspendsWithUiRequest() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"form",
                  "exitNodeIds":["form"],
                  "nodes":[{"id":"form","type":"INTERACTION","config":{
                    "interactionType":"COLLECT_INPUT",
                    "title":"查询条件",
                    "fields":[{"key":"q","label":"关键词","type":"string","required":true}]
                  }}]
                }
                """, Map.of("traceId", "t1", "runId", "r1"));

        assertEquals(false, result.success());
        assertTrue(result.isWaitingUser());
        assertEquals(WorkflowExecutionStatus.SUSPENDED, result.executionStatus());
        assertTrue(result.interactionId() != null && result.interactionId().startsWith("wfi_"));
        @SuppressWarnings("unchecked")
        Map<String, Object> ui = (Map<String, Object>) result.uiRequest();
        assertEquals("form", ui.get("component"));
        assertEquals("COLLECT_INPUT", ui.get("type"));
        assertEquals("form", ui.get("nodeId"));
        assertEquals(result.interactionId(), ui.get("interactionId"));
    }

    @Test
    void interactionRejectsMismatchedResumeNode() {
        RuntimeGraphSpecExecutionResult waiting = executor.execute("""
                {"entryNodeId":"a","exitNodeIds":["b"],"nodes":[
                  {"id":"a","type":"INTERACTION","config":{"interactionType":"COLLECT_INPUT","fields":[{"key":"x","required":true}]}},
                  {"id":"b","type":"INTERACTION","config":{"interactionType":"COLLECT_INPUT","fields":[{"key":"y","required":true}]}}
                ],"edges":[{"from":"a","to":"b"}]}
                """, Map.of());
        assertTrue(waiting.isWaitingUser());

        RuntimeGraphSpecExecutionResult resumed = executor.executeFromNode("""
                {"entryNodeId":"a","exitNodeIds":["b"],"nodes":[
                  {"id":"a","type":"INTERACTION","config":{"interactionType":"COLLECT_INPUT","fields":[{"key":"x","required":true}]}},
                  {"id":"b","type":"INTERACTION","config":{"interactionType":"COLLECT_INPUT","fields":[{"key":"y","required":true}]}}
                ],"edges":[{"from":"a","to":"b"}]}
                """, Map.of(
                "__pendingInteractionId", waiting.interactionId(),
                "__pendingInteractionNodeId", "a",
                "__interactionResume", Map.of(
                        "interactionId", waiting.interactionId(),
                        "nodeId", "b",
                        "action", "submit",
                        "values", Map.of("x", "1"))), "a");
        assertTrue(resumed.isWaitingUser());
        assertEquals(waiting.interactionId(), resumed.interactionId());
    }

    @Test
    void collectInputRequiredValidationKeepsWaiting() {
        RuntimeGraphSpecExecutionResult waiting = executor.execute("""
                {"entryNodeId":"form","exitNodeIds":["form"],"nodes":[{"id":"form","type":"INTERACTION","config":{
                  "interactionType":"COLLECT_INPUT",
                  "fields":[{"key":"q","required":true,"type":"string"}]
                }}]}
                """, Map.of());
        RuntimeGraphSpecExecutionResult resumed = executor.executeFromNode("""
                {"entryNodeId":"form","exitNodeIds":["form"],"nodes":[{"id":"form","type":"INTERACTION","config":{
                  "interactionType":"COLLECT_INPUT",
                  "fields":[{"key":"q","required":true,"type":"string"}]
                }}]}
                """, Map.of(
                "__pendingInteractionId", waiting.interactionId(),
                "__pendingInteractionNodeId", "form",
                "__interactionResume", Map.of(
                        "interactionId", waiting.interactionId(),
                        "nodeId", "form",
                        "action", "submit",
                        "values", Map.of())), "form");
        assertTrue(resumed.isWaitingUser());
        assertEquals(waiting.interactionId(), resumed.interactionId());
    }

    @Test
    void userChoiceRejectsUndeclaredOption() {
        String graph = """
                {"entryNodeId":"choice","exitNodeIds":["choice"],"nodes":[{"id":"choice","type":"INTERACTION","config":{
                  "interactionType":"USER_CHOICE",
                  "options":[{"value":"a","label":"A"},{"value":"b","label":"B"}]
                }}]}
                """;
        RuntimeGraphSpecExecutionResult waiting = executor.execute(graph, Map.of());
        RuntimeGraphSpecExecutionResult resumed = executor.executeFromNode(graph, Map.of(
                "__pendingInteractionId", waiting.interactionId(),
                "__pendingInteractionNodeId", "choice",
                "__interactionResume", Map.of(
                        "interactionId", waiting.interactionId(),
                        "nodeId", "choice",
                        "action", "submit",
                        "values", Map.of("selected", "z"))), "choice");
        assertTrue(resumed.isWaitingUser());
    }

    @Test
    void confirmActionRoutesAndRejectDoesNotFollowAlwaysEdge() {
        String graph = """
                {
                  "entryNodeId":"confirm",
                  "exitNodeIds":["done"],
                  "nodes":[
                    {"id":"confirm","type":"INTERACTION","config":{"interactionType":"CONFIRM_ACTION"}},
                    {"id":"write","type":"TOOL","ref":{"qualifiedName":"system.echo"},"config":{}},
                    {"id":"done","type":"ANSWER","config":{"template":"ok"}}
                  ],
                  "edges":[
                    {"from":"confirm","to":"write","condition":"always"},
                    {"from":"write","to":"done"}
                  ]
                }
                """;
        RuntimeGraphSpecExecutionResult waiting = executor.execute(graph, Map.of());
        RuntimeGraphSpecExecutionResult rejected = executor.executeFromNode(graph, Map.of(
                "__pendingInteractionId", waiting.interactionId(),
                "__pendingInteractionNodeId", "confirm",
                "__interactionResume", Map.of(
                        "interactionId", waiting.interactionId(),
                        "nodeId", "confirm",
                        "action", "reject",
                        "values", Map.of())), "confirm");
        assertEquals(true, rejected.success());
        assertEquals(0, capabilityClient.requests.size());
    }

    @Test
    void humanApprovalRequiresExplicitDecisionRoute() {
        String graph = """
                {"entryNodeId":"approval","exitNodeIds":["done"],
                 "nodes":[{"id":"approval","type":"HUMAN_APPROVAL","config":{}},
                          {"id":"done","type":"ANSWER","config":{"template":"downstream"}}],
                 "edges":[{"from":"approval","to":"done","condition":"always"}]}
                """;
        RuntimeGraphSpecExecutionResult waiting = executor.execute(graph, Map.of());
        assertTrue(waiting.isWaitingUser());
        Map<String, Object> resume = Map.of("__pendingInteractionId", waiting.interactionId(),
                "__pendingInteractionNodeId", "approval", "__interactionResume", Map.of(
                        "interactionId", waiting.interactionId(), "nodeId", "approval", "action", "reject", "values", Map.of()));
        RuntimeGraphSpecExecutionResult rejected = executor.executeFromNode(graph, resume, "approval");
        assertTrue(rejected.success());
        assertFalse("downstream".equals(rejected.answer()));

        String explicit = graph.replace("\"condition\":\"always\"", "\"condition\":\"route:rejected\"");
        RuntimeGraphSpecExecutionResult routed = executor.executeFromNode(explicit, resume, "approval");
        assertEquals("downstream", routed.answer());
    }

    @Test
    void presentOutputIsNonBlocking() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"show",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"show","type":"INTERACTION","config":{
                      "interactionType":"PRESENT_OUTPUT",
                      "component":"table",
                      "dataExpression":"lastOutput"
                    }},
                    {"id":"answer","type":"ANSWER","config":{"template":"done:{{ lastOutput }}"}}
                  ],
                  "edges":[{"from":"show","to":"answer"}]
                }
                """, Map.of("lastOutput", List.of(Map.of("id", 1))));
        assertEquals(true, result.success());
        assertTrue(result.answer().contains("done:"));
        assertTrue(result.uiRequest() instanceof Map<?, ?>);
        @SuppressWarnings("unchecked")
        Map<String, Object> behavior = (Map<String, Object>) ((Map<?, ?>) result.uiRequest()).get("behavior");
        assertEquals(false, behavior.get("blocking"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> traces = (List<Map<String, Object>>) result.metadata()
                .get("workflowNodeTraces");
        assertEquals(
                "PRESENT_OUTPUT",
                traces.get(0).get("interactionType"));
    }

    @Test
    void sequentialInteractionsDoNotReuseStalePayload() {
        String graph = """
                {
                  "entryNodeId":"a",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"a","type":"INTERACTION","config":{"interactionType":"COLLECT_INPUT","fields":[{"key":"x","required":true}]}},
                    {"id":"b","type":"INTERACTION","config":{"interactionType":"COLLECT_INPUT","fields":[{"key":"y","required":true}]}},
                    {"id":"answer","type":"ANSWER","config":{"template":"{{ x }}:{{ y }}"}}
                  ],
                  "edges":[{"from":"a","to":"b"},{"from":"b","to":"answer"}]
                }
                """;
        RuntimeGraphSpecExecutionResult firstWait = executor.execute(graph, Map.of());
        assertTrue(firstWait.isWaitingUser());
        RuntimeGraphSpecExecutionResult secondWait = executor.executeFromNode(graph, Map.of(
                "__pendingInteractionId", firstWait.interactionId(),
                "__pendingInteractionNodeId", "a",
                "__interactionResume", Map.of(
                        "interactionId", firstWait.interactionId(),
                        "nodeId", "a",
                        "action", "submit",
                        "values", Map.of("x", "1"))), "a");
        assertTrue(secondWait.isWaitingUser());
        assertEquals("b", secondWait.nodeId());
        assertTrue(!firstWait.interactionId().equals(secondWait.interactionId()));

        // stale global submittedPayload must not auto-complete second interaction
        RuntimeGraphSpecExecutionResult stillWaiting = executor.executeFromNode(graph, Map.of(
                "__pendingInteractionId", secondWait.interactionId(),
                "__pendingInteractionNodeId", "b",
                "submittedPayload", Map.of("x", "1"),
                "x", "1"), "b");
        assertTrue(stillWaiting.isWaitingUser());
        assertEquals(secondWait.interactionId(), stillWaiting.interactionId());
    }

    @Test
    void resumeDoesNotReExecutePriorToolSideEffect() {
        String graph = """
                {
                  "entryNodeId":"tool",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"tool","type":"TOOL","ref":{"qualifiedName":"system.echo"},"config":{"inputMapping":{"message":"hi"}}},
                    {"id":"form","type":"INTERACTION","config":{"interactionType":"COLLECT_INPUT","fields":[{"key":"q","required":true}]}},
                    {"id":"answer","type":"ANSWER","config":{"template":"tool={{ lastOutput }} q={{ q }}"}}
                  ],
                  "edges":[{"from":"tool","to":"form"},{"from":"form","to":"answer"}]
                }
                """;
        RuntimeGraphSpecExecutionResult waiting = executor.execute(graph, Map.of());
        assertTrue(waiting.isWaitingUser());
        assertEquals(1, capabilityClient.requests.size());
        assertFalse(waiting.resumeCheckpoint().isEmpty(), "pause must return live executor resumeCheckpoint");
        assertTrue(waiting.resumeCheckpoint().containsKey("nodeOutput")
                        || waiting.resumeCheckpoint().containsKey("lastOutput"),
                "snapshot must keep TOOL output: " + waiting.resumeCheckpoint().keySet());

        Map<String, Object> resumeContext = new java.util.LinkedHashMap<>(waiting.resumeCheckpoint());
        resumeContext.put("__pendingInteractionId", waiting.interactionId());
        resumeContext.put("__pendingInteractionNodeId", "form");
        resumeContext.put("__interactionResume", Map.of(
                "interactionId", waiting.interactionId(),
                "nodeId", "form",
                "action", "submit",
                "values", Map.of("q", "ok")));
        RuntimeGraphSpecExecutionResult done = executor.executeFromNode(graph, resumeContext, "form");
        assertEquals(true, done.success());
        assertTrue(String.valueOf(done.answer()).contains("q=ok"));
        assertEquals(1, capabilityClient.requests.size(), "TOOL must not re-run after resume");
    }

    @Test
    void waitingResumeCheckpointKeepsAccumulatedStateAcrossTwoInteractions() {
        String graph = """
                {
                  "entryNodeId":"a",
                  "exitNodeIds":["final"],
                  "nodes":[
                    {"id":"a","type":"INTERACTION","config":{"interactionType":"COLLECT_INPUT","fields":[{"key":"x","required":true}]}},
                    {"id":"mid","type":"PARAMETER_EXTRACT","config":{
                      "extractMode":"expression",
                      "fields":[{"name":"x","source":"lastOutput.x","required":true}]
                    }},
                    {"id":"b","type":"INTERACTION","config":{"interactionType":"COLLECT_INPUT","fields":[{"key":"y","required":true}]}},
                    {"id":"final","type":"ANSWER","config":{"template":"{{ x }}:{{ y }}"}}
                  ],
                  "edges":[
                    {"from":"a","to":"mid"},
                    {"from":"mid","to":"b"},
                    {"from":"b","to":"final"}
                  ]
                }
                """;
        RuntimeGraphSpecExecutionResult first = executor.execute(graph, Map.of("seed", 1));
        assertTrue(first.isWaitingUser());
        assertTrue(first.resumeCheckpoint().containsKey("seed"));

        Map<String, Object> afterA = new java.util.LinkedHashMap<>(first.resumeCheckpoint());
        afterA.put("__interactionResume", Map.of(
                "interactionId", first.interactionId(),
                "nodeId", "a",
                "action", "submit",
                "values", Map.of("x", "1")));
        RuntimeGraphSpecExecutionResult second = executor.executeFromNode(graph, afterA, "a");
        assertTrue(second.isWaitingUser());
        assertEquals("b", second.nodeId());
        assertTrue(second.resumeCheckpoint().containsKey("x")
                        || String.valueOf(second.resumeCheckpoint().get("lastOutput")).contains("1"),
                "second wait must accumulate first interaction output");

        Map<String, Object> afterB = new java.util.LinkedHashMap<>(second.resumeCheckpoint());
        afterB.put("__interactionResume", Map.of(
                "interactionId", second.interactionId(),
                "nodeId", "b",
                "action", "submit",
                "values", Map.of("y", "2")));
        RuntimeGraphSpecExecutionResult done = executor.executeFromNode(graph, afterB, "b");
        assertEquals(true, done.success());
        assertEquals("1:2", done.answer());
    }

    @Test
    void preservesStructuredToolInputTypes() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"team",
                  "exitNodeIds":["team"],
                  "nodes":[{
                    "id":"team",
                    "type":"TOOL",
                    "ref":{"qualifiedName":"demoqa:teamArchivePage"},
                    "config":{"inputMapping":{"query":{"pageIndex":1,"pageSize":10,"enabled":true,"keyword":"{{ keyword }}"}}}
                  }]
                }
                """, Map.of("keyword", "一班"));

        assertEquals(true, result.success());
        assertEquals(Map.of(
                        "query", Map.of("pageIndex", 1, "pageSize", 10, "enabled", true, "keyword", "一班")),
                capabilityClient.requests.get(0).get("input"));
    }

    @Test
    void preservesLiteralToolArgumentsWhenVariableNamespaceExists() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"search",
                  "exitNodeIds":["search"],
                  "nodes":[{
                    "id":"search",
                    "type":"TOOL",
                    "ref":{"qualifiedName":"knowledge:business.search"},
                    "config":{"args":{
                      "query":"business index canary team",
                      "scope":"businessScope"
                    }}
                  }]
                }
                """, Map.of("var", Map.of("businessScope", "authorized")));

        assertTrue(result.success());
        assertEquals(Map.of(
                        "query", "business index canary team",
                        "scope", "authorized"),
                capabilityClient.requests.get(0).get("input"));
    }

    @Test
    void explicitEmptyToolArgsDoNotFallBackToLegacyInput() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"health",
                  "exitNodeIds":["health"],
                  "nodes":[{
                    "id":"health",
                    "type":"TOOL",
                    "ref":{"qualifiedName":"orders:healthCheck"},
                    "config":{"args":{}}
                  }]
                }
                """, Map.of("input", "legacy input", "message", "legacy message"));

        assertTrue(result.success());
        assertEquals(Map.of(), capabilityClient.requests.get(0).get("input"));
    }

    @Test
    void executesLinearUserInputLlmAnswerGraph() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"user_input",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"user_input","type":"USER_INPUT"},
                    {"id":"llm","type":"LLM","config":{"modelInstanceId":"model-1","messages":[{"role":"user","content":"{{ input }}"}]}},
                    {"id":"answer","type":"ANSWER","config":{"template":"最终：{{ lastOutput }}"}}
                  ],
                  "edges":[
                    {"from":"user_input","to":"llm"},
                    {"from":"llm","to":"answer"}
                  ]
                }
                """, Map.of("message", "查订单"));

        assertEquals(true, result.success());
        assertEquals("最终：model answer", result.answer());
        assertEquals(List.of(
                Map.of("name", "execute-node", "detail", "user_input"),
                Map.of("name", "execute-node", "detail", "llm"),
                Map.of("name", "execute-node", "detail", "answer")
        ), result.steps());
        assertEquals(1, modelClient.requests.size());
        assertMessage(modelClient.requests.get(0).getMessages().get(0), "user", "查订单");
    }

    @Test
    void executesLinearUserInputToolAnswerGraphThroughCapabilityService() {
        capabilityClient.nextData = Map.of("orderStatus", "PAID");

        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"user_input",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"user_input","type":"USER_INPUT"},
                    {"id":"query_order","type":"TOOL","ref":{"qualifiedName":"orders:queryOrder"},"config":{"inputMapping":{"orderNo":"{{ input }}"}}},
                    {"id":"answer","type":"ANSWER","config":{"template":"工具结果：{{ lastOutput }}"}}
                  ],
                  "edges":[
                    {"from":"user_input","to":"query_order"},
                    {"from":"query_order","to":"answer"}
                  ]
                }
                """, Map.of("message", "A001"));

        assertEquals(true, result.success());
        assertEquals("工具结果：{\"orderStatus\":\"PAID\"}", result.answer());
        assertEquals(List.of(
                Map.of("name", "execute-node", "detail", "user_input"),
                Map.of("name", "execute-node", "detail", "query_order"),
                Map.of("name", "execute-node", "detail", "answer")
        ), result.steps());
        assertEquals("orders:queryOrder", capabilityClient.qualifiedNames.get(0));
        assertEquals(Map.of("orderNo", "A001"), ((Map<?, ?>) capabilityClient.requests.get(0).get("input")));
    }

    @Test
    void stopsToolWorkflowWhenCapabilityReportsBusinessFailure() {
        capabilityClient.businessFailure = true;

        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"query",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"query","type":"TOOL","ref":{"qualifiedName":"demoqa:team.search"}},
                    {"id":"answer","type":"ANSWER","config":{"template":"不应执行"}}
                  ],
                  "edges":[{"from":"query","to":"answer"}]
                }
                """, Map.of());

        assertFalse(result.success());
        assertEquals("RUNTIME_GRAPH_TOOL_BUSINESS_RESPONSE_FAILED", result.code());
        assertEquals("查询失败：无权查看班组", result.answer());
        assertEquals("500", result.metadata().get("businessCode"));
        assertEquals(1, capabilityClient.requests.size());
    }

    @Test
    void rejectsBusinessFailurePayloadFromOlderCapabilityService() {
        capabilityClient.nextData = Map.of("code", 403, "success", false, "message", "角色无权限");

        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {"entryNodeId":"query","exitNodeIds":["query"],"nodes":[
                  {"id":"query","type":"TOOL","ref":{"qualifiedName":"demoqa:team.search"}}
                ]}
                """, Map.of());

        assertFalse(result.success());
        assertEquals("RUNTIME_GRAPH_TOOL_BUSINESS_RESPONSE_FAILED", result.code());
        assertEquals("查询失败：角色无权限", result.answer());
        assertEquals("403", result.metadata().get("businessCode"));
    }

    @Test
    void preservesToolMapOutputForConditionAndParameterExtraction() {
        capabilityClient.nextData = Map.of(
                "status", "PAID",
                "orderNo", "A001",
                "detail", Map.of("owner", "alice"));

        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"lookup",
                  "exitNodeIds":["answer","unpaid"],
                  "nodes":[
                    {"id":"lookup","type":"TOOL","ref":{"qualifiedName":"orders:query"}},
                    {"id":"judge","type":"IF_ELSE","config":{
                      "conditionGroups":[{"id":"paid","conditions":[
                        {"left":"lastOutput.status","operator":"equals","right":"PAID"}
                      ]}],
                      "defaultRoute":"unpaid"
                    }},
                    {"id":"extract","type":"PARAMETER_EXTRACT","config":{
                      "extractMode":"expression",
                      "fields":[
                        {"name":"orderNo","source":"nodeOutput.lookup.orderNo","required":true},
                        {"name":"owner","source":"nodeOutput.lookup.detail.owner","required":true}
                      ]
                    }},
                    {"id":"answer","type":"ANSWER","config":{
                      "template":"{{ nodeOutput.extract.orderNo }}:{{ nodeOutput.extract.owner }}"
                    }},
                    {"id":"unpaid","type":"ANSWER","config":{"template":"unpaid"}}
                  ],
                  "edges":[
                    {"from":"lookup","to":"judge"},
                    {"from":"judge","to":"extract","condition":"paid"},
                    {"from":"judge","to":"unpaid","condition":"unpaid"},
                    {"from":"extract","to":"answer"}
                  ]
                }
                """, Map.of("message", "query order"));

        assertEquals(true, result.success());
        assertEquals("A001:alice", result.answer());
        assertEquals("paid", result.steps().get(1).get("route"));
    }

    @Test
    void rejectsRetiredConfigBeforeRunningEarlierToolsOrChoosingAnApprovalDefault() {
        for (var pair : List.of("HUMAN_APPROVAL:approvalConfig", "HUMAN_APPROVAL:assigneeMode",
                "HUMAN_APPROVAL:approverUserIds", "HUMAN_APPROVAL:approverRoleCodes", "HUMAN_APPROVAL:timeoutAction",
                "TOOL:toolConfig", "TOOL:ref", "TOOL:qualifiedName", "TOOL:toolName", "TOOL:arguments",
                "INTERACTION:interactionConfig", "INTERACTION:mode", "INTERACTION:type", "INTERACTION:interactionType",
                "PAGE_ACTION:confirmRequired", "PAGE_ACTION:route", "PAGE_ACTION:confirm", "PAGE_ACTION:routePattern",
                "KNOWLEDGE_WRITE:knowledgeWriteConfig", "KNOWLEDGE_WRITE:content", "KNOWLEDGE_WRITE:title",
                "KNOWLEDGE_WRITE:writeMode", "PAGE_ACTION:pageActionConfig", "USER_INPUT:userInputConfig",
                "HTTP_REQUEST:httpConfig", "LIST_OPERATOR:listConfig", "FILE_INPUT:fileConfig", "FILE_OUTPUT:fileConfig",
                "SUB_WORKFLOW:subWorkflowConfig", "PARAMETER_EXTRACT:parameterConfig", "INTENT_CLASSIFIER:classifierConfig",
                "DOCUMENT_EXTRACT:documentExtractConfig", "IF_ELSE:conditionConfig", "VARIABLE_AGGREGATOR:aggregateConfig",
                "LLM:llmConfig", "SKILL:skillConfig", "CODE:codeConfig", "KNOWLEDGE_RETRIEVAL:knowledgeConfig",
                "LOOP:loopConfig", "LOOP:loopKey", "LOOP:itemExpression", "PARALLEL:parallelConfig",
                "MCP_CALL:mcpConfig", "ANSWER:answerConfig")) {
            var fields = pair.split(":");
            var result = executor.execute("""
                    {"entryNodeId":"tool","exitNodeIds":["retired"],"nodes":[
                      {"id":"tool","type":"TOOL","ref":{"qualifiedName":"orders:query"}},
                      {"id":"retired","type":"%s","config":{"%s":{},"outputAlias":"result"%s}}
                    ],"edges":[{"from":"tool","to":"retired"}]}
                    """.formatted(fields[0], fields[1],
                    "PARAMETER_EXTRACT".equals(fields[0]) ? ",\"extractMode\":\"expression\"" : ""), Map.of());
            assertEquals("RUNTIME_GRAPH_NODE_CONFIG_UNSUPPORTED", result.code(), pair);
            assertTrue(result.answer().contains(fields[1]), pair);
        }
        assertTrue(capabilityClient.requests.isEmpty());
    }

    @Test
    void usesNodeReferenceForStringToolOutput() {
        capabilityClient.nextData = "plain result";

        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"tool",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"tool","type":"TOOL","ref":{"qualifiedName":"orders:plain"}},
                    {"id":"answer","type":"ANSWER","config":{"template":"{{ lastOutput }}"}}
                  ],
                  "edges":[{"from":"tool","to":"answer"}]
                }
                """, Map.of());

        assertEquals(true, result.success());
        assertEquals("plain result", result.answer());
        assertEquals("orders:plain", capabilityClient.qualifiedNames.get(0));
    }

    @Test
    void keywordClassifierUsesInputExpressionAndRoutesToMatchedBranchWithoutModel() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"classifier",
                  "exitNodeIds":["search_answer","reset_answer","fallback_answer"],
                  "nodes":[
                    {"id":"classifier","type":"INTENT_CLASSIFIER","config":{
                      "strategy":"KEYWORD",
                      "inputExpression":"params.question",
                      "classes":[
                        {"id":"search","label":"查询","keywords":["查订单","查询"]},
                        {"id":"reset","label":"重置","keywords":["重置"]}
                      ],
                      "defaultRoute":"else"
                    }},
                    {"id":"search_answer","type":"ANSWER","config":{"template":"search"}},
                    {"id":"reset_answer","type":"ANSWER","config":{"template":"reset"}},
                    {"id":"fallback_answer","type":"ANSWER","config":{"template":"fallback"}}
                  ],
                  "edges":[
                    {"from":"classifier","to":"fallback_answer","condition":"always","priority":0},
                    {"from":"classifier","to":"search_answer","condition":"route:search","priority":100},
                    {"from":"classifier","to":"reset_answer","condition":"route:reset"},
                    {"from":"classifier","to":"fallback_answer","condition":"route:else"}
                  ]
                }
                """, Map.of("params", Map.of("question", "请帮我查订单 A001")));

        assertEquals(true, result.success());
        assertEquals("search", result.answer());
        assertEquals("search", result.steps().get(0).get("route"));
        assertEquals(0, modelClient.requests.size());
    }

    @Test
    void keywordClassifierUsesDefaultRouteWhenNoKeywordMatches() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"classifier",
                  "exitNodeIds":["search_answer","fallback_answer"],
                  "nodes":[
                    {"id":"classifier","type":"INTENT_CLASSIFIER","config":{
                      "strategy":"KEYWORD",
                      "classes":[{"id":"search","label":"查询","keywords":["查询"]}],
                      "defaultRoute":"else"
                    }},
                    {"id":"search_answer","type":"ANSWER","config":{"template":"search"}},
                    {"id":"fallback_answer","type":"ANSWER","config":{"template":"fallback"}}
                  ],
                  "edges":[
                    {"from":"classifier","to":"search_answer","condition":"route:search"},
                    {"from":"classifier","to":"fallback_answer","condition":"route:else"}
                  ]
                }
                """, Map.of("message", "你好"));

        assertEquals(true, result.success());
        assertEquals("fallback", result.answer());
        assertEquals("else", result.steps().get(0).get("route"));
    }

    @Test
    void hybridClassifierDefersAnEquallySpecificCrossIntentKeywordTieToModel() {
        CapturingModelClient classifierModel = new CapturingModelClient(
                "{\"route\":\"page_state\",\"confidence\":0.96}");
        RuntimeGraphSpecExecutor classifierExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), classifierModel, capabilityClient, mock(RuntimeControlCatalogClient.class), null, null, null);

        RuntimeGraphSpecExecutionResult result = classifierExecutor.execute("""
                {
                  "entryNodeId":"classifier",
                  "exitNodeIds":["search_answer","state_answer"],
                  "nodes":[
                    {"id":"classifier","type":"INTENT_CLASSIFIER","config":{
                      "strategy":"HYBRID",
                      "modelInstanceId":"model-1",
                      "classes":[
                        {"id":"search","keywords":["班组名称"]},
                        {"id":"page_state","keywords":["页面状态"]}
                      ],
                      "defaultRoute":"search",
                      "confidenceThreshold":0.7
                    }},
                    {"id":"search_answer","type":"ANSWER","config":{"template":"search"}},
                    {"id":"state_answer","type":"ANSWER","config":{"template":"state"}}
                  ],
                  "edges":[
                    {"from":"classifier","to":"search_answer","condition":"route:search"},
                    {"from":"classifier","to":"state_answer","condition":"route:page_state"}
                  ]
                }
                """, Map.of("message", "读取页面状态和班组名称筛选值"));

        assertEquals(true, result.success());
        assertEquals("state", result.answer());
        assertEquals("page_state", result.steps().get(0).get("route"));
        assertEquals(1, classifierModel.requests.size());
    }

    @Test
    void llmClassifierParsesStructuredDecisionAndRoutesToMatchedBranch() {
        CapturingModelClient classifierModel = new CapturingModelClient("{\"route\":\"reset\",\"confidence\":0.92}");
        RuntimeGraphSpecExecutor classifierExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), classifierModel, capabilityClient, mock(RuntimeControlCatalogClient.class), null, null, null);

        RuntimeGraphSpecExecutionResult result = classifierExecutor.execute("""
                {
                  "entryNodeId":"classifier",
                  "exitNodeIds":["reset_answer","fallback_answer"],
                  "nodes":[
                    {"id":"classifier","type":"INTENT_CLASSIFIER","config":{
                      "strategy":"LLM",
                      "modelInstanceId":"model-1",
                      "classes":[
                        {"id":"search","label":"查询","keywords":[]},
                        {"id":"reset","label":"重置","keywords":[]}
                      ],
                      "defaultRoute":"else",
                      "confidenceThreshold":0.7
                    }},
                    {"id":"reset_answer","type":"ANSWER","config":{"template":"reset"}},
                    {"id":"fallback_answer","type":"ANSWER","config":{"template":"fallback"}}
                  ],
                  "edges":[
                    {"from":"classifier","to":"reset_answer","condition":"route:reset"},
                    {"from":"classifier","to":"fallback_answer","condition":"route:else"}
                  ]
                }
                """, Map.of("message", "清空条件"));

        assertEquals(true, result.success());
        assertEquals("reset", result.answer());
        assertEquals("reset", result.steps().get(0).get("route"));
        assertEquals("model-1", classifierModel.requests.get(0).getModelInstanceId());
    }

    @Test
    void omittedActionInputsNeverForwardUserTextOrPriorOutput() {
        var result = executor.execute("""
                {"entryNodeId":"tool","exitNodeIds":["tool"],"nodes":[
                    {"id":"tool","type":"TOOL","ref":{"qualifiedName":"orders:queryOrder"}}
                ]}
                """, Map.of("input", "user-message", "lastOutput", "prior-private-output"));
        assertTrue(result.success(), result.answer());
        assertEquals(Map.of(), capabilityClient.requests.get(0).get("input"));
    }

    @Test
    void intentClassifierRouteDoesNotReplaceExplicitDownstreamInput() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"classifier",
                  "exitNodeIds":["tool"],
                  "nodes":[
                    {"id":"classifier","type":"INTENT_CLASSIFIER","config":{
                      "strategy":"KEYWORD",
                      "classes":[{"id":"search","keywords":["查询"]}],
                      "defaultRoute":"else"
                    }},
                    {"id":"tool","type":"TOOL","ref":{"qualifiedName":"orders:queryOrder"},
                     "config":{"inputMapping":{"input":"{{ input }}"}}}
                  ],
                  "edges":[{"from":"classifier","to":"tool","condition":"route:search"}]
                }
                """, Map.of("message", "查询订单 A001"));

        assertEquals(true, result.success());
        assertEquals(Map.of("input", "查询订单 A001"), capabilityClient.requests.get(0).get("input"));
    }

    @Test
    void userInputNamedSourceKeepsCallerBoundParamInsteadOfEmptyMessage() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"user_input",
                  "exitNodeIds":["tool"],
                  "nodes":[
                    {"id":"user_input","type":"USER_INPUT","config":{"outputAlias":"params","fields":[
                      {"name":"productName","type":"string","required":true,"source":"input.productName"}]}},
                    {"id":"tool","type":"TOOL","ref":{"qualifiedName":"orders:queryOrder"},
                     "config":{"inputMapping":{"keyword":"params.productName"}}}
                  ],
                  "edges":[{"from":"user_input","to":"tool","condition":"always"}]
                }
                """, Map.of("params", Map.of("productName", "联想笔记本")));

        assertEquals(true, result.success());
        assertEquals(Map.of("keyword", "联想笔记本"), capabilityClient.requests.get(0).get("input"));
    }

    @Test
    void explicitEmptyInputMappingCallsParameterlessToolWithoutLegacyInputField() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"tool",
                  "exitNodeIds":["tool"],
                  "nodes":[
                    {"id":"tool","type":"TOOL","ref":{"qualifiedName":"orders:queryOrder"},
                     "config":{"inputMapping":{}}}
                  ],
                  "edges":[]
                }
                """, Map.of("message", "查询全部产品"));

        assertEquals(true, result.success());
        assertEquals(Map.of(), capabilityClient.requests.get(0).get("input"));
    }

    @Test
    void conditionNodeEvaluatesGroupsRoutesAndPreservesPreviousOutput() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"input",
                  "exitNodeIds":["answer","reject"],
                  "nodes":[
                    {"id":"input","type":"USER_INPUT"},
                    {"id":"judge","type":"IF_ELSE","config":{
                      "conditionGroups":[{
                        "id":"metro",
                        "logic":"AND",
                        "conditions":[
                          {"left":"input","operator":"contains","right":"地铁"},
                          {"left":"params.city","operator":"equals","right":"广州"}
                        ]
                      }],
                      "defaultRoute":"reject"
                    }},
                    {"id":"answer","type":"ANSWER","config":{"template":"通过：{{ lastOutput }}"}},
                    {"id":"reject","type":"ANSWER","config":{"template":"拒绝"}}
                  ],
                  "edges":[
                    {"from":"input","to":"judge"},
                    {"from":"judge","to":"answer","condition":"metro"},
                    {"from":"judge","to":"reject","condition":"reject"}
                  ]
                }
                """, Map.of("message", "广州地铁末班车", "params", Map.of("city", "广州")));

        assertEquals(true, result.success());
        assertEquals("通过：广州地铁末班车", result.answer());
        assertEquals("metro", result.steps().get(1).get("route"));
    }

    @Test
    void conditionRouteWithoutMatchingEdgeFailsClearly() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"judge",
                  "exitNodeIds":["other"],
                  "nodes":[
                    {"id":"judge","type":"IF_ELSE","config":{
                      "conditionGroups":[{"id":"paid","conditions":[
                        {"left":"params.status","operator":"equals","right":"PAID"}
                      ]}],
                      "defaultRoute":"else"
                    }},
                    {"id":"other","type":"ANSWER","config":{"template":"other"}}
                  ],
                  "edges":[{"from":"judge","to":"other","condition":"other"}]
                }
                """, Map.of("params", Map.of("status", "PAID")));

        assertEquals(false, result.success());
        assertEquals("RUNTIME_GRAPH_ROUTE_UNRESOLVED", result.code());
        assertEquals("judge", result.nodeId());
        assertTrue(result.answer().contains("paid"));
    }

    @Test
    void conditionExitNodeCompletesSuccessfully() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"judge",
                  "exitNodeIds":["judge"],
                  "nodes":[{"id":"judge","type":"IF_ELSE","config":{
                    "conditionGroups":[{"id":"paid","conditions":[
                      {"left":"params.status","operator":"equals","right":"PAID"}
                    ]}],
                    "defaultRoute":"else"
                  }}]
                }
                """, Map.of("params", Map.of("status", "PAID")));

        assertEquals(true, result.success());
        assertEquals("paid", result.answer());
        assertEquals("IF_ELSE", result.nodeType());
        assertEquals(1, result.steps().size());
    }

    @Test
    void classifierRouteWithoutMatchingEdgeUsesSameFailureContract() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"classifier",
                  "exitNodeIds":["fallback"],
                  "nodes":[
                    {"id":"classifier","type":"INTENT_CLASSIFIER","config":{
                      "strategy":"KEYWORD",
                      "classes":[{"id":"search","keywords":["query"]}],
                      "defaultRoute":"else"
                    }},
                    {"id":"fallback","type":"ANSWER","config":{"template":"fallback"}}
                  ],
                  "edges":[{"from":"classifier","to":"fallback","condition":"route:else"}]
                }
                """, Map.of("message", "query orders"));

        assertEquals(false, result.success());
        assertEquals("RUNTIME_GRAPH_ROUTE_UNRESOLVED", result.code());
        assertEquals("classifier", result.nodeId());
        assertTrue(result.answer().contains("search"));
    }

    @Test
    void expressionParameterExtractPublishesTypedNodeOutputForToolMapping() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"extract",
                  "exitNodeIds":["tool"],
                  "nodes":[
                    {"id":"extract","type":"PARAMETER_EXTRACT","config":{
                      "extractMode":"expression",
                      "fields":[
                        {"name":"owner","type":"string","required":true,"source":"params.owner"},
                        {"name":"pageSize","type":"integer","source":"params.size"}
                      ]
                    }},
                    {"id":"tool","type":"TOOL","ref":{"qualifiedName":"orders:query"},"config":{
                      "inputMapping":{
                        "owner":"nodeOutput.extract.owner",
                        "pageSize":"nodeOutput.extract.pageSize"
                      }
                    }}
                  ],
                  "edges":[{"from":"extract","to":"tool"}]
                }
                """, Map.of("params", Map.of("owner", "张三", "size", "10")));

        assertEquals(true, result.success());
        assertEquals(Map.of("owner", "张三", "pageSize", 10), capabilityClient.requests.get(0).get("input"));
    }

    @Test
    void llmParameterExtractParsesJsonAndExposesFieldsToAnswerTemplate() {
        CapturingModelClient extractModel = new CapturingModelClient("{\"owner\":\"李四\",\"pageSize\":20}");
        RuntimeGraphSpecExecutor extractExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), extractModel, capabilityClient, mock(RuntimeControlCatalogClient.class), null, null, null);

        RuntimeGraphSpecExecutionResult result = extractExecutor.execute("""
                {
                  "entryNodeId":"extract",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"extract","type":"PARAMETER_EXTRACT","config":{
                      "extractMode":"llm",
                      "fields":[
                        {"name":"owner","type":"string","required":true},
                        {"name":"pageSize","type":"integer"}
                      ]
                    }},
                    {"id":"answer","type":"ANSWER","config":{
                      "template":"owner={{ nodeOutput.extract.owner }}, size={{ nodeOutput.extract.pageSize }}"
                    }}
                  ],
                  "edges":[{"from":"extract","to":"answer"}]
                }
                """, Map.of(
                "message", "负责人李四，每页20条",
                "workflowDefaultModelInstanceId", "published-model"));

        assertEquals(true, result.success());
        assertEquals("owner=李四, size=20", result.answer());
        assertEquals("published-model", extractModel.requests.get(0).getModelInstanceId());
    }

    @Test
    void parameterExtractUsesMessageWhenTransportAddsEmptyStructuredInput() {
        CapturingModelClient extractModel = new CapturingModelClient("{\"courseName\":\"Java\"}");
        RuntimeGraphSpecExecutor extractExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), extractModel, capabilityClient,
                mock(RuntimeControlCatalogClient.class), null, null, null);

        RuntimeGraphSpecExecutionResult result = extractExecutor.execute("""
                {
                  "entryNodeId":"user_input",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"user_input","type":"USER_INPUT"},
                    {"id":"extract","type":"PARAMETER_EXTRACT","config":{
                      "extractMode":"llm",
                      "messages":[{"role":"user","content":"{{ input }}"}],
                      "fields":[{"name":"courseName","type":"string","required":true}]
                    }},
                    {"id":"answer","type":"ANSWER","config":{
                      "template":"{{ nodeOutput.extract.courseName }}"
                    }}
                  ],
                  "edges":[
                    {"from":"user_input","to":"extract"},
                    {"from":"extract","to":"answer"}
                  ]
                }
                """, Map.of(
                "input", Map.of(),
                "message", "Find the Java course",
                "workflowDefaultModelInstanceId", "published-model"));

        assertTrue(result.success());
        assertEquals("Java", result.answer());
        assertMessage(extractModel.requests.get(0).getMessages().get(1), "user", "Find the Java course");
    }

    @Test
    void reportsUnsupportedEntryNodeTypeWithoutFallingBackToLegacyAgent() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {"entryNodeId":"code","exitNodeIds":["code"],"nodes":[{"id":"code","type":"UNSUPPORTED_CUSTOM_NODE","config":{"code":"input"}}]}
                """, Map.of("message", "hello"));

        assertEquals(false, result.success());
        assertEquals("RUNTIME_GRAPH_NODE_TYPE_INVALID", result.code());
        assertEquals("code", result.nodeId());
        assertEquals("UNSUPPORTED_CUSTOM_NODE", result.nodeType());
    }

    @Test
    void stopsLinearExecutionWhenStepLimitIsExceeded() {
        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"user_input",
                  "exitNodeIds":["done"],
                  "nodes":[
                    {"id":"user_input","type":"USER_INPUT"},
                    {"id":"done","type":"ANSWER","config":{"template":"done"}}
                  ],
                  "edges":[{"from":"user_input","to":"user_input"}]
                }
                """, Map.of("message", "hello"));

        assertEquals(false, result.success());
        assertEquals("RUNTIME_GRAPH_STEP_LIMIT_EXCEEDED", result.code());
    }

    private void assertMessage(ChatMessage message, String role, String content) {
        assertEquals(role, message.getRole());
        assertEquals(content, message.getContent());
    }

    private static final class CapturingModelClient implements RuntimeModelServiceClient {
        private final List<String> answers;
        private final List<ModelChatRequest> requests = new ArrayList<>();
        private int nextAnswer;

        private CapturingModelClient(String... answers) {
            this.answers = List.of(answers);
        }

        @Override
        public ModelChatResult chat(ModelChatRequest request) {
            requests.add(request);
            String answer = answers.get(Math.min(nextAnswer, answers.size() - 1));
            nextAnswer++;
            return new ModelChatResult(200, "ok",
                    new ModelChatData(answer, "gpt-test", "openai", null, null, null, "stop"));
        }
    }

    private static final class CapturingCapabilityClient implements RuntimeCapabilityCatalogClient {
        private final List<String> qualifiedNames = new ArrayList<>();
        private final List<Map<String, Object>> requests = new ArrayList<>();
        private Object nextData = Map.of();
        private boolean businessFailure;

        @Override
        public Map<String, Object> getToolDefinition(String qualifiedName) {
            return Map.of("qualifiedName", qualifiedName);
        }

        @Override
        public CapabilityInvocationResponse invokeTool(String qualifiedName, Map<String, Object> request) {
            qualifiedNames.add(qualifiedName);
            requests.add(request);
            if (!businessFailure) return CapabilityResponses.success(qualifiedName, request, nextData);
            return new CapabilityInvocationResponse(CapabilityInvocationRequest.CONTRACT_VERSION,
                    (String) request.get("invocationId"), qualifiedName, null, null,
                    CapabilityInvocationStatus.BUSINESS_FAILED, false,
                    Map.of("code", "500", "success", false, "message", "无权查看班组"),
                    "CAPABILITY_BUSINESS_RESPONSE_FAILED", "查询失败：无权查看班组",
                    CapabilityInvocationFailureCategory.BUSINESS_RESPONSE, false, 1L, 1, "500", Map.of());
        }

        @Override
        public Map<String, Object> getProject(String projectCode) {
            return Map.of();
        }

        @Override
        public Map<String, Object> getProjectById(Long projectId) {
            return Map.of();
        }

        @Override
        public java.util.List<Map<String, Object>> listProjectTools(Long projectId) {
            return java.util.List.of();
        }

        @Override
        public Map<String, Object> projectReadinessFacts(Long projectId) {
            return Map.of();
        }

        @Override
        public HttpApiConsoleContracts.ExecutionContext getHttpApiExecutionContext(Long apiId, String projectCode) {
            throw new AssertionError("Unexpected HTTP execution context request");
        }

        @Override
        public HttpApiConsoleContracts.McpExecutionContext getHttpApiMcpExecutionContext(String name, String projectCode) {
            throw new AssertionError("Unexpected MCP execution context request");
        }

        @Override
        public ConsoleCapabilityInvocationContracts.InvocationContext getBusinessMethodExecutionContext(
                String name, String projectCode) {
            throw new AssertionError("Unexpected business method execution context request");
        }

        @Override
        public <T> T withBusinessMethodDraftScope(WorkflowReadOnlyTrialPolicy.BusinessMethodTrialScope scope,
                                                 java.util.function.BooleanSupplier currentDraft,
                                                 java.util.function.Supplier<T> execution) {
            if (!currentDraft.getAsBoolean()) throw new IllegalStateException("Stale trial draft");
            return execution.get();
        }

        @Override
        public Object captureThreadScope() {
            return null;
        }

        @Override
        public void installThreadScope(Object captured) {
            assertNull(captured);
        }

        @Override
        public void clearThreadScope() {
            // This client holds no thread-local state.
        }

    }

    @Test
    void emitsNodeEventsDuringExecutionWithTimingGaps() {
        List<String> events = new CopyOnWriteArrayList<>();
        List<Long> at = new CopyOnWriteArrayList<>();
        RuntimeGraphSpecExecutionEventSink sink = new RuntimeGraphSpecExecutionEventSink() {
            @Override
            public void onNodeStarted(String nodeId, String nodeType, String nodeName, Map<String, Object> safePayload) {
                events.add("started:" + nodeId);
                at.add(System.nanoTime());
            }

            @Override
            public void onNodeCompleted(String nodeId, String nodeType, String nodeName, Map<String, Object> safePayload) {
                events.add("completed:" + nodeId);
                at.add(System.nanoTime());
            }
        };
        RuntimeModelServiceClient slowModel = request -> {
            try {
                Thread.sleep(150);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return new ModelChatResult(200, "ok",
                    new ModelChatData("A", "m", "p", null, null, null, "stop"));
        };
        RuntimeGraphSpecExecutor timed = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), slowModel, capabilityClient,
                org.mockito.Mockito.mock(RuntimeControlCatalogClient.class), null, null, null);

        RuntimeGraphSpecExecutionResult result = timed.execute("""
                {
                  "entryNodeId":"n1",
                  "exitNodeIds":["n2"],
                  "nodes":[
                    {"id":"n1","type":"LLM","name":"one","config":{"modelInstanceId":"m1","messages":[{"role":"user","content":"{{input}}"}]}},
                    {"id":"n2","type":"ANSWER","name":"two","config":{"template":"{{lastOutput}}"}}
                  ],
                  "edges":[{"from":"n1","to":"n2"}]
                }
                """, Map.of("message", "q"), sink, RuntimeGraphSpecExecutionCancellation.none());

        assertTrue(result.success());
        assertEquals(List.of("started:n1", "completed:n1", "started:n2", "completed:n2"), events);
        assertTrue(at.get(1) - at.get(0) >= 100_000_000L, "node.completed should follow actual execution");
        assertTrue(at.get(2) > at.get(1), "second node.started must follow first node.completed");
    }

    @Test
    void cancelStopsSubsequentNodes() {
        List<String> events = new CopyOnWriteArrayList<>();
        RuntimeGraphSpecExecutionCancellation cancellation = new RuntimeGraphSpecExecutionCancellation();
        RuntimeGraphSpecExecutionEventSink sink = new RuntimeGraphSpecExecutionEventSink() {
            @Override
            public void onNodeStarted(String nodeId, String nodeType, String nodeName, Map<String, Object> safePayload) {
                events.add("started:" + nodeId);
                if ("n1".equals(nodeId)) {
                    cancellation.cancel();
                }
            }

            @Override
            public void onNodeCompleted(String nodeId, String nodeType, String nodeName, Map<String, Object> safePayload) {
                events.add("completed:" + nodeId);
            }

            @Override
            public void onExecutionCancelled(Map<String, Object> safePayload) {
                events.add("cancelled");
            }
        };

        RuntimeGraphSpecExecutionResult result = executor.execute("""
                {
                  "entryNodeId":"n1",
                  "exitNodeIds":["n2"],
                  "nodes":[
                    {"id":"n1","type":"USER_INPUT","name":"one"},
                    {"id":"n2","type":"ANSWER","name":"two","config":{"template":"done"}}
                  ],
                  "edges":[{"from":"n1","to":"n2"}]
                }
                """, Map.of("message", "q"), sink, cancellation);

        assertFalse(result.success());
        assertEquals("RUNTIME_GRAPH_CANCELLED", result.code());
        assertTrue(events.contains("started:n1"));
        assertTrue(events.contains("completed:n1") || events.contains("cancelled"));
        assertFalse(events.contains("started:n2"), "cancelled run must not start subsequent nodes");
    }

    @Test
    void cancelDuringLlmSyncChatDiscardsSuccessAndDoesNotEmitPublicDelta() {
        List<String> events = new CopyOnWriteArrayList<>();
        RuntimeGraphSpecExecutionCancellation cancellation = new RuntimeGraphSpecExecutionCancellation();
        RuntimeModelServiceClient cancellingModel = request -> {
            cancellation.cancel();
            return new ModelChatResult(200, "ok",
                    new ModelChatData("should-discard", "gpt-test", "openai", null, null, null, "stop"));
        };
        RuntimeGraphSpecExecutor cancellingExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), cancellingModel, capabilityClient,
                org.mockito.Mockito.mock(RuntimeControlCatalogClient.class), null, null, null);
        RuntimeGraphSpecExecutionEventSink sink = new RuntimeGraphSpecExecutionEventSink() {
            @Override
            public void onNodeDelta(String nodeId, String nodeType, String text, Map<String, Object> safePayload) {
                events.add("delta:" + text);
            }

            @Override
            public void onNodeFailed(String nodeId, String nodeType, String nodeName, Map<String, Object> safePayload) {
                events.add("failed");
            }

            @Override
            public void onExecutionCancelled(Map<String, Object> safePayload) {
                events.add("cancelled");
            }
        };

        RuntimeGraphSpecExecutionResult result = cancellingExecutor.execute("""
                {
                  "entryNodeId":"llm",
                  "exitNodeIds":["llm"],
                  "nodes":[{
                    "id":"llm","type":"LLM",
                    "config":{"modelInstanceId":"m1","messages":[{"role":"user","content":"{{input}}"}]}
                  }]
                }
                """, Map.of("message", "q"), sink, cancellation);

        assertEquals("RUNTIME_GRAPH_CANCELLED", result.code());
        assertTrue(events.contains("cancelled"));
        assertFalse(events.contains("failed"), "cancel must not map to node.failed");
        assertFalse(events.stream().anyMatch(e -> e.startsWith("delta:")),
                "cancelled LLM must not emit public delta");
    }

    @Test
    void llmRejectsUnsuccessfulResponsesEvenWhenTheyContainAnAnswer() {
        for (int code : List.of(0, 503)) {
            RuntimeModelServiceClient model = request -> new ModelChatResult(code, "unavailable",
                    new ModelChatData("must-not-be-published", "m", "p", null, null, null, "stop"));
            var graph = new RuntimeGraphSpecExecutor(
                    new ObjectMapper(), model, capabilityClient,
                    org.mockito.Mockito.mock(RuntimeControlCatalogClient.class), null, null, null);
            var result = graph.execute("""
                    {"entryNodeId":"llm","exitNodeIds":["llm"],"nodes":[
                      {"id":"llm","type":"LLM","config":{"modelInstanceId":"m1",
                        "messages":[{"role":"user","content":"{{input}}"}]}}]}
                    """, Map.of("message", "q"));
            assertEquals("RUNTIME_GRAPH_LLM_FAILED", result.code(), "code=" + code);
        }
    }

    @Test
    void realNodeExceptionStillFailsWhenNotCancelled() {
        RuntimeModelServiceClient exploding = request -> {
            throw new IllegalStateException("model down");
        };
        RuntimeGraphSpecExecutor failingExecutor = new RuntimeGraphSpecExecutor(
                new ObjectMapper(), exploding, capabilityClient,
                org.mockito.Mockito.mock(RuntimeControlCatalogClient.class), null, null, null);
        List<String> events = new CopyOnWriteArrayList<>();
        RuntimeGraphSpecExecutionEventSink sink = new RuntimeGraphSpecExecutionEventSink() {
            @Override
            public void onNodeFailed(String nodeId, String nodeType, String nodeName, Map<String, Object> safePayload) {
                events.add("failed:" + safePayload.get("code"));
            }

            @Override
            public void onExecutionCancelled(Map<String, Object> safePayload) {
                events.add("cancelled");
            }
        };

        RuntimeGraphSpecExecutionResult result = failingExecutor.execute("""
                {
                  "entryNodeId":"llm",
                  "exitNodeIds":["llm"],
                  "nodes":[{
                    "id":"llm","type":"LLM",
                    "config":{"modelInstanceId":"m1","messages":[{"role":"user","content":"{{input}}"}]}
                  }]
                }
                """, Map.of("message", "q"), sink, RuntimeGraphSpecExecutionCancellation.none());

        assertEquals("RUNTIME_GRAPH_LLM_FAILED", result.code());
        assertTrue(events.stream().anyMatch(e -> e.startsWith("failed:")));
        assertFalse(events.contains("cancelled"));
    }

    @Test
    void internalClassifierLlmDoesNotEmitPublicNodeDelta() {
        List<String> deltas = new CopyOnWriteArrayList<>();
        RuntimeGraphSpecExecutionEventSink sink = new RuntimeGraphSpecExecutionEventSink() {
            @Override
            public void onNodeDelta(String nodeId, String nodeType, String text, Map<String, Object> safePayload) {
                deltas.add(nodeId + ":" + text);
            }
        };
        var classifier = new CapturingModelClient("{\"route\":\"a\",\"confidence\":1.0}");
        var runtime = new RuntimeGraphSpecExecutor(new ObjectMapper(), classifier, capabilityClient,
                mock(RuntimeControlCatalogClient.class), null, null, null);
        RuntimeGraphSpecExecutionResult result = runtime.execute("""
                {
                  "entryNodeId":"cls",
                  "exitNodeIds":["ans"],
                  "nodes":[
                    {"id":"cls","type":"INTENT_CLASSIFIER","config":{
                      "strategy":"LLM","modelInstanceId":"m1",
                      "classes":[{"id":"a","label":"A"},{"id":"b","label":"B"}]
                    }},
                    {"id":"ans","type":"ANSWER","config":{"template":"route={{lastOutput}}"}}
                  ],
                  "edges":[{"from":"cls","to":"ans","condition":"route:a"},{"from":"cls","to":"ans","condition":"route:b"}]
                }
                """, Map.of("message", "hello"), sink, RuntimeGraphSpecExecutionCancellation.none());

        // INTENT_CLASSIFIER 不是 publicUserOutput LLM；不得公开内部 token/delta
        assertTrue(deltas.isEmpty(), "classifier must not emit public node delta, got " + deltas);
        assertTrue(result.success(), result.code());
        assertEquals(1, classifier.requests.size());
        assertEquals("ans", result.nodeId());
    }
}
