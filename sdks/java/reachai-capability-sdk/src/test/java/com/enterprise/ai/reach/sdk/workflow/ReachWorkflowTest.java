package com.enterprise.ai.reach.sdk.workflow;

import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachParam;
import com.enterprise.ai.reach.sdk.graph.ReachGraph;
import com.enterprise.ai.reach.sdk.graph.ReachGraphSpec;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

class ReachWorkflowTest {
    static class Request {
        @JsonProperty("order_id") public String orderId;
    }

    static class Quote {
        public long amount;
        public String note;
    }

    static class Refunds {
        @ReachCapability(name = "refund.quote", title = "Refund quote", implementationRevision = "policy-v2")
        public Quote quote(@ReachParam(name = "request", required = true, description = "Refund request") Request request) {
            throw new AssertionError("should not be called");
        }

        @ReachCapability(name = "refund.order")
        public Quote quoteOrder(@ReachParam(name = "orderNo", required = true, description = "商城订单号") String orderNo) {
            throw new AssertionError("should not be called");
        }

        @ReachCapability(name = "refund.amount")
        public long amount(@ReachParam(name = "quote") Quote quote) { throw new AssertionError("should not be called"); }

        public Quote unregistered(Request request) { throw new AssertionError("should not be called"); }
    }

    @Test
    void compilesBoundMethodsToSerializableProjectScopedNodesWithWireSchemas() {
        Refunds refunds = new Refunds();
        ReachWorkflow<Request, Long> workflow = ReachWorkflow.define("refund", Request.class, Long.class)
                .name("Refund").description("Calculate amount").revision(2)
                .step("calculate", refunds::quote).step("amount", refunds::amount).build();
        JsonNode registration = new ObjectMapper().valueToTree(workflow);
        assertEquals("refund", registration.path("code").asText());
        assertEquals(2, registration.path("sourceRevision").asLong());
        assertFalse(registration.has("inputType"));
        assertFalse(registration.has("outputType"));
        JsonNode graph = registration.path("graphSpec");
        assertEquals("string", graph.at("/inputSchema/properties/order_id/type").asText());
        assertFalse(graph.path("inputSchema").has("required"), "method annotations do not alter DTO field requirements");
        assertEquals("integer", registration.at("/outputSchema/type").asText());
        assertTrue(registration.at("/outputSchema/nullable").asBoolean());
        assertTrue(graph.at("/nodes/0/outputSchema/properties/note/nullable").asBoolean());
        assertFalse(graph.at("/nodes/0/outputSchema/properties/amount").has("nullable"));
        assertEquals("calculate", graph.path("entryNodeId").asText());
        assertEquals("amount", graph.at("/exitNodeIds/0").asText());
        assertEquals("amount", graph.at("/edges/0/to").asText());
        assertEquals("TOOL", graph.at("/nodes/0/type").asText());
        assertEquals("refund.quote", graph.at("/nodes/0/ref/name").asText());
        assertEquals("policy-v2", graph.at("/nodes/0/config/implementationRevision").asText());
        assertEquals("params", graph.at("/nodes/0/config/inputMapping/request").asText());
        assertEquals("string", graph.at("/nodes/0/inputSchema/properties/request/properties/order_id/type").asText());
        assertEquals("request", graph.at("/nodes/0/inputSchema/required/0").asText());
        assertEquals("Refund request", graph.at("/nodes/0/inputSchema/properties/request/description").asText());
        assertEquals("integer", graph.at("/nodes/0/outputSchema/properties/amount/type").asText());
        assertEquals("nodeOutput.calculate", graph.at("/nodes/1/config/inputMapping/quote").asText());
    }

    @Test
    void describesRequiredScalarInputUnderTheWorkflowAndMethodArgumentNames() {
        Refunds refunds = new Refunds();
        ReachWorkflow.Builder<String, Quote> builder = ReachWorkflow.define("refund", String.class, Quote.class)
                .step("calculate", refunds::quoteOrder);
        ObjectMapper json = new ObjectMapper();
        JsonNode graph = json.valueToTree(builder.build().getGraphSpec());
        assertEquals("value", graph.at("/inputSchema/required/0").asText());
        assertEquals("商城订单号", graph.at("/inputSchema/properties/value/description").asText());
        assertEquals("orderNo", graph.at("/nodes/0/inputSchema/required/0").asText());
        assertEquals("商城订单号", graph.at("/nodes/0/inputSchema/properties/orderNo/description").asText());
        assertEquals("params.value", graph.at("/nodes/0/config/inputMapping/orderNo").asText());

        JsonNode overridden = json.valueToTree(builder.input("orderNo", "env.orderNo").build().getGraphSpec());
        assertFalse(overridden.path("inputSchema").has("required"), "the entry node no longer consumes value");
        assertEquals("orderNo", overridden.at("/nodes/0/inputSchema/required/0").asText());
    }

    @Test
    void namedInputFollowsTheDefinitionAcrossRebuildsAndPreservesExplicitMappings() {
        Refunds refunds = new Refunds();
        ReachWorkflow.Builder<String, Quote> builder = ReachWorkflow.define("refund", String.class, Quote.class)
                .step("calculate", refunds::quoteOrder);
        ReachWorkflow<String, Quote> old = builder.build();
        ReachWorkflow<String, Quote> named = builder.inputName("orderId").revision(2).build();
        ObjectMapper json = new ObjectMapper();
        JsonNode registration = json.valueToTree(named);
        assertFalse(registration.has("inputName"));
        assertEquals("orderId", named.getInputName());
        assertEquals("orderId", registration.at("/graphSpec/inputSchema/required/0").asText());
        assertEquals("商城订单号", registration.at("/graphSpec/inputSchema/properties/orderId/description").asText());
        assertEquals("params.orderId", registration.at("/graphSpec/nodes/0/config/inputMapping/orderNo").asText());
        assertEquals("value", old.getInputName());
        assertEquals("params.value", json.valueToTree(old).at("/graphSpec/nodes/0/config/inputMapping/orderNo").asText());
        JsonNode remapped = json.valueToTree(builder.input("orderNo", "env.orderNo").build().getGraphSpec());
        assertFalse(remapped.path("inputSchema").has("required"));
        assertEquals("env.orderNo", remapped.at("/nodes/0/config/inputMapping/orderNo").asText());
        assertThrows(IllegalArgumentException.class, () -> builder.inputName("order.number"));
        assertThrows(IllegalArgumentException.class, () -> ReachWorkflow.define("refund", Request.class, Quote.class)
                .inputName("orderId"));
    }

    @Test
    void rejectsUnregisteredMethodsAndMismatchedReturnBeforeSync() {
        Refunds refunds = new Refunds();
        assertThrows(IllegalArgumentException.class, () -> ReachWorkflow.define("test", Request.class, Quote.class)
                .step("bad", refunds::unregistered));
        assertThrows(IllegalArgumentException.class, () -> ReachWorkflow.define("test", Request.class, String.class)
                .step("bad", refunds::quote).build());
    }

    @Test
    void hostedModelAndKnowledgeStepsUseTheRuntimeNodeContracts() {
        ReachWorkflow<Request, String> workflow = ReachWorkflow.define("explain", Request.class, String.class)
                .graph(ReachGraph.workflow("explain")
                        .retrieve("policy", "refund-policy", "params.order_id")
                        .llm("explain", "model-1", "Summarize {{ nodeOutput.policy }}")
                        .answer("missing", "No evidence")
                        .routeEdge("policy", "evidence", "explain")
                        .routeEdge("policy", "no_evidence", "missing")
                        .build().getGraphSpec()).build();
        JsonNode graph = new ObjectMapper().valueToTree(workflow.getGraphSpec());
        assertEquals("KNOWLEDGE_RETRIEVAL", graph.at("/nodes/0/type").asText());
        assertEquals("refund-policy", graph.at("/nodes/0/config/knowledgeBaseCodes/0").asText());
        assertEquals("model-1", graph.at("/nodes/1/config/modelInstanceId").asText());
        assertEquals("policy", graph.at("/edges/0/from").asText());
        assertEquals("REQUIRED", graph.at("/nodes/0/config/evidencePolicy").asText());
        assertEquals("route:evidence", graph.at("/edges/0/condition").asText());
        assertEquals("route:no_evidence", graph.at("/edges/1/condition").asText());
        assertEquals("missing", graph.at("/edges/1/to").asText());
        assertThrows(IllegalStateException.class, workflow::getMethodSteps);
    }

    @Test
    void nativeGraphKeepsItsRoutingAndConstantsAndCannotRunAsAJvmMethodChain() {
        ReachGraphSpec nativeSpec = new ReachGraphSpec();
        ReachGraphSpec.Node node = new ReachGraphSpec.Node();
        node.setId("answer");
        node.setType("ANSWER");
        nativeSpec.setNodes(Collections.singletonList(node));
        nativeSpec.setEntryNodeId("answer");
        nativeSpec.setExitNodeIds(Collections.singletonList("answer"));
        nativeSpec.setEnv(Collections.<String, Object>singletonMap("region", "west"));
        ReachWorkflow.Builder<Request, String> builder = ReachWorkflow.define("answer", Request.class, String.class).graph(nativeSpec);
        nativeSpec.setEntryNodeId("changed");
        assertThrows(IllegalStateException.class, () -> builder.capability("other", "orders:read"));
        ReachWorkflow<Request, String> definition = builder.build();
        assertEquals("answer", definition.getGraphSpec().getEntryNodeId());
        assertEquals("west", definition.getGraphSpec().getEnv().get("region"));
        assertThrows(IllegalStateException.class, definition::getMethodSteps);
    }

    static class SpringCglibLikeProxy extends Refunds {
        @Override
        public Quote quoteOrder(String orderNo) {
            return super.quoteOrder(orderNo);
        }
    }

    @Test
    void resolvesAnnotatedMethodAcrossSpringCglibSubclassProxy() {
        SpringCglibLikeProxy proxied = new SpringCglibLikeProxy();
        ReachWorkflow<String, Quote> workflow = ReachWorkflow.define("proxied-refund", String.class, Quote.class)
                .inputName("orderId")
                .step("calculate", proxied::quoteOrder)
                .build();
        JsonNode graph = new ObjectMapper().valueToTree(workflow.getGraphSpec());
        assertEquals("refund.order", graph.at("/nodes/0/ref/name").asText());
        assertEquals("params.orderId", graph.at("/nodes/0/config/inputMapping/orderNo").asText());
    }
}
