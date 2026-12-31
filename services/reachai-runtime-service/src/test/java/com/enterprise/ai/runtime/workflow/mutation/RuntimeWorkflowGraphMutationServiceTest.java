package com.enterprise.ai.runtime.workflow.mutation;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.workflow.mutation.RuntimeWorkflowGraphMutationService.MutationOperation;
import com.enterprise.ai.runtime.workflow.mutation.RuntimeWorkflowGraphMutationService.MutationResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeWorkflowGraphMutationServiceTest {

    private final RuntimeWorkflowGraphMutationService service =
            new RuntimeWorkflowGraphMutationService(new ObjectMapper(), new com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry());

    @Test
    void conversationVariablesRequireTheirDedicatedFieldAndExplicitEmptyListClearsIt() {
        var op = MutationOperation.Op.SET_CONVERSATION_VARIABLES;
        var values = List.of(Map.<String, Object>of("name", "account"));
        assertThrows(IllegalArgumentException.class, () -> service.mutate(graph(), List.of(
                new MutationOperation(op, null, null, Map.of("variables", values), null, null, null, null, null))));
        var saved = service.mutate(graph(), List.of(
                new MutationOperation(op, null, null, null, null, null, null, null, values))).graphSpec();
        assertEquals(values, saved.getConversationVariables());
        var cleared = service.mutate(saved, List.of(
                new MutationOperation(op, null, null, null, null, null, null, null, List.of()))).graphSpec();
        org.junit.jupiter.api.Assertions.assertNull(cleared.getConversationVariables());
    }

    @Test
    void appliesDeepGraphSpecPatchWithoutMutatingSource() {
        GraphSpec source = graph();

        MutationResult result = service.mutate(source, List.of(new MutationOperation(
                MutationOperation.Op.UPDATE_NODE,
                null,
                "answer",
                Map.of("config", Map.of("template", "new")),
                null,
                null,
                null,
                null, null)));

        assertNotSame(source, result.graphSpec());
        assertEquals("old", answerTemplate(source));
        assertEquals("new", answerTemplate(result.graphSpec()));
        assertEquals("keep", result.graphSpec().getNodes().get(0).getConfig()
                .get("format"));
        assertEquals(List.of("answer"), result.changedNodes());
    }

    @Test
    void setsWorkflowInputSchemaWithoutMutatingSource() {
        GraphSpec source = graph();

        MutationResult result = service.mutate(source, List.of(new MutationOperation(
                MutationOperation.Op.SET_INPUT_SCHEMA,
                null,
                null,
                Map.of(
                        "type", "object",
                        "required", List.of("message"),
                        "properties", Map.of("message", Map.of("type", "string"))),
                null,
                null,
                null,
                null, null)));

        assertEquals(null, source.getInputSchema());
        assertEquals(List.of("message"), result.graphSpec().getInputSchema().get("required"));
    }

    @Test
    void replacesToolInputMappingInsteadOfRetainingRemovedArguments() {
        GraphSpec source = graph();
        GraphSpec.Node tool = GraphSpec.Node.builder()
                .id("tool")
                .type("TOOL")
                .name("Tool")
                .config(Map.of("inputMapping", Map.of("legacy", "nodeOutput.extract.legacy")))
                .build();
        source.setNodes(List.of(source.getNodes().get(0), tool));

        MutationResult result = service.mutate(source, List.of(new MutationOperation(
                MutationOperation.Op.UPDATE_NODE,
                null,
                "tool",
                Map.of("config", Map.of("inputMapping", Map.of("teamName", "nodeOutput.extract.teamName"))),
                null,
                null,
                null,
                null, null)));

        assertEquals(
                Map.of("teamName", "nodeOutput.extract.teamName"),
                result.graphSpec().getNodes().get(1).getConfig().get("inputMapping"));
    }

    @Test
    void rejectsNodeIdMutationAndLeavesSourceUnchanged() {
        GraphSpec source = graph();

        assertThrows(IllegalArgumentException.class, () -> service.mutate(source, List.of(new MutationOperation(
                MutationOperation.Op.UPDATE_NODE,
                null,
                "answer",
                Map.of("id", "renamed"),
                null,
                null,
                null,
                null, null))));

        assertEquals("answer", source.getNodes().get(0).getId());
    }

    @Test
    void operationBatchIsAtomicWhenLaterOperationFails() {
        GraphSpec source = graph();
        GraphSpec.Node tool = GraphSpec.Node.builder().id("tool").type("TOOL").name("Tool").build();

        assertThrows(IllegalArgumentException.class, () -> service.mutate(source, List.of(
                new MutationOperation(MutationOperation.Op.ADD_NODE, tool, null, null, null, null, null, null, null),
                new MutationOperation(MutationOperation.Op.SET_ENTRY_NODE, null, null, null, null, null, "missing", null, null))));

        assertEquals(List.of("answer"), source.getNodes().stream().map(GraphSpec.Node::getId).toList());
        assertEquals("answer", source.getEntryNodeId());
    }

    @Test
    void updateEdgeUsesCanonicalEndpointsAndKeepsEdgeIdStable() {
        GraphSpec source = graph();
        GraphSpec.Node tool = GraphSpec.Node.builder().id("tool").type("TOOL").name("Tool").build();
        source.setNodes(List.of(source.getNodes().get(0), tool));

        MutationResult result = service.mutate(source, List.of(new MutationOperation(
                MutationOperation.Op.UPDATE_EDGE,
                null,
                null,
                Map.of("to", "tool", "condition", "ok"),
                null,
                "e-answer-answer",
                null,
                null, null)));

        GraphSpec.Edge edge = result.graphSpec().getEdges().get(0);
        assertEquals("e-answer-answer", edge.getId());
        assertEquals("tool", edge.getTo());
        assertEquals("ok", edge.getCondition());
    }

    @Test
    void rejectsAddAndUpdateForNonAuthorableNodesButAllowsDelete() {
        GraphSpec.Node approval = GraphSpec.Node.builder()
                .id("approve")
                .type("INTERACTION")
                .name("Approve")
                .config(Map.of("interactionType", "CUSTOM"))
                .build();
        GraphSpec source = GraphSpec.builder()
                .node(approval)
                .entryNodeId("approve")
                .exitNodeIds(List.of("approve"))
                .build();

        IllegalArgumentException addRejected = assertThrows(IllegalArgumentException.class, () ->
                service.mutate(graph(), List.of(new MutationOperation(
                        MutationOperation.Op.ADD_NODE, approval, null, null, null, null, null, null, null))));
        assertTrue(addRejected.getMessage().contains("WORKFLOW_NODE_NOT_AUTHORABLE"));

        IllegalArgumentException updateRejected = assertThrows(IllegalArgumentException.class, () ->
                service.mutate(source, List.of(new MutationOperation(
                        MutationOperation.Op.UPDATE_NODE,
                        null,
                        "approve",
                        Map.of("name", "changed"),
                        null,
                        null,
                        null,
                        null, null))));
        assertTrue(updateRejected.getMessage().contains("WORKFLOW_NODE_NOT_AUTHORABLE"));

        IllegalArgumentException typeRejected = assertThrows(IllegalArgumentException.class, () ->
                service.mutate(graph(), List.of(new MutationOperation(
                        MutationOperation.Op.UPDATE_NODE,
                        null,
                        "answer",
                        Map.of("type", "INTERACTION", "config", Map.of("interactionType", "CUSTOM")),
                        null,
                        null,
                        null,
                        null, null))));
        assertTrue(typeRejected.getMessage().contains("WORKFLOW_NODE_NOT_AUTHORABLE"));

        GraphSpec.Node reviewEditNode = GraphSpec.Node.builder()
                .id("review_1")
                .type("INTERACTION")
                .name("审阅参数")
                .config(Map.of(
                        "interactionType", "REVIEW_EDIT",
                        "fields", List.of(Map.of("key", "amount", "type", "number"))))
                .build();
        MutationResult addedReview = service.mutate(graph(), List.of(new MutationOperation(
                MutationOperation.Op.ADD_NODE, reviewEditNode, null, null, null, null, null, null, null)));
        assertTrue(addedReview.graphSpec().getNodes().stream().anyMatch(n -> "review_1".equals(n.getId())));

        MutationResult deleted = service.mutate(source, List.of(new MutationOperation(
                MutationOperation.Op.DELETE_NODE, null, "approve", null, null, null, null, null, null)));
        assertEquals(List.of(), deleted.graphSpec().getNodes());
        assertEquals(List.of("approve"), deleted.changedNodes());
    }

    @Test
    void rejectsCanvasKindsBoundaryEndpointsAndEmptyExitNodes() {
        GraphSpec.Node canvasKindNode = GraphSpec.Node.builder()
                .id("tool")
                .type("tool")
                .build();
        assertThrows(IllegalArgumentException.class, () -> service.mutate(graph(), List.of(new MutationOperation(
                MutationOperation.Op.ADD_NODE, canvasKindNode, null, null, null, null, null, null, null))));

        GraphSpec.Edge boundaryEdge = GraphSpec.Edge.builder()
                .id("e-start-answer")
                .from("START")
                .to("answer")
                .build();
        assertThrows(IllegalArgumentException.class, () -> service.mutate(graph(), List.of(new MutationOperation(
                MutationOperation.Op.ADD_EDGE, null, null, null, boundaryEdge, null, null, null, null))));

        assertThrows(IllegalArgumentException.class, () -> service.mutate(graph(), List.of(new MutationOperation(
                MutationOperation.Op.SET_EXIT_NODES, null, null, null, null, null, null, List.of(), null))));
    }

    private GraphSpec graph() {
        GraphSpec.Node answer = GraphSpec.Node.builder()
                .id("answer")
                .type("ANSWER")
                .name("Answer")
                .config(Map.of("template", "old", "format", "keep"))
                .build();
        GraphSpec.Edge edge = GraphSpec.Edge.builder()
                .id("e-answer-answer")
                .from("answer")
                .to("answer")
                .condition("always")
                .build();
        return GraphSpec.builder()
                .node(answer)
                .edge(edge)
                .entryNodeId("answer")
                .exitNodeIds(List.of("answer"))
                .build();
    }

    private Object answerTemplate(GraphSpec graph) {
        return graph.getNodes().get(0).getConfig().get("template");
    }
}
