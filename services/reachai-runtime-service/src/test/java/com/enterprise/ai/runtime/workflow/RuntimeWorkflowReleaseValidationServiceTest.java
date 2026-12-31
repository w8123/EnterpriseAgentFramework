package com.enterprise.ai.runtime.workflow;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService.BindingView;
import com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeWorkflowReleaseValidationServiceTest {

    @Test
    void retrievalRejectsRetiredFieldsEvenAlongsideAValidArrayAndThreshold() {
        var validator = service(mock(RuntimeControlCatalogClient.class));
        String graph = """
                {"entryNodeId":"kb","exitNodeIds":["kb"],"nodes":[{"id":"kb","type":"KNOWLEDGE_RETRIEVAL",
                 "config":{"query":"question","knowledgeBaseCodes":%s,"similarityThreshold":0.45%s}}]}
                """;
        for (String extra : List.of(",\"knowledgeBaseCode\":\"other\"", ",\"minScore\":0.1", ",\"minScore\":null")) {
            assertTrue(hasError(validator.validate(workflow(graph.formatted("[\"orders\"]", extra))),
                    "GRAPH_KNOWLEDGE_CONFIG_INVALID"));
        }
        for (String codes : List.of("\"orders\"", "[]", "[\"orders\",null]", "[1]")) {
            assertTrue(hasError(validator.validate(workflow(graph.formatted(codes, ""))), "GRAPH_KNOWLEDGE_BASE_REQUIRED"));
        }
    }

    @Test
    void releaseRequiresRealRegistryAndBindings() {
        var client = mock(RuntimeControlCatalogClient.class);
        var bindings = mock(RuntimeWorkflowResourceBindingService.class);
        org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class,
                () -> new RuntimeWorkflowReleaseValidationService(client, new ObjectMapper(), null, bindings));
        org.junit.jupiter.api.Assertions.assertThrows(NullPointerException.class,
                () -> new RuntimeWorkflowReleaseValidationService(client, new ObjectMapper(),
                        new RuntimeWorkflowNodeCapabilityRegistry(), null));
    }

    @Test
    void codeAndDocumentRequireCurrentFieldsWhileListKeepsItsOwnSource() {
        var validator = service(mock(RuntimeControlCatalogClient.class));
        String graph = """
                {"entryNodeId":"n","exitNodeIds":["n"],"nodes":[{"id":"n","type":"%s","config":%s}]}
                """;
        for (String language : List.of("js", "py", "python3")) {
            var result = validator.validate(workflow(graph.formatted("CODE",
                    "{\"language\":\"" + language + "\",\"code\":\"return 1\"}")));
            assertTrue(hasError(result, "GRAPH_CODE_LANGUAGE_INVALID"), language);
        }
        assertTrue(hasError(validator.validate(workflow(graph.formatted("DOCUMENT_EXTRACT", "{\"source\":\"input\"}"))),
                "GRAPH_DOCUMENT_SOURCE_REQUIRED"));
        assertFalse(hasError(validator.validate(workflow(graph.formatted("DOCUMENT_EXTRACT", "{\"sourceExpression\":\"input\"}"))),
                "GRAPH_DOCUMENT_SOURCE_REQUIRED"));
        assertFalse(hasError(validator.validate(workflow(graph.formatted("LIST_OPERATOR", "{\"source\":\"input\"}"))),
                "GRAPH_LIST_SOURCE_REQUIRED"));
    }

    @Test
    void releaseAndAiReviewUseTheSameSopDeclarationRules() throws Exception {
        var validator = service(mock(RuntimeControlCatalogClient.class));
        var mapper = new ObjectMapper();
        for (var type : List.of("HUMAN_APPROVAL", "KNOWLEDGE_WRITE", "PAGE_ACTION", "HTTP_REQUEST", "MCP_CALL",
                "INTERACTION", "SUB_WORKFLOW", "CODE", "SKILL", "LOOP", "PARALLEL", "ANSWER")) {
            var graph = """
                    {"entryNodeId":"n","exitNodeIds":["n"],"nodes":[
                      {"id":"n","type":"%s","config":{"sopRequirement":"RECOMMENDED"}}]}
                    """.formatted(type);
            var row = workflow(graph);
            assertTrue(hasError(validator.validate(row), "GRAPH_SOP_REQUIREMENT_INVALID"), type);
            assertTrue(hasError(validator.validateProposed(row, mapper.readValue(graph, GraphSpec.class)),
                    "GRAPH_SOP_REQUIREMENT_INVALID"), type);
        }
        String graph = """
                {"entryNodeId":"t","exitNodeIds":["done"],"nodes":[
                  {"id":"t","type":"TEMPLATE","config":{"template":"hello","sopRequirement":"REQUIRED"}},
                  {"id":"done","type":"ANSWER","config":{"template":"ok","sopRequirement":"FIXED"}}],
                 "edges":[{"from":"t","to":"done"}]}
                """;
        assertTrue(validator.validate(workflow(graph)).valid());
        assertTrue(hasError(validator.validate(workflow(graph.replace("REQUIRED", "OPTIONAL"))),
                "GRAPH_SOP_REQUIREMENT_INVALID"));
        assertTrue(hasError(validator.validate(workflow(graph.replace("\"entryNodeId\":\"t\"", "\"entryNodeId\":\"done\""))),
                "GRAPH_SOP_REQUIRED_PATH_INVALID"));
    }

    @Test
    void releaseAndAiReviewRequireUnambiguousVariableAssignments() throws Exception {
        var validator = service(mock(RuntimeControlCatalogClient.class));
        var mapper = new ObjectMapper();
        String graph = """
                {"schemaVersion":2,"entryNodeId":"n","exitNodeIds":["done"],"nodes":[
                  {"id":"n","type":"VARIABLE_ASSIGN","config":%s},
                  {"id":"done","type":"ANSWER","config":{"template":"ok"}}],"edges":[{"from":"n","to":"done"}]}
                """;
        String mixed = graph.formatted("""
                {"assignments":{"var.n":2},"operations":[{"target":"var.n","operator":"increment","value":2}]}
                """);
        assertTrue(hasError(validator.validate(workflow(mixed)), "GRAPH_NODE_CONFIG_UNSUPPORTED"));
        assertTrue(hasError(validator.validateProposed(workflow(mixed), mapper.readValue(mixed, GraphSpec.class)),
                "GRAPH_NODE_CONFIG_UNSUPPORTED"));
        for (String alias : List.of("overwrite", "add", "subtract")) {
            String invalid = graph.formatted("""
                    {"operations":[{"target":"var.n","operator":"%s","value":2}]}
                    """.formatted(alias));
            assertTrue(hasError(validator.validate(workflow(invalid)), "GRAPH_NODE_CONFIG_UNSUPPORTED"), alias);
        }
        assertTrue(hasError(validator.validate(workflow(graph.formatted("""
                {"assignments":{"n":2,"var.n":10}}
                """))), "GRAPH_ASSIGNMENT_TARGET_INVALID"));
        assertTrue(validator.validate(workflow(graph.formatted("""
                {"assignments":{"n":2},"operations":[]}
                """))).valid());
        assertTrue(validator.validate(workflow(graph.formatted("""
                {"assignments":{},"operations":[{"target":"n","operator":"set","value":10},
                  {"target":"n","operator":"increment","value":2}]}
                """))).valid());
    }

    @Test
    void releaseChecksLlmReferencesAgainstWorkflowOwner() {
        var control = mock(RuntimeControlCatalogClient.class);
        var workflow = workflow("""
                {"entryNodeId":"ask","exitNodeIds":["ask"],"nodes":[
                 {"id":"ask","type":"LLM","config":{
                    "modelInstanceId":"m1","messages":[{"role":"user","content":"{{prompt:orders@v3}}"}]}}],"edges":[]}
                """);
        workflow.setProjectId(7L);
        var validator = service(control);
        assertTrue(hasError(validator.validate(workflow), "GRAPH_LLM_PROMPT_REFERENCE_INVALID"));
        when(control.resolvePrompts(new RuntimeControlCatalogClient.PromptRequest(7L,
                List.of(new RuntimeControlCatalogClient.PromptReference("orders", 3)))))
                .thenReturn(List.of(new RuntimeControlCatalogClient.PromptFragment("orders", 3, "订单规则")));
        assertFalse(hasError(validator.validate(workflow), "GRAPH_LLM_PROMPT_REFERENCE_INVALID"));
    }

    @Test
    void humanApprovalRequiresExplicitApprovedEdge() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {"schemaVersion":2,"entryNodeId":"approval","exitNodeIds":["done"],
                 "nodes":[{"id":"approval","type":"HUMAN_APPROVAL","config":{}},
                   {"id":"done","type":"ANSWER","config":{"template":"done"}}],
                 "edges":[{"from":"approval","to":"done","condition":"always"}]}
                """);
        assertTrue(hasError(service(mock(RuntimeControlCatalogClient.class)).validate(workflow),
                "GRAPH_APPROVAL_APPROVED_ROUTE_REQUIRED"));
    }

    @Test
    void conflictingSubWorkflowReferencesFailPublication() {
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {"schemaVersion":2,"entryNodeId":"child","exitNodeIds":["answer"],
                 "nodes":[{"id":"child","type":"SUB_WORKFLOW","config":{
                   "workflowId":"write-child","versionId":8,
                   "subWorkflowConfig":{"workflowId":"read-child","versionId":7}}},
                   {"id":"answer","type":"ANSWER","config":{"template":"done"}}],
                 "edges":[{"from":"child","to":"answer","condition":"always"}]}
                """);
        assertTrue(hasError(service(mock(RuntimeControlCatalogClient.class)).validate(workflow),
                "GRAPH_NODE_CONFIG_UNSUPPORTED"));
    }

    @Test
    void missingGraphSpecFails() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow(null);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(hasError(result, "GRAPH_SPEC_MISSING"));
    }

    @Test
    void jsonNullGraphSpecFailsAsInvalid() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("null");

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(hasError(result, "GRAPH_SPEC_INVALID"));
    }

    @Test
    void missingEntryNodeFails() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {"nodes":[{"id":"answer","type":"ANSWER"}],"edges":[]}
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(hasError(result, "GRAPH_ENTRY_MISSING"));
    }

    @Test
    void edgeConditionTheEngineIgnoresIsRejected() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "schemaVersion":2,
                  "nodes":[
                    {"id":"tpl","type":"TEMPLATE","config":{"template":"hi"}},
                    {"id":"ok","type":"ANSWER","config":{"template":"ok"}},
                    {"id":"oops","type":"ANSWER","config":{"template":"oops"}},
                    {"id":"weird","type":"ANSWER","config":{"template":"weird"}}
                  ],
                  "edges":[
                    {"from":"tpl","to":"ok","condition":"not_empty"},
                    {"from":"tpl","to":"oops","condition":"error"},
                    {"from":"tpl","to":"weird","condition":"contains"}
                  ],
                  "entryNodeId":"tpl",
                  "exitNodeIds":["ok","oops","weird"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertTrue(hasError(result, "GRAPH_EDGE_CONDITION_UNSUPPORTED"));
        assertEquals(1, result.errors().stream()
                .filter(issue -> "GRAPH_EDGE_CONDITION_UNSUPPORTED".equals(issue.code()))
                .count());
    }

    @Test
    void pageAssistantRequiresCanonicalUserInputContract() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "schemaVersion":2,
                  "nodes":[{"id":"answer","type":"ANSWER"}],
                  "edges":[],
                  "entryNodeId":"answer",
                  "exitNodeIds":["answer"]
                }
                """);
        workflow.setWorkflowKind(WorkflowSemanticValues.KIND_PAGE_ASSISTANT);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(hasError(result, "PAGE_ASSISTANT_USER_INPUT_REQUIRED"));
    }

    @Test
    void pageAssistantStarterGraphUsesTheSamePublishContract() {
        RuntimeWorkflowResourceBindingService bindings = mock(RuntimeWorkflowResourceBindingService.class);
        when(bindings.list("wf-1")).thenReturn(List.of(new BindingView(
                1L, "wf-1", 1L, "demo", "PAGE", "orders.detail", "TARGET", "ACTIVE", null)));
        RuntimeWorkflowReleaseValidationService service = new RuntimeWorkflowReleaseValidationService(
                mock(RuntimeControlCatalogClient.class),
                new ObjectMapper(),
                new RuntimeWorkflowNodeCapabilityRegistry(),
                bindings);
        RuntimeWorkflowDefinitionEntity workflow = workflow(null);
        workflow.setWorkflowKind(WorkflowSemanticValues.KIND_PAGE_ASSISTANT);
        try {
            workflow.setGraphSpecJson(new ObjectMapper().writeValueAsString(
                    RuntimeWorkflowInputContract.pageAssistantStarterGraph()));
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertTrue(result.valid());
    }

    @Test
    void pageAssistantRejectsRetiredUserInputTypesEvenWithMatchingJsonSchema() throws Exception {
        var validator = service(mock(RuntimeControlCatalogClient.class));
        var json = new ObjectMapper();
        for (String alias : List.of("text", "bool")) {
            var graph = RuntimeWorkflowInputContract.pageAssistantStarterGraph();
            graph.getNodes().get(0).setConfig(Map.of("outputAlias", "params", "fields", List.of(
                    Map.of("name", "question", "source", "input.message", "type", alias, "required", true))));
            graph.setInputSchema(Map.of("type", "object", "required", List.of("question"),
                    "properties", Map.of("question", Map.of("type", alias.equals("text") ? "string" : "boolean"))));
            var workflow = workflow(json.writeValueAsString(graph));
            workflow.setWorkflowKind(WorkflowSemanticValues.KIND_PAGE_ASSISTANT);
            var result = validator.validate(workflow);
            assertTrue(hasError(result, "PAGE_ASSISTANT_INPUT_FIELD_TYPE_INVALID"));
            assertTrue(hasError(result, "GRAPH_NODE_CONFIG_UNSUPPORTED"));
        }
    }

    @Test
    void userInputFieldReadThroughNodeOutputFailsWithParamsHint() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "schemaVersion":2,
                  "nodes":[
                    {"id":"user_input","type":"USER_INPUT","config":{"outputAlias":"params",
                      "fields":[{"name":"productName","type":"string","source":"input.productName"}]}},
                    {"id":"answer","type":"ANSWER","config":{"template":"{{ nodeOutput.user_input.productName }}"}}
                  ],
                  "edges":[{"id":"e1","from":"user_input","to":"answer"}],
                  "entryNodeId":"user_input",
                  "exitNodeIds":["answer"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(result.errors().stream().anyMatch(item ->
                "GRAPH_USER_INPUT_FIELD_REFERENCE_INVALID".equals(item.code())
                        && item.message().contains("params.productName")));
    }

    @Test
    void userInputFieldReadThroughParamsIsValid() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "schemaVersion":2,
                  "nodes":[
                    {"id":"user_input","type":"USER_INPUT","config":{"outputAlias":"params",
                      "fields":[{"name":"productName","type":"string","source":"input.productName"}]}},
                    {"id":"answer","type":"ANSWER","config":{"template":"{{ params.productName }} {{ nodeOutput.user_input }}"}}
                  ],
                  "edges":[{"id":"e1","from":"user_input","to":"answer"}],
                  "entryNodeId":"user_input",
                  "exitNodeIds":["answer"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(hasError(result, "GRAPH_USER_INPUT_FIELD_REFERENCE_INVALID"));
    }

    @Test
    void llmNodeRequiresModelInstanceWhenWorkflowDefaultIsMissing() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "nodes":[{"id":"answer","type":"LLM","config":{"messages":[{"role":"user","content":"hello"}]}}],
                  "edges":[],
                  "entryNodeId":"answer",
                  "exitNodeIds":["answer"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(hasError(result, "GRAPH_MODEL_INSTANCE_REQUIRED"));
    }

    @Test
    void proposedValidationUsesInMemoryWorkflowDefaultModelOverride() throws Exception {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow(null);
        workflow.setDefaultModelInstanceId("db-model");
        GraphSpec proposed = new ObjectMapper().readValue("""
                {
                  "nodes":[{"id":"answer","type":"LLM","config":{"messages":[{"role":"user","content":"hello"}]}}],
                  "edges":[],
                  "entryNodeId":"answer",
                  "exitNodeIds":["answer"]
                }
                """, GraphSpec.class);

        RuntimeWorkflowReleaseValidationResult persistedDefault = service.validateProposed(workflow, proposed);
        workflow.setDefaultModelInstanceId("");
        RuntimeWorkflowReleaseValidationResult explicitBlankOverride = service.validateProposed(workflow, proposed);

        assertTrue(persistedDefault.valid());
        assertFalse(explicitBlankOverride.valid());
        assertTrue(hasError(explicitBlankOverride, "GRAPH_MODEL_INSTANCE_REQUIRED"));
    }

    @Test
    void keywordIntentClassifierDoesNotRequireModelInstance() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "nodes":[{"id":"classifier","type":"INTENT_CLASSIFIER","config":{
                    "strategy":"KEYWORD",
                    "classes":[{"id":"search","keywords":["查询"]}],
                    "defaultRoute":"else"
                  }},
                  {"id":"search-answer","type":"ANSWER"},
                  {"id":"fallback-answer","type":"ANSWER"}],
                  "edges":[
                    {"from":"classifier","to":"search-answer","condition":"search"},
                    {"from":"classifier","to":"fallback-answer","condition":"else"}],
                  "entryNodeId":"classifier",
                  "exitNodeIds":["search-answer","fallback-answer"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertTrue(result.valid());
        assertFalse(hasError(result, "GRAPH_MODEL_INSTANCE_REQUIRED"));
    }

    @Test
    void llmAndHybridIntentClassifiersRequireModelInstance() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity llmWorkflow = classifierWorkflow("LLM");
        RuntimeWorkflowDefinitionEntity hybridWorkflow = classifierWorkflow("HYBRID");

        RuntimeWorkflowReleaseValidationResult llmResult = service.validate(llmWorkflow);
        RuntimeWorkflowReleaseValidationResult hybridResult = service.validate(hybridWorkflow);

        assertFalse(llmResult.valid());
        assertTrue(hasError(llmResult, "GRAPH_MODEL_INSTANCE_REQUIRED"));
        assertFalse(hybridResult.valid());
        assertTrue(hasError(hybridResult, "GRAPH_MODEL_INSTANCE_REQUIRED"));
    }

    @Test
    void mcpCallNodeValidatesRequiredServerUrlAndToolNameBeforePublishing() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity invalidWorkflow = workflow("""
                {
                  "nodes":[{"id":"mcp_1","type":"MCP_CALL","config":{"serverUrl":"ftp://invalid","toolName":""}}],
                  "edges":[],
                  "entryNodeId":"mcp_1",
                  "exitNodeIds":["mcp_1"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult invalid = service.validate(invalidWorkflow);

        assertFalse(invalid.valid());
        assertTrue(hasError(invalid, "GRAPH_MCP_SERVER_URL_INVALID"));
        assertTrue(hasError(invalid, "GRAPH_MCP_TOOL_NAME_REQUIRED"));

        RuntimeWorkflowDefinitionEntity validWorkflow = workflow("""
                {
                  "nodes":[{"id":"mcp_1","type":"MCP_CALL","config":{"serverUrl":"https://mcp.example.com/v1","toolName":"inventory.query"}}],
                  "edges":[],
                  "entryNodeId":"mcp_1",
                  "exitNodeIds":["mcp_1"]
                }
                """);
        RuntimeWorkflowReleaseValidationResult valid = service.validate(validWorkflow);
        assertTrue(valid.valid());
    }

    @Test
    void retiredFieldsCannotChangeThePublishedActionOrInteraction() {
        var service = service(mock(RuntimeControlCatalogClient.class));
        for (var config : java.util.List.of(
                """
                "type":"TOOL","ref":{"qualifiedName":"orders:query"},"config":{"qualifiedName":"orders:other"}
                """,
                """
                "type":"INTERACTION","config":{"interactionType":"PRESENT_OUTPUT","mode":"CONFIRM_ACTION"}
                """,
                """
                "type":"INTERACTION","config":{"interactionType":"PRESENT_OUTPUT","renderer":"table"}
                """,
                """
                "type":"INTERACTION","config":{"interactionType":"CONFIRM_ACTION","actionKey":"orders.save"}
                """,
                """
                "type":"PAGE_ACTION","config":{"confirm":false,"confirmRequired":true}
                """,
                """
                "type":"PAGE_ACTION","config":{"confirm":"true"}
                """)) {
            var result = service.validate(workflow("""
                    {"nodes":[{"id":"node",%s}],"edges":[],"entryNodeId":"node","exitNodeIds":["node"]}
                    """.formatted(config)));
            assertTrue(hasError(result, "GRAPH_NODE_CONFIG_UNSUPPORTED"), config);
        }
    }

    @Test
    void interactionNodeFailsPublishingAsNotPublishableWhileRegistryClosed() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "nodes":[{"id":"ask","type":"INTERACTION","config":{"interactionType":"custom"}}],
                  "edges":[],
                  "entryNodeId":"ask",
                  "exitNodeIds":["ask"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(hasError(result, "GRAPH_NODE_NOT_PUBLISHABLE"));
        assertFalse(hasError(result, "GRAPH_NODE_RUNTIME_UNSUPPORTED"));
        assertFalse(hasError(result, "GRAPH_NODE_TYPE_UNSUPPORTED"));
    }

    @Test
    void interactionCollectInputValidatesFieldsWhenPublishable() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity missingFields = workflow("""
                {
                  "nodes":[{"id":"ask","type":"INTERACTION","config":{"interactionType":"COLLECT_INPUT"}}],
                  "edges":[],
                  "entryNodeId":"ask",
                  "exitNodeIds":["ask"]
                }
                """);
        RuntimeWorkflowDefinitionEntity valid = workflow("""
                {
                  "nodes":[{"id":"ask","type":"INTERACTION","config":{
                    "interactionType":"COLLECT_INPUT",
                    "fields":[{"key":"q","type":"string","required":true}]
                  }}],
                  "edges":[],
                  "entryNodeId":"ask",
                  "exitNodeIds":["ask"]
                }
                """);

        assertTrue(hasError(service.validate(missingFields), "GRAPH_INTERACTION_FIELDS_REQUIRED"));
        assertTrue(service.validate(valid).valid());
    }

    @Test
    void interactionConfirmRequiresConfirmRouteAndRejectsUnsafeAlwaysFallback() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity unsafe = workflow("""
                {
                  "nodes":[
                    {"id":"ask","type":"INTERACTION","config":{"interactionType":"CONFIRM_ACTION"}},
                    {"id":"write","type":"ANSWER","config":{"template":"done"}}
                  ],
                  "edges":[{"from":"ask","to":"write","condition":"always"}],
                  "entryNodeId":"ask",
                  "exitNodeIds":["write"]
                }
                """);
        RuntimeWorkflowDefinitionEntity valid = workflow("""
                {
                  "nodes":[
                    {"id":"ask","type":"INTERACTION","config":{"interactionType":"CONFIRM_ACTION"}},
                    {"id":"write","type":"ANSWER","config":{"template":"done"}},
                    {"id":"reject","type":"ANSWER","config":{"template":"cancelled"}}
                  ],
                  "edges":[
                    {"from":"ask","to":"write","condition":"route:confirm"},
                    {"from":"ask","to":"reject","condition":"route:reject"}
                  ],
                  "entryNodeId":"ask",
                  "exitNodeIds":["write","reject"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult unsafeResult = service.validate(unsafe);
        assertTrue(hasError(unsafeResult, "GRAPH_INTERACTION_CONFIRM_ROUTE_MISSING")
                || hasError(unsafeResult, "GRAPH_INTERACTION_REJECT_FALLBACK_UNSAFE"));
        assertTrue(service.validate(valid).valid());
    }

    @Test
    void interactionCustomFailsClosedWhileReviewEditValidatesFields() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity badCustom = workflow("""
                {
                  "nodes":[{"id":"ask","type":"INTERACTION","config":{
                    "interactionType":"CUSTOM","rendererKey":"evil_html"
                  }}],
                  "edges":[],
                  "entryNodeId":"ask",
                  "exitNodeIds":["ask"]
                }
                """);
        RuntimeWorkflowDefinitionEntity reviewEditValid = workflow("""
                {
                  "nodes":[{"id":"ask","type":"INTERACTION","config":{
                    "interactionType":"REVIEW_EDIT",
                    "fields":[{"key":"text","type":"string"}]
                  }}],
                  "edges":[],
                  "entryNodeId":"ask",
                  "exitNodeIds":["ask"]
                }
                """);
        RuntimeWorkflowDefinitionEntity reviewEditMissingFields = workflow("""
                {
                  "nodes":[{"id":"ask","type":"INTERACTION","config":{
                    "interactionType":"REVIEW_EDIT"
                  }}],
                  "edges":[],
                  "entryNodeId":"ask",
                  "exitNodeIds":["ask"]
                }
                """);

        assertTrue(hasError(service.validate(badCustom), "GRAPH_NODE_NOT_PUBLISHABLE"));
        assertTrue(service.validate(reviewEditValid).valid());
        assertTrue(hasError(service.validate(reviewEditMissingFields), "GRAPH_INTERACTION_FIELDS_REQUIRED"));
    }

    @Test
    void canvasKindsAndLegacyLoopOrInputShapesCannotBecomeGraphContracts() {
        assertTrue(com.enterprise.ai.agent.graph.AgentGraphNodeType.find("knowledge").isEmpty());
        assertTrue(com.enterprise.ai.agent.graph.AgentGraphNodeType.find("http-request").isEmpty());
        assertTrue(com.enterprise.ai.agent.graph.AgentGraphNodeType.find("HTTP_REQUEST").isPresent());
        var validator = service(mock(RuntimeControlCatalogClient.class));
        String graph = """
                {"entryNodeId":"node","exitNodeIds":["node"],"edges":[],"nodes":[{"id":"node","type":"%s","config":%s}]}
                """;
        assertTrue(hasError(validator.validate(workflow(graph.formatted("LOOP", "{\"loopVariables\":{\"i\":0}}"))),
                "GRAPH_NODE_CONFIG_UNSUPPORTED"));
        for (String field : List.of("{\"key\":\"q\"}", "{\"key\":\"alias\",\"name\":\"q\"}")) {
            assertTrue(hasError(validator.validate(workflow(graph.formatted("USER_INPUT", "{\"fields\":[" + field + "]}"))),
                    "GRAPH_NODE_CONFIG_UNSUPPORTED"));
        }
    }

    @Test
    void rejectsRetiredInteractionSchemasWithoutChangingOtherNodes() {
        var validator = service(mock(RuntimeControlCatalogClient.class));
        String graph = """
                {"nodes":[{"id":"show","type":"INTERACTION","config":{"interactionType":"PRESENT_OUTPUT",
                "component":"LIST_CARD","dataExpression":"var.results",%s}}],
                "edges":[],"entryNodeId":"show","exitNodeIds":["show"]}
                """;
        for (var invalid : List.of("\"schema\":{}", "\"schema\":null,\"renderSchema\":{}",
                "\"renderSchema\":{\"schema\":{},\"initialVisibleCount\":2}")) {
            assertTrue(hasError(validator.validate(workflow(graph.formatted(invalid))), "GRAPH_NODE_CONFIG_UNSUPPORTED"));
        }
        assertTrue(validator.validate(workflow(graph.formatted("\"renderSchema\":{\"initialVisibleCount\":2}"))).valid());
        assertTrue(GraphSpec.Node.unsupportedConfigField(com.enterprise.ai.agent.graph.AgentGraphNodeType.TOOL,
                Map.of("schema", Map.of("type", "object"))) == null);
    }

    @Test
    void resultViewsUseOnlyDisplayColumnsOrLocalComponentKeys() {
        var validator = service(mock(RuntimeControlCatalogClient.class));
        String graph = """
                {"nodes":[{"id":"show","type":"INTERACTION","config":{"interactionType":"PRESENT_OUTPUT",
                  "component":"TABLE","dataExpression":"var.results","renderSchema":{"columns":["site","duration"],"resultView":%s}}}],
                  "edges":[],"entryNodeId":"show","exitNodeIds":["show"]}
                """;
        for (String valid : List.of(
                "{\"type\":\"bar\",\"labelIndex\":0,\"valueIndex\":1}",
                "{\"type\":\"line\",\"labelIndex\":1,\"valueIndex\":0}",
                "{\"type\":\"component\",\"key\":\"team.duration\"}")) {
            var result = validator.validate(workflow(graph.formatted(valid)));
            assertTrue(result.valid(), result.errors().toString());
        }
        for (String invalid : List.of(
                "{\"type\":\"line\",\"labelIndex\":0,\"valueIndex\":0}",
                "{\"type\":\"bar\",\"labelIndex\":0,\"valueIndex\":2}",
                "{\"type\":\"component\",\"key\":\"https://invalid.example\"}",
                "{\"type\":\"component\",\"key\":\"team.duration\",\"script\":true}")) {
            assertTrue(hasError(validator.validate(workflow(graph.formatted(invalid))), "GRAPH_INTERACTION_RESULT_VIEW_INVALID"));
        }
    }

    @Test
    void interactionPresentOutputPublishesWhileBlockingVariantsStayClosed() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity valid = workflow("""
                {
                  "nodes":[{"id":"show","type":"INTERACTION","config":{
                    "interactionType":"PRESENT_OUTPUT",
                    "component":"LIST_CARD",
                    "dataExpression":"var.results",
                    "renderSchema":{
                      "titleField":"name",
                      "initialVisibleCount":5,
                      "fields":[{"key":"owner","label":"Owner"}]
                    }
                  }}],
                  "edges":[],
                  "entryNodeId":"show",
                  "exitNodeIds":["show"]
                }
                """);
        RuntimeWorkflowDefinitionEntity invalid = workflow("""
                {
                  "nodes":[{"id":"show","type":"INTERACTION","config":{
                    "interactionType":"PRESENT_OUTPUT",
                    "component":"list-card",
                    "presentation":{"mode":"cards"},
                    "renderSchema":{"initialVisibleCount":0,"fields":{}}
                  }}],
                  "edges":[],
                  "entryNodeId":"show",
                  "exitNodeIds":["show"]
                }
                """);

        assertTrue(service.validate(valid).valid(), () -> service.validate(valid).errors().toString());
        RuntimeWorkflowReleaseValidationResult invalidResult = service.validate(invalid);
        assertTrue(hasError(invalidResult, "GRAPH_INTERACTION_LIST_CARD_VISIBLE_COUNT_INVALID"));
        assertTrue(hasError(invalidResult, "GRAPH_INTERACTION_LIST_CARD_FIELDS_INVALID"));
        assertTrue(hasError(invalidResult, "GRAPH_INTERACTION_PRESENTATION_MODE_UNSUPPORTED"));
    }

    @Test
    void blockingInteractionCannotHideItsInteractiveCard() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "nodes":[{"id":"ask","type":"INTERACTION","config":{
                    "interactionType":"COLLECT_INPUT",
                    "presentation":{"mode":"text_only"},
                    "fields":[{"key":"q","type":"string","required":true}]
                  }}],
                  "edges":[],
                  "entryNodeId":"ask",
                  "exitNodeIds":["ask"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertTrue(hasError(result, "GRAPH_INTERACTION_PRESENTATION_TEXT_ONLY_UNSAFE"));
    }

    @Test
    void toolAndCapabilityNodesRequireExecutableReference() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "nodes":[
                    {"id":"tool","type":"TOOL","config":{"inputMapping":{}}},
                    {"id":"capability","type":"TOOL","config":{}}
                  ],
                  "edges":[{"from":"tool","to":"capability"}],
                  "entryNodeId":"tool",
                  "exitNodeIds":["capability"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(result.errors().stream()
                .filter(item -> "GRAPH_TOOL_REF_REQUIRED".equals(item.code()))
                .map(RuntimeWorkflowReleaseValidationResult.Item::nodeId)
                .toList()
                .containsAll(java.util.List.of("tool", "capability")));
    }

    @Test
    void toolReferenceRejectsNestedConfigurationEvenWhenARefWasSelected() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "nodes":[
                    {"id":"tool","type":"TOOL","ref":{"qualifiedName":"orders:query"}},
                    {"id":"capability","type":"TOOL","ref":{"qualifiedName":"orders:query"},"config":{
                      "toolConfig":{"ref":{"qualifiedName":"orders:submit"}}
                    }}
                  ],
                  "edges":[{"from":"tool","to":"capability"}],
                  "entryNodeId":"tool",
                  "exitNodeIds":["capability"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(hasError(result, "GRAPH_NODE_CONFIG_UNSUPPORTED"));
        assertFalse(hasError(result, "GRAPH_TOOL_REF_REQUIRED"));
    }

    @Test
    void classifierConfigProvidesStrategyModelClassesAndRoutes() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "nodes":[
                    {"id":"classifier","type":"INTENT_CLASSIFIER","config":{
                      "strategy":"LLM",
                      "modelInstanceId":"classifier-model",
                      "classes":[
                        {"id":"search","keywords":["查询"]},
                        {"id":"reset","keywords":["重置"]}
                      ],
                      "defaultRoute":"else"
                    }},
                    {"id":"search-answer","type":"ANSWER"},
                    {"id":"reset-answer","type":"ANSWER"},
                    {"id":"fallback-answer","type":"ANSWER"}
                  ],
                  "edges":[
                    {"from":"classifier","to":"search-answer","condition":"search"},
                    {"from":"classifier","to":"reset-answer","condition":"route:reset"},
                    {"from":"classifier","to":"fallback-answer","condition":"else"}
                  ],
                  "entryNodeId":"classifier",
                  "exitNodeIds":["search-answer","reset-answer","fallback-answer"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertTrue(result.valid());
        assertFalse(hasError(result, "GRAPH_MODEL_INSTANCE_REQUIRED"));
        assertFalse(hasWarning(result, "GRAPH_CLASSIFIER_CLASS_ROUTE_MISSING"));
        assertFalse(hasWarning(result, "GRAPH_CLASSIFIER_DEFAULT_ROUTE_MISSING"));
    }

    @Test
    void classifierRequiresNonEmptyClassesWithUniqueIds() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity missingClasses = workflow("""
                {
                  "nodes":[{"id":"classifier","type":"INTENT_CLASSIFIER","config":{"strategy":"KEYWORD"}}],
                  "edges":[],
                  "entryNodeId":"classifier",
                  "exitNodeIds":["classifier"]
                }
                """);
        RuntimeWorkflowDefinitionEntity emptyClasses = workflow("""
                {
                  "nodes":[{"id":"classifier","type":"INTENT_CLASSIFIER","config":{
                    "strategy":"KEYWORD",
                    "classes":[]
                  }}],
                  "edges":[],
                  "entryNodeId":"classifier",
                  "exitNodeIds":["classifier"]
                }
                """);
        RuntimeWorkflowDefinitionEntity invalidClassIds = workflow("""
                {
                  "nodes":[{"id":"classifier","type":"INTENT_CLASSIFIER","config":{
                    "strategy":"KEYWORD",
                    "classes":[{"id":""},{"id":"search"},{"id":"Search"}]
                  }}],
                  "edges":[],
                  "entryNodeId":"classifier",
                  "exitNodeIds":["classifier"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult missingResult = service.validate(missingClasses);
        RuntimeWorkflowReleaseValidationResult emptyResult = service.validate(emptyClasses);
        RuntimeWorkflowReleaseValidationResult invalidResult = service.validate(invalidClassIds);

        assertFalse(missingResult.valid());
        assertTrue(hasError(missingResult, "GRAPH_CLASSIFIER_CLASSES_REQUIRED"));
        assertFalse(emptyResult.valid());
        assertTrue(hasError(emptyResult, "GRAPH_CLASSIFIER_CLASSES_REQUIRED"));
        assertFalse(invalidResult.valid());
        assertTrue(hasError(invalidResult, "GRAPH_CLASSIFIER_CLASS_ID_EMPTY"));
        assertTrue(hasError(invalidResult, "GRAPH_CLASSIFIER_CLASS_ID_DUPLICATE"));
    }

    @Test
    void missingClassifierRouteEdgesBlockRelease() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "nodes":[
                    {"id":"classifier","type":"INTENT_CLASSIFIER","config":{
                      "strategy":"KEYWORD",
                      "classes":[{"id":"search","keywords":["查询"]}],
                      "defaultRoute":"else"
                    }},
                    {"id":"answer","type":"ANSWER"}
                  ],
                  "edges":[{"from":"classifier","to":"answer","condition":"always"}],
                  "entryNodeId":"classifier",
                  "exitNodeIds":["answer"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(hasError(result, "GRAPH_CLASSIFIER_CLASS_ROUTE_MISSING"));
        assertTrue(hasError(result, "GRAPH_CLASSIFIER_DEFAULT_ROUTE_MISSING"));
    }

    @Test
    void conditionRequiresEdgesForEveryGroupAndDefaultRoute() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "nodes":[
                    {"id":"judge","type":"IF_ELSE","config":{
                      "conditionGroups":[
                        {"id":"paid","conditions":[{"left":"status","operator":"equals","right":"PAID"}]},
                        {"id":"refunded","conditions":[{"left":"status","operator":"equals","right":"REFUNDED"}]}
                      ],
                      "defaultRoute":"else"
                    }},
                    {"id":"paid-answer","type":"ANSWER"}
                  ],
                  "edges":[{"from":"judge","to":"paid-answer","condition":"route:paid"}],
                  "entryNodeId":"judge",
                  "exitNodeIds":["paid-answer"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(hasError(result, "GRAPH_CONDITION_GROUP_ROUTE_MISSING"));
        assertTrue(hasError(result, "GRAPH_CONDITION_DEFAULT_ROUTE_MISSING"));
        assertTrue(result.errors().stream().anyMatch(item -> item.message().endsWith("refunded")));
    }

    @Test
    void conditionConfigAcceptsDirectRouteAndDefaultRouteToRealExitNodes() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "nodes":[
                    {"id":"judge","type":"IF_ELSE","config":{
                    "conditionGroups":[{"id":"paid","conditions":[
                      {"left":"status","operator":"equals","right":"PAID"}
                    ]}],
                    "defaultRoute":"else"
                    }},
                    {"id":"paid-answer","type":"ANSWER"},
                    {"id":"default-answer","type":"ANSWER"}
                  ],
                  "edges":[
                    {"from":"judge","to":"paid-answer","condition":"paid"},
                    {"from":"judge","to":"default-answer","condition":"route:default"}
                  ],
                  "entryNodeId":"judge",
                  "exitNodeIds":["paid-answer","default-answer"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertTrue(result.valid());
        assertFalse(hasError(result, "GRAPH_CONDITION_GROUP_ROUTE_MISSING"));
        assertFalse(hasError(result, "GRAPH_CONDITION_DEFAULT_ROUTE_MISSING"));
    }

    @Test
    void expressionParameterExtractRequiresFieldsButNotModel() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity valid = workflow("""
                {
                  "nodes":[{"id":"extract","type":"PARAMETER_EXTRACT","config":{
                    "extractMode":"expression",
                    "fields":[{"name":"owner","type":"string","source":"params.owner"}]
                  }}],
                  "edges":[],
                  "entryNodeId":"extract",
                  "exitNodeIds":["extract"]
                }
                """);
        RuntimeWorkflowDefinitionEntity missingFields = workflow("""
                {
                  "nodes":[{"id":"extract","type":"PARAMETER_EXTRACT","config":{
                    "extractMode":"expression",
                    "fields":[]
                  }}],
                  "edges":[],
                  "entryNodeId":"extract",
                  "exitNodeIds":["extract"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult validResult = service.validate(valid);
        RuntimeWorkflowReleaseValidationResult missingResult = service.validate(missingFields);

        assertTrue(validResult.valid());
        assertFalse(hasError(validResult, "GRAPH_MODEL_INSTANCE_REQUIRED"));
        assertFalse(missingResult.valid());
        assertTrue(hasError(missingResult, "GRAPH_PARAMETER_FIELDS_REQUIRED"));
    }

    @Test
    void rejectsIneffectiveWriteAndApprovalOptionsEvenWithDefaults() {
        var validator = service(mock(RuntimeControlCatalogClient.class));
        String graph = """
                {"nodes":[{"id":"n","type":"%s","config":{%s}}],
                 "entryNodeId":"n","exitNodeIds":["n"],"edges":[]}
                """;
        for (String invalid : List.of("\"mode\":\"append\"", "\"tags\":[]", "\"tags\":null")) {
            var write = workflow(graph.formatted("KNOWLEDGE_WRITE", "\"knowledgeBaseCode\":\"docs\"," + invalid));
            assertTrue(hasError(validator.validate(write), "GRAPH_NODE_CONFIG_UNSUPPORTED"));
        }
        String assigned = "\"approverMode\":\"ASSIGNED\",\"approverUsers\":[\"owner\"],\"approverRoles\":[\"sales\"]";
        assertFalse(hasError(validator.validate(workflow(graph.formatted("HUMAN_APPROVAL", assigned))),
                "GRAPH_NODE_CONFIG_UNSUPPORTED"));
        assertTrue(hasError(validator.validate(workflow(graph.formatted("HUMAN_APPROVAL", assigned + ",\"approvers\":[]"))),
                "GRAPH_NODE_CONFIG_UNSUPPORTED"));
    }

    @Test
    void extractModeIsExplicitEvenWithModelOrInstruction() {
        var validator = service(mock(RuntimeControlCatalogClient.class));
        String graph = """
                {"nodes":[{"id":"extract","type":"PARAMETER_EXTRACT","config":{
                  "fields":[{"name":"owner","type":"string"}],%s
                }}],"edges":[],"entryNodeId":"extract","exitNodeIds":["extract"]}
                """;
        for (String options : List.of("\"instruction\":\"extract\"", "\"modelInstanceId\":\"model\"",
                "\"extractMode\":null", "\"extractMode\":\"unknown\"", "\"extractMode\":\"LLM\"")) {
            var result = validator.validate(workflow(graph.formatted(options)));
            assertTrue(hasError(result, "GRAPH_NODE_CONFIG_UNSUPPORTED"), () -> result.errors().toString());
        }
        var expression = validator.validate(workflow(graph.formatted(
                "\"extractMode\":\"expression\",\"instruction\":\"no model inference\"")));
        assertTrue(expression.valid(), () -> expression.errors().toString());
    }

    @Test
    void obsoleteNodeFieldsAreInvalidAloneAndAlongsideCanonicalFields() {
        var validator = service(mock(RuntimeControlCatalogClient.class));
        String graph = """
                {"nodes":[{"id":"n","type":"%s","config":{%s"%s":null}}],
                 "entryNodeId":"n","exitNodeIds":["n"],"edges":[]}
                """;
        for (var test : List.of(
                List.of("TEMPLATE", "content", "\"template\":\"text\","),
                List.of("VARIABLE_AGGREGATOR", "mode", "\"aggregateMode\":\"array\","),
                List.of("IF_ELSE", "groups", "\"conditionGroups\":[],"),
                List.of("IF_ELSE", "cases", "\"conditionGroups\":[],"),
                List.of("PARAMETER_EXTRACT", "parameters", "\"extractMode\":\"llm\",\"fields\":[],"),
                List.of("PARAMETER_EXTRACT", "mode", "\"extractMode\":\"expression\","),
                List.of("PARAMETER_EXTRACT", "input", "\"extractMode\":\"expression\",\"inputExpression\":\"input\","),
                List.of("INTENT_CLASSIFIER", "categories", "\"classes\":[],"),
                List.of("INTENT_CLASSIFIER", "input", "\"inputExpression\":\"input\","))) {
            for (String canonical : List.of("", test.get(2))) {
                var result = validator.validate(workflow(graph.formatted(test.get(0), canonical, test.get(1))));
                assertTrue(hasError(result, "GRAPH_NODE_CONFIG_UNSUPPORTED"), () -> test + ": " + result.errors());
            }
        }
    }

    @Test
    void llmParameterExtractRequiresModelInstance() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "nodes":[{"id":"extract","type":"PARAMETER_EXTRACT","config":{
                    "extractMode":"llm",
                    "fields":[{"name":"owner","type":"string"}]
                  }}],
                  "edges":[],
                  "entryNodeId":"extract",
                  "exitNodeIds":["extract"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(hasError(result, "GRAPH_MODEL_INSTANCE_REQUIRED"));
    }

    @Test
    void llmParameterExtractCannotHideNodeOutputBehindCustomUserPrompt() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity invalid = workflow("""
                {
                  "nodes":[{"id":"extract","type":"PARAMETER_EXTRACT","config":{
                    "extractMode":"llm",
                    "modelInstanceId":"model-1",
                    "inputExpression":"nodeOutput.lookup",
                    "userPrompt":"目标名称：{{ params.name }}",
                    "fields":[{"name":"id","type":"string","required":true}]
                  }}],
                  "edges":[],
                  "entryNodeId":"extract",
                  "exitNodeIds":["extract"]
                }
                """);
        RuntimeWorkflowDefinitionEntity valid = workflow("""
                {
                  "nodes":[{"id":"extract","type":"PARAMETER_EXTRACT","config":{
                    "extractMode":"llm",
                    "modelInstanceId":"model-1",
                    "inputExpression":"nodeOutput.lookup",
                    "userPrompt":"目标名称：{{ params.name }}；列表：{{ nodeOutput.lookup }}",
                    "fields":[{"name":"id","type":"string","required":true}]
                  }}],
                  "edges":[],
                  "entryNodeId":"extract",
                  "exitNodeIds":["extract"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult invalidResult = service.validate(invalid);
        RuntimeWorkflowReleaseValidationResult validResult = service.validate(valid);

        assertTrue(hasError(invalidResult, "GRAPH_PARAMETER_USER_PROMPT_INPUT_MISSING"));
        assertFalse(hasError(validResult, "GRAPH_PARAMETER_USER_PROMPT_INPUT_MISSING"));
    }

    @Test
    void pageActionValidatesAgainstControlInternalCatalogApi() {
        RuntimeControlCatalogClient client = mock(RuntimeControlCatalogClient.class);
        RuntimeWorkflowReleaseValidationService service = service(client);
        when(client.getPageAction("demo", "orders", "open"))
                .thenReturn(activePageAction());
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "nodes":[{"id":"open","type":"PAGE_ACTION","config":{"projectCode":"demo","pageKey":"orders","actionKey":"open"}}],
                  "edges":[],
                  "entryNodeId":"open",
                  "exitNodeIds":["open"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertTrue(result.valid());
        assertFalse(hasWarning(result, "GRAPH_NODE_BETA"));
        assertFalse(hasError(result, "GRAPH_NODE_NOT_PUBLISHABLE"));
    }

    @Test
    void pageActionChecksRequiredArgumentsAgainstOnlyTheEffectiveMapping() {
        var client = mock(RuntimeControlCatalogClient.class);
        var service = service(client);
        when(client.getPageAction("demo", "orders", "open"))
                .thenReturn(pageAction("open", Map.of("required", java.util.List.of("id")), Map.of()));
        var graph = """
                {"nodes":[{"id":"open","type":"PAGE_ACTION","config":{"projectCode":"demo","pageKey":"orders",
                  "actionKey":"open","inputMapping":%s,"args":{"id":42}}}],
                 "edges":[],"entryNodeId":"open","exitNodeIds":["open"]}
                """;
        assertTrue(hasError(service.validate(workflow(graph.formatted("{\"other\":1}"))),
                "GRAPH_PAGE_ACTION_ARGS_REQUIRED_MISSING"));
        assertTrue(service.validate(workflow(graph.formatted("{}"))).valid());
    }


    @Test
    void pageActionNodeOutputRejectsASecondUndeclaredDataWrapper() {
        RuntimeControlCatalogClient client = mock(RuntimeControlCatalogClient.class);
        RuntimeWorkflowReleaseValidationService service = service(client);
        when(client.getPageAction("demo", "orders", "readDetail"))
                .thenReturn(pageAction(
                        "readDetail",
                        Map.of(),
                        Map.of(
                                "type", "object",
                                "properties", Map.of("id", Map.of("type", "string")))));
        when(client.getPageAction("demo", "orders", "close"))
                .thenReturn(pageAction(
                        "close",
                        Map.of("type", "object", "required", List.of("id")),
                        Map.of("type", "object")));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "nodes":[
                    {"id":"read","type":"PAGE_ACTION","config":{"projectCode":"demo","pageKey":"orders","actionKey":"readDetail"}},
                    {"id":"close","type":"PAGE_ACTION","config":{"projectCode":"demo","pageKey":"orders","actionKey":"close","args":{"id":"nodeOutput.read.data.id"}}}
                  ],
                  "edges":[{"from":"read","to":"close","condition":"always"}],
                  "entryNodeId":"read",
                  "exitNodeIds":["close"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(hasError(result, "GRAPH_PAGE_ACTION_OUTPUT_DATA_REDUNDANT"));
    }

    @Test
    void pageActionNodeOutputAllowsDataWhenBusinessSchemaDeclaresThatProperty() {
        RuntimeControlCatalogClient client = mock(RuntimeControlCatalogClient.class);
        RuntimeWorkflowReleaseValidationService service = service(client);
        when(client.getPageAction("demo", "orders", "readEnvelope"))
                .thenReturn(pageAction(
                        "readEnvelope",
                        Map.of(),
                        Map.of(
                                "type", "object",
                                "properties", Map.of(
                                        "data", Map.of(
                                                "type", "object",
                                                "properties", Map.of("id", Map.of("type", "string")))))));
        when(client.getPageAction("demo", "orders", "close"))
                .thenReturn(pageAction(
                        "close",
                        Map.of("type", "object", "required", List.of("id")),
                        Map.of("type", "object")));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "nodes":[
                    {"id":"read","type":"PAGE_ACTION","config":{"projectCode":"demo","pageKey":"orders","actionKey":"readEnvelope"}},
                    {"id":"close","type":"PAGE_ACTION","config":{"projectCode":"demo","pageKey":"orders","actionKey":"close","args":{"id":"nodeOutput.read.data.id"}}}
                  ],
                  "edges":[{"from":"read","to":"close","condition":"always"}],
                  "entryNodeId":"read",
                  "exitNodeIds":["close"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(hasError(result, "GRAPH_PAGE_ACTION_OUTPUT_DATA_REDUNDANT"));
    }

    @Test
    void missingPageActionCatalogFails() {
        RuntimeControlCatalogClient client = mock(RuntimeControlCatalogClient.class);
        RuntimeWorkflowReleaseValidationService service = service(client);
        when(client.getPageAction("demo", "orders", "open"))
                .thenReturn(null);
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "nodes":[{"id":"open","type":"PAGE_ACTION","config":{"projectCode":"demo","pageKey":"orders","actionKey":"open"}}],
                  "edges":[],
                  "entryNodeId":"open",
                  "exitNodeIds":["open"]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(hasError(result, "GRAPH_PAGE_ACTION_CATALOG_MISSING"));
    }

    @Test
    void phase1NodesValidConfigCanPublishIncludingKnowledgeHttp() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "entryNodeId":"assign",
                  "nodes":[
                    {"id":"assign","type":"VARIABLE_ASSIGN","config":{"assignments":{"var.count":1,"var.flag":true}}},
                    {"id":"tpl","type":"TEMPLATE","config":{"template":"hi {{ var.count }}","outputAlias":"tpl_out"}},
                    {"id":"agg","type":"VARIABLE_AGGREGATOR","config":{"aggregateMode":"object","items":[{"name":"a","source":"var.count"}]}},
                    {"id":"kb","type":"KNOWLEDGE_RETRIEVAL","config":{"knowledgeBaseCodes":["kb1"],"query":"input","searchMode":"hybrid"}},
                    {"id":"http","type":"HTTP_REQUEST","config":{"method":"GET","url":"https://example.com/api"}},
                    {"id":"answer","type":"ANSWER","config":{"template":"done"}}
                  ],
                  "edges":[
                    {"from":"assign","to":"tpl","condition":"always"},
                    {"from":"tpl","to":"agg","condition":"always"},
                    {"from":"agg","to":"kb","condition":"always"},
                    {"from":"kb","to":"http","condition":"always"},
                    {"from":"http","to":"answer","condition":"always"}
                  ],
                  "exitNodeIds":["answer"]
                }
                """);
        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);
        assertFalse(result.valid());
        assertTrue(hasError(result, "GRAPH_KNOWLEDGE_EVIDENCE_POLICY_INVALID"));
        workflow.setGraphSpecJson(workflow.getGraphSpecJson().replace("\"searchMode\"", "\"evidencePolicy\":\"OPTIONAL\",\"searchMode\""));
        var optional = service.validate(workflow);
        assertTrue(optional.valid(), () -> optional.errors().toString());
    }

    @Test
    void requiredKnowledgeRequiresBothExplicitRoutesAndRejectsFallbackEdge() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "entryNodeId":"kb",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"kb","type":"KNOWLEDGE_RETRIEVAL","config":{
                      "knowledgeBaseCodes":["kb1"],
                      "query":"input",
                      "evidencePolicy":"REQUIRED"
                    }},
                    {"id":"answer","type":"ANSWER","config":{"template":"done"}}
                  ],
                  "edges":[{"from":"kb","to":"answer","condition":"always"}]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(hasError(result, "GRAPH_KNOWLEDGE_EVIDENCE_ROUTE_MISSING"));
        assertTrue(hasError(result, "GRAPH_KNOWLEDGE_NO_EVIDENCE_ROUTE_MISSING"));
        assertTrue(hasError(result, "GRAPH_KNOWLEDGE_EVIDENCE_FALLBACK_UNSAFE"));
    }

    @Test
    void requiredKnowledgeWithEvidenceAndNoEvidenceRoutesCanPublish() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "entryNodeId":"kb",
                  "exitNodeIds":["evidence","no_evidence"],
                  "nodes":[
                    {"id":"kb","type":"KNOWLEDGE_RETRIEVAL","config":{
                      "knowledgeBaseCodes":["kb1"],
                      "query":"input",
                      "evidencePolicy":"REQUIRED"
                    }},
                    {"id":"evidence","type":"ANSWER","config":{"template":"found"}},
                    {"id":"no_evidence","type":"ANSWER","config":{"template":"not found"}}
                  ],
                  "edges":[
                    {"from":"kb","to":"evidence","condition":"route:evidence"},
                    {"from":"kb","to":"no_evidence","condition":"route:no_evidence"}
                  ]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertTrue(result.valid(), () -> result.errors().toString());
    }

    @Test
    void requiredKnowledgeNoEvidenceRouteCannotTargetLlm() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "entryNodeId":"kb",
                  "exitNodeIds":["evidence","unsafe_llm"],
                  "nodes":[
                    {"id":"kb","type":"KNOWLEDGE_RETRIEVAL","config":{
                      "knowledgeBaseCodes":["kb1"],
                      "query":"input",
                      "evidencePolicy":"REQUIRED"
                    }},
                    {"id":"evidence","type":"ANSWER","config":{"template":"found"}},
                    {"id":"unsafe_llm","type":"LLM","config":{"modelInstanceId":"model-1","messages":[{"role":"user","content":"guess"}]}}
                  ],
                  "edges":[
                    {"from":"kb","to":"evidence","condition":"route:evidence"},
                    {"from":"kb","to":"unsafe_llm","condition":"route:no_evidence"}
                  ]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(hasError(result, "GRAPH_KNOWLEDGE_NO_EVIDENCE_TARGET_UNSAFE"));
    }

    @Test
    void knowledgeEvidencePolicyRejectsUnknownValue() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {
                  "entryNodeId":"kb",
                  "exitNodeIds":["answer"],
                  "nodes":[
                    {"id":"kb","type":"KNOWLEDGE_RETRIEVAL","config":{
                      "knowledgeBaseCodes":["kb1"],
                      "query":"input",
                      "evidencePolicy":"invent"
                    }},
                    {"id":"answer","type":"ANSWER","config":{"template":"done"}}
                  ],
                  "edges":[{"from":"kb","to":"answer","condition":"always"}]
                }
                """);

        RuntimeWorkflowReleaseValidationResult result = service.validate(workflow);

        assertFalse(result.valid());
        assertTrue(hasError(result, "GRAPH_KNOWLEDGE_EVIDENCE_POLICY_INVALID"));
    }

    @Test
    void rejectsRetryOnNonRetryableNodeAndHttpNonIdempotentWithoutFlag() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity assignRetry = workflow("""
                {"entryNodeId":"assign","exitNodeIds":["answer"],"nodes":[
                  {"id":"assign","type":"VARIABLE_ASSIGN","retry":{"enabled":true,"maxAttempts":2},
                   "config":{"assignments":{"var.x":"input"}}},
                  {"id":"answer","type":"ANSWER","config":{"template":"x"}}
                ],"edges":[{"from":"assign","to":"answer","condition":"always"}]}
                """);
        assertTrue(hasError(service.validate(assignRetry), "GRAPH_RETRY_NOT_ALLOWED"));

        RuntimeWorkflowDefinitionEntity postRetry = workflow("""
                {"entryNodeId":"http","exitNodeIds":["answer"],"nodes":[
                  {"id":"http","type":"HTTP_REQUEST","retry":{"enabled":true,"maxAttempts":2},
                   "config":{"method":"POST","url":"https://example.com","bodyType":"json","body":"{}"}},
                  {"id":"answer","type":"ANSWER","config":{"template":"x"}}
                ],"edges":[{"from":"http","to":"answer","condition":"always"}]}
                """);
        assertTrue(hasError(service.validate(postRetry), "GRAPH_HTTP_RETRY_NON_IDEMPOTENT"));
    }

    @Test
    void rejectsAggregateDuplicateNameAndKnowledgeEmptyCodes() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity dup = workflow("""
                {"entryNodeId":"agg","exitNodeIds":["answer"],"nodes":[
                  {"id":"agg","type":"VARIABLE_AGGREGATOR","config":{"aggregateMode":"object",
                    "items":[{"name":"a","source":"input"},{"name":"a","source":"input"}]}},
                  {"id":"answer","type":"ANSWER","config":{"template":"x"}}
                ],"edges":[{"from":"agg","to":"answer","condition":"always"}]}
                """);
        assertTrue(hasError(service.validate(dup), "GRAPH_AGGREGATE_ITEM_NAME_DUPLICATE"));

        RuntimeWorkflowDefinitionEntity emptyKb = workflow("""
                {"entryNodeId":"kb","exitNodeIds":["answer"],"nodes":[
                  {"id":"kb","type":"KNOWLEDGE_RETRIEVAL","config":{"knowledgeBaseCodes":[],"query":"input"}},
                  {"id":"answer","type":"ANSWER","config":{"template":"x"}}
                ],"edges":[{"from":"kb","to":"answer","condition":"always"}]}
                """);
        assertTrue(hasError(service.validate(emptyKb), "GRAPH_KNOWLEDGE_BASE_REQUIRED"));
    }

    @Test
    void rejectsFallbackSelfLoop() {
        RuntimeWorkflowReleaseValidationService service = service(mock(RuntimeControlCatalogClient.class));
        RuntimeWorkflowDefinitionEntity workflow = workflow("""
                {"entryNodeId":"http","exitNodeIds":["answer"],"nodes":[
                  {"id":"http","type":"HTTP_REQUEST",
                   "errorPolicy":{"strategy":"FALLBACK","fallbackNodeId":"http"},
                   "config":{"method":"GET","url":"https://example.com"}},
                  {"id":"answer","type":"ANSWER","config":{"template":"x"}}
                ],"edges":[{"from":"http","to":"answer","condition":"always"}]}
                """);
        assertTrue(hasError(service.validate(workflow), "GRAPH_FALLBACK_SELF"));
    }

    @Test
    void collectInputMultiSelectWithDeclaredOptionsMatchesTheRuntimeContract() {
        var result = service(mock(RuntimeControlCatalogClient.class)).validate(multiSelectWorkflow(
                ",\"options\":[{\"value\":\"a\",\"label\":\"甲\"},{\"value\":\"b\",\"label\":\"乙\"}]"));
        assertTrue(result.valid(), () -> result.errors().toString());
    }

    @Test
    void collectInputMultiSelectRequiresANonEmptyOptionList() {
        for (String options : List.of("", ",\"options\":[]", ",\"options\":\"a\"")) {
            var result = service(mock(RuntimeControlCatalogClient.class)).validate(multiSelectWorkflow(options));
            assertTrue(hasError(result, "GRAPH_INTERACTION_FIELD_OPTIONS_REQUIRED"),
                    () -> result.errors().toString());
        }
    }

    @Test
    void validMultiSelectCollectInputIsPublishable() {
        var result = service(mock(RuntimeControlCatalogClient.class)).validate(multiSelectWorkflow(
                ",\"options\":[{\"value\":\"a\",\"label\":\"甲\"}]"));
        assertFalse(hasError(result, "GRAPH_NODE_NOT_PUBLISHABLE"), () -> result.errors().toString());
    }

    private RuntimeWorkflowDefinitionEntity multiSelectWorkflow(String options) {
        return workflow("""
                {"entryNodeId":"ask","exitNodeIds":["answer"],"nodes":[
                  {"id":"ask","type":"INTERACTION","config":{"interactionType":"COLLECT_INPUT",
                    "fields":[{"key":"items","type":"multi_select","required":true%s}]}},
                  {"id":"answer","type":"ANSWER","config":{"template":"{{ items }}"}}
                ],"edges":[{"from":"ask","to":"answer"}]}
                """.formatted(options));
    }

    private RuntimeWorkflowReleaseValidationService service(RuntimeControlCatalogClient client) {
        return new RuntimeWorkflowReleaseValidationService(client, new ObjectMapper(),
                new com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry(),
                org.mockito.Mockito.mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService.class));
    }

    private boolean hasError(RuntimeWorkflowReleaseValidationResult result, String code) {
        return result.errors().stream().anyMatch(item -> code.equals(item.code()));
    }

    private boolean hasWarning(RuntimeWorkflowReleaseValidationResult result, String code) {
        return result.warnings().stream().anyMatch(item -> code.equals(item.code()));
    }

    private RuntimeWorkflowDefinitionEntity workflow(String graphSpecJson) {
        RuntimeWorkflowDefinitionEntity entity = new RuntimeWorkflowDefinitionEntity();
        entity.setId("wf-1");
        entity.setProjectCode("demo");
        entity.setKeySlug("orders");
        entity.setName("Orders");
        entity.setExecutionEngine("GRAPH_SPEC");
        entity.setGraphSpecJson(graphSpecJson);
        return entity;
    }

    private RuntimeWorkflowDefinitionEntity classifierWorkflow(String strategy) {
        return workflow("""
                {
                  "nodes":[{"id":"classifier","type":"INTENT_CLASSIFIER","config":{
                    "strategy":"%s",
                    "classes":[{"id":"search","keywords":["查询"]}],
                    "defaultRoute":"else"
                  }}],
                  "edges":[],
                  "entryNodeId":"classifier",
                  "exitNodeIds":["classifier"]
                }
                """.formatted(strategy));
    }

    private RuntimeControlCatalogClient.PageActionCatalogEntry activePageAction() {
        return new RuntimeControlCatalogClient.PageActionCatalogEntry(
                        1L, "demo", "orders", "open", null, null, "READ", false, null,
                        Map.of(), Map.of(), Map.of(), List.of(), null, Map.of(), "ACTIVE");
    }

    private RuntimeControlCatalogClient.PageActionCatalogEntry pageAction(
            String actionKey,
            Map<String, Object> inputSchema,
            Map<String, Object> outputSchema) {
        return new RuntimeControlCatalogClient.PageActionCatalogEntry(
                null,
                "demo",
                "orders",
                actionKey,
                actionKey,
                null,
                "READ",
                false,
                null,
                inputSchema,
                outputSchema,
                Map.of(),
                List.of(),
                null,
                Map.of(),
                "ACTIVE");
    }
}
