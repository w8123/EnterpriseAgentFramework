package com.enterprise.ai.runtime.workflow.proposal;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatRequest;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.workflow.layout.RuntimeWorkflowCanvasLayoutService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationResult;
import com.enterprise.ai.runtime.workflow.mutation.RuntimeWorkflowGraphMutationService;
import com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityDescriptor;
import com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeWorkflowProposalGenerationServiceTest {

    @Test
    void malformedArrayConfigReturnsFieldValidationInsteadOfLeakingJacksonConversionFailure() {
        for (String field : List.of("assignments", "inputMapping", "outputSchema")) {
            CapturingModelClient modelClient = new CapturingModelClient("""
                    {"entryNodeId":"result","exitNodeIds":["result"],"nodes":[{"id":"result","type":"VARIABLE_ASSIGN","label":"Count","config":{"%s":[{"count":"nodeOutput.dictionary_count"}]}}],"edges":[]}
                    """.formatted(field));
            ObjectMapper mapper = new ObjectMapper();
            RuntimeWorkflowProposalValidationService validation = validationService();
            var service = new RuntimeWorkflowProposalGenerationService(mapper, modelClient,
                    new RuntimeWorkflowCanvasLayoutService(mapper), validation,
                    new RuntimeWorkflowProposalRepairService(mapper, modelClient,
                            new RuntimeWorkflowGraphMutationService(mapper), validation));
            var result = service.generate(new RuntimeWorkflowProposalGenerationRequest(
                    "workflow-1", "Count", "Generate count", "orders", "model-1", "GENERAL",
                    List.of(), List.of(), List.of(), List.of()));
            assertTrue(result.validationErrors().stream().anyMatch(error -> error.contains(".config." + field + " must be a JSON object")));
            assertTrue(result.graphSpec().getNodes().isEmpty());
            assertFalse(result.validationErrors().toString().contains("LinkedHashMap"));
        }
    }

    @Test
    void generatesCanvasAndGraphSpecFromModelProposal() {
        CapturingModelClient modelClient = new CapturingModelClient("""
                {"entryNodeId":"collect_order","exitNodeIds":["answer"],"nodes":[{"id":"collect_order","type":"USER_INPUT","label":"Collect order","config":{"fields":[{"name":"orderNo","type":"string"}]}},{"id":"answer","type":"ANSWER","label":"Answer","config":{"template":"Order {{collect_order.orderNo}} received"}}],"edges":[{"from":"collect_order","to":"answer"}]}
                """);
        ObjectMapper objectMapper = new ObjectMapper();
        RuntimeWorkflowProposalValidationService validationService = validationService();
        RuntimeWorkflowGraphMutationService mutationService = new RuntimeWorkflowGraphMutationService(objectMapper);
        RuntimeWorkflowProposalGenerationService service = new RuntimeWorkflowProposalGenerationService(
                objectMapper,
                modelClient,
                new RuntimeWorkflowCanvasLayoutService(objectMapper),
                validationService,
                new RuntimeWorkflowProposalRepairService(objectMapper, modelClient, mutationService, validationService));
        RuntimeWorkflowProposalGenerationRequest request = new RuntimeWorkflowProposalGenerationRequest(
                "workflow-1",
                "Order Workflow",
                "Generate an order intake workflow",
                "orders",
                "model-1",
                "GENERAL",
                List.of(),
                List.of(),
                List.of(),
                List.of());

        RuntimeWorkflowProposalGenerationView result = service.generate(request);

        assertEquals("LLM_PROPOSAL", result.provider());
        assertTrue(result.validationErrors().isEmpty());
        assertEquals("collect_order", result.graphSpec().getEntryNodeId());
        assertEquals(2, result.graphSpec().getNodes().size());
        assertEquals(1, result.canvasSnapshot().get("layoutVersion"));
        assertFalse(result.canvasSnapshot().containsKey("graphCode"));
        assertFalse(node(result.canvasSnapshot(), "collect_order").containsKey("data"));
        assertEquals(88.0, x(node(result.canvasSnapshot(), "collect_order"))
                - x(node(result.canvasSnapshot(), "start")) - 240.0);
        assertEquals(centerY(node(result.canvasSnapshot(), "start")), centerY(node(result.canvasSnapshot(), "answer")));
        assertEquals("model-1", modelClient.requests.get(0).getModelInstanceId());
    }

    @Test
    void projectsNodesAddedByRepairIntoTheReturnedCanvas() {
        ObjectMapper mapper = new ObjectMapper();
        var validation = RuntimeWorkflowReleaseValidationResult.builder().build();
        GraphSpec repaired = GraphSpec.builder()
                .entryNodeId("repaired")
                .exitNodeIds(List.of("answer"))
                .node(GraphSpec.Node.builder().id("repaired").type("TEMPLATE")
                        .config(Map.of("template", "fixed")).build())
                .node(GraphSpec.Node.builder().id("answer").type("ANSWER")
                        .config(Map.of("template", "done")).build())
                .edge(GraphSpec.Edge.builder().id("fixed-edge").from("repaired").to("answer").build())
                .build();
        RuntimeWorkflowProposalRepairService repair = mock(RuntimeWorkflowProposalRepairService.class);
        when(repair.repair(any(), any(), any())).thenReturn(
                new RuntimeWorkflowProposalRepairService.RepairResult(repaired, validation, 1, List.of()));
        var model = new CapturingModelClient("""
                {"entryNodeId":"answer","exitNodeIds":["answer"],"nodes":[{"id":"answer","type":"ANSWER","label":"Answer","config":{"template":"done"}}],"edges":[]}
                """);
        var service = new RuntimeWorkflowProposalGenerationService(mapper, model,
                new RuntimeWorkflowCanvasLayoutService(mapper), validationService(), repair);

        var result = service.generate(new RuntimeWorkflowProposalGenerationRequest(
                "workflow-1", "Repaired", "Generate workflow", "orders", "model-1", "GENERAL",
                List.of(), List.of(), List.of(), List.of()));

        assertTrue(result.validationErrors().isEmpty());
        assertEquals(Set.of("start", "repaired", "answer", "end"),
                ((List<?>) result.canvasSnapshot().get("nodes")).stream()
                        .map(item -> String.valueOf(((Map<?, ?>) item).get("id")))
                        .collect(Collectors.toSet()));
        assertTrue(x(node(result.canvasSnapshot(), "repaired")) < x(node(result.canvasSnapshot(), "answer")));
    }

    @Test
    void returnsValidationErrorWithoutCallingModelWhenRequirementIsBlank() {
        CapturingModelClient modelClient = new CapturingModelClient("{}");
        ObjectMapper objectMapper = new ObjectMapper();
        RuntimeWorkflowProposalValidationService validationService = validationService();
        RuntimeWorkflowGraphMutationService mutationService = new RuntimeWorkflowGraphMutationService(objectMapper);
        RuntimeWorkflowProposalGenerationService service = new RuntimeWorkflowProposalGenerationService(
                objectMapper,
                modelClient,
                new RuntimeWorkflowCanvasLayoutService(objectMapper),
                validationService,
                new RuntimeWorkflowProposalRepairService(objectMapper, modelClient, mutationService, validationService));

        RuntimeWorkflowProposalGenerationView result = service.generate(new RuntimeWorkflowProposalGenerationRequest(
                "workflow-1",
                "Order Workflow",
                " ",
                "orders",
                "model-1",
                "GENERAL",
                List.of(),
                List.of(),
                List.of(),
                List.of()));

        assertEquals(List.of("请填写需求并选择模型；还没有模型的话先到模型中心添加"), result.validationErrors());
        assertTrue(modelClient.requests.isEmpty());
    }

    @Test
    void proposalPromptExposesPresentOutputAndRejectsBlockingInteractionVariant() throws Exception {
        CapturingModelClient modelClient = new CapturingModelClient("""
                {"entryNodeId":"ask","exitNodeIds":["answer"],"nodes":[{"id":"ask","type":"INTERACTION","label":"Ask","config":{"interactionType":"REVIEW_EDIT"}},{"id":"answer","type":"ANSWER","label":"Answer"}],"edges":[{"from":"ask","to":"answer"}]}
                """);
        ObjectMapper objectMapper = new ObjectMapper();
        RuntimeWorkflowProposalValidationService validationService = validationService();
        RuntimeWorkflowGraphMutationService mutationService = new RuntimeWorkflowGraphMutationService(objectMapper);
        RuntimeWorkflowNodeCapabilityRegistry registry = new RuntimeWorkflowNodeCapabilityRegistry();
        RuntimeWorkflowProposalGenerationService service = new RuntimeWorkflowProposalGenerationService(
                objectMapper,
                modelClient,
                new RuntimeWorkflowCanvasLayoutService(objectMapper),
                validationService,
                new RuntimeWorkflowProposalRepairService(objectMapper, modelClient, mutationService, validationService),
                registry);

        RuntimeWorkflowProposalGenerationView result = service.generate(new RuntimeWorkflowProposalGenerationRequest(
                "workflow-1",
                "Order Workflow",
                "Collect confirmation before answering",
                "orders",
                "model-1",
                "GENERAL",
                List.of(),
                List.of(),
                List.of(),
                List.of()));

        assertFalse(result.validationErrors().isEmpty());
        assertTrue(result.validationErrors().stream().anyMatch(item -> item.contains("WORKFLOW_NODE_VARIANT_NOT_AUTHORABLE")));

        String userPrompt = modelClient.requests.get(0).getMessages().stream()
                .filter(message -> "user".equals(message.getRole()))
                .map(ModelChatRequest.ChatMessage::getContent)
                .findFirst()
                .orElseThrow();
        String systemPrompt = modelClient.requests.get(0).getMessages().stream()
                .filter(message -> "system".equals(message.getRole()))
                .map(ModelChatRequest.ChatMessage::getContent)
                .findFirst()
                .orElseThrow();
        JsonNode nodeTypes = objectMapper.readTree(userPrompt).get("nodeTypes");
        Set<String> promptTypes = new HashSet<>();
        nodeTypes.forEach(item -> promptTypes.add(item.get("type").asText()));
        Set<String> authorable = registry.aiAuthoringCatalog().stream()
                .map(RuntimeWorkflowNodeCapabilityDescriptor::type)
                .collect(Collectors.toSet());
        assertEquals(authorable, promptTypes);
        assertTrue(promptTypes.contains("KNOWLEDGE_RETRIEVAL"));
        assertTrue(promptTypes.contains("HTTP_REQUEST"));
        assertTrue(promptTypes.contains("LOOP"));
        assertTrue(promptTypes.contains("INTERACTION"));
        assertTrue(promptTypes.contains("HUMAN_APPROVAL"));
        assertTrue(promptTypes.contains("MCP_CALL"));
        assertTrue(systemPrompt.contains("Authorable canonical node types"));
        assertTrue(systemPrompt.contains("Closed / non-authorable types are forbidden"));
        assertTrue(systemPrompt.contains("config.interactionType=PRESENT_OUTPUT"));
        assertTrue(systemPrompt.contains("COLLECT_INPUT"));
        assertTrue(systemPrompt.contains("USER_CHOICE"));
        assertTrue(systemPrompt.contains("CONFIRM_ACTION"));
        assertTrue(systemPrompt.contains("MCP_CALL"));
        assertTrue(systemPrompt.contains("SET_CONVERSATION_VARIABLES"));
        assertTrue(systemPrompt.contains("config.evidencePolicy to REQUIRED"));
        assertTrue(systemPrompt.contains("route:no_evidence"));
        assertTrue(systemPrompt.contains("must not ask an LLM to invent an answer"));
        assertFalse(systemPrompt.contains("INTERACTION(confirm_action)"));
        assertFalse(systemPrompt.contains("|approval|"));
    }

    @Test
    void confirmRequiredPageActionKeepsPreExecutionConfirmSemantics() throws Exception {
        CapturingModelClient modelClient = new CapturingModelClient("""
                {"entryNodeId":"input","exitNodeIds":["answer"],"nodes":[
                  {"id":"input","type":"USER_INPUT","label":"Input"},
                  {"id":"open","type":"PAGE_ACTION","label":"Open","config":{"ref":"openRowAction"}},
                  {"id":"answer","type":"ANSWER","label":"Answer","config":{"template":"已处理"}}
                ],"edges":[
                  {"from":"input","to":"open"},
                  {"from":"open","to":"answer"}
                ]}
                """);
        ObjectMapper objectMapper = new ObjectMapper();
        RuntimeWorkflowProposalValidationService validationService = validationService();
        RuntimeWorkflowGraphMutationService mutationService = new RuntimeWorkflowGraphMutationService(objectMapper);
        RuntimeWorkflowProposalGenerationService service = new RuntimeWorkflowProposalGenerationService(
                objectMapper,
                modelClient,
                new RuntimeWorkflowCanvasLayoutService(objectMapper),
                validationService,
                new RuntimeWorkflowProposalRepairService(objectMapper, modelClient, mutationService, validationService));

        RuntimeWorkflowProposalResourceView pageAction = new RuntimeWorkflowProposalResourceView(
                "PAGE_ACTION",
                "openRowAction",
                "demo.orders.openRowAction",
                null,
                "orders",
                "Open row",
                Map.of(
                        "projectCode", "orders",
                        "pageKey", "orders",
                        "actionKey", "openRowAction",
                        "confirmRequired", true));

        RuntimeWorkflowProposalGenerationView result = service.generate(new RuntimeWorkflowProposalGenerationRequest(
                "workflow-1",
                "Page Workflow",
                "Open a table row with confirmation",
                "orders",
                "model-1",
                "PAGE_ASSISTANT",
                List.of(),
                List.of(),
                List.of(),
                List.of(pageAction)));

        assertTrue(result.validationErrors().isEmpty(), String.valueOf(result.validationErrors()));
        Object confirm = result.graphSpec().getNodes().stream()
                .filter(node -> "PAGE_ACTION".equals(node.getType()))
                .findFirst()
                .orElseThrow()
                .getConfig()
                .get("confirm");
        assertEquals(true, confirm);

        String systemPrompt = modelClient.requests.get(0).getMessages().stream()
                .filter(message -> "system".equals(message.getRole()))
                .map(ModelChatRequest.ChatMessage::getContent)
                .findFirst()
                .orElseThrow();
        assertTrue(systemPrompt.contains("Page Bridge performs pre-execution confirmation")
                || systemPrompt.contains("Page Bridge confirms before execution"));
        assertFalse(systemPrompt.contains("ask the user to reconfirm"));
        assertFalse(systemPrompt.contains("动作后再要求确认"));
        assertFalse(systemPrompt.contains("let ANSWER state the action result or ask the user to reconfirm"));
        assertTrue(systemPrompt.contains("Do not emit blocking INTERACTION or HUMAN_APPROVAL"));
        assertTrue(systemPrompt.contains("Every branch that returns structured read data must end with INTERACTION/PRESENT_OUTPUT"));
        assertFalse(systemPrompt.contains("INTERACTION(confirm_action)"));
    }

    @Test
    void acceptsAndNormalizesDisplayOnlyPresentOutputProposal() {
        CapturingModelClient modelClient = new CapturingModelClient("""
                {"entryNodeId":"answer","exitNodeIds":["display"],"nodes":[
                  {"id":"answer","type":"ANSWER","label":"Answer","config":{"template":"ok"}},
                  {"id":"display","type":"INTERACTION","label":"Display","config":{"interactionType":"present-output","component":"list_card","dataExpression":"nodeOutput.answer"}}
                ],"edges":[{"from":"answer","to":"display"}]}
                """);
        ObjectMapper objectMapper = new ObjectMapper();
        RuntimeWorkflowProposalValidationService validationService = validationService();
        RuntimeWorkflowGraphMutationService mutationService = new RuntimeWorkflowGraphMutationService(objectMapper);
        RuntimeWorkflowProposalGenerationService service = new RuntimeWorkflowProposalGenerationService(
                objectMapper,
                modelClient,
                new RuntimeWorkflowCanvasLayoutService(objectMapper),
                validationService,
                new RuntimeWorkflowProposalRepairService(objectMapper, modelClient, mutationService, validationService),
                new RuntimeWorkflowNodeCapabilityRegistry());

        RuntimeWorkflowProposalGenerationView result = service.generate(new RuntimeWorkflowProposalGenerationRequest(
                "workflow-1", "Order Workflow", "展示查询结果", "orders", "model-1", "GENERAL",
                List.of(), List.of(), List.of(), List.of()));

        assertTrue(result.validationErrors().isEmpty(), String.valueOf(result.validationErrors()));
        Map<String, Object> config = result.graphSpec().getNodes().stream()
                .filter(node -> "INTERACTION".equals(node.getType()))
                .findFirst()
                .orElseThrow()
                .getConfig();
        assertEquals("PRESENT_OUTPUT", config.get("interactionType"));
        assertEquals("card_only", ((Map<?, ?>) config.get("presentation")).get("mode"));
        assertEquals(false, ((Map<?, ?>) config.get("behavior")).get("blocking"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> node(Map<String, Object> canvas, String nodeId) {
        return ((List<Map<String, Object>>) canvas.get("nodes")).stream()
                .filter(item -> nodeId.equals(item.get("id")))
                .findFirst()
                .orElseThrow();
    }

    private RuntimeWorkflowProposalValidationService validationService() {
        RuntimeWorkflowProposalValidationService service = mock(RuntimeWorkflowProposalValidationService.class);
        when(service.validate(
                nullable(String.class),
                nullable(String.class),
                nullable(String.class),
                nullable(String.class),
                any(com.enterprise.ai.agent.graph.GraphSpec.class)))
                .thenReturn(RuntimeWorkflowReleaseValidationResult.builder().build());
        return service;
    }

    @Test
    void finalKnowledgeConfigSerializationOmitsDirectReturnFields() throws Exception {
        ObjectMapper objectMapper = new ObjectMapper();
        var model = new CapturingModelClient("""
                {"entryNodeId":"lookup","exitNodeIds":["lookup"],"nodes":[{"id":"lookup","type":"KNOWLEDGE_RETRIEVAL","label":"Lookup","config":{"knowledgeBaseCodes":["kb1"],"query":"input","directReturnEnabled":true,"directReturnThreshold":0.9}}],"edges":[]}
                """);
        var validation = validationService();
        RuntimeWorkflowProposalGenerationService service = new RuntimeWorkflowProposalGenerationService(
                objectMapper,
                model,
                new RuntimeWorkflowCanvasLayoutService(objectMapper),
                validation,
                new RuntimeWorkflowProposalRepairService(objectMapper, model,
                        new RuntimeWorkflowGraphMutationService(objectMapper), validation));
        var result = service.generate(new RuntimeWorkflowProposalGenerationRequest(
                "workflow-1", "Knowledge", "Generate knowledge lookup", "orders", "model-1", "GENERAL",
                List.of(), List.of(), List.of(), List.of()));
        Map<String, Object> config = result.graphSpec().getNodes().get(0).getConfig();
        String json = objectMapper.writeValueAsString(config);
        assertFalse(json.contains("directReturnEnabled"));
        assertFalse(json.contains("directReturnThreshold"));
        assertFalse(config.containsKey("directReturnEnabled"));
        assertFalse(config.containsKey("directReturnThreshold"));
        assertEquals("REQUIRED", config.get("evidencePolicy"));
    }

    @Test
    void acceptsStructuredLlmOutputSchemaVariableOperationsAndIntermediateAnswerInProposal() {
        ObjectMapper objectMapper = new ObjectMapper();
        var model = new CapturingModelClient("""
                {
                  "summary": "结构化风控与中间播报流",
                  "entryNodeId": "assess",
                  "exitNodeIds": ["final_reply"],
                  "nodes": [
                    {
                      "id": "assess",
                      "type": "LLM",
                      "label": "风控分析",
                      "config": {
                        "outputFormat": "json",
                        "structuredOutput": true,
                        "strictJsonSchema": true,
                        "outputSchema": [
                          {"name": "riskLevel", "type": "string", "required": true, "description": "风险等级"},
                          {"name": "score", "type": "number", "required": true, "description": "分数"}
                        ],
                        "contextVariables": ["params.orderId"],
                        "userPrompt": "分析订单 {{ params.orderId }}"
                      }
                    },
                    {
                      "id": "track",
                      "type": "VARIABLE_ASSIGN",
                      "label": "记录标签",
                      "config": {
                        "operations": [
                          {"target": "tags", "operator": "append", "value": "checked"},
                          {"target": "count", "operator": "increment", "value": 1}
                        ]
                      }
                    },
                    {
                      "id": "progress",
                      "type": "ANSWER",
                      "label": "阶段播报",
                      "config": {
                        "template": "风险等级：{{ nodeOutput.assess.riskLevel }}，正在生成建议...",
                        "continueAfterAnswer": true
                      }
                    },
                    {
                      "id": "final_reply",
                      "type": "ANSWER",
                      "label": "最终答复",
                      "config": {
                        "template": "完成，共处理 {{ var.count }} 次"
                      }
                    }
                  ],
                  "edges": [
                    {"from": "assess", "to": "track", "condition": "always"},
                    {"from": "track", "to": "progress", "condition": "always"},
                    {"from": "progress", "to": "final_reply", "condition": "always"}
                  ]
                }
                """);
        var validation = validationService();
        RuntimeWorkflowProposalGenerationService service = new RuntimeWorkflowProposalGenerationService(
                objectMapper,
                model,
                new RuntimeWorkflowCanvasLayoutService(objectMapper),
                validation,
                new RuntimeWorkflowProposalRepairService(objectMapper, model,
                        new RuntimeWorkflowGraphMutationService(objectMapper), validation));

        var result = service.generate(new RuntimeWorkflowProposalGenerationRequest(
                "workflow-phase2", "Risk Flow", "输出结构化风险评估并播报进度", "orders", "model-1", "GENERAL",
                List.of(), List.of(), List.of(), List.of()));

        assertTrue(result.validationErrors().isEmpty(), "Unexpected validation errors: " + result.validationErrors());
        assertEquals(4, result.graphSpec().getNodes().size());
        GraphSpec.Node assess = result.graphSpec().getNodes().stream()
                .filter(n -> "assess".equals(n.getId())).findFirst().orElseThrow();
        assertTrue(assess.getConfig().get("outputSchema") instanceof List<?>);
        assertEquals(2, ((List<?>) assess.getConfig().get("outputSchema")).size());
        assertEquals(List.of("params.orderId"), assess.getConfig().get("contextVariables"));

        GraphSpec.Node track = result.graphSpec().getNodes().stream()
                .filter(n -> "track".equals(n.getId())).findFirst().orElseThrow();
        assertTrue(track.getConfig().get("operations") instanceof List<?>);

        GraphSpec.Node progress = result.graphSpec().getNodes().stream()
                .filter(n -> "progress".equals(n.getId())).findFirst().orElseThrow();
        assertEquals(Boolean.TRUE, progress.getConfig().get("continueAfterAnswer"));

        String sentSystemPrompt = model.requests.get(0).getMessages().stream()
                .filter(message -> "system".equals(message.getRole()))
                .map(ModelChatRequest.ChatMessage::getContent)
                .findFirst()
                .orElseThrow();
        assertTrue(sentSystemPrompt.contains("strictJsonSchema"));
        assertTrue(sentSystemPrompt.contains("continueAfterAnswer"));
        assertTrue(sentSystemPrompt.contains("config.operations"));
        assertTrue(sentSystemPrompt.contains("hits[0].content"));
    }

    @Test
    void preservesCollectInputUserChoiceMcpCallAndCanonicalHumanApprovalInProposal() {
        ObjectMapper objectMapper = new ObjectMapper();
        var model = new CapturingModelClient("""
                {
                  "summary": "多轮采集、选择、MCP 调用与审批流",
                  "entryNodeId": "collect_info",
                  "exitNodeIds": ["done", "rejected_ans", "timeout_ans"],
                  "nodes": [
                    {
                      "id": "collect_info",
                      "type": "INTERACTION",
                      "label": "采集工单信息",
                      "config": {
                        "interactionType": "COLLECT_INPUT",
                        "title": "请填写工单信息",
                        "fields": [{"key": "ticketId", "label": "工单号", "type": "string", "required": true}]
                      }
                    },
                    {
                      "id": "pick_plan",
                      "type": "INTERACTION",
                      "label": "选择处理方案",
                      "config": {
                        "interactionType": "USER_CHOICE",
                        "options": [
                          {"value": "fast", "label": "加急处理", "route": "urgent_branch"},
                          {"value": "normal", "label": "常规处理", "route": "normal_branch"}
                        ]
                      }
                    },
                    {
                      "id": "call_mcp",
                      "type": "MCP_CALL",
                      "label": "查询外部工单",
                      "config": {
                        "serverUrl": "https://mcp.example.com/sse",
                        "toolName": "get_ticket",
                        "inputMapping": {"id": "var.ticketId"}
                      }
                    },
                    {
                      "id": "approve_exec",
                      "type": "HUMAN_APPROVAL",
                      "label": "主管审批",
                      "config": {
                        "title": "确认执行",
                        "prompt": "确认执行工单 {{ var.ticketId }}",
                        "assigneeMode": "ASSIGNED",
                        "approverUserIds": ["alice"],
                        "timeoutAction": "route_timeout",
                        "timeoutSeconds": 600
                      }
                    },
                    {"id": "done", "type": "ANSWER", "label": "完成", "config": {"template": "已执行"}},
                    {"id": "rejected_ans", "type": "ANSWER", "label": "已拒绝", "config": {"template": "已取消"}},
                    {"id": "timeout_ans", "type": "ANSWER", "label": "超时", "config": {"template": "审批超时"}}
                  ],
                  "edges": [
                    {"from": "collect_info", "to": "pick_plan", "condition": "always"},
                    {"from": "pick_plan", "to": "call_mcp", "condition": "route:urgent_branch"},
                    {"from": "pick_plan", "to": "call_mcp", "condition": "route:normal_branch"},
                    {"from": "call_mcp", "to": "approve_exec", "condition": "always"},
                    {"from": "approve_exec", "to": "done", "condition": "route:approved"},
                    {"from": "approve_exec", "to": "rejected_ans", "condition": "route:rejected"},
                    {"from": "approve_exec", "to": "timeout_ans", "condition": "route:timeout"}
                  ]
                }
                """);
        var validation = validationService();
        RuntimeWorkflowProposalGenerationService service = new RuntimeWorkflowProposalGenerationService(
                objectMapper,
                model,
                new RuntimeWorkflowCanvasLayoutService(objectMapper),
                validation,
                new RuntimeWorkflowProposalRepairService(objectMapper, model,
                        new RuntimeWorkflowGraphMutationService(objectMapper), validation),
                new RuntimeWorkflowNodeCapabilityRegistry());

        var result = service.generate(new RuntimeWorkflowProposalGenerationRequest(
                "workflow-wave-b", "Ticket Flow", "采集工单并调用 MCP 后审批", "orders", "model-1", "GENERAL",
                List.of(), List.of(), List.of(), List.of()));

        assertTrue(result.validationErrors().isEmpty(), "Unexpected validation errors: " + result.validationErrors());
        assertTrue(result.placeholderNodes().isEmpty(), "Configured MCP_CALL must not become a placeholder: " + result.placeholderNodes());

        GraphSpec.Node collect = result.graphSpec().getNodes().stream()
                .filter(n -> "collect_info".equals(n.getId())).findFirst().orElseThrow();
        assertEquals("COLLECT_INPUT", collect.getConfig().get("interactionType"));
        assertEquals(true, ((Map<?, ?>) collect.getConfig().get("behavior")).get("blocking"));

        GraphSpec.Node choice = result.graphSpec().getNodes().stream()
                .filter(n -> "pick_plan".equals(n.getId())).findFirst().orElseThrow();
        assertEquals("USER_CHOICE", choice.getConfig().get("interactionType"));
        assertEquals(2, ((List<?>) choice.getConfig().get("options")).size());

        GraphSpec.Node mcp = result.graphSpec().getNodes().stream()
                .filter(n -> "call_mcp".equals(n.getId())).findFirst().orElseThrow();
        assertEquals(null, mcp.getRef(), "MCP_CALL must not emit a Tool CapabilityRef");
        assertEquals("https://mcp.example.com/sse", mcp.getConfig().get("serverUrl"));
        assertEquals("get_ticket", mcp.getConfig().get("toolName"));

        GraphSpec.Node approval = result.graphSpec().getNodes().stream()
                .filter(n -> "approve_exec".equals(n.getId())).findFirst().orElseThrow();
        assertEquals("ASSIGNED", approval.getConfig().get("approverMode"));
        assertEquals(List.of("alice"), approval.getConfig().get("approverUsers"));
        assertEquals("route_timeout", approval.getConfig().get("onTimeout"));
        assertFalse(approval.getConfig().containsKey("approvers"));
        assertFalse(approval.getConfig().containsKey("defaultRoute"));
    }

    @SuppressWarnings("unchecked")
    private double x(Map<String, Object> node) {
        return ((Number) ((Map<String, Object>) node.get("position")).get("x")).doubleValue();
    }

    @SuppressWarnings("unchecked")
    private double centerY(Map<String, Object> node) {
        double y = ((Number) ((Map<String, Object>) node.get("position")).get("y")).doubleValue();
        return y + 78.0;
    }

    private static final class CapturingModelClient implements RuntimeModelServiceClient {
        private final String answer;
        private final List<ModelChatRequest> requests = new ArrayList<>();

        private CapturingModelClient(String answer) {
            this.answer = answer;
        }

        @Override
        public ModelChatResult chat(ModelChatRequest request) {
            requests.add(request);
            return new ModelChatResult(0, "ok",
                    new ModelChatData(answer, "gpt-test", "openai", null, null, null, "stop"));
        }
    }
}
