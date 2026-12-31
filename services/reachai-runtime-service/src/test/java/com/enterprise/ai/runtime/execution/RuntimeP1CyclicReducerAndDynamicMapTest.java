package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.checkpoint.WorkflowCheckpointCodec;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.workflow.RuntimePublishedWorkflowSnapshot;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class RuntimeP1CyclicReducerAndDynamicMapTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private RuntimeGraphSpecExecutor newExecutor() {
        return new RuntimeGraphSpecExecutor(
                mapper,
                mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);
    }

    @Test
    void controlledCyclicBackEdgeSupportsMultiRoundReviewAndEnforcesMaxTraversals() {
        String graph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "draft",
                  "exitNodeIds": ["done"],
                  "nodes": [
                    {
                      "id": "draft",
                      "type": "TEMPLATE",
                      "config": {
                        "template": "v-{{ var.round | default('1') }}:{{ var.feedback | default('init') }}",
                        "outputAlias": "draftText"
                      }
                    },
                    {
                      "id": "review",
                      "type": "INTERACTION",
                      "config": {
                        "interactionType": "REVIEW_EDIT",
                        "title": "Review Draft",
                        "fields": [
                          {"key": "draftText", "label": "Draft", "type": "string", "required": true, "defaultValue": "{{ var.draftText }}"},
                          {"key": "feedback", "label": "Feedback", "type": "string", "required": false}
                        ]
                      }
                    },
                    {
                      "id": "revise",
                      "type": "VARIABLE_ASSIGN",
                      "config": {
                        "assignments": {
                          "var.round": "2",
                          "var.feedback": "needs-polish"
                        }
                      }
                    },
                    {
                      "id": "done",
                      "type": "ANSWER",
                      "config": {
                        "template": "APPROVED={{ var.draftText }}"
                      }
                    }
                  ],
                  "edges": [
                    {"from": "draft", "to": "review", "condition": "always"},
                    {"from": "review", "to": "done", "condition": "route:submit"},
                    {"from": "review", "to": "revise", "condition": "route:reject"},
                    {"id": "loop_back", "from": "revise", "to": "draft", "condition": "always", "allowLoop": true, "maxTraversals": 2}
                  ]
                }
                """;

        RuntimeGraphSpecExecutor executor = newExecutor();

        // Round 1: pauses at review with v-1:init
        RuntimeGraphSpecExecutionResult firstPause = executor.execute(graph, Map.of());
        assertTrue(firstPause.isWaitingUser());
        assertEquals("review", firstPause.nodeId());

        // Reject round 1 -> loops via revise -> draft -> pauses again at review with v-2:needs-polish
        Map<String, Object> resume1 = new LinkedHashMap<>(firstPause.resumeCheckpoint());
        resume1.put(WorkflowInteractionCodes.RESUME_CONTEXT_KEY, Map.of(
                "interactionId", firstPause.interactionId(),
                "nodeId", "review",
                "action", "reject",
                "values", Map.of()));
        RuntimeGraphSpecExecutionResult secondPause = executor.executeFromCheckpoint(
                graph, resume1, "review",
                WorkflowCheckpointCodec.SCHEMA_VERSION, WorkflowCheckpointCodec.ENGINE_VERSION,
                WorkflowExecutionIdentity.untrustedDebug());
        assertTrue(secondPause.isWaitingUser());
        assertEquals("review", secondPause.nodeId());
        assertEquals("v-2:needs-polish", ((Map<?, ?>) secondPause.resumeCheckpoint().get("var")).get("draftText"));

        // Submit edited text on round 2 -> completes at done
        Map<String, Object> resume2 = new LinkedHashMap<>(secondPause.resumeCheckpoint());
        resume2.put(WorkflowInteractionCodes.RESUME_CONTEXT_KEY, Map.of(
                "interactionId", secondPause.interactionId(),
                "nodeId", "review",
                "action", "submit",
                "values", Map.of("draftText", "v-2:human-edited")));
        RuntimeGraphSpecExecutionResult completed = executor.executeFromCheckpoint(
                graph, resume2, "review",
                WorkflowCheckpointCodec.SCHEMA_VERSION, WorkflowCheckpointCodec.ENGINE_VERSION,
                WorkflowExecutionIdentity.untrustedDebug());
        assertTrue(completed.success(), completed::answer);
        assertEquals("APPROVED=v-2:human-edited", completed.answer());
    }

    @Test
    void controlledCyclicEdgeFailsClosedWhenMaxTraversalsExceeded() {
        String graph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "step",
                  "exitNodeIds": ["done"],
                  "nodes": [
                    {"id": "step", "type": "TEMPLATE", "config": {"template": "tick"}},
                    {"id": "check", "type": "IF_ELSE", "config": {
                      "conditionGroups": [{"id": "done_branch", "logic": "AND", "conditions": [
                        {"left": "{{ var.never }}", "operator": "equals", "right": "yes"}
                      ]}]
                    }},
                    {"id": "done", "type": "ANSWER", "config": {"template": "ok"}}
                  ],
                  "edges": [
                    {"from": "step", "to": "check", "condition": "always"},
                    {"from": "check", "to": "done", "condition": "route:done_branch"},
                    {"from": "check", "to": "step", "condition": "route:else", "allowLoop": true, "maxTraversals": 2}
                  ]
                }
                """;
        RuntimeGraphSpecExecutionResult result = newExecutor().execute(graph, Map.of());
        assertFalse(result.success());
        assertEquals("RUNTIME_GRAPH_EDGE_LOOP_LIMIT_EXCEEDED", result.code());
        var matched = newExecutor().execute(graph, Map.of("var", Map.of("never", "yes")));
        assertTrue(matched.success(), matched::answer);
        assertEquals("ok", matched.answer());
    }

    @Test
    void stateSchemaReducersMergeAppendAddMessagesSumAndDeepMergeAcrossParallelBranches() throws Exception {
        String graph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "fork",
                  "exitNodeIds": ["done"],
                  "stateSchema": {
                    "reducers": {
                      "tags": "append",
                      "messages": "add_messages",
                      "score": "sum",
                      "meta": "merge_dict"
                    }
                  },
                  "nodes": [
                    {"id": "fork", "type": "PARALLEL", "config": {}},
                    {"id": "b1", "type": "CODE", "config": {
                      "language": "javascript",
                      "code": "function main(inputs) { return { tags: ['alpha'], messages: [{id: 'm1', text: 'v2'}, {id: 'm2', text: 'from-b1'}], score: 15, meta: { left: true } }; }",
                      "outputFields": [
                        {"name": "tags", "type": "array"},
                        {"name": "messages", "type": "array"},
                        {"name": "score", "type": "number"},
                        {"name": "meta", "type": "object"}
                      ]
                    }},
                    {"id": "w1", "type": "VARIABLE_ASSIGN", "config": {
                      "assignments": {
                        "var.tags": "{{ nodeOutput.b1.tags }}",
                        "var.messages": "{{ nodeOutput.b1.messages }}",
                        "var.score": "{{ nodeOutput.b1.score }}",
                        "var.meta": "{{ nodeOutput.b1.meta }}"
                      }
                    }},
                    {"id": "b2", "type": "CODE", "config": {
                      "language": "javascript",
                      "code": "function main(inputs) { return { tags: ['beta'], messages: [{id: 'm3', text: 'from-b2'}], score: 25, meta: { right: true } }; }",
                      "outputFields": [
                        {"name": "tags", "type": "array"},
                        {"name": "messages", "type": "array"},
                        {"name": "score", "type": "number"},
                        {"name": "meta", "type": "object"}
                      ]
                    }},
                    {"id": "w2", "type": "VARIABLE_ASSIGN", "config": {
                      "assignments": {
                        "var.tags": "{{ nodeOutput.b2.tags }}",
                        "var.messages": "{{ nodeOutput.b2.messages }}",
                        "var.score": "{{ nodeOutput.b2.score }}",
                        "var.meta": "{{ nodeOutput.b2.meta }}"
                      }
                    }},
                    {"id": "done", "type": "ANSWER", "config": {
                      "template": "{{ var.tags | json }}|{{ var.score }}|{{ var.messages | length }}|{{ var.meta | json }}"
                    }}
                  ],
                  "edges": [
                    {"from": "fork", "to": "b1", "priority": 1},
                    {"from": "fork", "to": "b2", "priority": 2},
                    {"from": "b1", "to": "w1"},
                    {"from": "w1", "to": "done"},
                    {"from": "b2", "to": "w2"},
                    {"from": "w2", "to": "done"}
                  ]
                }
                """;

        Map<String, Object> initialVar = new LinkedHashMap<>();
        initialVar.put("tags", List.of("seed"));
        initialVar.put("messages", List.of(Map.of("id", "m1", "text", "v1")));
        initialVar.put("score", 0);
        initialVar.put("meta", Map.of("base", 1));

        RuntimeGraphSpecExecutionResult result = newExecutor().execute(graph, Map.of("var", initialVar));
        assertTrue(result.success(), result::answer);
        @SuppressWarnings("unchecked")
        Map<String, Object> finalVars = (Map<String, Object>) result.resumeCheckpoint().get("var");
        assertEquals(List.of("seed", "alpha", "beta"), finalVars.get("tags"));
        // Note: baseline score was 0; b1 assigned 15 (+15), b2 assigned 25 (+25) => 40
        assertEquals(40L, ((Number) finalVars.get("score")).longValue());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> msgs = (List<Map<String, Object>>) finalVars.get("messages");
        assertEquals(3, msgs.size());
        assertEquals("v2", msgs.get(0).get("text"));
        assertEquals(Map.of("base", 1, "left", true, "right", true), finalVars.get("meta"));
    }

    @Test
    void dynamicMapSendFansOutOverRuntimeCollectionAndReducesResults() {
        String graph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "map_topics",
                  "exitNodeIds": ["join_answer"],
                  "stateSchema": {
                    "reducers": {
                      "summaries": "append"
                    }
                  },
                  "nodes": [
                    {
                      "id": "map_topics",
                      "type": "PARALLEL",
                      "config": {
                        "mode": "DYNAMIC_MAP",
                        "itemsExpression": "params.topics",
                        "itemAlias": "topic",
                        "indexAlias": "idx",
                        "maxItems": 16,
                        "maxConcurrency": 4,
                        "joinNodeId": "join_answer",
                        "outputAlias": "mapped"
                      }
                    },
                    {
                      "id": "worker_tpl",
                      "type": "TEMPLATE",
                      "config": {
                        "template": "#{{ var.idx }}:{{ var.topic | upper }}",
                        "outputAlias": "summaryItem"
                      }
                    },
                    {
                      "id": "worker_collect",
                      "type": "VARIABLE_ASSIGN",
                      "config": {
                        "assignments": {
                          "var.summaries": "{{ var.summaryItem }}"
                        }
                      }
                    },
                    {
                      "id": "join_answer",
                      "type": "ANSWER",
                      "config": {
                        "template": "{{ var.summaries | join(';') }}|count={{ var.mapped.succeeded }}"
                      }
                    }
                  ],
                  "edges": [
                    {"from": "map_topics", "to": "worker_tpl"},
                    {"from": "worker_tpl", "to": "worker_collect"},
                    {"from": "worker_collect", "to": "join_answer"}
                  ]
                }
                """;

        RuntimeGraphSpecExecutionResult result = newExecutor().execute(
                graph, Map.of("params", Map.of("topics", List.of("rag", "agent", "eval"))));
        assertTrue(result.success(), result::answer);
        assertEquals("#0:RAG;#1:AGENT;#2:EVAL|count=3", result.answer());
    }

    @Test
    void subWorkflowWithAllowPauseSuspendsToParentAndResumesIntoChildNode() {
        String childGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "child_prep",
                  "exitNodeIds": ["child_done"],
                  "nodes": [
                    {"id": "child_prep", "type": "TEMPLATE", "config": {"template": "Order:{{ params.orderNo }}", "outputAlias": "summary"}},
                    {"id": "child_confirm", "type": "INTERACTION", "config": {
                      "interactionType": "REVIEW_EDIT",
                      "title": "Confirm Child Order",
                      "fields": [{"key": "note", "label": "Note", "type": "string", "required": true}]
                    }},
                    {"id": "child_done", "type": "ANSWER", "config": {"template": "{{ var.summary }}|note={{ var.note }}"}}
                  ],
                  "edges": [
                    {"from": "child_prep", "to": "child_confirm", "condition": "always"},
                    {"from": "child_confirm", "to": "child_done", "condition": "route:submit"}
                  ]
                }
                """;

        String parentGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "call_sub",
                  "exitNodeIds": ["parent_done"],
                  "nodes": [
                    {"id": "call_sub", "type": "SUB_WORKFLOW", "config": {
                      "workflowId": "wf_child",
                      "versionId": 1,
                      "allowPause": true,
                      "inputs": {"orderNo": "{{ params.orderNo }}"},
                      "outputAlias": "subRes"
                    }},
                    {"id": "parent_done", "type": "ANSWER", "config": {"template": "PARENT=>{{ var.subRes.answer }}"}}
                  ],
                  "edges": [
                    {"from": "call_sub", "to": "parent_done", "condition": "always"}
                  ]
                }
                """;

        RuntimeGraphSpecExecutor executor = newExecutor();
        executor.setSubWorkflowPort((wfId, verId) -> {
            assertEquals("wf_child", wfId);
            assertEquals(1L, verId);
            return childGraph;
        });

        RuntimeGraphSpecExecutionResult paused = executor.execute(parentGraph, Map.of("params", Map.of("orderNo", "ORD-900")));
        assertTrue(paused.isWaitingUser());
        assertEquals("call_sub", paused.nodeId());
        assertEquals("SUB_WORKFLOW", paused.nodeType());
        assertNotNull(paused.interactionId());
        assertNotNull(paused.uiRequest());
        assertEquals("child_confirm", paused.metadata().get("subWorkflowWaitingNodeId"));

        Map<String, Object> resumeState = new LinkedHashMap<>(paused.resumeCheckpoint());
        resumeState.put(WorkflowInteractionCodes.RESUME_CONTEXT_KEY, Map.of(
                "interactionId", paused.interactionId(),
                "nodeId", "call_sub",
                "action", "submit",
                "values", Map.of("note", "shipped-fast")));
        RuntimeGraphSpecExecutionResult finished = executor.executeFromCheckpoint(
                parentGraph, resumeState, "call_sub",
                WorkflowCheckpointCodec.SCHEMA_VERSION, WorkflowCheckpointCodec.ENGINE_VERSION,
                WorkflowExecutionIdentity.untrustedDebug());
        assertTrue(finished.success(), finished::answer);
        assertEquals("PARENT=>Order:ORD-900|note=shipped-fast", finished.answer());
    }

    @Test
    void releaseValidationValidatesControlledCyclesReducersAndSubWorkflowAllowPause() {
        RuntimeWorkflowReleaseValidationService validator =
                new RuntimeWorkflowReleaseValidationService(mock(RuntimeControlCatalogClient.class), mapper,
                new com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry(),
                org.mockito.Mockito.mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService.class));

        // 1. Unmarked cycle fails with GRAPH_CYCLE_UNSUPPORTED
        RuntimeWorkflowDefinitionEntity unmarkedCycle = new RuntimeWorkflowDefinitionEntity();
        unmarkedCycle.setId("wf_1");
        unmarkedCycle.setProjectCode("proj_a");
        unmarkedCycle.setGraphSpecJson("""
                {
                  "schemaVersion": 2,
                  "entryNodeId": "a",
                  "exitNodeIds": ["end"],
                  "nodes": [
                    {"id": "a", "type": "TEMPLATE", "config": {"template": "hi"}},
                    {"id": "b", "type": "IF_ELSE", "config": {
                      "conditionGroups": [{"id": "ok", "logic": "AND", "conditions": [{"left": "1", "operator": "equals", "right": "1"}]}]
                    }},
                    {"id": "end", "type": "ANSWER", "config": {"template": "done"}}
                  ],
                  "edges": [
                    {"from": "a", "to": "b"},
                    {"from": "b", "to": "end", "condition": "route:ok"},
                    {"from": "b", "to": "a", "condition": "route:else"}
                  ]
                }
                """);
        RuntimeWorkflowReleaseValidationResult r1 = validator.validate(unmarkedCycle);
        assertFalse(r1.valid());
        assertTrue(r1.errors().stream().anyMatch(i -> "GRAPH_CYCLE_UNSUPPORTED".equals(i.code())));

        // 2. Controlled cycle + valid stateSchema reducers passes validation
        RuntimeWorkflowDefinitionEntity controlledCycle = new RuntimeWorkflowDefinitionEntity();
        controlledCycle.setId("wf_2");
        controlledCycle.setProjectCode("proj_a");
        controlledCycle.setGraphSpecJson("""
                {
                  "schemaVersion": 2,
                  "entryNodeId": "a",
                  "exitNodeIds": ["end"],
                  "stateSchema": {"reducers": {"notes": "append", "messages": "add_messages"}},
                  "nodes": [
                    {"id": "a", "type": "TEMPLATE", "config": {"template": "hi"}},
                    {"id": "b", "type": "IF_ELSE", "config": {
                      "conditionGroups": [{"id": "ok", "logic": "AND", "conditions": [{"left": "1", "operator": "equals", "right": "1"}]}]
                    }},
                    {"id": "end", "type": "ANSWER", "config": {"template": "done"}}
                  ],
                  "edges": [
                    {"from": "a", "to": "b"},
                    {"from": "b", "to": "end", "condition": "route:ok"},
                    {"from": "b", "to": "a", "condition": "route:else", "allowLoop": true, "maxTraversals": 4}
                  ]
                }
                """);
        RuntimeWorkflowReleaseValidationResult r2 = validator.validate(controlledCycle);
        assertTrue(r2.valid(), () -> String.valueOf(r2.errors()));

        // 3. Invalid reducer rejected
        RuntimeWorkflowDefinitionEntity invalidReducer = new RuntimeWorkflowDefinitionEntity();
        invalidReducer.setId("wf_3");
        invalidReducer.setProjectCode("proj_a");
        invalidReducer.setGraphSpecJson("""
                {
                  "schemaVersion": 2,
                  "entryNodeId": "end",
                  "exitNodeIds": ["end"],
                  "stateSchema": {"reducers": {"notes": "unknown_magic_reducer"}},
                  "nodes": [{"id": "end", "type": "ANSWER", "config": {"template": "done"}}],
                  "edges": []
                }
                """);
        RuntimeWorkflowReleaseValidationResult r3 = validator.validate(invalidReducer);
        assertFalse(r3.valid());
        assertTrue(r3.errors().stream().anyMatch(i -> "GRAPH_STATE_REDUCER_INVALID".equals(i.code())));

        // 4. Sub-workflow with blocking INTERACTION allowed only when allowPause=true
        String childWithInteraction = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "ask",
                  "exitNodeIds": ["end"],
                  "nodes": [
                    {"id": "ask", "type": "INTERACTION", "config": {"interactionType": "CONFIRM_ACTION", "title": "Confirm"}},
                    {"id": "end", "type": "ANSWER", "config": {"template": "ok"}}
                  ],
                  "edges": [{"from": "ask", "to": "end", "condition": "route:confirm"}]
                }
                """;
        validator.setPublishedSnapshots((wfId, verId) ->
                new RuntimePublishedWorkflowSnapshot(wfId, verId, childWithInteraction, "GENERAL", 1L, "proj_a", null, null, null));
        RuntimeWorkflowDefinitionEntity parentAllowPause = new RuntimeWorkflowDefinitionEntity();
        parentAllowPause.setId("wf_parent");
        parentAllowPause.setProjectCode("proj_a");
        parentAllowPause.setGraphSpecJson("""
                {
                  "schemaVersion": 2,
                  "entryNodeId": "sub",
                  "exitNodeIds": ["end"],
                  "nodes": [
                    {"id": "sub", "type": "SUB_WORKFLOW", "config": {"workflowId": "wf_child", "versionId": 1, "allowPause": true}},
                    {"id": "end", "type": "ANSWER", "config": {"template": "ok"}}
                  ],
                  "edges": [{"from": "sub", "to": "end"}]
                }
                """);
        RuntimeWorkflowReleaseValidationResult r4 = validator.validate(parentAllowPause);
        assertTrue(r4.valid(), () -> String.valueOf(r4.errors()));
    }
}
