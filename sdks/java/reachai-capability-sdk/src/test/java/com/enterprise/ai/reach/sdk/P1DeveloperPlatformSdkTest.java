package com.enterprise.ai.reach.sdk;

import com.enterprise.ai.reach.sdk.agent.ReachAgent;
import com.enterprise.ai.reach.sdk.client.ReachAiClient;
import com.enterprise.ai.reach.sdk.client.ReachAiClientConfig;
import com.enterprise.ai.reach.sdk.client.ReachAiResources;
import com.enterprise.ai.reach.sdk.client.ReachWorkflowClient;
import com.enterprise.ai.reach.sdk.eval.ReachEvalRunner;
import com.enterprise.ai.reach.sdk.graph.ReachAgentGraph;
import com.enterprise.ai.reach.sdk.graph.ReachGraph;
import com.enterprise.ai.reach.sdk.graph.ReachGraphSpec;
import com.enterprise.ai.reach.sdk.trace.ReachTracer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class P1DeveloperPlatformSdkTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void agentDependenciesAreOptionalImmutableAndSeparateFromGrants() {
        var builder = ReachAgent.define("buy").instructions("Purchase").model("primary");
        JsonNode unbound = json.valueToTree(builder.build());
        assertFalse(unbound.has("businessDiscovery"));
        assertFalse(unbound.has("marketTools"));
        var revision = "a".repeat(64);
        var agent = builder.linkedProject(8, "erp", "CAPABILITY:erp.inventory")
                .requestWrite(8, "erp", "HTTP_API", "http-api:erp:create")
                .marketTool(11, 2, 3, revision).build();
        JsonNode config = json.valueToTree(agent);
        assertEquals(2, config.at("/businessDiscovery/sourceVersion").asInt());
        assertEquals("false", config.at("/businessDiscovery/ownerEnabled").asText());
        assertEquals("CUSTOM", config.at("/businessDiscovery/systems/0/scope/mode").asText());
        assertEquals("READ", config.at("/businessDiscovery/systems/0/scope/follow").asText());
        assertEquals("CAPABILITY:erp.inventory", config.at("/businessDiscovery/systems/0/scope/include/0").asText());
        assertEquals("HTTP_API", config.at("/businessDiscovery/writeRequests/0/sourceKind").asText());
        assertEquals(revision, config.at("/marketTools/0/sourceRevision").asText());
        assertThrows(IllegalArgumentException.class, () -> builder.linkedProject(8, "erp"));
        assertThrows(IllegalArgumentException.class, () -> builder.linkedProject(9, "fin", "PAGE:admin"));
        assertThrows(IllegalArgumentException.class, () -> builder.requestWrite(8, "erp", "HTTP_API", "http-api:erp:create"));
        assertThrows(IllegalArgumentException.class, () -> builder.requestWrite(8, "erp", "PAGE", "admin"));
        assertThrows(IllegalArgumentException.class, () -> builder.marketTool(11, 3, 4, revision));
        assertThrows(IllegalArgumentException.class, () -> builder.marketTool(12, 3, 4, "stale"));
        assertThrows(UnsupportedOperationException.class, () -> agent.getMarketTools().get(0).clear());
        var newer = builder.ownerProject("orders").linkedProject(9, "fin").build();
        assertEquals(Boolean.TRUE, newer.getBusinessDiscovery().get("ownerEnabled"));
        assertEquals(config, json.valueToTree(agent));
    }

    @Test
    void graphAndAgentBuildersEmitP1ContractFields() {
        ReachAgentGraph graph = ReachGraph.workflow("p1-dsl-flow")
                .stateReducer("messages", "add_messages")
                .stateReducer("total", "sum")
                .dynamicParallel("fan", "params.items", "item", "idx", 16, 4, "join")
                .variableAssign("worker").assign("total", "1")
                .subWorkflow("child", "wf_child", 2L).subWorkflowAllowPause(true)
                .answer("join", "done")
                .edge("fan", "worker")
                .edge("worker", "join")
                .cyclicEdge("join", "worker", "route:retry", 3)
                .edge("join", "child")
                .exit("child")
                .build();

        ReachGraphSpec spec = graph.getGraphSpec();
        assertNotNull(spec.getStateSchema());
        @SuppressWarnings("unchecked")
        Map<String, Object> reducers = (Map<String, Object>) spec.getStateSchema().get("reducers");
        assertEquals("add_messages", reducers.get("messages"));
        assertEquals("sum", reducers.get("total"));

        ReachGraphSpec.Node fan = spec.getNodes().get(0);
        assertEquals("DYNAMIC_MAP", fan.getConfig().get("mode"));
        assertEquals("params.items", fan.getConfig().get("itemsExpression"));
        assertEquals(Integer.valueOf(16), fan.getConfig().get("maxItems"));

        ReachGraphSpec.Node child = spec.getNodes().get(2);
        assertEquals(Boolean.TRUE, child.getConfig().get("allowPause"));

        ReachGraphSpec.Edge loopEdge = spec.getEdges().get(2);
        assertEquals(Boolean.TRUE, loopEdge.getAllowLoop());
        assertEquals(Integer.valueOf(3), loopEdge.getMaxTraversals());

        ReachAgent specialist = ReachAgent.define("refund_specialist")
                .instructions("Handle refunds")
                .model("primary_llm")
                .build();
        ReachAgent triage = ReachAgent.define("triage_agent")
                .instructions("Route tickets")
                .model("primary_llm")
                .handoff(specialist)
                .contextPromptTemplate("User={{ userId }}")
                .allowToolsForRole("support", "order_query")
                .denyTools("wipe_db")
                .redactPii("PHONE", "EMAIL")
                .outputBlockedKeywords("INTERNAL_SECRET")
                .beforeModelCapability("orders.guard.before")
                .afterModelCapability("orders.guard.after")
                .build();

        assertEquals(Collections.singletonList("refund_specialist"), triage.getHandoffAgents());
        assertEquals("User={{ userId }}", triage.getMiddleware().get("contextPromptTemplate"));
        assertEquals("orders.guard.before", triage.getMiddleware().get("beforeModelCapability"));
    }

    @Test
    void workflowClientResourcesEvalRunnerAndTracerCoverP1Endpoints() throws Exception {
        ReachAiClientConfig cfg = ReachAiClientConfig.builder()
                .endpoint("https://reach.example.com")
                .projectCode("orders")
                .appKey("ak_1")
                .appSecret("sk_1")
                .build();
        final List<String> seenRequests = new ArrayList<String>();

        ReachWorkflowClient workflows = new ReachWorkflowClient(
                () -> cfg,
                (method, url, headers, body) -> {
                    String bodyStr = body == null ? "" : new String(body, StandardCharsets.UTF_8);
                    seenRequests.add(method + " " + url + " " + bodyStr);
                    if (url.endsWith("/checkpoints")) {
                        return "{\"code\":200,\"data\":{\"items\":[{\"checkpointId\":\"cp_1\",\"stepIndex\":1,\"nodeId\":\"n1\",\"phase\":\"AFTER\",\"nextNodeId\":\"n2\",\"variables\":{\"x\":1}}]}}";
                    }
                    if (url.endsWith("/checkpoints/cp_1")) {
                        return "{\"code\":200,\"data\":{\"checkpointId\":\"cp_1\",\"stepIndex\":1,\"nodeId\":\"n1\",\"phase\":\"AFTER\",\"nextNodeId\":\"n2\",\"variables\":{\"x\":1},\"params\":{\"orderId\":\"o1\"},\"conversationVariables\":{\"turn\":2},\"nodeOutputs\":{\"n1\":{\"ok\":true}}}}";
                    }
                    if (url.endsWith("/state")) {
                        return "{\"code\":200,\"data\":{\"checkpoint\":{\"checkpointId\":\"cp_2\",\"stepIndex\":2,\"nodeId\":\"n1\",\"phase\":\"PATCH\"},\"forkedExecution\":{\"executionId\":\"exec_fork\",\"status\":\"COMPLETED\",\"success\":true,\"answer\":\"patched\"}}}";
                    }
                    if (url.endsWith("/recover")) {
                        return "{\"code\":200,\"data\":{\"executionId\":\"exec_1\",\"status\":\"COMPLETED\",\"success\":true,\"answer\":\"recovered\"}}";
                    }
                    if (url.endsWith("/feedback") && "POST".equals(method)) {
                        return "{\"code\":200,\"data\":{\"feedbackId\":\"fb_1\",\"executionId\":\"exec_1\",\"key\":\"ci_eval\",\"score\":1.0,\"value\":\"PASS\"}}";
                    }
                    if (url.endsWith("/feedback") && "GET".equals(method)) {
                        return "{\"code\":200,\"data\":{\"items\":[{\"feedbackId\":\"fb_1\",\"executionId\":\"exec_1\",\"key\":\"ci_eval\",\"score\":1.0}]}}";
                    }
                    if (url.endsWith("/spans")) {
                        assertFalse(bodyStr.contains("\"durationMs\""));
                        assertFalse(bodyStr.contains("\"error\":"));
                        assertTrue(bodyStr.contains("\"exception.message\":\"boom\""));
                        return "{\"code\":200,\"data\":{\"accepted\":2}}";
                    }
                    return "{\"code\":200,\"data\":{\"executionId\":\"exec_1\",\"status\":\"WAITING_INPUT\",\"waiting\":true,\"nodeId\":\"n2\"}}";
                },
                null);

        ReachAiResources resources = new ReachAiResources(
                () -> cfg,
                (url, headers, body) -> {
                    String bodyStr = new String(body, StandardCharsets.UTF_8);
                    seenRequests.add("POST " + url + " " + bodyStr);
                    if (url.endsWith("/prompts/get")) {
                        return "{\"code\":200,\"data\":{\"promptKey\":\"order_reply\",\"version\":2,\"resolvedLabel\":\"production\",\"modelAlias\":\"primary_llm\",\"systemTemplate\":\"Sys\",\"userTemplate\":\"Hi {{name}}\",\"contentDigest\":\"dig_1\"}}";
                    }
                    if (url.endsWith("/prompts/render")) {
                        if (bodyStr.contains("\"multi\"")) {
                            return "{\"code\":200,\"data\":{\"promptKey\":\"order_reply\",\"version\":3,\"resolvedLabel\":\"canary\",\"contentDigest\":\"dig_2\",\"systemPrompt\":\"Sys\",\"userPrompt\":\"Fallback\",\"messages\":[{\"role\":\"system\",\"content\":\"Sys\"},{\"role\":\"user\",\"content\":\"Turn 1\"},{\"role\":\"assistant\",\"content\":\"Ack\"},{\"role\":\"user\",\"content\":\"Hi Multi\"}],\"resolvedVariables\":{\"name\":\"Multi\"}}}";
                        }
                        return "{\"code\":200,\"data\":{\"promptKey\":\"order_reply\",\"version\":2,\"resolvedLabel\":\"production\",\"modelAlias\":\"primary_llm\",\"systemPrompt\":\"Sys\",\"userPrompt\":\"Hi Alice\",\"contentDigest\":\"dig_3\",\"messages\":[{\"role\":\"system\",\"content\":\"Sys\"},{\"role\":\"user\",\"content\":\"Hi Alice\"}]}}";
                    }
                    if (url.endsWith("/model/chat")) {
                        return "{\"code\":200,\"data\":{\"content\":\"ok\",\"model\":\"backup-model\"}}";
                    }
                    if (url.endsWith("/model/embed")) {
                        return "{\"code\":200,\"data\":{\"model\":\"emb\",\"provider\":\"p\",\"dimension\":2,\"embeddings\":[[0.1,0.2]]}}";
                    }
                    return "{\"code\":200,\"data\":{\"results\":[{\"index\":0,\"score\":0.9,\"document\":\"doc\"}]}}";
                });

        ReachAiClient client = new ReachAiClient(() -> cfg, resources, workflows);

        ReachWorkflowClient.WorkflowExecutionResult bpRun = client.runWorkflow("wf1",
                Collections.<String, Object>singletonMap("k", "v"),
                ReachWorkflowClient.RunOptions.defaults().interruptBefore("n2").interruptAfter("n1"));
        assertTrue(bpRun.isWaiting());
        assertTrue(seenRequests.get(0).contains("\"interruptBefore\":[\"n2\"]"));

        List<ReachWorkflowClient.CheckpointSummary> cps = client.workflows().listCheckpoints("exec_1");
        assertEquals(1, cps.size());
        assertEquals("cp_1", cps.get(0).getCheckpointId());
        ReachWorkflowClient.CheckpointDetail cpDetail = client.workflows().getCheckpoint("exec_1", "cp_1");
        assertEquals("cp_1", cpDetail.getCheckpointId());
        assertEquals(Integer.valueOf(1), cpDetail.getVariables().get("x"));
        assertEquals("o1", cpDetail.getParams().get("orderId"));

        ReachWorkflowClient.StateUpdateResult patched = client.workflows().updateState("exec_1",
                ReachWorkflowClient.StateUpdateOptions.create()
                        .checkpointId("cp_1")
                        .values(Collections.<String, Object>singletonMap("x", Integer.valueOf(99)))
                        .forkAndRun(true));
        assertEquals("cp_2", patched.getCheckpoint().getCheckpointId());
        assertEquals("exec_fork", patched.getForkedExecution().getExecutionId());

        assertEquals("recovered", client.workflows().recover("exec_1",
                ReachWorkflowClient.RecoverOptions.create().checkpointId("cp_1")).getAnswer());

        ReachAiResources.RenderedPrompt rendered = client.renderPrompt("order_reply",
                Collections.<String, Object>singletonMap("name", "Alice"), null, "production");
        assertEquals(2, rendered.toChatMessages().size());
        assertEquals("Hi Alice", rendered.toChatMessages().get(1).getContent());
        assertEquals(Integer.valueOf(2), rendered.getVersion());
        assertEquals("dig_3", rendered.getContentDigest());

        ReachAiResources.RenderedPrompt multiRendered = client.renderPrompt("order_reply",
                Collections.<String, Object>singletonMap("mode", "multi"), null, "canary");
        assertEquals(4, multiRendered.toChatMessages().size());
        assertEquals("assistant", multiRendered.toChatMessages().get(2).getRole());
        assertEquals("Hi Multi", multiRendered.toChatMessages().get(3).getContent());
        assertEquals("canary", multiRendered.getResolvedLabel());

        ReachAiResources.PromptTemplateView tplView = client.getPrompt("order_reply", null, "production");
        assertEquals(Integer.valueOf(2), tplView.getVersion());
        assertEquals("production", tplView.getResolvedLabel());
        assertEquals("Sys", tplView.getSystemTemplate());
        assertEquals("Hi {{name}}", tplView.getUserTemplate());
        assertEquals("dig_1", tplView.getContentDigest());

        client.chat("primary_llm", rendered.toChatMessages(),
                ReachAiResources.ChatOptions.defaults().fallbackAliases("backup_llm"));
        client.embed("emb_primary", Collections.singletonList("hello"), Collections.singletonList("emb_backup"));
        client.rerank("rr_primary", "q", Collections.singletonList("doc"), Integer.valueOf(1),
                Collections.singletonList("rr_backup"));

        boolean sawFallbackChat = false;
        for (String req : seenRequests) {
            if (req.contains("/model/chat") && req.contains("\"fallbackAliases\":[\"backup_llm\"]")) {
                sawFallbackChat = true;
            }
        }
        assertTrue(sawFallbackChat);

        // EvalRunner + automatic feedback reporting
        List<ReachEvalRunner.EvalCase<String>> cases = Collections.singletonList(
                ReachEvalRunner.EvalCase.of("c1", Collections.<String, Object>singletonMap("q", "hi"), "hello world"));
        ReachEvalRunner.SuiteReport<String> report = ReachEvalRunner.evaluateAndReport(
                cases,
                c -> new ReachEvalRunner.EvalOutcome<String>("hello world", Arrays.asList("n1", "n2"), "exec_1", null),
                Arrays.asList(
                        ReachEvalRunner.<String>exactMatch(),
                        ReachEvalRunner.<String>visitedNodes("n1", "n2"),
                        ReachEvalRunner.<String>didNotVisit("bad_node"),
                        ReachEvalRunner.<String>stepCountAtMost(5)),
                client,
                "ci_eval");
        report.assertPassRateAtLeast(1.0);
        List<ReachWorkflowClient.FeedbackRecord> feedbacks = client.workflows().listFeedback("exec_1");
        assertEquals(1, feedbacks.size());
        assertEquals("fb_1", feedbacks.get(0).getFeedbackId());

        // ReachTracer nested spans + error attribute + flush
        ReachTracer tracer = new ReachTracer();
        String traced = tracer.trace("outer", Collections.<String, Object>singletonMap("k", "v"), () ->
                tracer.trace("inner", null, () -> "done"));
        assertEquals("done", traced);
        try {
            tracer.trace("failing", null, () -> {
                throw new IllegalStateException("boom");
            });
        } catch (IllegalStateException expected) {
            assertEquals("boom", expected.getMessage());
        }
        List<Map<String, Object>> snap = tracer.snapshotSpans();
        assertEquals(3, snap.size());
        assertNotNull(snap.get(0).get("startTimeEpochMs"));
        assertNotNull(snap.get(0).get("endTimeEpochMs"));
        @SuppressWarnings("unchecked")
        Map<String, Object> errAttrs = (Map<String, Object>) snap.get(2).get("attributes");
        assertEquals("boom", errAttrs.get("exception.message"));
        assertFalse(snap.get(2).containsKey("error"));
        assertFalse(snap.get(2).containsKey("durationMs"));
        tracer.flushToExecution(client.workflows(), "exec_1");
        assertTrue(tracer.snapshotSpans().isEmpty());
        assertFalse(seenRequests.isEmpty());
    }
}
