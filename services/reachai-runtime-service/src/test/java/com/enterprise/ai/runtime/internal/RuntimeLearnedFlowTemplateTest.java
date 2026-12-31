package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationResult;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.ArrayList;
import java.util.Collections;
import com.enterprise.ai.runtime.internal.RuntimeLearnedFlowService.CapabilityStep;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

class RuntimeLearnedFlowTemplateTest {

    private static final String PARAMETERS = """
            [{"name":"customerId","type":"number","description":"客户编号","required":true},
             {"name":"no","type":"string","description":"销售单编号"}]
            """;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private GraphSpec graph() {
        Map<String, Object> definition = new LinkedHashMap<>();
        definition.put("name", "yudao_erp_erpSaleOrderPage");
        definition.put("projectCode", "yudao-erp");
        definition.put("sideEffect", "READ_ONLY");
        definition.put("parametersJson", PARAMETERS);
        definition.put("title", "查询销售订单");
        return new LearnedFlowTemplate(objectMapper).build(List.of(
                RuntimeLearnedFlowService.step("yudao-erp:erpSaleOrderPage", definition)), "model-1");
    }

    @Test
    void templatePassesReleaseValidation() throws Exception {
        RuntimeWorkflowDefinitionEntity workflow = new RuntimeWorkflowDefinitionEntity();
        workflow.setId("wf-flow");
        workflow.setProjectCode("yudao-erp");
        workflow.setKeySlug(RuntimeLearnedFlowService.chainKeySlug("yudao-erp", List.of("yudao-erp:erpSaleOrderPage")));
        workflow.setName("直达流程");
        workflow.setWorkflowKind("GENERAL");
        workflow.setExecutionEngine("GRAPH_SPEC");
        workflow.setGraphSpecJson(objectMapper.writeValueAsString(graph()));

        RuntimeWorkflowReleaseValidationResult result = new RuntimeWorkflowReleaseValidationService(
                mock(RuntimeControlCatalogClient.class), objectMapper,
                new com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry(),
                org.mockito.Mockito.mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService.class)).validate(workflow);

        assertTrue(result.valid(), () -> String.valueOf(result.errors()));
        assertTrue(workflow.getKeySlug().startsWith("flow-chain-yudao-erp-"));
        assertFalse(workflow.getKeySlug().equals(RuntimeLearnedFlowService.chainKeySlug(
                "owner", List.of("yudao-erp:erpSaleOrderPage"))));
        assertThrows(IllegalArgumentException.class, () -> RuntimeLearnedFlowService.chainKeySlug(" ", List.of("erp:a")));
    }

    @Test
    void chainIdentityIncludesTheCompleteProjectAndUnambiguousOrderedReferences() {
        var project = "x".repeat(125);
        var refs = List.of("erp:a|b","erp:c");
        var slug = RuntimeLearnedFlowService.chainKeySlug(project, refs);
        assertTrue(slug.length() <= 128);
        assertFalse(slug.equals(RuntimeLearnedFlowService.chainKeySlug(project + "b", refs)));
        assertFalse(slug.equals(RuntimeLearnedFlowService.chainKeySlug(project, List.of("erp:a","b|erp:c"))));
        assertFalse(slug.equals(RuntimeLearnedFlowService.chainKeySlug(project, List.of("erp:c","erp:a|b"))));
    }

    @Test
    void preservesRequiredScalarParametersAndDeclaresDirectAnswer() throws Exception {
        JsonNode graph = objectMapper.readTree(objectMapper.writeValueAsString(graph()));
        JsonNode properties = graph.path("inputSchema").path("properties");
        assertTrue(properties.has("question"));
        assertTrue(properties.has("customerId"));
        assertTrue(properties.has("no"));
        assertEquals(List.of("question", "customerId"), objectMapper.convertValue(graph.at("/inputSchema/required"), List.class));
        assertTrue(graph.at("/nodes/0/config/fields/1/required").asBoolean());
        assertTrue(graph.at("/nodes/0/config/fields/1/name").isTextual());
        assertTrue(graph.at("/nodes/0/config/fields/1/key").isMissingNode());
        assertEquals("system", graph.at("/nodes/2/config/messages/0/role").asText());
        JsonNode nodes = graph.path("nodes");
        assertEquals("params.customerId", nodes.get(1).path("config").path("inputMapping").path("customerId").asText());
        assertEquals("yudao-erp:erpSaleOrderPage", nodes.get(1).path("ref").path("qualifiedName").asText());
        assertTrue(nodes.get(3).path("config").path("directAnswer").asBoolean());
    }

    private final RuntimeLearnedFlowService service =
            new RuntimeLearnedFlowService(null, null, null, null, null, null, null, objectMapper, null);

    private static Map<String,Object> definition(String name, String parameters) {
        return Map.of("name", name, "projectCode", "erp", "sideEffect", "READ_ONLY", "parametersJson", parameters);
    }

    @Test
    void refusesTruncatedRepeatedAndAmbiguousChainsInsteadOfGuessingArguments() {
        var refs = List.of("a", "b", "c", "d", "write");
        assertThrows(IllegalArgumentException.class, () -> RuntimeLearnedFlowService.normalizeRefs(refs));
        assertThrows(IllegalArgumentException.class, () -> RuntimeLearnedFlowService.normalizeRefs(List.of("a", " ", "b")));
        assertEquals(List.of("a", "a"), RuntimeLearnedFlowService.normalizeRefs(List.of("a", "a")));
        var a = definition("a", "[]");
        assertFalse(service.assessChain(List.of("a", "a"), Map.of("a", a)).canDraft());
        assertFalse(service.assessChain(List.of("a", "missing"), Map.of("a", a)).canDraft());
        var b = definition("b", "[{\"name\":\"supplierId\",\"type\":\"integer\"}]");
        var denied = service.assessChain(List.of("a", "b"), Map.of("a", a, "b", b));
        assertFalse(denied.canDraft());
        assertTrue(denied.reason().contains("第 2 步"));
        assertThrows(IllegalArgumentException.class, () -> new LearnedFlowTemplate(objectMapper).build(List.of(
                new CapabilityStep("a", "A", true, a), new CapabilityStep("b", "B", true, b)), "m"));
        var ok = service.assessChain(List.of("b", "a"), Map.of("a", a, "b", b));
        assertTrue(ok.canDraft());
    }

    @Test
    void malformedOrUnsupportedParametersAreNeverDroppedSilently() {
        for (var parameters : List.of("", "{}", "[] {}", "not-json",
                "[{\"name\":\"secret\",\"type\":\"string\",\"metadata\":{\"sensitive\":true}}]",
                "[{\"name\":\"a.id\",\"type\":\"number\"}]",
                "[{\"name\":\"x\",\"type\":\"object\"}]", "[{\"name\":\"question\",\"type\":\"string\"}]",
                "[{\"name\":\"x\",\"type\":\"string\"},{\"name\":\"x\",\"type\":\"string\"}]",
                "[{\"name\":\"list\",\"type\":\"array\",\"required\":true}]")) {
            assertFalse(service.assessChain(List.of("a"), Map.of("a", definition("a", parameters))).canDraft(), parameters);
        }
    }

    @Test
    void reuseRequiresSameExecutionOrderMappingsAndReferencesRegardlessOfNodeListOrder() throws Exception {
        var template = new LearnedFlowTemplate(objectMapper);
        var graph = template.build(List.of(new CapabilityStep("erp:a", "A", true, definition("a", PARAMETERS)),
                new CapabilityStep("erp:b", "B", true, definition("b", "[]"))), "model");
        var reordered = new ArrayList<>(graph.getNodes());
        Collections.reverse(reordered);
        graph.setNodes(reordered);
        String original = objectMapper.writeValueAsString(graph);
        assertTrue(template.matches(original, graph));
        Collections.reverse(reordered);
        assertTrue(template.matches(original, graph));
        var second = graph.getNodes().get(2);
        second.getRef().setQualifiedName("erp:a");
        assertFalse(template.matches(original, graph));
        second.getRef().setQualifiedName("erp:b");
        graph.getEdges().get(0).setTo("step_2");
        assertFalse(template.matches(original, graph));
        graph.getEdges().get(0).setTo("step_1");
        second.setConfig(Map.of("inputMapping", Map.of("id", "params.customerId")));
        assertFalse(template.matches(original, graph));
    }

    @Test
    void directTemplateAlsoRequiresAnApprovalForWritesAndCannotInterpolateCatalogLabels() {
        var write = new LinkedHashMap<>(definition("submit", PARAMETERS));
        write.put("sideEffect", "IDEMPOTENT_WRITE");
        write.put("title", "订单 {{params.question}}");
        var graph = new LearnedFlowTemplate(objectMapper).build(List.of(RuntimeLearnedFlowService.step("erp:submit", write)), null);
        var gate = graph.getNodes().stream().filter(n -> "HUMAN_APPROVAL".equals(n.getType())).findFirst().orElseThrow();
        assertEquals("fail", gate.configOrEmpty().get("onTimeout"));
        assertTrue(gate.configOrEmpty().get("prompt").toString().contains("幂等"));
        assertFalse(gate.configOrEmpty().get("prompt").toString().contains("{{params.question}}"));
        assertFalse(graph.getNodes().stream().anyMatch(n -> "LLM".equals(n.getType())));
        write.remove("sideEffect");
        assertThrows(IllegalArgumentException.class, () -> RuntimeLearnedFlowService.step("erp:submit", write));
    }

    @Test
    void everyWriteHasItsOwnApprovalAndRejectionExit() throws Exception {
        var template = new LearnedFlowTemplate(objectMapper);
        var first = new LinkedHashMap<>(definition("a", PARAMETERS));
        var second = new LinkedHashMap<>(definition("b", "[]"));
        first.put("sideEffect", "WRITE");
        second.put("sideEffect", "IRREVERSIBLE");
        var graph = template.build(List.of(new CapabilityStep("erp:a", "A", false, first),
                new CapabilityStep("erp:b", "B", false, second)), "model");
        var approvals = graph.getNodes().stream().filter(node -> node.getType().equals("HUMAN_APPROVAL")).toList();
        assertEquals(2, approvals.size());
        for (var gate : approvals) {
            assertEquals("RUNNER", gate.getConfig().get("approverMode"));
            var branches = graph.getEdges().stream().filter(edge -> gate.getId().equals(edge.getFrom())).toList();
            assertEquals(2, branches.size());
            assertTrue(branches.stream().anyMatch(edge -> "approved".equals(edge.getCondition()) && edge.getTo().startsWith("step_")));
            assertTrue(branches.stream().anyMatch(edge -> "rejected".equals(edge.getCondition()) && graph.getExitNodeIds().contains(edge.getTo())));
        }
        assertTrue(graph.getNodes().stream().filter(n -> n.getType().equals("ANSWER"))
                .allMatch(n -> Boolean.FALSE.equals(n.getConfig().get("directAnswer"))));
        String original = objectMapper.writeValueAsString(graph);
        graph.getEdges().get(1).setCondition("approved");
        assertFalse(template.matches(original, graph));
    }
}
