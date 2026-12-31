package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.client.capability.CapabilityResponses;
import com.enterprise.ai.agent.graph.AgentGraphNodeType;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Proves RuntimeGraphSpecExecutor.handledNodeTypes() matches real executeNode() dispatch branches.
 */
class RuntimeGraphSpecExecutorHandlerConformanceTest {

    private static final String UNSUPPORTED = "RUNTIME_GRAPH_NODE_UNSUPPORTED";

    private final RuntimeModelServiceClient modelClient = mock(RuntimeModelServiceClient.class);
    private final RuntimeCapabilityCatalogClient capabilityClient = mock(RuntimeCapabilityCatalogClient.class);
    private final RuntimeControlCatalogClient controlClient = mock(RuntimeControlCatalogClient.class);
    private final RuntimeGraphSpecExecutor executor =
            new RuntimeGraphSpecExecutor(new ObjectMapper(), modelClient, capabilityClient, controlClient, null, null, null);

    @Test
    void aSearchMethodReturnsItsAuthorizedRowsWithoutImplicitToolCalls() {
        String graph = """
                {"schemaVersion":2,"entryNodeId":"n","exitNodeIds":["n"],"edges":[],
                 "nodes":[{"id":"n","type":"TOOL","ref":{"qualifiedName":"inventory:search"}}]}
                """;
        var rows = java.util.List.of(Map.of("bizId", "A-14", "score", 0.9, "matchContent", "Projector"));
        when(capabilityClient.invokeTool(any(), any())).thenAnswer(CapabilityResponses.returning(rows));

        var result = executor.execute(graph, Map.of());

        assertEquals(true, result.success(), result::answer);
        assertEquals(true, result.metadata().get("confirmedBusinessData"));
        assertEquals(rows, result.metadata().get("structuredOutput"));
        verify(capabilityClient).invokeTool(any(), any());
    }

    @Test
    void aVoidToolProducesNoBusinessPayloadAndAMissingReceiptFails() {
        String graph = """
                {"schemaVersion":2,"entryNodeId":"n","exitNodeIds":["n"],"edges":[],
                 "nodes":[{"id":"n","type":"TOOL","ref":{"qualifiedName":"orders:ack"}}]}
                """;
        when(capabilityClient.invokeTool(any(), any()))
                .thenAnswer(CapabilityResponses.returning(null)).thenReturn(null);
        var empty = executor.execute(graph, Map.of());
        assertEquals(true, empty.success(), empty::answer);
        assertFalse(empty.metadata().containsKey("structuredOutput"));
        assertEquals(false, empty.metadata().get("confirmedBusinessData"));
        assertFalse(empty.answer().contains("invocationId"));
        assertFalse(executor.execute(graph, Map.of()).success());
    }

    @Test
    void everyHandledNodeTypeIsDispatchedByRealHandler() {
        when(modelClient.chat(any(ModelChatRequest.class))).thenReturn(new ModelChatResult(
                200, "ok", new ModelChatData("llm-answer", "gpt-test", "openai", null, null, null, "stop")));
        when(capabilityClient.invokeTool(any(), any())).thenAnswer(CapabilityResponses.returning("tool-ok"));

        Map<String, String> codes = new LinkedHashMap<>();
        for (String nodeType : new TreeSet<>(RuntimeGraphSpecExecutor.handledNodeTypes())) {
            RuntimeGraphSpecExecutionResult result = executor.execute(minimalGraph(nodeType), minimalContext(nodeType));
            codes.put(nodeType, result.code());
            assertNotEquals(UNSUPPORTED, result.code(),
                    () -> nodeType + " must not fall through to UNSUPPORTED, got " + result.code()
                            + " / " + result.answer());
        }

        assertEquals("RUNTIME_GRAPH_INTERACTION_WAITING", codes.get("INTERACTION"));
        assertEquals("RUNTIME_PAGE_ACTION_CONTEXT_REQUIRED", codes.get("PAGE_ACTION"));
        assertEquals("RUNTIME_KNOWLEDGE_CLIENT_UNAVAILABLE", codes.get("KNOWLEDGE_RETRIEVAL"));
        assertEquals("RUNTIME_HTTP_CLIENT_UNAVAILABLE", codes.get("HTTP_REQUEST"));
        assertNotEquals(UNSUPPORTED, codes.get("LLM"));
        assertNotEquals(UNSUPPORTED, codes.get("TOOL"));
        assertNotEquals(UNSUPPORTED, codes.get("VARIABLE_ASSIGN"));
        assertNotEquals(UNSUPPORTED, codes.get("TEMPLATE"));
        assertNotEquals(UNSUPPORTED, codes.get("VARIABLE_AGGREGATOR"));
        assertNotEquals(UNSUPPORTED, codes.get("LOOP"));
        assertEquals("RUNTIME_GRAPH_PARALLEL_BRANCH_COUNT_INVALID", codes.get("PARALLEL"));
        assertEquals("RUNTIME_GRAPH_CODE_OUTPUTS_REQUIRED", codes.get("CODE"));
        assertEquals("RUNTIME_GRAPH_LIST_SOURCE_REQUIRED", codes.get("LIST_OPERATOR"));
        assertEquals("RUNTIME_GRAPH_SUB_WORKFLOW_REQUIRED", codes.get("SUB_WORKFLOW"));
        assertEquals("RUNTIME_GRAPH_KNOWLEDGE_WRITE_KB_REQUIRED", codes.get("KNOWLEDGE_WRITE"));
        assertEquals("RUNTIME_GRAPH_INTERACTION_WAITING", codes.get("HUMAN_APPROVAL"));
        assertEquals("RUNTIME_MCP_CLIENT_UNAVAILABLE", codes.get("MCP_CALL"));
        assertNotEquals(UNSUPPORTED, codes.get("DOCUMENT_EXTRACT"));
        assertEquals("RUNTIME_GRAPH_SKILL_BINDING_REQUIRED", codes.get("SKILL"));
        assertEquals(26, codes.size());
    }

    @Test
    void unrecognizedProtocolTypeFailsAtCompilation() {
        var result = executor.execute("""
                {"entryNodeId":"n1","nodes":[{"id":"n1","type":"UNKNOWN_NODE"}],"exitNodeIds":["n1"]}
                """, Map.of("message", "x"));
        assertFalse(result.success());
        assertEquals("RUNTIME_GRAPH_NODE_TYPE_INVALID", result.code());
    }

    @Test
    void extractsAndAggregatesUsingPersistedFields() {
        var extraction = executor.execute(minimalGraph("PARAMETER_EXTRACT"), Map.of("input", "alice"));
        assertEquals(true, extraction.success(), extraction::answer);
        assertEquals(Map.of("owner", "alice"), extraction.metadata().get("structuredOutput"));
        var aggregation = executor.execute(minimalGraph("VARIABLE_AGGREGATOR"), Map.of("input", "alice"));
        assertEquals(true, aggregation.success(), aggregation::answer);
        assertEquals(Map.of("v", "alice"), aggregation.metadata().get("structuredOutput"));
    }

    @Test
    void handledSetEqualsKnownDispatchBranches() {
        assertEquals(Set.of(
                "USER_INPUT",
                "INTENT_CLASSIFIER",
                "IF_ELSE",
                "PARAMETER_EXTRACT",
                "ANSWER",
                "LLM",
                "TOOL",
                "PAGE_ACTION",
                "INTERACTION",
                "VARIABLE_ASSIGN",
                "TEMPLATE",
                "VARIABLE_AGGREGATOR",
                "KNOWLEDGE_RETRIEVAL",
                "HTTP_REQUEST",
                "LOOP",
                "PARALLEL",
                "SKILL",
                "CODE",
                "LIST_OPERATOR",
                "DOCUMENT_EXTRACT",
                "FILE_INPUT",
                "FILE_OUTPUT",
                "MCP_CALL",
                "SUB_WORKFLOW",
                "KNOWLEDGE_WRITE",
                "HUMAN_APPROVAL"), RuntimeGraphSpecExecutor.handledNodeTypes());
        assertEquals(Arrays.stream(AgentGraphNodeType.values()).count(), 26);
    }

    private Map<String, Object> minimalContext(String nodeType) {
        return switch (nodeType) {
            case "IF_ELSE" -> Map.of("params", Map.of("status", "PAID"));
            case "INTENT_CLASSIFIER" -> Map.of("message", "query orders");
            case "PARAMETER_EXTRACT" -> Map.of("message", "owner=alice");
            case "LOOP" -> Map.of("var", Map.of("items", java.util.List.of("a")));
            default -> Map.of("message", "hello");
        };
    }

    private String minimalGraph(String nodeType) {
        return switch (nodeType) {
            case "USER_INPUT" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"USER_INPUT"}],"exitNodeIds":["n1"]}
                    """;
            case "ANSWER" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"ANSWER","config":{"template":"ok {{ input }}"}}],"exitNodeIds":["n1"]}
                    """;
            case "LLM" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"LLM","config":{
                      "modelInstanceId":"model-1","messages":[{"role":"user","content":"{{ input }}"}]
                    }}],"exitNodeIds":["n1"]}
                    """;
            case "TOOL" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"TOOL","config":{}}],"exitNodeIds":["n1"]}
                    """;
            case "PAGE_ACTION" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"PAGE_ACTION","config":{
                      "projectCode":"demo","pageKey":"orders","actionKey":"open"
                    }}],"exitNodeIds":["n1"]}
                    """;
            case "INTERACTION" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"INTERACTION"}],"exitNodeIds":["n1"]}
                    """;
            case "INTENT_CLASSIFIER" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"INTENT_CLASSIFIER","config":{
                      "strategy":"KEYWORD",
                      "classes":[{"id":"search","keywords":["query"]}],
                      "defaultRoute":"else"
                    }}],"exitNodeIds":["n1"]}
                    """;
            case "IF_ELSE" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"IF_ELSE","config":{
                      "conditionGroups":[{"id":"paid","conditions":[
                        {"left":"params.status","operator":"equals","right":"PAID"}
                      ]}],
                      "defaultRoute":"else"
                    }}],"exitNodeIds":["n1"]}
                    """;
            case "PARAMETER_EXTRACT" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"PARAMETER_EXTRACT","config":{
                      "extractMode":"expression",
                      "fields":[{"name":"owner","source":"input"}]
                    }}],"exitNodeIds":["n1"]}
                    """;
            case "VARIABLE_ASSIGN" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"VARIABLE_ASSIGN","config":{
                      "assignments":{"demo":"input"}
                    }}],"exitNodeIds":["n1"]}
                    """;
            case "TEMPLATE" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"TEMPLATE","config":{
                      "template":"hi {{ input }}"
                    }}],"exitNodeIds":["n1"]}
                    """;
            case "VARIABLE_AGGREGATOR" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"VARIABLE_AGGREGATOR","config":{
                      "aggregateMode":"object",
                      "items":[{"name":"v","source":"input"}]
                    }}],"exitNodeIds":["n1"]}
                    """;
            case "KNOWLEDGE_RETRIEVAL" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"KNOWLEDGE_RETRIEVAL","config":{
                      "evidencePolicy":"OPTIONAL","knowledgeBaseCodes":["kb"],"query":"input"
                    }}],"exitNodeIds":["n1"]}
                    """;
            case "HTTP_REQUEST" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"HTTP_REQUEST","config":{
                      "method":"GET","url":"https://example.com"
                    }}],"exitNodeIds":["n1"]}
                    """;
            case "LOOP" -> """
                    {"entryNodeId":"n1","nodes":[
                      {"id":"n1","type":"LOOP","config":{
                        "collection":"var.items","itemAlias":"item","indexAlias":"index",
                        "outputAlias":"results","bodyOutput":"lastOutput","maxIterations":10,
                        "bodyEntry":"tpl","bodyExit":"tpl","bodyNodeIds":["tpl"]
                      }},
                      {"id":"tpl","type":"TEMPLATE","config":{"template":"{{ var.item }}"}}
                    ],"exitNodeIds":["n1"]}
                    """;
            case "PARALLEL" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"PARALLEL","config":{}}],"exitNodeIds":["n1"]}
                    """;
            case "SKILL", "CODE", "LIST_OPERATOR", "DOCUMENT_EXTRACT", "FILE_INPUT", "FILE_OUTPUT", "MCP_CALL",
                    "SUB_WORKFLOW", "KNOWLEDGE_WRITE", "HUMAN_APPROVAL" -> """
                    {"entryNodeId":"n1","nodes":[{"id":"n1","type":"%s","config":{}}],"exitNodeIds":["n1"]}
                    """.formatted(nodeType);
            default -> throw new IllegalArgumentException("unexpected handled type: " + nodeType);
        };
    }
}
