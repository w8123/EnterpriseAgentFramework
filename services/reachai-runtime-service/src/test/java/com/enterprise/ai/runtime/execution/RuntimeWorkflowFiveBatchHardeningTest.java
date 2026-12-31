package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.trace.RuntimeToolCallLogMapper;
import com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter;
import com.enterprise.ai.runtime.trace.RuntimeTraceRootService;
import com.enterprise.ai.runtime.trace.RuntimeTraceSpanMapper;
import com.enterprise.ai.runtime.trace.RuntimeTraceSpanTerminationService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDebugService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDocumentCanonicalizer;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationResult;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * Regression suite covering defects discovered during live end-to-end testing of all five workflow batches.
 */
class RuntimeWorkflowFiveBatchHardeningTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
            objectMapper,
            mock(RuntimeModelServiceClient.class),
            mock(RuntimeCapabilityCatalogClient.class),
            mock(RuntimeControlCatalogClient.class), null, null, null);
    private final RuntimeWorkflowReleaseValidationService validator =
            new RuntimeWorkflowReleaseValidationService(mock(RuntimeControlCatalogClient.class), objectMapper,
                new com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry(),
                org.mockito.Mockito.mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService.class));
    private final RuntimeWorkflowDebugService debugService = new RuntimeWorkflowDebugService(
            mock(RuntimeWorkflowDefinitionService.class),
            executor,
            mock(RuntimeRunLifecycleService.class),
            new RuntimeTraceEvidenceWriter(mock(RuntimeTraceSpanMapper.class), mock(RuntimeToolCallLogMapper.class)),
            objectMapper,
            new RuntimeWorkflowDocumentCanonicalizer(objectMapper),
            new RuntimeTraceRootService(mock(RuntimeTraceSpanMapper.class), objectMapper),
            mock(RuntimeTraceSpanTerminationService.class));

    @Test
    void mustacheSingleTokenPreservesArrayAndObjectTypesInCodeAndCondition() {
        String graph = """
                {
                  "schemaVersion":2,
                  "entryNodeId":"check",
                  "exitNodeIds":["ok","fail"],
                  "nodes":[
                    {"id":"check","type":"IF_ELSE","config":{
                      "conditionGroups":[{"id":"is_arr","logic":"AND","conditions":[
                        {"left":"{{ var.nums }}","operator":"is_list"},
                        {"left":"{{ var.emptyList }}","operator":"empty"},
                        {"left":"var.limit","operator":"equals","right":"env.targetLimit"}
                      ]}],
                      "defaultRoute":"else"
                    }},
                    {"id":"calc","type":"CODE","config":{
                      "language":"javascript",
                      "inputs":{"nums":"{{ var.nums }}"},
                      "code":"const main = (inputs) => { console.log('len', inputs.nums.length); const pad = String(inputs.nums.length).padStart(2, '0'); return { isArr: Array.isArray(inputs.nums), sum: inputs.nums.reduce((a, b) => a + b, 0), pad }; }"
                    }},
                    {"id":"ok","type":"ANSWER","config":{"template":"{{ nodeOutput.calc.isArr }}|{{ nodeOutput.calc.sum }}|{{ nodeOutput.calc.pad }}"}},
                    {"id":"fail","type":"ANSWER","config":{"template":"failed"}}
                  ],
                  "env":{"targetLimit":5},
                  "edges":[
                    {"from":"check","to":"calc","condition":"route:is_arr"},
                    {"from":"check","to":"fail","condition":"else"},
                    {"from":"calc","to":"ok","condition":"always"}
                  ]
                }
                """;
        RuntimeGraphSpecExecutionResult result = executor.execute(graph,
                Map.of("var", Map.of("nums", List.of(10, 20, 30), "emptyList", List.of(), "limit", 5)),
                WorkflowExecutionIdentity.untrustedDebug());
        assertTrue(result.success(), result::answer);
        assertEquals("true|60|03", result.answer());

        RuntimeWorkflowDefinitionEntity wf = entity(graph);
        RuntimeWorkflowReleaseValidationResult report = validator.validate(wf);
        assertFalse(report.errors().stream().anyMatch(e -> "GRAPH_CODE_MAIN_MISSING".equals(e.code())),
                () -> report.errors().toString());
        assertFalse(report.errors().stream().anyMatch(e -> "GRAPH_CODE_LANGUAGE_INVALID".equals(e.code())),
                () -> report.errors().toString());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"'x'.repeat(200000)", "'x'.padStart(200000, 'y')"})
    void codeSandboxStillBlocksOversizedRepeatAndPadStart(String operation) {
        String graph = """
                {"schemaVersion":2,"entryNodeId":"c","exitNodeIds":["c"],
                 "nodes":[{"id":"c","type":"CODE","config":{"language":"javascript",
                   "code":"function main() { return { s: %s }; }"}}],
                 "edges":[]}
                """.formatted(operation);
        RuntimeGraphSpecExecutionResult result = executor.execute(graph, Map.of(),
                WorkflowExecutionIdentity.untrustedDebug());
        assertFalse(result.success());
        assertEquals("RUNTIME_GRAPH_CODE_FAILED", result.code());
    }

    @Test
    void loopSupportsMustacheCollectionJsonArrayStringErrorEdgeAndNoWhileLeak() {
        // 1. FOREACH with {{ params.groups }} + LIST_OPERATOR filter inside LOOP (no item.* shadowing)
        String foreachGraph = """
                {
                  "schemaVersion":2,
                  "entryNodeId":"loop",
                  "exitNodeIds":["ans"],
                  "nodes":[
                    {"id":"loop","type":"LOOP","config":{
                      "mode":"FOREACH","collection":"{{ params.groups }}","itemAlias":"item","indexAlias":"index",
                      "outputAlias":"filtered","bodyOutput":"{{ nodeOutput.lo.count }}","maxIterations":10,
                      "bodyEntry":"lo","bodyExit":"lo","bodyNodeIds":["lo"]
                    }},
                    {"id":"lo","type":"LIST_OPERATOR","config":{
                      "source":"var.item.rows",
                      "operations":[{"type":"filter","logic":"AND","conditions":[{"left":"item.active","operator":"equals","right":"true"}]}]
                    }},
                    {"id":"ans","type":"ANSWER","config":{"template":"{{ var.filtered }}"}}
                  ],
                  "edges":[{"from":"loop","to":"ans","condition":"always"}]
                }
                """;
        List<Map<String, Object>> groups = List.of(
                Map.of("active", false, "rows", List.of(Map.of("active", true), Map.of("active", false))),
                Map.of("active", true, "rows", List.of(Map.of("active", false))));
        RuntimeGraphSpecExecutionResult res1 = executor.execute(foreachGraph,
                Map.of("params", Map.of("groups", groups)), WorkflowExecutionIdentity.untrustedDebug());
        assertTrue(res1.success(), res1::answer);
        assertEquals("[1,0]", res1.answer());

        // 2. FOREACH with JSON array string collection + error edge inside loop body
        String errorEdgeLoop = """
                {
                  "schemaVersion":2,
                  "entryNodeId":"loop",
                  "exitNodeIds":["ans"],
                  "nodes":[
                    {"id":"loop","type":"LOOP","config":{
                      "mode":"FOREACH","collection":"var.jsonArr","itemAlias":"item","indexAlias":"index",
                      "outputAlias":"out","bodyOutput":"lastOutput","maxIterations":10,
                      "bodyEntry":"c1","bodyExit":"done","bodyNodeIds":["c1","ok","fb","done"]
                    }},
                    {"id":"c1","type":"CODE","config":{"language":"javascript",
                      "inputs":{"x":"var.item"},
                      "code":"function main(inputs) { if (inputs.x === 'bad') throw new Error('boom'); return { v: inputs.x }; }"}},
                    {"id":"ok","type":"TEMPLATE","config":{"template":"OK:{{ nodeOutput.c1.v }}"}},
                    {"id":"fb","type":"TEMPLATE","config":{"template":"RECOVERED:{{ var.item }}"}},
                    {"id":"done","type":"TEMPLATE","config":{"template":"{{ lastOutput }}"}},
                    {"id":"ans","type":"ANSWER","config":{"template":"{{ var.out }}"}}
                  ],
                  "edges":[
                    {"from":"c1","to":"ok","condition":"always"},
                    {"from":"c1","to":"fb","condition":"error"},
                    {"from":"ok","to":"done","condition":"always"},
                    {"from":"fb","to":"done","condition":"always"},
                    {"from":"loop","to":"ans","condition":"always"}
                  ]
                }
                """;
        RuntimeGraphSpecExecutionResult res2 = executor.execute(errorEdgeLoop,
                Map.of("var", Map.of("jsonArr", "[\"good\",\"bad\"]")), WorkflowExecutionIdentity.untrustedDebug());
        assertTrue(res2.success(), res2::answer);
        assertEquals("[\"OK:good\",\"RECOVERED:bad\"]", res2.answer());

        // 3. WHILE loop must not leak indexAlias to outer var namespace, and emits loop body traces
        String whileGraph = """
                {
                  "schemaVersion":2,
                  "entryNodeId":"loop",
                  "exitNodeIds":["ans"],
                  "nodes":[
                    {"id":"loop","type":"LOOP","config":{
                      "mode":"WHILE","indexAlias":"round","outputAlias":"tries","maxIterations":5,
                      "loopVariables":[{"name":"count","value":0}],
                      "breakConditions":[{"left":"var.count","operator":"gte","right":"2"}],
                      "bodyEntry":"inc","bodyExit":"inc","bodyNodeIds":["inc"]
                    }},
                    {"id":"inc","type":"VARIABLE_ASSIGN","config":{"assignments":{"count":"{{ var.round }}"}}},
                    {"id":"ans","type":"ANSWER","config":{"template":"{{ var.count }}|{{ var.round }}"}}
                  ],
                  "edges":[{"from":"loop","to":"ans","condition":"always"}]
                }
                """;
        RuntimeGraphSpecExecutionResult res3 = executor.execute(whileGraph, Map.of(),
                WorkflowExecutionIdentity.untrustedDebug());
        assertTrue(res3.success(), res3::answer);
        assertEquals("2|", res3.answer());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> traces = (List<Map<String, Object>>) res3.metadata().get("workflowNodeTraces");
        assertTrue(traces.stream().anyMatch(t -> "inc".equals(t.get("nodeId"))), traces::toString);
    }

    @Test
    void listOperatorSortDescKeepsNullsLast() {
        String graph = """
                {"schemaVersion":2,"entryNodeId":"lo","exitNodeIds":["ans"],
                 "nodes":[
                   {"id":"lo","type":"LIST_OPERATOR","config":{"source":"var.rows","operations":[
                     {"type":"sort","field":"score","order":"desc"},
                     {"type":"pluck","field":"name"}
                   ]}},
                   {"id":"ans","type":"ANSWER","config":{"template":"{{ nodeOutput.lo.items }}"}}],
                 "edges":[{"from":"lo","to":"ans","condition":"always"}]}
                """;
        Map<String, Object> nullScore = new LinkedHashMap<>();
        nullScore.put("name", "B");
        nullScore.put("score", null);
        List<Map<String, Object>> rows = List.of(
                Map.of("name", "A", "score", 10),
                nullScore,
                Map.of("name", "C", "score", 30));
        RuntimeGraphSpecExecutionResult res = executor.execute(graph, Map.of("var", Map.of("rows", rows)),
                WorkflowExecutionIdentity.untrustedDebug());
        assertTrue(res.success(), res::answer);
        assertEquals("[\"C\",\"A\",\"B\"]", res.answer());
    }

    @Test
    void variableAggregatorSupportsFirstNonEmptyMode() {
        String graph = """
                {"schemaVersion":2,"entryNodeId":"agg","exitNodeIds":["ans"],
                 "nodes":[
                   {"id":"agg","type":"VARIABLE_AGGREGATOR","config":{
                     "aggregateMode":"first_non_empty",
                     "items":[
                       {"name":"a","source":"var.emptyText"},
                       {"name":"b","source":"var.emptyList"},
                       {"name":"c","source":"var.chosen"},
                       {"name":"d","source":"var.later"}
                     ]}},
                   {"id":"ans","type":"ANSWER","config":{"template":"{{ nodeOutput.agg }}"}}],
                 "edges":[{"from":"agg","to":"ans","condition":"always"}]}
                """;
        RuntimeGraphSpecExecutionResult res = executor.execute(graph,
                Map.of("var", Map.of("emptyText", "  ", "emptyList", List.of(), "chosen", "picked!", "later", "ignored")),
                WorkflowExecutionIdentity.untrustedDebug());
        assertTrue(res.success(), res::answer);
        assertEquals("picked!", res.answer());

        RuntimeWorkflowReleaseValidationResult report = validator.validate(entity(graph));
        assertTrue(report.valid(), () -> report.errors().toString());
    }

    @Test
    void humanApprovalValidationEnforcesAssigneesAndTimeout() {
        String graph = """
                {"schemaVersion":2,"entryNodeId":"ap","exitNodeIds":["yes","no"],
                 "nodes":[
                   {"id":"ap","type":"HUMAN_APPROVAL","config":{
                     "title":"Approve","prompt":"Confirm?","approverMode":"ASSIGNED",
                     "approverUsers":[],"approverRoles":[],"timeoutSeconds":5
                   }},
                   {"id":"yes","type":"ANSWER","config":{"template":"yes"}},
                   {"id":"no","type":"ANSWER","config":{"template":"no"}}],
                 "edges":[
                   {"from":"ap","to":"yes","condition":"route:approved"},
                   {"from":"ap","to":"no","condition":"route:rejected"}]}
                """;
        RuntimeWorkflowReleaseValidationResult report = validator.validate(entity(graph));
        assertFalse(report.valid());
        assertTrue(report.errors().stream().anyMatch(e -> "GRAPH_APPROVAL_ASSIGNEE_REQUIRED".equals(e.code())),
                () -> report.errors().toString());
        assertTrue(report.errors().stream().anyMatch(e -> "GRAPH_APPROVAL_TIMEOUT_INVALID".equals(e.code())),
                () -> report.errors().toString());
    }

    @Test
    void debugNodeReturnsExecutedOutputStateAndHandlesNullStateValues() {
        String graph = """
                {"schemaVersion":2,"entryNodeId":"c","exitNodeIds":["c"],
                 "nodes":[{"id":"c","type":"CODE","config":{
                   "language":"javascript","outputAlias":"calc",
                   "inputs":{"x":"var.x"},
                   "code":"function main(inputs) { console.log('hi'); return { doubled: Number(inputs.x || 0) * 2 }; }"
                 }}],
                 "edges":[]}
                """;
        Map<String, Object> stateWithNull = new LinkedHashMap<>();
        stateWithNull.put("var", Map.of("x", 21));
        stateWithNull.put("optionalNull", null);
        RuntimeWorkflowDebugService.NodeDebugResult result = debugService.debugNode(
                new RuntimeWorkflowDebugService.NodeDebugRequest(null, "demo", "demo", "GENERAL", "demo",
                        "GRAPH_SPEC", null, graph, null, "c", "hello", stateWithNull));
        assertTrue(result.success(), () -> result.errorCode() + ": " + result.errorMessage());
        assertNull(result.inputState().get("optionalNull"));
        assertNotNull(result.outputState().get("nodeOutput"));
        @SuppressWarnings("unchecked")
        Map<String, Object> nodeOutputs = (Map<String, Object>) result.outputState().get("nodeOutput");
        assertEquals(Map.of("doubled", 42), nodeOutputs.get("c"));
        assertEquals(List.of("hi"), result.outputState().get("nodeLogs"));
    }

    private static RuntimeWorkflowDefinitionEntity entity(String graphSpecJson) {
        RuntimeWorkflowDefinitionEntity wf = new RuntimeWorkflowDefinitionEntity();
        wf.setId("wf-hardening");
        wf.setKeySlug("wf-hardening");
        wf.setName("Hardening Test");
        wf.setProjectCode("demo");
        wf.setGraphSpecJson(graphSpecJson);
        return wf;
    }
}
