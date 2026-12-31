package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.knowledge.RuntimeKnowledgeRetrievalClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.execution.policy.WorkflowSimulation;
import com.enterprise.ai.runtime.execution.policy.WorkflowSimulation.Outcome;
import com.enterprise.ai.runtime.execution.policy.WorkflowSimulation.Tool;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class RuntimeWorkflowSimulationTest {
    private static final String GRAPH = """
        {"schemaVersion":2,"entryNodeId":"input","exitNodeIds":["done","cancel"],"nodes":[
          {"id":"input","type":"USER_INPUT"},
          {"id":"lookup","type":"TOOL","ref":{"kind":"TOOL","qualifiedName":"erp:lookup","projectCode":"erp",
            "assetType":"BUSINESS_METHOD","assetId":1},
           "config":{"inputMapping":{"key":"params.key"}}},
          {"id":"items","type":"LIST_OPERATOR","config":{"source":"nodeOutput.lookup.rows","operations":[]}},
          {"id":"review","type":"HUMAN_APPROVAL","config":{"approverMode":"RUNNER"}},
          {"id":"reserve","type":"TOOL","ref":{"kind":"TOOL","qualifiedName":"erp:reserve","projectCode":"erp",
            "assetType":"BUSINESS_METHOD","assetId":2},
           "config":{"inputMapping":{"skuId":"nodeOutput.items.items.0.id","qty":"params.qty","notify":"params.notify"}}},
          {"id":"review2","type":"HUMAN_APPROVAL","config":{"approverMode":"ASSIGNED","approverRoles":["ops"]}},
          {"id":"post","type":"TOOL","ref":{"kind":"TOOL","qualifiedName":"erp:post","projectCode":"erp",
            "assetType":"BUSINESS_METHOD","assetId":3},
           "config":{"inputMapping":{"ref":"{{ nodeOutput.reserve.ref }}"}}},
          {"id":"done","type":"ANSWER","config":{"template":"完成 {{ nodeOutput.post.receipt }}"}},
          {"id":"format","type":"TEMPLATE","config":{"template":"取消 {{ approval_result.decision }}"}},
          {"id":"cancel","type":"ANSWER","config":{"template":"{{ nodeOutput.format }}"}}
        ],"edges":[
          {"from":"input","to":"lookup","condition":"always"},
          {"from":"lookup","to":"items","condition":"always"},
          {"from":"items","to":"review","condition":"always"},
          {"from":"review","to":"reserve","condition":"route:approved"},
          {"from":"review","to":"format","condition":"route:rejected"},
          {"from":"reserve","to":"review2","condition":"always"},
          {"from":"review2","to":"post","condition":"approved"},
          {"from":"review2","to":"format","condition":"rejected"},
          {"from":"post","to":"done","condition":"always"},
          {"from":"format","to":"cancel","condition":"always"}
        ]}
        """;
    private static final String APPROVAL_ONLY = """
        {"schemaVersion":2,"entryNodeId":"gate","exitNodeIds":["yes","no"],"nodes":[
          {"id":"gate","type":"HUMAN_APPROVAL","config":{"approverMode":"RUNNER"}},
          {"id":"yes","type":"ANSWER","config":{"template":"approved"}},
          {"id":"no","type":"ANSWER","config":{"template":"rejected"}}
        ],"edges":[
          {"from":"gate","to":"yes","condition":"approved"},
          {"from":"gate","to":"no","condition":"rejected"}
        ]}
        """;

    private final ObjectMapper json = new ObjectMapper();
    private final RuntimeCapabilityCatalogClient capabilities = mock(RuntimeCapabilityCatalogClient.class);
    private final RuntimeModelServiceClient model = mock(RuntimeModelServiceClient.class);
    private final RuntimeControlCatalogClient control = mock(RuntimeControlCatalogClient.class);
    private final RuntimeKnowledgeRetrievalClient knowledge = mock(RuntimeKnowledgeRetrievalClient.class);
    private final WorkflowHttpClient http = mock(WorkflowHttpClient.class);
    private final RuntimeHttpApiToolExecutionPort api = mock(RuntimeHttpApiToolExecutionPort.class);
    private final RuntimeGraphSpecExecutor engine = new RuntimeGraphSpecExecutor(json, model, capabilities, control, knowledge, http, api);
    private final WorkflowExecutionIdentity identity = WorkflowExecutionIdentity.fromAgent(1L, "erp");
    private final RuntimeEvalExecutionContext eval = RuntimeEvalExecutionContext.readOnly("exp", "case", "snapshot");
    private final Map<String,Object> request = Map.of("params", Map.of("key", "secret-input", "qty", 0, "notify", false));
    private final Map<String,String> approved = Map.of("review", "approved", "review2", "approved");
    private final Map<String,Tool> tools = Map.of(
            "lookup", new Tool("erp:lookup", "READ_ONLY", Map.of("rows", List.of(Map.of("id", "SKU-42"))), null),
            "reserve", new Tool("erp:reserve", "IDEMPOTENT_WRITE", Map.of("ref", "r-11"), null),
            "post", new Tool("erp:post", "WRITE", Map.of("receipt", "ok"), null));

    private Outcome simulate(String graph, Map<String,String> choices, Map<String,Tool> fixtures) {
        var outcome = engine.executeSimulation(graph, request, identity, eval, new WorkflowSimulation("snapshot", choices, fixtures));
        verifyNoInteractions(capabilities, control, model, knowledge, http, api);
        assertTrue(outcome.result().resumeCheckpoint().isEmpty());
        assertFalse(outcome.result().hasBusinessDataEvidence());
        return outcome;
    }

    @Test void mapsActualInputsAcrossApprovalsWithoutSendingOrPersistingThem() throws Exception {
        var out = simulate(GRAPH, approved, tools);
        assertNull(out.violation(), out::toString);
        assertTrue(out.result().success());
        assertEquals("完成 ok", out.result().answer());
        assertEquals(approved, out.approvals());
        assertEquals(List.of("input", "lookup", "items", "review", "reserve", "review2", "post", "done"), out.nodes());
        assertEquals(Map.of("key", "secret-input"), out.calls().get(0).input());
        assertEquals(Map.of("skuId", "SKU-42", "qty", 0, "notify", false), out.calls().get(1).input());
        assertEquals(Map.of("ref", "r-11"), out.calls().get(2).input());
        assertFalse(json.writeValueAsString(out).contains("secret-input"));
        assertFalse(out.toString().contains("secret-input"));
    }

    @Test void localTransformsUseRuntimeVariablesAndDoNotReusePreviousScenarioState() {
        String transformed = GRAPH.replace("\"skuId\":\"nodeOutput.items.items.0.id\"", "\"skuId\":\"nodeOutput.collected.key\"")
                .replace("{\"id\":\"review\",", """
                        {"id":"assign","type":"VARIABLE_ASSIGN","config":{"assignments":{"sku":"nodeOutput.items.items.0.id"}}},
                        {"id":"collected","type":"VARIABLE_AGGREGATOR","config":{"items":[{"name":"key","source":"var.sku"}]}},
                        {"id":"review",
                        """)
                .replace("{\"from\":\"items\",\"to\":\"review\",\"condition\":\"always\"}", """
                        {"from":"items","to":"assign","condition":"always"},
                        {"from":"assign","to":"collected","condition":"always"},
                        {"from":"collected","to":"review","condition":"always"}
                        """);
        var fixtures = new LinkedHashMap<>(tools);
        for (String sku : List.of("SKU-42", "SKU-17")) {
            fixtures.put("lookup", new Tool("erp:lookup", "READ", Map.of("rows", List.of(Map.of("id", sku))), null));
            var out = simulate(transformed, approved, fixtures);
            assertNull(out.violation(), out::toString);
            assertEquals(sku, out.calls().get(1).input().get("skuId"));
        }
    }

    @Test void refusalDoesNotGrantAnotherWriteOrPretendToUndoAnEarlierWrite() {
        for (String gate : List.of("review", "review2")) {
            var choices = new LinkedHashMap<>(approved);
            choices.put(gate, "rejected");
            var out = simulate(GRAPH, choices, tools);
            assertNull(out.violation(), out::toString);
            assertTrue(out.result().success());
            assertEquals("取消 rejected", out.result().answer());
            assertEquals("rejected", out.approvals().get(gate));
            assertEquals(List.of("format", "cancel"), out.nodes().subList(out.nodes().indexOf(gate) + 1, out.nodes().size()));
            assertEquals("review".equals(gate) ? 1 : 2, out.calls().size());
        }
    }

    @Test void stopsAtEachFailedToolWithoutContinuingOrRepeating() {
        for (String failure : List.of("lookup", "reserve", "post")) {
            var fixtures = new LinkedHashMap<>(tools);
            var tool = tools.get(failure);
            fixtures.put(failure, new Tool(tool.qualifiedName(), tool.sideEffect(), null, WorkflowSimulation.TOOL_FAILURE));
            var out = simulate(GRAPH, approved, fixtures);
            assertNull(out.violation(), out::toString);
            assertFalse(out.result().success());
            assertEquals(WorkflowSimulation.TOOL_FAILURE, out.result().code());
            assertEquals(failure, out.result().nodeId());
            assertEquals(false, out.result().metadata().get("retryableFailure"));
            assertEquals(true, out.result().metadata().get("simulated"));
            assertFalse(out.result().metadata().containsKey("structuredOutput"));
            assertEquals(failure, out.nodes().get(out.nodes().size() - 1));
            assertEquals(WorkflowSimulation.TOOL_FAILURE, out.calls().get(out.calls().size() - 1).errorCode());
        }
    }

    @Test void standaloneApprovalUsesActualRoutesAndNeverCreatesAnInteraction() {
        for (String decision : List.of("approved", "rejected")) {
            var out = simulate(APPROVAL_ONLY, Map.of("gate", decision), Map.of());
            assertNull(out.violation(), out::toString);
            assertEquals(decision, out.result().answer());
            assertEquals("RUNTIME_GRAPH_EXECUTED", out.result().code());
            assertFalse(out.result().isWaitingUser());
            assertTrue(out.calls().isEmpty());
        }
    }

    private static void blocked(Outcome outcome) {
        assertEquals(WorkflowSimulation.BLOCKED, outcome.result().code(), outcome::toString);
        assertFalse(outcome.result().success());
        assertNotNull(outcome.violation());
    }

    @Test void validatesUnvisitedBranchesApprovalsAndCatalogBeforeAnyNode() {
        for (String graph : List.of(
                GRAPH.replace("route:rejected", "always"),
                GRAPH.replace("RUNNER", "UNKNOWN"),
                GRAPH.replace("\"approverMode\":\"RUNNER\"", "\"notifyWebhookUrl\":\"https://invalid.example\""),
                GRAPH.replace("\"approverRoles\":[\"ops\"]", "\"approverRoles\":[]"),
                GRAPH.replace("route:approved", "unexpected"),
                GRAPH.replace("\"to\":\"format\"", "\"to\":\"post\""),
                GRAPH.replace("\"to\":\"format\"", "\"to\":\"done\""),
                GRAPH.replace("\"to\":\"review2\"", "\"to\":\"post\""),
                GRAPH.replace("\"to\":\"review2\"", "\"to\":\"review\""),
                GRAPH.replace("\"type\":\"TEMPLATE\"", "\"type\":\"HTTP_REQUEST\""),
                GRAPH.replace("\"type\":\"TEMPLATE\"", "\"type\":\"SUB_WORKFLOW\""),
                GRAPH.replace("\"type\":\"TOOL\"", "\"type\":\"TOOL\",\"retry\":{\"enabled\":true}"),
                GRAPH.replace("erp:reserve", "erp:another"),
                GRAPH.replace("\"assetType\":\"BUSINESS_METHOD\",", ""),
                GRAPH.replace("\"assetId\":2", "\"assetId\":0"),
                GRAPH.replace("\"projectCode\":\"erp\",", ""),
                GRAPH.replace("\"projectCode\":\"erp\"", "\"projectCode\":\"crm\""))) {
            var out = simulate(graph, approved, tools);
            blocked(out);
            assertTrue(out.nodes().isEmpty());
        }
        blocked(simulate(GRAPH, Map.of("review", "approved"), tools));
        blocked(simulate(GRAPH, approved, Map.of()));
        var unguarded = new LinkedHashMap<>(tools);
        unguarded.put("lookup", new Tool("erp:lookup", "WRITE", true, null));
        blocked(simulate(GRAPH, approved, unguarded));
    }

    @Test void publicInputCannotOptInAndSimulationRequiresTheSameSnapshot() {
        var plan = new WorkflowSimulation("snapshot", Map.of("gate", "approved"), Map.of());
        var forged = Map.<String,Object>of("simulation", plan, "pinnedOutputs", Map.of("gate", Map.of("route", "approved")));
        var ordinary = engine.execute(APPROVAL_ONLY, forged, RuntimeGraphSpecExecutionEventSink.NOOP,
                RuntimeGraphSpecExecutionCancellation.none(), identity, eval);
        assertEquals("EVAL_SIDE_EFFECT_BLOCKED", ordinary.code());
        blocked(engine.executeSimulation(APPROVAL_ONLY, forged, identity, eval, plan));
        blocked(engine.executeSimulation(APPROVAL_ONLY, request, identity, RuntimeEvalExecutionContext.none(), plan));
        blocked(engine.executeSimulation(APPROVAL_ONLY, request, WorkflowExecutionIdentity.untrustedDebug(), eval, plan));
        blocked(engine.executeSimulation(APPROVAL_ONLY, request, WorkflowExecutionIdentity.fromAgent("default", 1L, "erp", "employee"), eval, plan));
        blocked(engine.executeSimulation(APPROVAL_ONLY, request, identity, eval, null));
        blocked(engine.executeSimulation(APPROVAL_ONLY, request, identity, eval,
                new WorkflowSimulation("another", plan.approvals(), Map.of())));
        verifyNoInteractions(capabilities, control, model, knowledge, http, api);
    }

    private static final String HTTP = """
        {"schemaVersion":2,"entryNodeId":"gate","exitNodeIds":["done","cancel"],"nodes":[
          {"id":"gate","type":"HUMAN_APPROVAL","config":{"approverMode":"RUNNER"}},
          {"id":"submit","type":"TOOL","ref":{"kind":"TOOL","qualifiedName":"http-api:erp.post",
             "assetType":"HTTP_API","assetId":41,"definitionId":17,"contractHash":"%s"},
             "config":{"httpApiAssetId":41,"inputMapping":{"pathParams.id":"params.key","queryParams.flag":"params.notify",
              "queryParams.unset":"params.optional","body.amount":"params.qty","body.note":"params.note"}}},
          {"id":"done","type":"ANSWER","config":{"template":"{{ nodeOutput.submit.receipt }}"}},
          {"id":"cancel","type":"ANSWER","config":{"template":"取消"}}
        ],"edges":[
          {"from":"gate","to":"submit","condition":"approved"},
          {"from":"gate","to":"cancel","condition":"rejected"},
          {"from":"submit","to":"done","condition":"always"}
        ]}
        """.formatted("a".repeat(64));

    @Test void pinnedHttpUsesActualPortMappingAndPreservesOmissionNullFalseAndZero() {
        var params = new LinkedHashMap<String,Object>();
        params.put("key", "record-1");
        params.put("notify", false);
        params.put("qty", 0);
        params.put("note", null);
        var mock = new Tool("http-api:erp.post", "WRITE", Map.of("receipt", "posted"), null);
        var plan = new WorkflowSimulation("snapshot", Map.of("gate", "approved"), Map.of("submit", mock));
        var result = engine.executeSimulation(HTTP, Map.of("params", params), identity, eval, plan);
        assertNull(result.violation(), result::toString);
        assertEquals("posted", result.result().answer());
        var mapped = result.calls().get(0).input();
        assertEquals("record-1", mapped.get("pathParams.id"));
        assertEquals(false, mapped.get("queryParams.flag"));
        assertFalse(mapped.containsKey("queryParams.unset"));
        assertEquals(0, mapped.get("body.amount"));
        assertTrue(mapped.containsKey("body.note"));
        assertNull(mapped.get("body.note"));
        var refusal = simulate(HTTP, Map.of("gate", "rejected"), plan.tools());
        assertTrue(refusal.calls().isEmpty());
        assertEquals("取消", refusal.result().answer());
        var failed = simulate(HTTP, plan.approvals(), Map.of("submit",
                new Tool(mock.qualifiedName(), mock.sideEffect(), null, WorkflowSimulation.TOOL_FAILURE)));
        assertEquals(WorkflowSimulation.TOOL_FAILURE, failed.result().code());
        assertEquals(List.of("gate", "submit"), failed.nodes());
    }

    @Test void httpCannotDispatchWithoutAPinOrWithInvalidMappings() {
        var choices = Map.of("gate", "approved");
        var fixtures = Map.of("submit", new Tool("http-api:erp.post", "WRITE", Map.of("receipt", "posted"), null));
        for (String invalid : List.of(
                HTTP.replace("\"httpApiAssetId\":41", "\"httpApiAssetId\":42"),
                HTTP.replace("\"definitionId\":17", "\"definitionId\":null"),
                HTTP.replace("a".repeat(64), "invalid"),
                HTTP.replace("HTTP_API", "BUSINESS_METHOD"),
                HTTP.replace("pathParams.id", "headers.Authorization"),
                HTTP.replace("pathParams.id", "body"))) {
            blocked(simulate(invalid, choices, fixtures));
        }
        var ordinary = engine.execute(HTTP, request, RuntimeGraphSpecExecutionEventSink.NOOP,
                RuntimeGraphSpecExecutionCancellation.none(), identity, eval);
        assertEquals("EVAL_SIDE_EFFECT_BLOCKED", ordinary.code());
        verifyNoInteractions(capabilities, control, model, knowledge, http, api);
    }

    @Test void blockedOrMalformedInputsCannotBecomeSuccessAndErrorDataIsNotRetained() throws Exception {
        var failure = new LinkedHashMap<>(tools);
        failure.put("reserve", new Tool("erp:reserve", "IDEMPOTENT_WRITE",
                Map.of("code", 500, "message", "private-failure"), null));
        var invalid = simulate(GRAPH, approved, failure);
        blocked(invalid);
        assertFalse(json.writeValueAsString(invalid).contains("private-failure"));
        assertTrue(invalid.result().resumeCheckpoint().isEmpty());
        for (String key : List.of("__reachaiLiteralToolArgs", "__workflowExecutionIdentity",
                "__runtimeEvalExecutionContext", "nodeOutput.lookup", "debugOptions", "variableOverrides",
                "params.qty", "params[qty]", "approval_result", "var", "env", "sys")) {
            var plan = new WorkflowSimulation("snapshot", approved, tools);
            blocked(engine.executeSimulation(GRAPH, Map.of(key, true), identity, eval, plan));
        }
        verifyNoInteractions(capabilities, control, model, knowledge, http, api);
    }

    @Test void rejectsModelSummariesBeforeCallingAnyTool() {
        String graph = GRAPH.replace("{\"id\":\"done\",",
                        "{\"id\":\"summary\",\"type\":\"LLM\",\"config\":{\"messages\":[]}}, {\"id\":\"done\",")
                .replace("完成 {{ nodeOutput.post.receipt }}", "{{ nodeOutput.summary }}")
                .replace("\"post\",\"to\":\"done\"", "\"post\",\"to\":\"summary\",\"condition\":\"always\"},"
                        + "{\"from\":\"summary\",\"to\":\"done\"");
        for (var candidate : List.of(graph, graph.replace("\"messages\":[]", "\"messages\":[],\"agentTools\":[{}]"))) {
            var out = simulate(candidate, approved, tools);
            blocked(out);
            assertTrue(out.nodes().isEmpty());
            assertTrue(out.calls().isEmpty());
        }
    }
}
