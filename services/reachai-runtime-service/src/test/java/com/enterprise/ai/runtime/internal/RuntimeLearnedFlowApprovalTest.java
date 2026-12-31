package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.client.capability.CapabilityResponses;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeInteractionEventMapper;
import com.enterprise.ai.runtime.execution.RuntimeInteractionExpiryProcessor;
import com.enterprise.ai.runtime.execution.RuntimeInteractionExpiryTracePort;
import com.enterprise.ai.runtime.execution.RuntimeInteractionResumeService;
import com.enterprise.ai.runtime.execution.RuntimeInteractionSessionMapper;
import com.enterprise.ai.runtime.execution.RuntimeSupervisorApprovalService;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.execution.policy.WorkflowSimulation;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.internal.RuntimeLearnedFlowService.CapabilityStep;
import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.enterprise.ai.runtime.workflow.RuntimeCapabilityContractPins;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDocumentCanonicalizer;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowReleaseValidationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Generated graph, real checkpoint codec, H2 session claims and real resume. Only external calls are fixtures. */
class RuntimeLearnedFlowApprovalTest {
    private static final String ORDER = "orders:submit";
    private static final String NOTIFY = "orders:notify";
    private static final String PARAMETERS = """
            [{"name":"orderNo","type":"string","required":true},{"name":"urgent","type":"boolean","required":true}]
            """;
    private static final String RECEIPT = "第 1 步「提交订单」业务回执\n演练回执 A001";
    private static final Map<String,Object> PARAMS = Map.of("question", "提交订单", "orderNo", "A001", "urgent", false);
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final RuntimeCapabilityCatalogClient tools = mock(RuntimeCapabilityCatalogClient.class);
    private final RuntimeModelServiceClient models = mock(RuntimeModelServiceClient.class);
    private final RuntimeControlCatalogClient control = mock(RuntimeControlCatalogClient.class);
    private final WorkflowExecutionIdentity runner = WorkflowExecutionIdentity.fromEmbedSession("tenant", 7L, "orders", "runner");
    private final RuntimeInteractionResumeService.Ownership owner =
            new RuntimeInteractionResumeService.Ownership("orders", "chat", runner);
    private final RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(json, models, tools, control, null, null, null);
    private RuntimeQueryTestDatabase db;
    private RuntimeInteractionSessionMapper sessions;
    private RuntimeWorkflowInteractionSessionService waits;
    private RuntimeInteractionResumeService resume;

    @BeforeEach
    void setUp() throws Exception {
        db = new RuntimeQueryTestDatabase(List.of("runtime_interaction_session", "runtime_interaction_event"),
                RuntimeInteractionSessionMapper.class, RuntimeInteractionEventMapper.class);
        sessions = db.mapper(RuntimeInteractionSessionMapper.class);
        waits = transactional(new RuntimeWorkflowInteractionSessionService(sessions,
                db.mapper(RuntimeInteractionEventMapper.class), json));
        var expiry = transactional(new RuntimeInteractionExpiryProcessor(sessions, waits,
                mock(RuntimeInteractionExpiryTracePort.class), mock(RuntimeSupervisorApprovalService.class)));
        resume = transactional(new RuntimeInteractionResumeService(waits, executor, json, expiry));
        when(tools.getToolDefinition(ORDER)).thenReturn(definition(ORDER, 31L, "IRREVERSIBLE", PARAMETERS));
        when(tools.getToolDefinition(NOTIFY)).thenReturn(definition(NOTIFY, 32L, "WRITE", "[]"));
    }

    private static Map<String,Object> definition(String ref, long asset, String effect, String parameters) {
        return Map.ofEntries(Map.entry("qualifiedName", ref), Map.entry("name", ref.split(":")[1]),
                Map.entry("sideEffect", effect), Map.entry("parametersJson", parameters),
                Map.entry("enabled", true), Map.entry("sourceAvailability", "READY"),
                Map.entry("assetType", "BUSINESS_METHOD"), Map.entry("assetId", asset),
                Map.entry("acceptedRevisionId", 11L), Map.entry("projectId", 7L), Map.entry("projectCode", "orders"),
                Map.entry("contractHash", "a".repeat(64)), Map.entry("businessContractHash", "b".repeat(64)),
                Map.entry("bindingHash", "c".repeat(64)), Map.entry("executionRevision", "d".repeat(64)));
    }

    @AfterEach
    void close() {
        if (db != null) db.close();
        verifyNoInteractions(models);
    }

    @Test
    void confirmationUsesTheDisplayedCheckpointOnceAndReplaysTheReceipt() throws Exception {
        var wait = start(false);
        String message = json.valueToTree(wait.uiRequest()).path("message").asText();
        assertTrue(message.contains("不可撤销") && message.contains("orderNo = \"A001\"")
                && message.contains("urgent = false"), message);
        when(tools.invokeTool(eq(ORDER), anyMap())).thenAnswer(CapabilityResponses.returning("演练回执 A001"));
        var confirmed = Map.<String,Object>of("action", "confirm", "idempotencyKey", "attempt",
                "values", Map.of("orderNo", "changed", "params", Map.of("urgent", true)));
        var first = resume.resume(wait.interactionId(), confirmed, owner);
        assertEquals("COMPLETED", first.get("status"), first.toString());
        assertEquals(RECEIPT, first.get("answer"));
        var replay = resume.resume(wait.interactionId(), confirmed, owner);
        assertEquals(true, replay.get("idempotentReplay"));
        assertEquals(RECEIPT, replay.get("answer"));
        assertEquals(false, submit(wait.interactionId(), "confirm", "new-attempt").get("success"));
        verify(tools).invokeTool(eq(ORDER), argThat(body -> Map.of("orderNo", "A001", "urgent", false)
                .equals(body.get("input")) && body.get("idempotencyKey") != null));
        verify(tools, times(1)).invokeTool(anyString(), anyMap());
    }

    @Test
    void anotherSubmitterCannotDispatchTheWriteWhileItsReceiptIsOutstanding() throws Exception {
        String id = start(false).interactionId();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(tools.invokeTool(eq(ORDER), anyMap())).thenAnswer(call -> {
            started.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS));
            return CapabilityResponses.success(ORDER, call.getArgument(1), "演练回执 A001");
        });
        var worker = Executors.newSingleThreadExecutor();
        try {
            var first = worker.submit(() -> submit(id, "confirm", "primary"));
            assertTrue(started.await(10, TimeUnit.SECONDS));
            assertEquals("RESUMING", sessions.selectById(id).getStatus());
            assertEquals(false, submit(id, "confirm", "concurrent").get("success"));
            release.countDown();
            assertEquals(RECEIPT, first.get(10, TimeUnit.SECONDS).get("answer"));
            verify(tools).invokeTool(eq(ORDER), anyMap());
        } finally {
            release.countDown();
            worker.shutdownNow();
        }
    }

    @Test
    void rejectionStopsTheWholeChainAndCannotBeReopened() throws Exception {
        String id = start(true).interactionId();
        var result = submit(id, "reject", "no");
        assertEquals("已取消「提交订单」，后续步骤将停止。", result.get("answer"), result.toString());
        assertEquals(false, submit(id, "confirm", "late").get("success"));
        verify(tools, never()).invokeTool(anyString(), anyMap());
    }

    @Test
    void expiryRejectsLateApprovalWithoutExecutingTheTool() throws Exception {
        String id = start(false).interactionId();
        db.jdbc().update("UPDATE runtime_interaction_session SET expires_at = ? WHERE id = ?",
                java.time.LocalDateTime.now().minusMinutes(1), id);
        assertEquals("RUNTIME_INTERACTION_EXPIRED", submit(id, "confirm", "late").get("code"));
        assertEquals("EXPIRED", sessions.selectById(id).getStatus());
        verify(tools, never()).invokeTool(anyString(), anyMap());
    }

    @Test
    void separateApprovalsDoNotReplayOrConcealAnEarlierWrite() throws Exception {
        String id = start(true).interactionId();
        when(tools.invokeTool(eq(ORDER), anyMap())).thenAnswer(CapabilityResponses.returning("演练回执 A001"));
        var next = submit(id, "confirm", "yes");
        assertEquals("WAITING_USER", next.get("status"), next.toString());
        String nextId = (String) next.get("interactionId");
        assertNotEquals(id, nextId);
        var second = sessions.selectById(nextId);
        assertEquals("write_approval_2", second.getNodeId());
        String message = json.readTree(second.getUiRequestJson()).path("message").asText();
        assertTrue(message.contains("不接收业务参数") && message.contains(RECEIPT), message);
        var result = submit(nextId, "reject", "no");
        assertEquals("已取消「发送通知」，后续步骤将停止。\n此前已执行的操作不会撤销。\n" + RECEIPT, result.get("answer"));
        verify(tools).invokeTool(eq(ORDER), anyMap());
        verify(tools, never()).invokeTool(eq(NOTIFY), anyMap());
    }

    @Test
    void businessFailureStopsBeforeReceiptAndCannotBeRetriedByReplay() throws Exception {
        String id = start(true).interactionId();
        when(tools.invokeTool(eq(ORDER), anyMap())).thenAnswer(CapabilityResponses.returning(
                Map.of("success", false, "code", "500", "message", "订单状态不允许提交")));
        var result = submit(id, "confirm", "try");
        assertEquals("FAILED", result.get("status"), result.toString());
        assertEquals(false, result.get("success"));
        assertEquals("RUNTIME_GRAPH_TOOL_BUSINESS_RESPONSE_FAILED", result.get("code"));
        assertFalse(result.get("answer").toString().contains("业务回执"));
        assertEquals(false, submit(id, "confirm", "try").get("success"));
        verify(tools).invokeTool(eq(ORDER), anyMap());
        verify(tools, never()).invokeTool(eq(NOTIFY), anyMap());
    }

    @Test
    void transportFailureDoesNotProduceAReceiptOrRetryTheWrite() throws Exception {
        String id = start(false).interactionId();
        when(tools.invokeTool(eq(ORDER), anyMap())).thenThrow(new IllegalStateException("timeout"));
        var result = submit(id, "confirm", "try");
        assertEquals("FAILED", result.get("status"));
        assertEquals("RUNTIME_GRAPH_TOOL_FAILED", result.get("code"));
        assertFalse(result.get("answer").toString().contains("业务回执"));
        assertEquals(false, submit(id, "confirm", "try").get("success"));
        verify(tools).invokeTool(eq(ORDER), anyMap());
    }

    @Test
    void successfulResponseWithoutDetailsAsksForVerificationInsteadOfInventingAnOutcome() throws Exception {
        String id = start(false).interactionId();
        when(tools.invokeTool(eq(ORDER), anyMap())).thenAnswer(CapabilityResponses.returning(null));
        assertEquals("第 1 步「提交订单」业务回执\n业务系统未返回回执内容，请核对结果，勿重复提交。",
                submit(id, "confirm", "try").get("answer"));
        verify(tools).invokeTool(eq(ORDER), anyMap());
    }

    @Test
    void generatedGraphUsesTheSameApprovalRoutesArgumentsAndReceiptInSimulation() throws Exception {
        String graph = graph(false);
        var approved = simulate(graph, "approved", "演练回执 A001", null);
        assertNull(approved.violation());
        assertEquals(List.of("user_input", "write_approval", "step_1", "answer"), approved.nodes());
        assertEquals(RECEIPT, approved.result().answer());
        assertEquals(1, approved.calls().size());
        assertEquals(Map.of("orderNo", "A001", "urgent", false), approved.calls().get(0).input());
        var rejected = simulate(graph, "rejected", null, null);
        assertNull(rejected.violation());
        assertEquals("已取消「提交订单」，后续步骤将停止。", rejected.result().answer());
        assertTrue(rejected.calls().isEmpty());
        var failed = simulate(graph, "approved", null, WorkflowSimulation.TOOL_FAILURE);
        assertNull(failed.violation());
        assertFalse(failed.result().success());
        assertEquals(WorkflowSimulation.TOOL_FAILURE, failed.result().code());
        assertEquals(List.of("user_input", "write_approval", "step_1"), failed.nodes());
        verify(tools, never()).invokeTool(anyString(), anyMap());
    }

    private WorkflowSimulation.Outcome simulate(String graph, String decision, Object output, String error) {
        String hash = "e".repeat(64);
        var plan = new WorkflowSimulation(hash, Map.of("write_approval", decision),
                Map.of("step_1", new WorkflowSimulation.Tool(ORDER, "IRREVERSIBLE", output, error)));
        return executor.executeSimulation(graph, Map.of("params", PARAMS, "message", "提交订单"),
                WorkflowExecutionIdentity.fromAgent("tenant", 7L, "orders", null),
                RuntimeEvalExecutionContext.readOnly("experiment:1", "item:1", hash), plan);
    }

    private Map<String,Object> submit(String id, String action, String key) {
        return resume.resume(id, Map.of("action", action, "idempotencyKey", key), owner);
    }

    private String graph(boolean twoWrites) throws Exception {
        var order = new CapabilityStep(ORDER, "提交订单", false, tools.getToolDefinition(ORDER));
        var notify = new CapabilityStep(NOTIFY, "发送通知", false, tools.getToolDefinition(NOTIFY));
        var draft = new LearnedFlowTemplate(json).build(twoWrites ? List.of(order, notify) : List.of(order), null);
        String graph = json.writeValueAsString(new RuntimeWorkflowDocumentCanonicalizer(json).canonicalizeGraphSpec(draft));
        var workflow = new RuntimeWorkflowDefinitionEntity();
        workflow.setId("wf_orders");
        workflow.setProjectId(7L);
        workflow.setProjectCode("orders");
        workflow.setName("订单提交");
        workflow.setWorkflowKind("GENERAL");
        workflow.setExecutionEngine("GRAPH_SPEC");
        workflow.setGraphSpecJson(graph);
        var report = new RuntimeWorkflowReleaseValidationService(control, json,
                new com.enterprise.ai.runtime.workflow.node.RuntimeWorkflowNodeCapabilityRegistry(),
                org.mockito.Mockito.mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowResourceBindingService.class)).validate(workflow);
        assertTrue(report.valid(), () -> report.errors().toString());
        var pins = new RuntimeCapabilityContractPins(tools, json, org.mockito.Mockito.mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowHttpApiService.class));
        String published = pins.pin(graph, workflow);
        assertEquals("IRREVERSIBLE", pins.businessMethodRiskFloor(published));
        return published;
    }

    private RuntimeGraphSpecExecutionResult start(boolean twoWrites) throws Exception {
        String graph = graph(twoWrites);
        var wait = executor.execute(graph, Map.of("params", PARAMS, "sessionId", "chat", "projectCode", "orders",
                "agentId", "bot", "message", "提交订单"), runner);
        assertTrue(wait.isWaitingUser(), wait.toString());
        verify(tools, never()).invokeTool(anyString(), anyMap());
        waits.createWaitingSession(new RuntimeWorkflowInteractionSessionService.CreateRequest(
                wait.interactionId(), "WORKFLOW", "run", "trace", "wf_orders", 23L, graph, wait.nodeId(),
                "CONFIRM_ACTION", wait.resumeCheckpoint(), wait.uiRequest(), Map.of(), "orders", "tenant",
                "chat", "runner", 3600));
        return wait;
    }

    @SuppressWarnings("unchecked")
    private <T> T transactional(T target) {
        var proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(db.jdbc().getDataSource()),
                new AnnotationTransactionAttributeSource()));
        return (T) proxy.getProxy();
    }
}
