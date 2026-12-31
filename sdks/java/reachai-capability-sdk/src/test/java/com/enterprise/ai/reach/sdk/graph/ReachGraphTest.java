package com.enterprise.ai.reach.sdk.graph;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReachGraphTest {

    @Test
    void buildsSharedWorkflowContractWithTypedArguments() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode expected = mapper.readTree(
                new java.io.File("../../../scripts/fixtures/workflow-contract.json"));
        Map<String, Object> arguments = new java.util.LinkedHashMap<>();
        arguments.put("id", 42);
        arguments.put("active", false);
        arguments.put("info", Collections.singletonMap("flag", true));
        arguments.put("values", java.util.Arrays.asList(1, 2));
        ReachAgentGraph graph = ReachGraph.workflow("policy").revision(3)
                .entry("kb").exit("lookup", "stop")
                .retrieve("kb", "faq", "params.query")
                .llm("llm").systemPrompt("one").userPrompt("question")
                .modelParam("temperature", 0.2).modelParam("topP", 0.8).modelParam("maxTokens", 128)
                .humanApproval("review", "Review", "Accept?").timeoutSeconds(125).onTimeout("route_timeout")
                .tool("lookup").qualifiedName("demo:lookup").config("inputMapping", arguments)
                .answer("stop", "stop")
                .routeEdge("kb", "evidence", "llm")
                .routeEdge("kb", "no_evidence", "stop")
                .edge("llm", "review")
                .routeEdge("review", "approved", "lookup")
                .routeEdge("review", "rejected", "stop")
                .routeEdge("review", "timeout", "stop")
                .build();

        assertEquals(expected.path("code").asText(), graph.getCode());
        assertEquals(expected.path("name").asText(), graph.getName());
        assertEquals(expected.path("executionEngine").asText(), graph.getExecutionEngine());
        assertEquals(expected.path("sourceRevision").asLong(), graph.getSourceRevision().longValue());
        assertEquals(expected.path("graphSpec"), mapper.readTree(ReachGraphSerializer.toJson(graph.getGraphSpec())));
    }

    @Test
    void buildsWorkflowGraphSpecForCentralRuntime() {
        ReachAgentGraph graph = ReachGraph.workflow("contract-review").revision(2L)
                .name("合同审查助手")
                .description("审查合同风险")
                .modelInstanceId("default-qwen")
                .llm("classify")
                .nodeName("识别审查类型")
                .systemPrompt("判断用户需要审查合同风险、抽取条款还是生成意见")
                .outputAlias("intent")
                .tool("queryContract")
                .nodeName("查询合同")
                .qualifiedName("contract.query")
                .input("contractNo", ReachVars.params("contractNo"))
                .outputAlias("contract")
                .answer("final", ReachVars.expr(ReachVars.varPath("contract")))
                .nodeName("最终回答")
                .edge(ReachGraph.START, "classify")
                .edge("classify", "queryContract")
                .edge("queryContract", "final")
                .edge("final", ReachGraph.END)
                .build();

        assertEquals("contract-review", graph.getCode());
        assertEquals(2L, graph.getSourceRevision());
        assertEquals("GRAPH_SPEC", graph.getExecutionEngine());
        assertEquals("default-qwen", graph.getModelInstanceId());

        ReachGraphSpec spec = graph.getGraphSpec();
        assertEquals(2, spec.getSchemaVersion());
        assertEquals("classify", spec.getEntryNodeId());
        assertEquals("final", spec.getExitNodeIds().get(0));
        assertEquals(3, spec.getNodes().size());
        assertEquals(2, spec.getEdges().size());

        ReachGraphSpec.Node llm = spec.getNodes().get(0);
        assertEquals("LLM", llm.getType());
        assertFalse(llm.getConfig().containsKey("systemPrompt"));
        assertEquals(1, ((List<?>) llm.getConfig().get("messages")).size());
        assertEquals("default-qwen", llm.getConfig().get("modelInstanceId"));
        assertEquals("intent", llm.getConfig().get("outputAlias"));

        ReachGraphSpec.Node capability = spec.getNodes().get(1);
        assertEquals("TOOL", capability.getType());
        assertEquals("contract.query", capability.getRef().getQualifiedName());
        assertFalse(capability.getConfig().containsKey("qualifiedName"));
        Map<?, ?> inputMapping = (Map<?, ?>) capability.getConfig().get("inputMapping");
        assertEquals("params.contractNo", inputMapping.get("contractNo"));
        assertEquals("{{ var.contract }}", spec.getNodes().get(2).getConfig().get("template"));
        assertFalse(spec.getNodes().get(2).getConfig().containsKey("inputExpression"));
    }

    @Test
    void emitsInteractionDefaultAndDistinctPageMapping() {
        List<ReachGraphSpec.Node> nodes = ReachGraph.workflow("page").interaction("input", null, null)
                .pageAction("page", "fill").routePattern("/new")
                .config("inputMapping", Collections.singletonMap("id", "params.id")).build().getGraphSpec().getNodes();
        assertEquals("COLLECT_INPUT", nodes.get(0).getConfig().get("interactionType"));
        assertEquals(Collections.singletonMap("id", "params.id"), nodes.get(1).getConfig().get("inputMapping"));
        assertFalse(nodes.get(1).getConfig().containsKey("args"));
    }

    @Test
    void graphObjectsDoNotExposeLocalRuntimeExecutionApi() {
        assertNoMethodNamed(ReachAgentGraph.class, "run");
        assertNoMethodNamed(ReachAgentGraph.class, "execute");
        assertNoMethodNamed(ReachGraphSpec.class, "run");
        assertNoMethodNamed(ReachGraphSpec.class, "execute");
    }

    @Test
    void serializesGraphSpecUsingPlatformContractNames() throws Exception {
        ReachAgentGraph graph = ReachGraph.workflow("contract-review").revision(2L)
                .name("合同审查助手")
                .modelInstanceId("default-qwen")
                .llm("classify")
                .systemPrompt("识别用户意图")
                .outputAlias("intent")
                .answer("final", ReachVars.expr(ReachVars.varPath("intent")))
                .edge(ReachGraph.START, "classify")
                .edge("classify", "final")
                .edge("final", ReachGraph.END)
                .build();

        String json = ReachGraphSerializer.toJson(graph.getGraphSpec());
        Map<String, Object> parsed = new ObjectMapper().readValue(json, new TypeReference<Map<String, Object>>() {
        });

        assertEquals(2, parsed.get("schemaVersion"));
        assertEquals("classify", parsed.get("entryNodeId"));
        assertEquals(Collections.singletonList("final"), parsed.get("exitNodeIds"));
        assertTrue(parsed.containsKey("nodes"));
        assertTrue(parsed.containsKey("edges"));
        assertFalse(parsed.containsKey("canvasJson"));

        List<?> edges = (List<?>) parsed.get("edges");
        Map<?, ?> firstEdge = (Map<?, ?>) edges.get(0);
        assertTrue(firstEdge.containsKey("from"));
        assertTrue(firstEdge.containsKey("to"));
    }

    private static void assertNoMethodNamed(Class<?> type, String methodName) {
        for (Method method : type.getMethods()) {
            assertFalse(methodName.equals(method.getName()), type.getName() + " exposes local runtime method " + methodName);
        }
        assertNotNull(type);
    }
}
