package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.credential.RuntimeWorkflowCredentialCipher;
import com.enterprise.ai.runtime.execution.interaction.WorkflowApprovalAssignment;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowWebhookDispatcher;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeHitlAdvancedTest {

    @Test
    void expiryRecognizesOnlyCanonicalRouteTimeoutPolicy() {
        assertTrue(RuntimeWorkflowApprovalService.isTimeoutRouteEnabled(Map.of("onTimeout", "route_timeout")));
        for (String value : List.of("fail", "route", "route:timeout", "ROUTE_TIMEOUT", "timeout")) {
            assertFalse(RuntimeWorkflowApprovalService.isTimeoutRouteEnabled(Map.of("onTimeout", value)));
        }
        assertFalse(RuntimeWorkflowApprovalService.isTimeoutRouteEnabled(Map.of()));
    }

    @Test
    void humanApprovalTimeoutActionRoutesStrictlyToTimeoutBranch() {
        ObjectMapper objectMapper = new ObjectMapper();
        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper,
                mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class), null, null, null);

        String graphJson = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "approve_1",
                  "exitNodeIds": ["ans_ok", "ans_timeout"],
                  "nodes": [
                    {
                      "id": "approve_1",
                      "type": "HUMAN_APPROVAL",
                      "name": "主管审批",
                      "config": {
                        "title": "大额退款审批",
                        "prompt": "请审批退款请求",
                        "onTimeout": "route_timeout",
                        "timeoutSeconds": 120,
                        "outputAlias": "approval_out"
                      }
                    },
                    {
                      "id": "ans_ok",
                      "type": "ANSWER",
                      "config": {"template": "APPROVED"}
                    },
                    {
                      "id": "ans_timeout",
                      "type": "ANSWER",
                      "config": {"template": "TIMED_OUT:{{var.approval_out.timedOut}}"}
                    }
                  ],
                  "edges": [
                    {"id": "e1", "from": "approve_1", "to": "ans_ok", "condition": "route:approved"},
                    {"id": "e2", "from": "approve_1", "to": "ans_timeout", "condition": "route:timeout"}
                  ]
                }
                """;

        String assigned = graphJson.replace("\"timeoutSeconds\": 120",
                "\"approverMode\":\"ASSIGNED\",\"approverUsers\":[\"A\"]");
        var defaultWait = executor.execute(assigned, Map.of("message", "refund 999"));
        assertEquals(86400, ((Map<?, ?>) defaultWait.uiRequest()).get("ttlSeconds"));
        String explicit = assigned.replace("\"approverMode\":", "\"timeoutSeconds\":3600,\"approverMode\":");
        var oneHourWait = executor.execute(explicit, Map.of("message", "refund 999"));
        assertEquals(3600, ((Map<?, ?>) oneHourWait.uiRequest()).get("ttlSeconds"));
        assertEquals("RUNTIME_GRAPH_NODE_CONFIG_UNSUPPORTED", executor.execute(
                assigned.replace("route_timeout", "timeout"), Map.of("message", "refund 999")).code());

        // Step 1: initial run pauses with approvalPolicy metadata
        RuntimeGraphSpecExecutionResult waiting = executor.execute(graphJson, Map.of("message", "refund 999"));
        assertTrue(waiting.isWaitingUser());
        @SuppressWarnings("unchecked")
        Map<String, Object> policy = (Map<String, Object>) waiting.metadata().get("approvalPolicy");
        assertEquals("route_timeout", policy.get("onTimeout"));

        // Step 2: resume with timeout action routes cleanly to ans_timeout
        Map<String, Object> resumeReq = new LinkedHashMap<>();
        resumeReq.put("message", "refund 999");
        resumeReq.put(WorkflowInteractionCodes.RESUME_CONTEXT_KEY, Map.of(
                "nodeId", "approve_1",
                "interactionId", waiting.interactionId(),
                "action", "timeout",
                "values", Map.of("timedOut", true)));
        RuntimeGraphSpecExecutionResult resumed = executor.executeFromNode(graphJson, resumeReq, "approve_1");
        assertTrue(resumed.success(), "Timeout route should succeed: " + resumed.answer());
        assertEquals("TIMED_OUT:true", resumed.answer());
    }

    @Test
    void expiryProcessorRecordsTimeoutDecisionForRouteTimeoutPolicy() {
        ObjectMapper objectMapper = new ObjectMapper();
        RuntimeInteractionSessionMapper sessionMapper = mock(RuntimeInteractionSessionMapper.class);
        RuntimeInteractionEventMapper eventMapper = mock(RuntimeInteractionEventMapper.class);
        RuntimeWorkflowInteractionSessionService sessionService =
                new RuntimeWorkflowInteractionSessionService(sessionMapper, eventMapper, objectMapper);
        RuntimeInteractionExpiryTracePort tracePort = mock(RuntimeInteractionExpiryTracePort.class);
        RuntimeSupervisorApprovalService supervisor = mock(RuntimeSupervisorApprovalService.class);
        RuntimeInteractionExpiryProcessor processor =
                new RuntimeInteractionExpiryProcessor(sessionMapper, sessionService, tracePort, supervisor);

        RuntimeInteractionSessionEntity row = new RuntimeInteractionSessionEntity();
        row.setId("int_timeout_1");
        row.setSourceType("WORKFLOW");
        row.setInteractionType(WorkflowApprovalAssignment.INTERACTION_TYPE);
        row.setStatus("WAITING_USER");
        row.setRevision(1);
        row.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        row.setUiRequestJson("{\"title\":\"审批\",\"message\":\"请确认\"}");
        row.setContinuationJson(sessionService.writeJson(Map.of(
                RuntimeWorkflowApprovalService.ON_TIMEOUT_KEY, "route_timeout",
                WorkflowApprovalAssignment.METADATA_KEY, Map.of("users", List.of(), "roles", List.of("MANAGER"), "allowRunner", false))));

        when(sessionMapper.update(eq(null), any())).thenReturn(1);

        boolean handled = processor.expireOne(row, LocalDateTime.now());
        assertTrue(handled);
        assertEquals("WAITING_USER", row.getStatus());
        assertEquals(2, row.getRevision());
        Map<String, Object> cont = sessionService.readMap(row.getContinuationJson());
        Map<String, Object> decision = RuntimeWorkflowApprovalService.decisionForResume(cont);
        assertEquals("timeout", decision.get("action"));
        assertEquals("TIMED_OUT", RuntimeWorkflowApprovalService.approvalStatus(row, cont));
        verify(eventMapper).insert(any());
    }

    @Test
    void webhookApprovalCardPayloadsAndSignedCallbackVerificationWorkEndToEnd() {
        ObjectMapper objectMapper = new ObjectMapper();
        var notification = new RuntimeWorkflowWebhookDispatcher.ApprovalNotification(
                "int_im_1", "采购审批", "**金额**: ¥50,000", "wf_buy", "采购流程",
                "erp", "张三", "财务主管", "2026-12-07T12:00:00", "/api/v1/webhooks/approvals/int_im_1");

        Map<String, Object> feishu = RuntimeWorkflowWebhookDispatcher.buildApprovalCardPayload("feishu", notification);
        assertEquals("interactive", feishu.get("msg_type"));
        Map<String, Object> dingtalk = RuntimeWorkflowWebhookDispatcher.buildApprovalCardPayload("dingtalk", notification);
        assertEquals("actionCard", dingtalk.get("msgtype"));
        Map<String, Object> wecom = RuntimeWorkflowWebhookDispatcher.buildApprovalCardPayload("wecom", notification);
        assertEquals("markdown", wecom.get("msgtype"));

        // Verify signed IM webhook callback with AES-GCM encrypted secret
        RuntimeWorkflowCredentialCipher cipher = new RuntimeWorkflowCredentialCipher("unit-test-secret-32-chars-minimum!");
        RuntimeInteractionSessionMapper sessionMapper = mock(RuntimeInteractionSessionMapper.class);
        RuntimeInteractionEventMapper eventMapper = mock(RuntimeInteractionEventMapper.class);
        RuntimeWorkflowInteractionSessionService sessionService =
                new RuntimeWorkflowInteractionSessionService(sessionMapper, eventMapper, objectMapper);
        RuntimeWorkflowApprovalService approvalService = new RuntimeWorkflowApprovalService(sessionMapper, sessionService);
        approvalService.setCredentialCipher(cipher);

        String secret = "im-callback-secret-xyz";
        RuntimeInteractionSessionEntity row = new RuntimeInteractionSessionEntity();
        row.setId("int_im_1");
        row.setSourceType("WORKFLOW");
        row.setInteractionType(WorkflowApprovalAssignment.INTERACTION_TYPE);
        row.setStatus("WAITING_USER");
        row.setRevision(0);
        row.setExpiresAt(LocalDateTime.now().plusHours(2));
        row.setUiRequestJson("{\"title\":\"采购审批\",\"message\":\"**金额**: ¥50,000\"}");
        row.setContinuationJson(sessionService.writeJson(Map.of(
                RuntimeWorkflowApprovalService.APPROVAL_WEBHOOK_KEY, Map.of(
                        "enabled", true,
                        "format", "feishu",
                        "secretCipher", cipher.encrypt(secret)))));

        when(sessionMapper.selectForUpdate("int_im_1")).thenReturn(row);
        when(sessionMapper.update(eq(null), any())).thenReturn(1);

        String feishuBody = "{\"action\":{\"value\":{\"decision\":\"approve\",\"comment\":\"飞书卡片同意\"}},\"operator\":{\"open_id\":\"ou_123\",\"name\":\"李财务\"}}";
        String ts = String.valueOf(Instant.now().getEpochSecond());
        String sig = "sha256=" + RuntimeWorkflowWebhookDispatcher.signHmacSha256(secret, ts + "\n" + feishuBody);

        // Tampered signature rejected 401
        RuntimeWorkflowApprovalService.ApprovalException tampered = assertThrows(
                RuntimeWorkflowApprovalService.ApprovalException.class,
                () -> approvalService.decideByWebhook("int_im_1",
                        Map.of("x-reachai-timestamp", ts, "x-reachai-signature", "sha256=deadbeef"),
                        feishuBody));
        assertEquals(401, tampered.status());

        // Valid signature succeeds
        Map<String, Object> decided = approvalService.decideByWebhook(
                "int_im_1",
                Map.of("x-reachai-timestamp", ts, "x-reachai-signature", sig),
                feishuBody);
        assertEquals("APPROVED", decided.get("status"));
        assertEquals("approved", decided.get("decision"));
        assertEquals("李财务", decided.get("approverName"));
        assertEquals("IM_WEBHOOK", decided.get("source"));
        assertFalse(Boolean.TRUE.equals(decided.get("alreadyDecided")));

        // Without credentialCipher, session creation fails closed rather than storing plaintext secret
        RuntimeWorkflowInteractionSessionService noCipherService =
                new RuntimeWorkflowInteractionSessionService(sessionMapper, eventMapper, objectMapper);
        RuntimeWorkflowInteractionSessionService.CreateRequest unencryptedReq =
                RuntimeWorkflowApprovalService.assign(
                        new RuntimeWorkflowInteractionSessionService.CreateRequest(
                                "int_no_cipher", "WORKFLOW", "run_1", "trace_1", "wf_buy", 1L,
                                "{\"schemaVersion\":2,\"entryNodeId\":\"a\",\"exitNodeIds\":[\"a\"],\"nodes\":[{\"id\":\"a\",\"type\":\"HUMAN_APPROVAL\"}],\"edges\":[]}",
                                "a", "HUMAN_APPROVAL", Map.of(), Map.of("title", "审批"), Map.of(),
                                "erp", "erp", "run_1", "user_1", 3600),
                        Map.of("approvalPolicy", Map.of(
                                "notifyWebhookUrl", "https://hooks.example.com/im",
                                "notifyWebhookFormat", "feishu",
                                "notifyWebhookSecret", "top-secret-123")),
                        Map.of(),
                        Map.of());
        assertThrows(IllegalStateException.class, () -> noCipherService.createWaitingSession(unencryptedReq));

        // Plaintext secretCipher in continuation_json is rejected 403 even if tampered into DB
        RuntimeInteractionSessionEntity plainRow = new RuntimeInteractionSessionEntity();
        plainRow.setId("int_plain_tampered");
        plainRow.setSourceType("WORKFLOW");
        plainRow.setInteractionType(WorkflowApprovalAssignment.INTERACTION_TYPE);
        plainRow.setStatus("WAITING_USER");
        plainRow.setRevision(0);
        plainRow.setExpiresAt(LocalDateTime.now().plusHours(1));
        plainRow.setContinuationJson(sessionService.writeJson(Map.of(
                RuntimeWorkflowApprovalService.APPROVAL_WEBHOOK_KEY, Map.of(
                        "enabled", true,
                        "format", "feishu",
                        "secretCipher", "plaintext-not-aesgcm"))));
        when(sessionMapper.selectForUpdate("int_plain_tampered")).thenReturn(plainRow);
        RuntimeWorkflowApprovalService.ApprovalException plainRejected = assertThrows(
                RuntimeWorkflowApprovalService.ApprovalException.class,
                () -> approvalService.decideByWebhook("int_plain_tampered",
                        Map.of("x-reachai-timestamp", ts, "x-reachai-signature", sig),
                        feishuBody));
        assertEquals(403, plainRejected.status());
    }

    @Test
    void approvalCardIncludesMobileDeepLinkWhenPublicOriginConfigured() {
        RuntimeWorkflowWebhookDispatcher.ApprovalNotification notification =
                new RuntimeWorkflowWebhookDispatcher.ApprovalNotification(
                        "int_mobile_99",
                        "采购订单审批",
                        "金额 18000 元",
                        "wf_po",
                        "采购审批流",
                        "yudao-erp",
                        "王采购",
                        "张经理",
                        "2026-12-09T12:00:00",
                        "/api/v1/webhooks/approvals/int_mobile_99");

        Map<String, Object> feishu = RuntimeWorkflowWebhookDispatcher.buildApprovalCardPayload(
                "feishu", notification, "https://reachai.example.com/");
        String approvalPage = "https://reachai.example.com/me/work?tab=todo&kind=workflow&ref=int_mobile_99";
        assertTrue(feishu.toString().contains(approvalPage));

        Map<String, Object> wecom = RuntimeWorkflowWebhookDispatcher.buildApprovalCardPayload(
                "wecom", notification, "https://reachai.example.com");
        assertTrue(wecom.toString().contains("[打开 ReachAI 处理此项审批](" + approvalPage + ")"));
    }
}
