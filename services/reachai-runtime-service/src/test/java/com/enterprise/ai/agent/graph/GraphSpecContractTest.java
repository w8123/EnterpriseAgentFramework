package com.enterprise.ai.agent.graph;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GraphSpecContractTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void parameterModeIsMandatoryAndScopedToParameterNodes() {
        var type = AgentGraphNodeType.PARAMETER_EXTRACT;
        assertEquals("extractMode", GraphSpec.Node.unsupportedConfigField(type, null));
        assertEquals("extractMode", GraphSpec.Node.unsupportedConfigField(type, java.util.Map.of()));
        assertEquals("extractMode", GraphSpec.Node.unsupportedConfigField(type, java.util.Map.of("instruction", "extract")));
        for (String mode : List.of("llm", "expression")) {
            org.junit.jupiter.api.Assertions.assertNull(GraphSpec.Node.unsupportedConfigField(type,
                    java.util.Map.of("extractMode", mode)));
        }
        org.junit.jupiter.api.Assertions.assertNull(GraphSpec.Node.unsupportedConfigField(
                AgentGraphNodeType.LIST_OPERATOR, java.util.Map.of("source", "input")));
        assertEquals("items.expression", GraphSpec.Node.unsupportedConfigField(AgentGraphNodeType.VARIABLE_AGGREGATOR,
                java.util.Map.of("items", List.of(java.util.Map.of("source", "x", "expression", "y")))));
        assertEquals("conditionGroups.conditions.variable", GraphSpec.Node.unsupportedConfigField(AgentGraphNodeType.IF_ELSE,
                java.util.Map.of("conditionGroups", List.of(java.util.Map.of("conditions",
                        List.of(java.util.Map.of("left", "x", "variable", "y")))))));
    }

    @Test
    void retiredConfigurationMustBeConvertedBeforePublishing() throws Exception {
        var graph = objectMapper.readValue("""
                {"nodes":[
                  {"id":"loop","type":"LOOP","config":{"loopConfig":{"collection":"x"}}},
                  {"id":"fork","type":"PARALLEL","config":{"parallelConfig":{"maxConcurrency":2}}},
                  {"id":"kb","type":"KNOWLEDGE_RETRIEVAL","config":{"knowledgeConfig":{"evidencePolicy":"REQUIRED"}}},
                  {"id":"current","type":"KNOWLEDGE_RETRIEVAL","config":{"evidencePolicy":"REQUIRED"}},
                  {"id":"llm","type":"LLM","config":{"publicUserOutput":true}}
                ]}
                """, GraphSpec.class);
        assertEquals("loopConfig", graph.getNodes().get(0).unsupportedConfigField());
        assertEquals("parallelConfig", graph.getNodes().get(1).unsupportedConfigField());
        assertEquals("knowledgeConfig", graph.getNodes().get(2).unsupportedConfigField());
        assertEquals(GraphSpecSop.FIXED, GraphSpecSop.requirement(graph.getNodes().get(3)));
        assertEquals(GraphSpecSop.FIXED, GraphSpecSop.requirement(graph.getNodes().get(4)));
    }

    @Test
    void serializesRuntimeSemanticsWithoutWorkflowIdentityOrCanvasLayout() throws Exception {
        GraphSpec graphSpec = GraphSpec.builder()
                .node(GraphSpec.Node.builder()
                        .id("answer")
                        .type("ANSWER")
                        .build())
                .edge(GraphSpec.Edge.builder()
                        .id("answer-to-next")
                        .from("answer")
                        .to("next")
                        .build())
                .entryNodeId("answer")
                .exitNodeIds(List.of("answer"))
                .build();

        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(graphSpec));

        assertEquals(2, json.path("schemaVersion").asInt());
        assertEquals("answer", json.path("entryNodeId").asText());
        assertEquals(List.of("answer"), objectMapper.convertValue(
                json.path("exitNodeIds"),
                objectMapper.getTypeFactory().constructCollectionType(List.class, String.class)));
        assertFalse(json.has("entry"));
        assertFalse(json.has("finish"));
        assertFalse(json.has("code"));
        assertFalse(json.has("name"));
        assertFalse(json.has("mode"));
        assertFalse(json.has("runtimeHint"));
        assertFalse(json.has("layout"));
        assertFalse(json.path("nodes").get(0).has("layout"));
        assertFalse(json.path("edges").get(0).has("layout"));
    }

    @Test
    void readsCanonicalGraphSpecFields() throws Exception {
        GraphSpec graphSpec = objectMapper.readValue("""
                {
                  "schemaVersion": 2,
                  "entryNodeId": "answer",
                  "exitNodeIds": ["answer"],
                  "nodes": [
                    {"id": "answer", "type": "ANSWER"}
                  ],
                  "edges": []
                }
                """, GraphSpec.class);

        assertEquals("answer", graphSpec.getEntryNodeId());
        assertEquals(List.of("answer"), graphSpec.getExitNodeIds());

        JsonNode rewritten = objectMapper.readTree(objectMapper.writeValueAsString(graphSpec));
        assertTrue(rewritten.has("entryNodeId"));
        assertTrue(rewritten.has("exitNodeIds"));
        assertFalse(rewritten.has("entry"));
        assertFalse(rewritten.has("finish"));
        assertTrue(rewritten.has("schemaVersion"));
    }

    @Test
    void rejectsUnknownGraphSpecFields() {
        assertThrows(Exception.class, () -> objectMapper.readValue("""
                {"schemaVersion":2,"entryNodeId":"answer","exitNodeIds":["answer"],
                 "nodes":[{"id":"answer","type":"ANSWER","layout":{"x":1}}],"edges":[]}
                """, GraphSpec.class));
    }
}
