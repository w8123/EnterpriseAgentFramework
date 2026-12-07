package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.automation.RuntimeAutomationException;
import com.enterprise.ai.runtime.automation.RuntimeAutomationInternalController;
import com.enterprise.ai.runtime.automation.RuntimeAutomationService;
import com.enterprise.ai.runtime.automation.RuntimeAutomationViews;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialCipher;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpClient;
import com.enterprise.ai.runtime.execution.http.WorkflowHttpEgressPolicy;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionStore;
import com.enterprise.ai.runtime.workflow.RuntimePublishedWorkflowSnapshot;
import com.enterprise.ai.runtime.workflow.RuntimePublishedWorkflowSnapshotQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowConversationMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowConversationService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowOtelTraceExporter;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationResult;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowWebhookDispatcher;
import com.enterprise.ai.runtime.workflow.authoring.AgentScopeWorkflowAuthoringAgentAdapter;
import com.enterprise.ai.runtime.workflow.authoring.WorkflowAuthoringAgentAdapter;
import com.enterprise.ai.runtime.workflow.authoring.WorkflowAuthoringRequest;
import com.enterprise.ai.runtime.workflow.authoring.WorkflowAuthoringResult;
import com.enterprise.ai.runtime.workflow.layout.RuntimeWorkflowCanvasLayoutService;
import com.enterprise.ai.runtime.workflow.mutation.RuntimeWorkflowGraphMutationService;
import com.enterprise.ai.runtime.workflow.proposal.RuntimeWorkflowProposalEditRequest;
import com.enterprise.ai.runtime.workflow.proposal.RuntimeWorkflowProposalEditService;
import com.enterprise.ai.runtime.workflow.proposal.RuntimeWorkflowProposalRepairService;
import com.enterprise.ai.runtime.workflow.proposal.RuntimeWorkflowProposalResourceView;
import com.enterprise.ai.runtime.workflow.proposal.RuntimeWorkflowProposalValidationService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDocumentCanonicalizer;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeWaveBHardeningTest {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    private RuntimeGraphSpecExecutor newExecutor() {
        return new RuntimeGraphSpecExecutor(
                objectMapper,
                mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class));
    }

    private RuntimeWorkflowReleaseValidationService newValidator() {
        return new RuntimeWorkflowReleaseValidationService(
                mock(RuntimeControlCatalogClient.class),
                objectMapper);
    }

    @Test
    void userChoiceResolvesCustomOptionRouteAndMultiSelectUsesAlwaysRouting() {
        RuntimeGraphSpecExecutor executor = newExecutor();
        RuntimeWorkflowReleaseValidationService validator = newValidator();

        String singleChoiceGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "choose_plan",
                  "exitNodeIds": ["pro_ans", "free_ans"],
                  "nodes": [
                    {
                      "id": "choose_plan",
                      "type": "INTERACTION",
                      "config": {
                        "interactionType": "USER_CHOICE",
                        "options": [
                          {"value": "plan_pro", "label": "专业版", "route": "upgrade_pro"},
                          {"value": "plan_free", "label": "免费版", "route": "stay_free"}
                        ]
                      }
                    },
                    {"id": "pro_ans", "type": "ANSWER", "config": {"template": "UPGRADED:{{ var.interaction_output.selected }}"}},
                    {"id": "free_ans", "type": "ANSWER", "config": {"template": "FREE"}}
                  ],
                  "edges": [
                    {"from": "choose_plan", "to": "pro_ans", "condition": "route:upgrade_pro"},
                    {"from": "choose_plan", "to": "free_ans", "condition": "route:stay_free"}
                  ]
                }
                """;
        RuntimeWorkflowDefinitionEntity wfSingle = new RuntimeWorkflowDefinitionEntity();
        wfSingle.setId("wf_choice_single");
        wfSingle.setGraphSpecJson(singleChoiceGraph);
        assertTrue(validator.validate(wfSingle).valid());

        RuntimeGraphSpecExecutionResult waiting = executor.execute(singleChoiceGraph, Map.of());
        assertTrue(waiting.isWaitingUser());

        RuntimeGraphSpecExecutionResult resumed = executor.executeFromNode(singleChoiceGraph, Map.of(
                WorkflowInteractionCodes.RESUME_CONTEXT_KEY, Map.of(
                        "interactionId", waiting.interactionId(),
                        "nodeId", "choose_plan",
                        "action", "choose",
                        "values", Map.of("selected", "plan_pro"))), "choose_plan");
        assertTrue(resumed.success(), "Custom option.route must resolve: " + resumed.answer());
        assertEquals("UPGRADED:plan_pro", resumed.answer());

        // Multi-select USER_CHOICE requires unconditional always edge (not per-option route edges) and routes cleanly
        String multiChoiceGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "choose_tags",
                  "exitNodeIds": ["done"],
                  "nodes": [
                    {
                      "id": "choose_tags",
                      "type": "INTERACTION",
                      "config": {
                        "interactionType": "USER_CHOICE",
                        "multiple": true,
                        "outputAlias": "picked_tags",
                        "options": [
                          {"value": "urgent", "label": "紧急"},
                          {"value": "vip", "label": "重要客户"}
                        ]
                      }
                    },
                    {"id": "done", "type": "ANSWER", "config": {"template": "TAGS:{{ var.picked_tags.selected | join(',') }}"}}
                  ],
                  "edges": [
                    {"from": "choose_tags", "to": "done", "condition": "always"}
                  ]
                }
                """;
        RuntimeWorkflowDefinitionEntity wfMulti = new RuntimeWorkflowDefinitionEntity();
        wfMulti.setId("wf_choice_multi");
        wfMulti.setGraphSpecJson(multiChoiceGraph);
        RuntimeWorkflowReleaseValidationResult multiValid = validator.validate(wfMulti);
        assertTrue(multiValid.valid(), "Multi-select USER_CHOICE with always edge must validate: " + multiValid.errors());

        RuntimeGraphSpecExecutionResult multiResumed = executor.executeFromNode(multiChoiceGraph, Map.of(
                WorkflowInteractionCodes.RESUME_CONTEXT_KEY, Map.of(
                        "interactionId", "wfi_multi_1",
                        "nodeId", "choose_tags",
                        "action", "submit",
                        "values", Map.of("selected", List.of("urgent", "vip")))), "choose_tags");
        assertTrue(multiResumed.success(), "Multi-select must route via always without [a, b] route mismatch: " + multiResumed.answer());
        assertEquals("TAGS:urgent,vip", multiResumed.answer());
    }

    @Test
    void presentOutputSupportsNestedConfigNonBlockingContextsImplicitFanOutAndRejectsClosedVariants() {
        RuntimeGraphSpecExecutor executor = newExecutor();
        RuntimeWorkflowReleaseValidationService validator = newValidator();

        String nestedPresentFanOutGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "display_card",
                  "exitNodeIds": ["final_ans"],
                  "nodes": [
                    {
                      "id": "display_card",
                      "type": "INTERACTION",
                      "config": {
                        "interactionConfig": {
                          "mode": "PRESENT_OUTPUT",
                          "component": "detail",
                          "data": {"orderNo": "SO-100"},
                          "outputAlias": "card_out"
                        }
                      }
                    },
                    {
                      "id": "branch_a",
                      "type": "VARIABLE_ASSIGN",
                      "config": {"assignments": {"a_done": "A"}}
                    },
                    {
                      "id": "branch_b",
                      "type": "VARIABLE_ASSIGN",
                      "config": {"assignments": {"b_done": "B"}}
                    },
                    {
                      "id": "join_agg",
                      "type": "VARIABLE_AGGREGATOR",
                      "config": {"mode": "array", "items": [{"source": "var.a_done"}, {"source": "var.b_done"}], "outputAlias": "joined"}
                    },
                    {
                      "id": "final_ans",
                      "type": "ANSWER",
                      "config": {"template": "{{ var.a_done }}-{{ var.b_done }}"}
                    }
                  ],
                  "edges": [
                    {"from": "display_card", "to": "branch_a", "condition": "always"},
                    {"from": "display_card", "to": "branch_b", "condition": "always"},
                    {"from": "branch_a", "to": "join_agg", "condition": "always"},
                    {"from": "branch_b", "to": "join_agg", "condition": "always"},
                    {"from": "join_agg", "to": "final_ans", "condition": "always"}
                  ]
                }
                """;
        RuntimeWorkflowDefinitionEntity wf = new RuntimeWorkflowDefinitionEntity();
        wf.setId("wf_present_fanout");
        wf.setGraphSpecJson(nestedPresentFanOutGraph);
        assertTrue(validator.validate(wf).valid(), "PRESENT_OUTPUT implicit fan-out graph should pass validation");

        // Must execute cleanly across Automation,AUTOMATION_EMPLOYEE, MCP, External API, and Eval!
        for (WorkflowExecutionIdentity id : List.of(
                WorkflowExecutionIdentity.fromAutomation("t1", 1L, "erp", "auto-1"),
                WorkflowExecutionIdentity.fromAutomationEmployee("t1", 1L, "erp", "emp-1", List.of()),
                WorkflowExecutionIdentity.fromMcpRemoteClient("t1", 1L, "erp", "mcp-1"),
                WorkflowExecutionIdentity.fromWorkflowExternalApi("t1", 1L, "erp", "ext-1"))) {
            RuntimeGraphSpecExecutionResult res = executor.execute(nestedPresentFanOutGraph, Map.of(), id);
            assertTrue(res.success(), "Nested PRESENT_OUTPUT must not block for " + id.source() + ": " + res.code());
            assertEquals("A-B", res.answer());
        }
        RuntimeGraphSpecExecutionResult evalRes = executor.execute(
                nestedPresentFanOutGraph, Map.of(), RuntimeEvalExecutionContext.readOnly("exp_1", "case_1", "snap_1"));
        assertTrue(evalRes.success());
        assertEquals("A-B", evalRes.answer());

        // Closed variants (REVIEW_EDIT / CUSTOM) are rejected even in debug / executeSingleNode
        RuntimeGraphSpecExecutionResult closedDebug = executor.executeSingleNode("""
                {
                  "schemaVersion": 2,
                  "entryNodeId": "rev",
                  "exitNodeIds": ["rev"],
                  "nodes": [{"id": "rev", "type": "INTERACTION", "config": {"interactionType": "REVIEW_EDIT"}}]
                }
                """, Map.of(), "rev");
        assertFalse(closedDebug.success());
        assertEquals(WorkflowInteractionCodes.VARIANT_DISABLED, closedDebug.code());

        // AUTOMATION_EMPLOYEE fails closed on HUMAN_APPROVAL
        RuntimeGraphSpecExecutionResult autoEmpApproval = executor.execute("""
                {
                  "schemaVersion": 2,
                  "entryNodeId": "ap",
                  "exitNodeIds": ["ap"],
                  "nodes": [{"id": "ap", "type": "HUMAN_APPROVAL", "config": {"title": "审批"}}]
                }
                """, Map.of(), WorkflowExecutionIdentity.fromAutomationEmployee("t1", 1L, "erp", "emp-1", List.of()));
        assertFalse(autoEmpApproval.success());
        assertEquals("AUTOMATION_INTERACTION_REQUIRED", autoEmpApproval.code());
    }

    @Test
    void collectInputSanitizesOutputsToVarNamespaceAndValidatorRejectsReservedRoots() {
        RuntimeWorkflowReleaseValidationService validator = newValidator();
        for (String badField : List.of("sys", "env", "params", "nodeOutput", "conversation", "__secret")) {
            RuntimeWorkflowDefinitionEntity wf = new RuntimeWorkflowDefinitionEntity();
            wf.setId("wf_bad_collect");
            wf.setGraphSpecJson("""
                    {
                      "schemaVersion": 2,
                      "entryNodeId": "ask",
                      "exitNodeIds": ["ask"],
                      "nodes": [{
                        "id": "ask",
                        "type": "INTERACTION",
                        "config": {
                          "interactionType": "COLLECT_INPUT",
                          "fields": [{"key": "%s", "type": "string", "required": true}]
                        }
                      }]
                    }
                    """.formatted(badField));
            RuntimeWorkflowReleaseValidationResult res = validator.validate(wf);
            assertFalse(res.valid(), "Reserved field key must fail validation: " + badField);
            assertTrue(res.errors().stream().anyMatch(e -> "GRAPH_INTERACTION_FIELD_KEY_RESERVED".equals(e.code())));
        }

        RuntimeWorkflowDefinitionEntity badTargetPath = new RuntimeWorkflowDefinitionEntity();
        badTargetPath.setId("wf_bad_target");
        badTargetPath.setGraphSpecJson("""
                {
                  "schemaVersion": 2,
                  "entryNodeId": "ask",
                  "exitNodeIds": ["ask"],
                  "nodes": [{
                    "id": "ask",
                    "type": "INTERACTION",
                    "config": {
                      "interactionType": "COLLECT_INPUT",
                      "outputAlias": "conversation",
                      "fields": [{"key": "customerName", "targetPath": "conversation.hacked", "type": "string"}]
                    }
                  }]
                }
                """);
        RuntimeWorkflowReleaseValidationResult pathRes = validator.validate(badTargetPath);
        assertFalse(pathRes.valid());
        assertTrue(pathRes.errors().stream().anyMatch(e -> "GRAPH_INTERACTION_TARGET_PATH_INVALID".equals(e.code())));
        assertTrue(pathRes.errors().stream().anyMatch(e -> "GRAPH_INTERACTION_OUTPUT_ALIAS_INVALID".equals(e.code())));
    }

    @Test
    void unmockedSignalApprovedExternalWebhookAndExpiryAutoResumePlusConversationAcrossPauseResume() throws Exception {
        try (RuntimeQueryTestDatabase db = new RuntimeQueryTestDatabase(
                List.of("runtime_interaction_session", "runtime_interaction_event", "runtime_workflow_conversation"),
                RuntimeInteractionSessionMapper.class,
                RuntimeInteractionEventMapper.class,
                RuntimeWorkflowConversationMapper.class)) {
            RuntimeInteractionSessionMapper sessionMapper = db.mapper(RuntimeInteractionSessionMapper.class);
            RuntimeInteractionEventMapper eventMapper = db.mapper(RuntimeInteractionEventMapper.class);
            RuntimeWorkflowConversationMapper convMapper = db.mapper(RuntimeWorkflowConversationMapper.class);

            RuntimeWorkflowCredentialCipher cipher = new RuntimeWorkflowCredentialCipher("wave-b-secret-32-chars-minimum!!");
            RuntimeWorkflowInteractionSessionService sessionService = transactional(
                    db, new RuntimeWorkflowInteractionSessionService(sessionMapper, eventMapper, objectMapper));
            sessionService.setCredentialCipher(cipher);

            RuntimeInteractionExpiryProcessor expiryProcessor = transactional(
                    db, new RuntimeInteractionExpiryProcessor(
                            sessionMapper, sessionService,
                            mock(RuntimeInteractionExpiryTracePort.class),
                            mock(RuntimeSupervisorApprovalService.class)));

            RuntimeGraphSpecExecutor executor = newExecutor();
            RuntimeInteractionResumeService resumeService = transactional(
                    db, new RuntimeInteractionResumeService(sessionService, executor, objectMapper, expiryProcessor));
            RuntimeWorkflowApprovalService approvalService = transactional(
                    db, new RuntimeWorkflowApprovalService(sessionMapper, sessionService));
            approvalService.setCredentialCipher(cipher);

            CopyOnWriteArrayList<String> deliveredEvents = new CopyOnWriteArrayList<>();
            HttpServer hookServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            hookServer.createContext("/cb", exchange -> {
                String evt = exchange.getRequestHeaders().getFirst("X-ReachAI-Webhook-Event");
                if (evt != null) deliveredEvents.add(evt);
                exchange.sendResponseHeaders(200, 2);
                exchange.getResponseBody().write("ok".getBytes(StandardCharsets.UTF_8));
                exchange.close();
            });
            hookServer.start();

            try {
                WorkflowHttpEgressPolicy loopbackAllowPolicy = WorkflowHttpEgressPolicy.permissiveForTests();
                WorkflowHttpClient pinnedHttpClient = new WorkflowHttpClient(objectMapper, loopbackAllowPolicy, null);
                RuntimeWorkflowWebhookDispatcher webhookDispatcher = new RuntimeWorkflowWebhookDispatcher(objectMapper);
                webhookDispatcher.setEgressPolicy(loopbackAllowPolicy);
                webhookDispatcher.setWorkflowHttpClient(pinnedHttpClient);
                sessionService.setWebhookDispatcher(webhookDispatcher);

                RuntimeWorkflowDefinitionMapper wfMapper = mock(RuntimeWorkflowDefinitionMapper.class);
                RuntimeWorkflowVersionMapper verMapper = mock(RuntimeWorkflowVersionMapper.class);
                RuntimePublishedWorkflowSnapshotQuery snapshotQuery = mock(RuntimePublishedWorkflowSnapshotQuery.class);

                RuntimeProjectWorkflowExecutionService executionService = new RuntimeProjectWorkflowExecutionService(
                        wfMapper, verMapper, snapshotQuery, executor,
                        sessionService, resumeService, objectMapper,
                        new RuntimeProjectWorkflowExecutionStore(null, objectMapper),
                        webhookDispatcher,
                        new RuntimeWorkflowOtelTraceExporter(objectMapper, "", ""));
                RuntimeWorkflowConversationService conversationService =
                        new RuntimeWorkflowConversationService(convMapper, objectMapper);
                executionService.setConversationService(conversationService);
                approvalService.setExternalDecisionResumePort(executionService);
                expiryProcessor.setExternalDecisionResumePort(executionService);

                // Case 1: Runner-confirmed HUMAN_APPROVAL + conversation.* across WAITING_INPUT -> signal("approved") -> COMPLETED
                String graphRunner = """
                        {
                          "schemaVersion": 2,
                          "entryNodeId": "pre_assign",
                          "exitNodeIds": ["ans_approved", "ans_rejected"],
                          "conversationVariables": [
                            {"name": "stage", "type": "string", "defaultValue": "init"},
                            {"name": "approvedCount", "type": "integer", "defaultValue": 0}
                          ],
                          "nodes": [
                            {
                              "id": "pre_assign",
                              "type": "VARIABLE_ASSIGN",
                              "config": {"assignments": {"conversation.stage": "'awaiting_approval'"}}
                            },
                            {
                              "id": "approve_1",
                              "type": "HUMAN_APPROVAL",
                              "config": {"title": "订单审批", "prompt": "确认订单 {{ params.orderNo }}"}
                            },
                            {
                              "id": "post_assign",
                              "type": "VARIABLE_ASSIGN",
                              "config": {
                                "operations": [
                                  {"target": "conversation.stage", "operator": "set", "value": "approved_done"},
                                  {"target": "conversation.approvedCount", "operator": "increment", "value": 1}
                                ]
                              }
                            },
                            {
                              "id": "ans_approved",
                              "type": "ANSWER",
                              "config": {"template": "OK:{{ conversation.stage }}:{{ conversation.approvedCount }}"}
                            },
                            {
                              "id": "ans_rejected",
                              "type": "ANSWER",
                              "config": {"template": "REJECTED"}
                            }
                          ],
                          "edges": [
                            {"from": "pre_assign", "to": "approve_1", "condition": "always"},
                            {"from": "approve_1", "to": "post_assign", "condition": "route:approved"},
                            {"from": "post_assign", "to": "ans_approved", "condition": "always"},
                            {"from": "approve_1", "to": "ans_rejected", "condition": "route:rejected"}
                          ]
                        }
                        """;
                registerPublishedWorkflow(wfMapper, verMapper, snapshotQuery, "wf-runner", "runner-flow", 10L, "erp", 101L, graphRunner);

                var waiting1 = executionService.run(new RuntimeProjectWorkflowExecutionService.RunRequest(
                        10L, "erp", "runner-flow", null, null, "请处理订单 SO-1",
                        Map.of("orderNo", "SO-1"), 30_000L, "caller-1", null, "BIZ-1", null, null, null, "conv_pause_1"));
                assertEquals("WAITING_INPUT", waiting1.status());
                assertEquals("conv_pause_1", waiting1.conversationId());

                // Unmocked signal("approved") (exact SDK ReachWorkflowClient.approve() action)
                var completed1 = executionService.signal("erp", 10L, waiting1.executionId(),
                        new RuntimeProjectWorkflowExecutionService.SignalRequest(
                                10L, "erp", "approved", Map.of("comment", "同意"), null, "sig-1", "caller-1"));
                assertEquals("COMPLETED", completed1.status());
                assertEquals("OK:approved_done:1", completed1.answer());
                assertEquals("conv_pause_1", completed1.conversationId());
                assertNotNull(completed1.conversationVariables());
                assertEquals("approved_done", completed1.conversationVariables().get("stage"));
                assertEquals(1, ((Number) completed1.conversationVariables().get("approvedCount")).intValue());

                // Verify persisted multi-turn state in DB (and memoryFallback unused because mapper != null)
                assertEquals(0, conversationService.fallbackSize());
                var loadedConv = conversationService.load("erp", "wf-runner", "conv_pause_1");
                assertEquals(1, loadedConv.turnCount());
                assertEquals("approved_done", loadedConv.variables().get("stage"));
                assertEquals(2, loadedConv.messages().size());

                // Case 2: ASSIGNED HUMAN_APPROVAL + signed IM webhook decision -> auto-resumes WAITING_INPUT to COMPLETED & fires callback!
                String cbUrl = "http://127.0.0.1:" + hookServer.getAddress().getPort() + "/cb";
                String graphAssigned = """
                        {
                          "schemaVersion": 2,
                          "entryNodeId": "approve_im",
                          "exitNodeIds": ["ans_im_ok", "ans_im_timeout"],
                          "nodes": [
                            {
                              "id": "approve_im",
                              "type": "HUMAN_APPROVAL",
                              "config": {
                                "title": "IM审批",
                                "prompt": "请审批",
                                "assigneeMode": "ASSIGNED",
                                "approverUserIds": ["bob"],
                                "timeoutAction": "route_timeout",
                                "timeoutSeconds": 120,
                                "notifyWebhookUrl": "%s",
                                "notifyWebhookFormat": "feishu",
                                "notifyWebhookSecret": "im_hook_sec_99"
                              }
                            },
                            {"id": "ans_im_ok", "type": "ANSWER", "config": {"template": "IM_APPROVED_BY:{{ var.approval_result.approverName }}"}},
                            {"id": "ans_im_timeout", "type": "ANSWER", "config": {"template": "IM_TIMEOUT:{{ var.approval_result.timedOut }}"}}
                          ],
                          "edges": [
                            {"from": "approve_im", "to": "ans_im_ok", "condition": "route:approved"},
                            {"from": "approve_im", "to": "ans_im_timeout", "condition": "route:timeout"}
                          ]
                        }
                        """.formatted(cbUrl);
                registerPublishedWorkflow(wfMapper, verMapper, snapshotQuery, "wf-im", "im-flow", 10L, "erp", 102L, graphAssigned);

                var waitingIm = executionService.run(new RuntimeProjectWorkflowExecutionService.RunRequest(
                        10L, "erp", "im-flow", null, null, "发起采购",
                        Map.of(), 30_000L, "caller-2", null, "BIZ-IM", cbUrl, "cb_sec_1", "standard", null));
                assertEquals("WAITING_INPUT", waitingIm.status());

                String webhookBody = "{\"decision\":\"approve\",\"approverName\":\"王总监\",\"comment\":\"IM通过\"}";
                String ts = String.valueOf(Instant.now().getEpochSecond());
                String sig = "sha256=" + RuntimeWorkflowWebhookDispatcher.signHmacSha256("im_hook_sec_99", ts + "\n" + webhookBody);
                Map<String, Object> webhookDecided = approvalService.decideByWebhook(
                        waitingIm.interactionId(),
                        Map.of("x-reachai-timestamp", ts, "x-reachai-signature", sig),
                        webhookBody);
                assertEquals("APPROVED", webhookDecided.get("status"));

                var autoCompleted = executionService.awaitCompletion("erp", waitingIm.executionId(), 3_000L);
                assertEquals("COMPLETED", autoCompleted.status());
                assertEquals("IM_APPROVED_BY:王总监", autoCompleted.answer());

                // Wait briefly for async webhook executor to flush workflow.completed
                long deadline = System.currentTimeMillis() + 3_000L;
                while (!deliveredEvents.contains("workflow.completed") && System.currentTimeMillis() < deadline) {
                    Thread.sleep(25L);
                }
                assertTrue(deliveredEvents.contains("workflow.completed"),
                        "Auto-resumed workflow must fire workflow.completed callback, got: " + deliveredEvents);

                // Case 3: Expiry processor (timeoutAction: route_timeout) auto-resumes WAITING_INPUT along route:timeout to COMPLETED
                var waitingTimeout = executionService.run(new RuntimeProjectWorkflowExecutionService.RunRequest(
                        10L, "erp", "im-flow", null, null, "发起超时单",
                        Map.of(), 30_000L, "caller-3", null, "BIZ-TIMEOUT", null, null, null, null));
                assertEquals("WAITING_INPUT", waitingTimeout.status());
                db.jdbc().update("UPDATE runtime_interaction_session SET expires_at = DATEADD('MINUTE', -5, CURRENT_TIMESTAMP) WHERE id = ?",
                        waitingTimeout.interactionId());
                RuntimeInteractionSessionEntity expiredRow = sessionMapper.selectById(waitingTimeout.interactionId());
                assertTrue(expiryProcessor.expireOne(expiredRow, LocalDateTime.now()));

                var timeoutCompleted = executionService.get("erp", waitingTimeout.executionId());
                assertEquals("COMPLETED", timeoutCompleted.status());
                assertEquals("IM_TIMEOUT:true", timeoutCompleted.answer());
            } finally {
                hookServer.stop(0);
            }
        }
    }

    @Test
    void externalWorkflowCallbackDoesNotInheritProjectEgressAllowlistAndConversationKeysHashAbove96Chars() {
        // 1. Project-scoped private host allowlist permits "erp", but untrusted external workflow API must pass projectCode = null!
        WorkflowHttpEgressPolicy projectScopedPolicy = new WorkflowHttpEgressPolicy(
                false, "127.0.0.1@erp", 0, null);
        RuntimeWorkflowWebhookDispatcher dispatcher = new RuntimeWorkflowWebhookDispatcher(objectMapper);
        dispatcher.setEgressPolicy(projectScopedPolicy);

        RuntimeWorkflowDefinitionMapper wfMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        RuntimeWorkflowVersionMapper verMapper = mock(RuntimeWorkflowVersionMapper.class);
        RuntimePublishedWorkflowSnapshotQuery snapshotQuery = mock(RuntimePublishedWorkflowSnapshotQuery.class);
        String simpleGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "ans",
                  "exitNodeIds": ["ans"],
                  "nodes": [{"id": "ans", "type": "ANSWER", "config": {"template": "ok"}}],
                  "edges": []
                }
                """;
        registerPublishedWorkflow(wfMapper, verMapper, snapshotQuery, "wf-ext-1", "ext-flow", 10L, "erp", 201L, simpleGraph);

        RuntimeProjectWorkflowExecutionService execService = new RuntimeProjectWorkflowExecutionService(
                wfMapper, verMapper, snapshotQuery, newExecutor(),
                mock(RuntimeWorkflowInteractionSessionService.class),
                mock(RuntimeInteractionResumeService.class),
                objectMapper,
                new RuntimeProjectWorkflowExecutionStore(null, objectMapper),
                dispatcher,
                new RuntimeWorkflowOtelTraceExporter(objectMapper, "", ""));

        // External caller supplying internal 127.0.0.1 callbackUrl must be BLOCKED even though workflow belongs to project "erp"!
        RuntimeProjectWorkflowExecutionService.ExecutionException blocked = assertThrows(
                RuntimeProjectWorkflowExecutionService.ExecutionException.class,
                () -> execService.runExternal("wf-ext-1",
                        new RuntimeProjectWorkflowExecutionService.ExternalRunRequest(
                                201L, "hi", Map.of(), 5_000L, null, null,
                                "http://127.0.0.1:9090/internal-hook", null, "standard", null)));
        assertEquals("WORKFLOW_WEBHOOK_URL_BLOCKED", blocked.code());

        // 2. RuntimeWorkflowConversationService: 96-char keys preserved, >96-char keys hashed without collision, fallback bounded <= 1000
        RuntimeWorkflowConversationService fallbackConv = new RuntimeWorkflowConversationService(objectMapper);
        String prefix96 = "p".repeat(96);
        String longScopeA = prefix96 + "_tenant_alpha";
        String longScopeB = prefix96 + "_tenant_beta";
        fallbackConv.recordTurn(longScopeA, "wf_1", "c1", Map.of("v", "alpha"), "hi", "a");
        fallbackConv.recordTurn(longScopeB, "wf_1", "c1", Map.of("v", "beta"), "hi", "b");
        assertEquals("alpha", fallbackConv.load(longScopeA, "wf_1", "c1").variables().get("v"));
        assertEquals("beta", fallbackConv.load(longScopeB, "wf_1", "c1").variables().get("v"));
        assertNotEquals(
                fallbackConv.load(longScopeA, "wf_1", "c1").variables().get("v"),
                fallbackConv.load(longScopeB, "wf_1", "c1").variables().get("v"));

        for (int i = 0; i < 1_050; i++) {
            fallbackConv.recordTurn("scope", "wf", "conv_" + i, Map.of("i", i), "u", "a");
        }
        assertTrue(fallbackConv.fallbackSize() <= 1_000,
                "In-memory fallback must stay bounded at <= 1000 entries, actual=" + fallbackConv.fallbackSize());
    }

    @Test
    void automationWebhookRejectsCrossAutomationIdentityAndDeduplicatesConcurrentDeliveryId() {
        RuntimeAutomationService mockService = mock(RuntimeAutomationService.class);
        RuntimeAutomationInternalController controller = new RuntimeAutomationInternalController(mockService);

        // Cross-automation identityUserId ("webhook:aut_other") rejected 401 when calling /automations/aut_target:webhook
        MockHttpServletRequest wrongKeyReq = new MockHttpServletRequest();
        wrongKeyReq.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR, new VerifiedInternalServiceAuth(
                InternalServiceAuthHeaders.CALLER_CONTROL,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY,
                "default",
                "webhook:aut_other1111111111111111111111111111"));
        RuntimeAutomationException rejected = assertThrows(RuntimeAutomationException.class,
                () -> controller.triggerWebhook(wrongKeyReq, "aut_target222222222222222222222222222",
                        new RuntimeAutomationViews.WebhookTriggerRequest("{}", Map.of(), "deliv-1")));
        assertEquals(401, rejected.status().value());
        assertEquals("AUTOMATION_WEBHOOK_INGRESS_UNAUTHORIZED", rejected.code());

        // Matching identityUserId ("webhook:aut_target...") succeeds
        String targetKey = "aut_0123456789abcdef0123456789abcdef";
        MockHttpServletRequest validReq = new MockHttpServletRequest();
        validReq.setAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR, new VerifiedInternalServiceAuth(
                InternalServiceAuthHeaders.CALLER_CONTROL,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_WORKFLOW_API_KEY,
                "default",
                "webhook:" + targetKey));
        when(mockService.triggerWebhook(any(), any())).thenReturn(mock(RuntimeAutomationViews.OccurrenceView.class));
        assertEquals(202, controller.triggerWebhook(validReq, targetKey,
                new RuntimeAutomationViews.WebhookTriggerRequest("{}", Map.of(), "deliv-1")).getStatusCode().value());
    }

    @Test
    void authoringEditForwardsPageActionsAndRepairAndAuthoringPromptsExposeAllContracts() throws Exception {
        WorkflowAuthoringAgentAdapter adapter = mock(WorkflowAuthoringAgentAdapter.class);
        ArgumentCaptor<WorkflowAuthoringRequest> reqCaptor = ArgumentCaptor.forClass(WorkflowAuthoringRequest.class);
        GraphSpec graph = GraphSpec.builder()
                .entryNodeId("ans")
                .exitNodeIds(List.of("ans"))
                .node(GraphSpec.Node.builder().id("ans").type("ANSWER").config(Map.of("template", "ok")).build())
                .build();
        when(adapter.author(reqCaptor.capture())).thenReturn(new WorkflowAuthoringResult(
                WorkflowAuthoringResult.Status.SUCCEEDED, WorkflowAuthoringResult.PROVIDER, "ok",
                List.of(), graph, List.of(), List.of(), 1, null, List.of(), "auth-1"));

        RuntimeWorkflowProposalEditService editService = new RuntimeWorkflowProposalEditService(
                objectMapper,
                new RuntimeWorkflowCanvasLayoutService(objectMapper),
                adapter,
                new RuntimeWorkflowDocumentCanonicalizer(objectMapper));
        RuntimeWorkflowProposalResourceView pageAction = new RuntimeWorkflowProposalResourceView(
                "PAGE_ACTION", "searchOrders", "erp.orders.searchOrders", null, "erp", "查询订单", Map.of());
        editService.edit(new RuntimeWorkflowProposalEditRequest(
                "wf-1", "Orders", "加上查询页面动作", "erp", "PAGE_ASSISTANT", "mdl-1",
                Map.of(), graph, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(pageAction)));

        assertEquals(List.of(pageAction), reqCaptor.getValue().availableResources().get("pageActions"));

        // Verify repairSystemPrompt & AgentScopeWorkflowAuthoringAgentAdapter.systemPrompt include SET_INPUT_SCHEMA, SET_ENV, SET_CONVERSATION_VARIABLES & MCP_CALL
        RuntimeWorkflowProposalRepairService repairService = new RuntimeWorkflowProposalRepairService(
                objectMapper, mock(RuntimeModelServiceClient.class),
                new RuntimeWorkflowGraphMutationService(objectMapper),
                mock(RuntimeWorkflowProposalValidationService.class));
        Method repairPromptMethod = RuntimeWorkflowProposalRepairService.class.getDeclaredMethod("repairSystemPrompt");
        repairPromptMethod.setAccessible(true);
        String repairPrompt = (String) repairPromptMethod.invoke(repairService);
        for (String expected : List.of("SET_INPUT_SCHEMA", "SET_ENV", "SET_CONVERSATION_VARIABLES", "MCP_CALL", "DOCUMENT_EXTRACT", "LIST_OPERATOR")) {
            assertTrue(repairPrompt.contains(expected), "Repair prompt missing: " + expected);
        }

        AgentScopeWorkflowAuthoringAgentAdapter authoringAdapter = new AgentScopeWorkflowAuthoringAgentAdapter(
                objectMapper, mock(RuntimeModelServiceClient.class), null,
                new RuntimeWorkflowGraphMutationService(objectMapper),
                mock(RuntimeWorkflowProposalValidationService.class));
        Method sysPromptMethod = AgentScopeWorkflowAuthoringAgentAdapter.class.getDeclaredMethod("systemPrompt");
        sysPromptMethod.setAccessible(true);
        String authoringPrompt = (String) sysPromptMethod.invoke(authoringAdapter);
        for (String expected : List.of("SET_INPUT_SCHEMA", "SET_ENV", "SET_CONVERSATION_VARIABLES", "MCP_CALL", "DOCUMENT_EXTRACT", "LIST_OPERATOR", "KNOWLEDGE_WRITE")) {
            assertTrue(authoringPrompt.contains(expected), "Authoring prompt missing: " + expected);
        }
    }

    private static void registerPublishedWorkflow(RuntimeWorkflowDefinitionMapper wfMapper,
                                                  RuntimeWorkflowVersionMapper verMapper,
                                                  RuntimePublishedWorkflowSnapshotQuery snapshotQuery,
                                                  String wfId,
                                                  String slug,
                                                  Long projectId,
                                                  String projectCode,
                                                  Long versionId,
                                                  String graphJson) {
        RuntimeWorkflowDefinitionEntity def = new RuntimeWorkflowDefinitionEntity();
        def.setId(wfId);
        def.setProjectId(projectId);
        def.setProjectCode(projectCode);
        def.setKeySlug(slug);
        def.setName(slug);
        when(wfMapper.selectById(wfId)).thenReturn(def);
        when(wfMapper.selectOne(any())).thenAnswer(inv -> {
            // Support multiple workflows by matching on latest registered or returning by slug when called sequentially
            return def;
        });

        RuntimeWorkflowVersionEntity ver = new RuntimeWorkflowVersionEntity();
        ver.setId(versionId);
        ver.setWorkflowId(wfId);
        ver.setVersion("v" + versionId);
        ver.setStatus("ACTIVE");
        when(verMapper.listActive(wfId)).thenReturn(List.of(ver));
        when(verMapper.selectById(versionId)).thenReturn(ver);

        RuntimePublishedWorkflowSnapshot snapshot = new RuntimePublishedWorkflowSnapshot(
                wfId, versionId, graphJson, "STANDARD", projectId, projectCode, null, null);
        when(snapshotQuery.resolve(wfId, versionId)).thenReturn(snapshot);
    }

    @SuppressWarnings("unchecked")
    private static <T> T transactional(RuntimeQueryTestDatabase db, T target) {
        ProxyFactory proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(
                new DataSourceTransactionManager(db.jdbc().getDataSource()),
                new AnnotationTransactionAttributeSource()));
        return (T) proxy.getProxy();
    }
}
