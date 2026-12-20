package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelUsage;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionMapper;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionService;
import com.enterprise.ai.runtime.workflow.RuntimeProjectWorkflowExecutionStore;
import com.enterprise.ai.runtime.workflow.RuntimePublishedWorkflowSnapshot;
import com.enterprise.ai.runtime.workflow.RuntimePublishedWorkflowSnapshotQuery;
import com.enterprise.ai.runtime.workflow.RuntimeSdkWorkflowLayeredLayout;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowOtelTraceExporter;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowWebhookDispatcher;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuntimeWorkflowPhaseFourUpgradeTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void implicitDagFanOutExecutesBranchesConcurrentlyAndAutoJoins() {
        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper,
                mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class));

        String diamondGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "seed",
                  "exitNodeIds": ["join_ans"],
                  "nodes": [
                    {
                      "id": "seed",
                      "type": "VARIABLE_ASSIGN",
                      "config": {"assignments": {"orderId": "{{ params.orderId }}"}}
                    },
                    {
                      "id": "branch_left",
                      "type": "TEMPLATE",
                      "config": {"template": "LEFT:{{ var.orderId }}"}
                    },
                    {
                      "id": "branch_right",
                      "type": "TEMPLATE",
                      "config": {"template": "RIGHT:{{ var.orderId }}"}
                    },
                    {
                      "id": "join_ans",
                      "type": "ANSWER",
                      "config": {"template": "{{ nodeOutput.branch_left }} + {{ nodeOutput.branch_right }}"}
                    }
                  ],
                  "edges": [
                    {"from": "seed", "to": "branch_left", "condition": "always"},
                    {"from": "seed", "to": "branch_right", "condition": "always"},
                    {"from": "branch_left", "to": "join_ans", "condition": "always"},
                    {"from": "branch_right", "to": "join_ans", "condition": "always"}
                  ]
                }
                """;

        RuntimeGraphSpecExecutionResult result = executor.execute(
                diamondGraph, Map.of("params", Map.of("orderId", "ORD-404")));
        assertTrue(result.success(), result.answer());
        assertEquals("LEFT:ORD-404 + RIGHT:ORD-404", result.answer());

        // Overlapping branch with HUMAN_APPROVAL inside implicit fan-out must be rejected explicitly.
        String forbiddenGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "seed",
                  "exitNodeIds": ["join_ans"],
                  "nodes": [
                    {"id": "seed", "type": "VARIABLE_ASSIGN", "config": {"assignments": {"k": "v"}}},
                    {"id": "b1", "type": "HUMAN_APPROVAL", "config": {"title": "Wait"}},
                    {"id": "b2", "type": "TEMPLATE", "config": {"template": "ok"}},
                    {"id": "join_ans", "type": "ANSWER", "config": {"template": "done"}}
                  ],
                  "edges": [
                    {"from": "seed", "to": "b1", "condition": "always"},
                    {"from": "seed", "to": "b2", "condition": "always"},
                    {"from": "b1", "to": "join_ans", "condition": "always"},
                    {"from": "b2", "to": "join_ans", "condition": "always"}
                  ]
                }
                """;
        RuntimeGraphSpecExecutionResult forbidden = executor.execute(forbiddenGraph, Map.of());
        assertFalse(forbidden.success());
        assertEquals("RUNTIME_GRAPH_DAG_FANOUT_FORBIDDEN", forbidden.code());

        // Configurable maxSteps in graph env limits runaway loops cleanly.
        String boundedLoopGraph = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "a",
                  "exitNodeIds": ["never"],
                  "env": {"maxSteps": 4},
                  "nodes": [
                    {"id": "a", "type": "TEMPLATE", "config": {"template": "a"}},
                    {"id": "b", "type": "TEMPLATE", "config": {"template": "b"}},
                    {"id": "never", "type": "ANSWER", "config": {"template": "done"}}
                  ],
                  "edges": [
                    {"from": "a", "to": "b", "condition": "always"},
                    {"from": "b", "to": "a", "condition": "always"}
                  ]
                }
                """;
        RuntimeGraphSpecExecutionResult stepLimited = executor.execute(boundedLoopGraph, Map.of());
        assertFalse(stepLimited.success());
        assertEquals("RUNTIME_GRAPH_STEP_LIMIT_EXCEEDED", stepLimited.code());
    }

    @Test
    @SuppressWarnings("unchecked")
    void sdkLayeredLayoutPlacesDiamondBranchesInDistinctLayersAndRows() throws Exception {
        GraphSpec spec = objectMapper.readValue("""
                {
                  "schemaVersion": 2,
                  "entryNodeId": "entry",
                  "exitNodeIds": ["join"],
                  "nodes": [
                    {"id": "entry", "type": "IF_ELSE"},
                    {"id": "left", "type": "TEMPLATE"},
                    {"id": "right", "type": "TEMPLATE"},
                    {"id": "join", "type": "ANSWER"}
                  ],
                  "edges": [
                    {"from": "entry", "to": "left", "condition": "route:true"},
                    {"from": "entry", "to": "right", "condition": "route:false"},
                    {"from": "left", "to": "join", "condition": "always"},
                    {"from": "right", "to": "join", "condition": "always"}
                  ]
                }
                """, GraphSpec.class);

        Map<String, Object> canvas = RuntimeSdkWorkflowLayeredLayout.buildCanvas(spec);
        assertEquals(1, canvas.get("layoutVersion"));
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) canvas.get("nodes");
        Map<String, Map<String, Object>> posById = new java.util.LinkedHashMap<>();
        for (Map<String, Object> n : nodes) {
            posById.put(String.valueOf(n.get("id")), (Map<String, Object>) n.get("position"));
        }
        int entryX = ((Number) posById.get("entry").get("x")).intValue();
        int leftX = ((Number) posById.get("left").get("x")).intValue();
        int rightX = ((Number) posById.get("right").get("x")).intValue();
        int joinX = ((Number) posById.get("join").get("x")).intValue();
        int leftY = ((Number) posById.get("left").get("y")).intValue();
        int rightY = ((Number) posById.get("right").get("y")).intValue();

        assertTrue(entryX < leftX && leftX == rightX && rightX < joinX);
        assertNotEquals(leftY, rightY);
    }

    @Test
    @SuppressWarnings("unchecked")
    void persistentExecutionStoreSupportsCrossInstanceIdempotencyBusinessKeyAndOtelTrace() {
        Map<String, RuntimeProjectWorkflowExecutionEntity> dbById = new ConcurrentHashMap<>();
        Map<String, RuntimeProjectWorkflowExecutionEntity> dbByIdem = new ConcurrentHashMap<>();
        RuntimeProjectWorkflowExecutionMapper execMapper = mock(RuntimeProjectWorkflowExecutionMapper.class);

        when(execMapper.insert(any(RuntimeProjectWorkflowExecutionEntity.class))).thenAnswer(inv -> {
            RuntimeProjectWorkflowExecutionEntity e = inv.getArgument(0);
            if (e.getIdempotencyKey() != null) {
                String k = e.getProjectCode() + ":" + e.getIdempotencyKey();
                if (dbByIdem.putIfAbsent(k, e) != null) {
                    throw new DuplicateKeyException("uk_rpwe_project_idem");
                }
            }
            dbById.put(e.getExecutionId(), e);
            return 1;
        });
        when(execMapper.updateById(any(RuntimeProjectWorkflowExecutionEntity.class))).thenAnswer(inv -> {
            RuntimeProjectWorkflowExecutionEntity e = inv.getArgument(0);
            dbById.put(e.getExecutionId(), e);
            if (e.getIdempotencyKey() != null) {
                dbByIdem.put(e.getProjectCode() + ":" + e.getIdempotencyKey(), e);
            }
            return 1;
        });
        when(execMapper.selectById(any())).thenAnswer(inv -> dbById.get(java.util.Objects.toString(inv.getArgument(0), null)));
        when(execMapper.selectOne(any())).thenAnswer(inv -> dbByIdem.values().stream().findFirst().orElse(null));
        when(execMapper.selectList(any())).thenAnswer(inv -> List.copyOf(dbById.values()));

        RuntimeWorkflowDefinitionMapper wfMapper = mock(RuntimeWorkflowDefinitionMapper.class);
        RuntimeWorkflowVersionMapper verMapper = mock(RuntimeWorkflowVersionMapper.class);
        RuntimePublishedWorkflowSnapshotQuery snapshotQuery = mock(RuntimePublishedWorkflowSnapshotQuery.class);
        RuntimeWorkflowInteractionSessionService sessionService = mock(RuntimeWorkflowInteractionSessionService.class);
        RuntimeInteractionResumeService resumeService = mock(RuntimeInteractionResumeService.class);

        RuntimeWorkflowDefinitionEntity wf = new RuntimeWorkflowDefinitionEntity();
        wf.setId("wf-otel");
        wf.setProjectId(11L);
        wf.setProjectCode("erp");
        wf.setKeySlug("invoice-audit");
        wf.setName("发票审核");
        when(wfMapper.selectOne(any())).thenReturn(wf);

        RuntimeWorkflowVersionEntity ver = new RuntimeWorkflowVersionEntity();
        ver.setId(9L);
        ver.setWorkflowId("wf-otel");
        when(verMapper.listActive("wf-otel")).thenReturn(List.of(ver));

        String graphJson = """
                {
                  "schemaVersion": 2,
                  "entryNodeId": "llm_1",
                  "exitNodeIds": ["llm_1"],
                  "nodes": [
                    {"id": "llm_1", "type": "LLM", "config": {"modelInstanceId": "m-1", "userPrompt": "Audit {{ sys.businessKey }}"}}
                  ],
                  "edges": []
                }
                """;
        when(snapshotQuery.resolve("wf-otel", 9L)).thenReturn(
                new RuntimePublishedWorkflowSnapshot("wf-otel", 9L, graphJson, "STANDARD", 11L, "erp", null, null));

        RuntimeModelServiceClient modelClient = req -> new ModelChatResult(200, "ok",
                new ModelChatData("AUDIT_OK", "gpt-4o", "openai", new ModelUsage(12, 8, 20), null, null, "stop"));
        RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(
                objectMapper, modelClient,
                mock(RuntimeCapabilityCatalogClient.class),
                mock(RuntimeControlCatalogClient.class));

        RuntimeProjectWorkflowExecutionStore storeA = new RuntimeProjectWorkflowExecutionStore(execMapper, objectMapper);
        RuntimeProjectWorkflowExecutionStore storeB = new RuntimeProjectWorkflowExecutionStore(execMapper, objectMapper);
        RuntimeWorkflowWebhookDispatcher webhook = new RuntimeWorkflowWebhookDispatcher(objectMapper);
        RuntimeWorkflowOtelTraceExporter otel = new RuntimeWorkflowOtelTraceExporter(objectMapper, "", "");

        RuntimeProjectWorkflowExecutionService instanceA = new RuntimeProjectWorkflowExecutionService(
                wfMapper, verMapper, snapshotQuery, executor, sessionService, resumeService, objectMapper, storeA, webhook, otel);
        RuntimeProjectWorkflowExecutionService instanceB = new RuntimeProjectWorkflowExecutionService(
                wfMapper, verMapper, snapshotQuery, executor, sessionService, resumeService, objectMapper, storeB, webhook, otel);

        var req = new RuntimeProjectWorkflowExecutionService.RunRequest(
                11L, "erp", "invoice-audit", null, null, null, Map.of("amount", 800),
                30_000L, "u1", "idem-cross-1", "INV-2026-88", null, null, null);
        var resA = instanceA.run(req);
        assertTrue(resA.success());
        assertEquals("AUDIT_OK", resA.answer());

        // Second Runtime instance hits shared DB unique constraint -> deduplicates cleanly!
        var resB = instanceB.run(req);
        assertEquals(resA.executionId(), resB.executionId());

        // Different payload on same idempotencyKey from instanceB -> 409 conflict!
        var conflictReq = new RuntimeProjectWorkflowExecutionService.RunRequest(
                11L, "erp", "invoice-audit", null, null, null, Map.of("amount", 999),
                30_000L, "u1", "idem-cross-1", "INV-2026-88", null, null, null);
        var ex = assertThrows(RuntimeProjectWorkflowExecutionService.ExecutionException.class,
                () -> instanceB.run(conflictReq));
        assertEquals(409, ex.status());
        assertEquals("WORKFLOW_IDEMPOTENCY_CONFLICT", ex.code());

        // Cross-instance businessKey lookup & OTLP trace export!
        List<RuntimeProjectWorkflowExecutionService.ExecutionView> found =
                instanceB.listByBusinessKey("erp", "INV-2026-88", 10);
        assertEquals(1, found.size());
        assertEquals(resA.executionId(), found.get(0).executionId());

        Map<String, Object> trace = instanceB.getOtelTrace("erp", resA.executionId());
        List<Map<String, Object>> resourceSpans = (List<Map<String, Object>>) trace.get("resourceSpans");
        assertNotNull(resourceSpans);
        List<Map<String, Object>> scopeSpans = (List<Map<String, Object>>) resourceSpans.get(0).get("scopeSpans");
        List<Map<String, Object>> spans = (List<Map<String, Object>>) scopeSpans.get(0).get("spans");
        assertTrue(spans.size() >= 2, "Expected workflow root span + LLM node span");
        assertEquals(32, String.valueOf(spans.get(0).get("traceId")).length());
    }

    @Test
    @SuppressWarnings("unchecked")
    void webhookDispatcherValidatesSsrfBuildsHitlCardsAndSignsRequests() throws Exception {
        RuntimeWorkflowWebhookDispatcher strict = new RuntimeWorkflowWebhookDispatcher(objectMapper);
        var blocked = assertThrows(RuntimeProjectWorkflowExecutionService.ExecutionException.class,
                () -> strict.validateCallbackUrl("http://127.0.0.1:8080/hook"));
        assertEquals("WORKFLOW_WEBHOOK_URL_BLOCKED", blocked.code());
        var blockedMeta = assertThrows(RuntimeProjectWorkflowExecutionService.ExecutionException.class,
                () -> strict.validateCallbackUrl("http://169.254.169.254/latest/meta-data"));
        assertEquals("WORKFLOW_WEBHOOK_URL_BLOCKED", blockedMeta.code());

        RuntimeProjectWorkflowExecutionService.ExecutionView waitingApproval =
                new RuntimeProjectWorkflowExecutionService.ExecutionView(
                        "wfe_approve_1", "trace_1", "erp", "wf-1", "refund-approval", 3L,
                        "WAITING_INPUT", true, true, "RUNTIME_INTERACTION_WAITING",
                        "请审批 500 元退款", null, "approve_1", "HUMAN_APPROVAL",
                        "ix_77", Map.of("title", "退款审批"), null,
                        "2026-12-06T03:00:00Z", "2026-12-06T03:00:01Z", "idem-1", "ORD-500");

        Map<String, Object> feishu = RuntimeWorkflowWebhookDispatcher.buildPayload(
                "feishu", "workflow.waiting_approval", waitingApproval);
        assertEquals("interactive", feishu.get("msg_type"));
        Map<String, Object> dingtalk = RuntimeWorkflowWebhookDispatcher.buildPayload(
                "dingtalk", "workflow.waiting_approval", waitingApproval);
        assertEquals("actionCard", dingtalk.get("msgtype"));
        Map<String, Object> wecom = RuntimeWorkflowWebhookDispatcher.buildPayload(
                "wecom", "workflow.waiting_approval", waitingApproval);
        assertEquals("markdown", wecom.get("msgtype"));

        AtomicReference<String> receivedSig = new AtomicReference<>();
        AtomicReference<String> receivedTs = new AtomicReference<>();
        AtomicReference<String> receivedEvent = new AtomicReference<>();
        AtomicReference<String> receivedBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            receivedSig.set(exchange.getRequestHeaders().getFirst("X-ReachAI-Webhook-Signature"));
            receivedTs.set(exchange.getRequestHeaders().getFirst("X-ReachAI-Webhook-Timestamp"));
            receivedEvent.set(exchange.getRequestHeaders().getFirst("X-ReachAI-Webhook-Event"));
            receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(200, 2);
            exchange.getResponseBody().write("ok".getBytes(StandardCharsets.UTF_8));
            exchange.close();
        });
        server.start();
        try {
            RuntimeWorkflowWebhookDispatcher localDispatcher = new RuntimeWorkflowWebhookDispatcher(
                    objectMapper, HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build(), true);
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/hook";
            boolean delivered = localDispatcher.deliverSync(
                    new RuntimeWorkflowWebhookDispatcher.CallbackConfig(url, "whsec_test_123", "feishu"),
                    "workflow.waiting_approval",
                    waitingApproval);
            assertTrue(delivered);
            assertEquals("workflow.waiting_approval", receivedEvent.get());
            String expected = "sha256=" + RuntimeWorkflowWebhookDispatcher.signHmacSha256(
                    "whsec_test_123", receivedTs.get() + "\n" + receivedBody.get());
            assertEquals(expected, receivedSig.get());
            assertTrue(receivedBody.get().contains("ORD-500"));
        } finally {
            server.stop(0);
        }
    }
}
