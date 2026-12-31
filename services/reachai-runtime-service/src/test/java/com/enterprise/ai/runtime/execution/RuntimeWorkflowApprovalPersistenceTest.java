package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.runtime.execution.interaction.WorkflowApprovalAssignment;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.interaction.RuntimeWorkflowApprovalInternalController;
import com.enterprise.ai.runtime.internalauth.VerifiedInternalServiceAuth;
import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Named approvers decide in their 待办; the runner's own conversation carries the decision forward. */
class RuntimeWorkflowApprovalPersistenceTest {
    private static final String ID = "wfi_approval";
    private static final String GRAPH = """
            {"schemaVersion":2,"entryNodeId":"approve","exitNodeIds":["done"],"nodes":[
              {"id":"approve","type":"HUMAN_APPROVAL"},{"id":"done","type":"ANSWER"}],
              "edges":[{"from":"approve","to":"done"}]}
            """;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private RuntimeQueryTestDatabase db;
    private RuntimeInteractionSessionMapper sessions;
    private RuntimeWorkflowInteractionSessionService waits;
    private RuntimeGraphSpecExecutor executor;
    private RuntimeInteractionResumeService resume;
    private RuntimeWorkflowApprovalService approvals;
    private RuntimeInteractionExpiryProcessor expiry;

    @BeforeEach
    void setUp() throws Exception {
        db = new RuntimeQueryTestDatabase(List.of("runtime_interaction_session", "runtime_interaction_event"),
                RuntimeInteractionSessionMapper.class, RuntimeInteractionEventMapper.class);
        sessions = spy(db.mapper(RuntimeInteractionSessionMapper.class));
        RuntimeInteractionEventMapper events = db.mapper(RuntimeInteractionEventMapper.class);
        waits = transactional(new RuntimeWorkflowInteractionSessionService(sessions, events, json));
        expiry = transactional(new RuntimeInteractionExpiryProcessor(sessions, waits,
                mock(RuntimeInteractionExpiryTracePort.class), mock(RuntimeSupervisorApprovalService.class)));
        executor = mock(RuntimeGraphSpecExecutor.class);
        when(executor.executeFromCheckpoint(any(), any(), any(), anyInt(), any(), any())).thenReturn(
                new RuntimeGraphSpecExecutionResult(true, "RUNTIME_GRAPH_EXECUTED", "已新建采购单", "done", "ANSWER",
                        List.of(), Map.of()));
        resume = transactional(new RuntimeInteractionResumeService(waits, executor, json, expiry));
        approvals = transactional(new RuntimeWorkflowApprovalService(sessions, waits));

        Map<String, Object> assignment = new LinkedHashMap<>();
        assignment.put("users", List.of(Map.of("username", "zhang", "displayName", "张经理")));
        assignment.put("roles", List.of("MANAGER"));
        assignment.put("allowRunner", false);
        var base = new RuntimeWorkflowInteractionSessionService.CreateRequest(ID, "WORKFLOW",
                "run-a", "trace-a", "wf-a", 23L, GRAPH, "approve", "CONFIRM_ACTION",
                Map.of("lastOutput", "采购 10 台电脑"),
                Map.of("component", "confirm", "title", "经理确认", "message", "采购 10 台电脑，确认吗？"),
                Map.of("agentId", "agent-1"), "orders", "tenant-a", "chat-a", "user-a", null);
        var assigned = RuntimeWorkflowApprovalService.assign(base,
                Map.of(WorkflowApprovalAssignment.METADATA_KEY, assignment),
                Map.of("userId", "user-a", "userName", "小王"), Map.of("workflowName", "新建采购单"));
        waits.createWaitingSession(assigned);
    }

    @AfterEach
    void close() { if (db != null) db.close(); }

    @Test
    void waitIsPersistedAsAssignedApprovalWithAPendingCardAndDayLongDeadline() {
        RuntimeInteractionSessionEntity row = row();
        assertEquals(WorkflowApprovalAssignment.INTERACTION_TYPE, row.getInteractionType());
        Map<String, Object> ui = waits.readMap(row.getUiRequestJson());
        assertEquals(WorkflowApprovalAssignment.COMPONENT, ui.get("component"));
        assertTrue(String.valueOf(ui.get("extension")).contains("张经理、管理人员"));
        assertTrue(row.getExpiresAt().isAfter(java.time.LocalDateTime.now().plusHours(23)));
    }

    @Test
    void theRunnerCannotConfirmForTheApprovers() {
        var response = resume.resume(ID, Map.of("action", "confirm", "values", Map.of(), "idempotencyKey", "k1"), owner());
        assertEquals(RuntimeWorkflowApprovalService.PENDING_CODE, response.get("code"));
        assertEquals(true, response.get("waiting"));
        assertEquals("WAITING_USER", row().getStatus());
        verifyNoInteractions(executor);
    }

    @Test
    void anAssignedUserSeesAndDecidesThenTheRunnerContinuesWithTheRecordedDecision() {
        var zhang = approver("zhang-runtime", "zhang", Map.of());
        List<Map<String, Object>> pending = approvals.page(zhang, "pending", 20, null, null).items();
        assertEquals(1, pending.size());
        assertEquals("新建采购单", pending.get(0).get("workflowName"));
        assertEquals("小王", pending.get(0).get("runnerName"));

        var decided = approvals.decide(ID, zhang, "approve", "同意，尽快下单");
        assertEquals("APPROVED", decided.get("status"));
        assertTrue(approvals.page(zhang, "pending", 20, null, null).items().isEmpty());
        assertEquals(1, approvals.page(zhang, "decided", 20, null, null).items().size());

        var status = approvals.runnerStatus(ID, "chat-a", "user-a", "orders");
        assertEquals("APPROVED", status.get("status"));
        assertEquals("张经理", status.get("approverName"));

        // The runner's client sends a generic "continue" (or even "reject"); the stored decision wins.
        var response = resume.resume(ID, Map.of("action", "reject", "values", Map.of(), "idempotencyKey", "k2"), owner());
        assertEquals(true, response.get("success"));
        assertEquals("COMPLETED", row().getStatus());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> checkpoint = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<WorkflowExecutionIdentity> identity = ArgumentCaptor.forClass(WorkflowExecutionIdentity.class);
        verify(executor).executeFromCheckpoint(any(), checkpoint.capture(), eq("approve"), anyInt(), any(), identity.capture());
        Map<?, ?> resumeContext = (Map<?, ?>) checkpoint.getValue().get(
                com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes.RESUME_CONTEXT_KEY);
        assertEquals("confirm", resumeContext.get("action"));
        assertEquals("同意，尽快下单", ((Map<?, ?>) resumeContext.get("values")).get("comment"));
        // Execution continues as the freshly authenticated runner, never as the approver.
        assertEquals("user-a", identity.getValue().getUserId());
        assertEquals("CONTINUED_APPROVED", approvals.page(zhang, "decided", 20, null, null).items().get(0).get("status"));
    }

    @Test
    void signedApprovalRequestsRequirePairedGrantsEvenIfSplitFieldsArePresent() throws Exception {
        var controller = new RuntimeWorkflowApprovalInternalController(approvals);
        var request = mock(HttpServletRequest.class);
        when(request.getAttribute(VerifiedInternalServiceAuth.REQUEST_ATTR)).thenReturn(new VerifiedInternalServiceAuth(
                InternalServiceAuthHeaders.CALLER_CONTROL,
                InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION, "default", "manager-id"));
        var reader = json.readerFor(RuntimeWorkflowApprovalInternalController.ApproverEnvelope.class)
                .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        for (String fields : List.of("", ",\"roleProjects\":{}", ",\"roleProjects\":{\"MANAGER\":[]}",
                ",\"roleProjects\":{\"MANAGER\":null}")) {
            RuntimeWorkflowApprovalInternalController.ApproverEnvelope actor = reader.readValue(
                    "{\"username\":\"manager\",\"roles\":[\"MANAGER\"],\"projectScope\":[\"*\"]" + fields + "}");
            var query = new RuntimeWorkflowApprovalInternalController.QueryRequest("count", null, actor, null, null);
            assertEquals(Map.of("count", 0L), controller.query(request, query).getBody());
            var decision = new RuntimeWorkflowApprovalInternalController.DecisionRequest("approve", null, actor);
            var denied = assertThrows(RuntimeWorkflowApprovalService.ApprovalException.class,
                    () -> controller.decide(request, ID, decision));
            assertEquals("WORKFLOW_APPROVAL_FORBIDDEN", denied.code());
        }
        assertNull(waits.readMap(row().getContinuationJson()).get(WorkflowApprovalAssignment.DECISION_KEY));

        RuntimeWorkflowApprovalInternalController.ApproverEnvelope granted = reader.readValue("""
                {"username":"manager","roleProjects":{"MANAGER":["orders"],"VIEWER":["crm"]}}
                """);
        var decision = new RuntimeWorkflowApprovalInternalController.DecisionRequest("approve", null, granted);
        assertEquals(401, controller.decide(mock(HttpServletRequest.class), ID, decision).getStatusCode().value());
        var result = (Map<?, ?>) controller.decide(request, ID, decision).getBody();
        assertEquals("APPROVED", result.get("status"));
        assertFalse(((Map<?, ?>) result.get("decision")).containsKey("approverUserId"));
        var recorded = (Map<?, ?>) waits.readMap(row().getContinuationJson()).get(WorkflowApprovalAssignment.DECISION_KEY);
        assertEquals("manager-id", recorded.get("approverUserId"));
        assertEquals(false, recorded.get("onBehalf"));
    }

    @Test
    void roleAssignmentsOnlyReachApproversWhoseGrantCoversTheProject() {
        var otherProject = approver("m1", "manager01", Map.of("MANAGER", List.of("crm")));
        assertTrue(approvals.page(otherProject, "pending", 20, null, null).items().isEmpty());
        var ex = assertThrows(RuntimeWorkflowApprovalService.ApprovalException.class,
                () -> approvals.decide(ID, otherProject, "approve", null));
        assertEquals(403, ex.status());

        var global = approver("m2", "manager02", Map.of("manager", List.of("*")));
        assertEquals(1, approvals.page(global, "pending", 20, null, null).items().size());
    }

    @Test
    void personalPagesAndCountsIncludeOlderWorkEvenWhenManyNewerRowsShareATimestamp() {
        db.jdbc().update("""
                insert into runtime_interaction_session
                  (id,node_id,interaction_type,continuation_json,app_id,user_id,create_time,expires_at,
                   checkpoint_schema_version,execution_engine_version)
                select concat('wfi_copy_', series.seq),node_id,interaction_type,continuation_json,app_id,user_id,
                       dateadd('SECOND', 1, create_time),expires_at,checkpoint_schema_version,execution_engine_version
                from runtime_interaction_session cross join system_range(1, 503) as series(seq) where id=?
                """, ID);
        var zhang = approver("zhang-runtime", "zhang", Map.of());
        assertEquals(504, approvals.page(zhang, "count", 0, null, null).count());
        assertEquals(1, approvals.page(zhang, "pending", 1, null, ID).items().size());
        var ids = new java.util.HashSet<Object>();
        String cursor = null;
        int pages = 0;
        do {
            var page = approvals.page(zhang, "personal", 200, cursor, null);
            assertTrue(++pages <= 3);
            for (var item : page.items()) {
                assertTrue(ids.add(item.get("interactionId")));
                assertEquals(true, item.get("actionable"));
                assertFalse(item.containsKey("message"));
                assertFalse(item.containsKey("sessionId"));
            }
            cursor = page.cursor();
        } while (cursor != null);
        assertEquals(504, ids.size());
        assertTrue(ids.contains(ID));
        db.jdbc().update("update runtime_interaction_session set user_id='zhang-runtime' where id<>?", ID);
        assertEquals(1, approvals.page(zhang, "count", 0, null, null).count());
        assertEquals(ID, approvals.page(zhang, "pending", 1, null, null).items().get(0).get("interactionId"));
    }

    @Test
    void oneProjectsRoleCannotBorrowAnotherProjectsPermissionsAndOwnerMustMatchVerifiedAccount() {
        var crossed = approver("m", "manager", Map.of("MANAGER", List.of("crm"), "VIEWER", List.of("orders")));
        assertEquals(0, approvals.page(crossed, "count", 0, null, null).count());
        assertEquals("WORKFLOW_APPROVAL_FORBIDDEN", assertThrows(RuntimeWorkflowApprovalService.ApprovalException.class,
                () -> approvals.decide(ID, crossed, "approve", null)).code());

        var row = row();
        var payload = new LinkedHashMap<>(waits.readMap(row.getContinuationJson()));
        payload.put(WorkflowApprovalAssignment.RUNNER_KEY, Map.of("source", "EMBED_SESSION", "userId", row.getUserId()));
        row.setContinuationJson(waits.writeJson(payload));
        sessions.updateById(row);
        var self = new RuntimeWorkflowApprovalService.Approver("platform-id", "manager", "Manager",
                false, Map.of("MANAGER", List.of("orders")), null,
                Map.of("orders", new RuntimeWorkflowApprovalService.BusinessActor("tenant-a", "user-a")));
        assertEquals(0, approvals.page(self, "count", 0, null, null).count());
        var follow = approvals.page(self, "personal", 1, null, null).items().get(0);
        assertEquals(false, follow.get("actionable"));
        assertEquals("chat-a", follow.get("sessionId"));
        assertEquals("WORKFLOW_APPROVAL_SELF_FORBIDDEN", assertThrows(RuntimeWorkflowApprovalService.ApprovalException.class,
                () -> approvals.decide(ID, self, "approve", null)).code());
        var other = new RuntimeWorkflowApprovalService.Approver("different", "other", "Other",
                false, Map.of(), null,
                Map.of("orders", new RuntimeWorkflowApprovalService.BusinessActor("other-tenant", "user-a")));
        assertTrue(approvals.page(other, "personal", 1, null, null).items().isEmpty());
    }

    @Test
    void theRunnerCannotApproveTheirOwnRunUnlessAllowed() {
        var runnerAsManager = approver("user-a", "xiaowang", Map.of("MANAGER", List.of("*")));
        var ex = assertThrows(RuntimeWorkflowApprovalService.ApprovalException.class,
                () -> approvals.decide(ID, runnerAsManager, "approve", null));
        assertEquals("WORKFLOW_APPROVAL_SELF_FORBIDDEN", ex.code());
        assertNull(waits.readMap(row().getContinuationJson()).get(WorkflowApprovalAssignment.DECISION_KEY));
    }

    @Test
    void aSecondDecisionIsRejectedAndTheFirstStands() {
        approvals.decide(ID, approver("z", "zhang", Map.of()), "reject", "预算不够");
        var ex = assertThrows(RuntimeWorkflowApprovalService.ApprovalException.class,
                () -> approvals.decide(ID, approver("m", "manager02", Map.of("MANAGER", List.of("*"))), "approve", null));
        assertEquals(409, ex.status());
        assertTrue(ex.getMessage().contains("张经理"));
        var response = resume.resume(ID, Map.of("action", "continue", "values", Map.of(), "idempotencyKey", "k3"), owner());
        assertEquals(true, response.get("success"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> checkpoint = ArgumentCaptor.forClass(Map.class);
        verify(executor).executeFromCheckpoint(any(), checkpoint.capture(), any(), anyInt(), any(), any());
        Map<?, ?> resumeContext = (Map<?, ?>) checkpoint.getValue().get(
                com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes.RESUME_CONTEXT_KEY);
        assertEquals("reject", resumeContext.get("action"));
    }

    @Test
    void anUnassignedUserCannotDecideButAnAdminMayOnBehalf() {
        var stranger = approver("s", "stranger", Map.of("DEVELOPER", List.of("*")));
        assertThrows(RuntimeWorkflowApprovalService.ApprovalException.class,
                () -> approvals.decide(ID, stranger, "approve", null));
        var admin = new RuntimeWorkflowApprovalService.Approver("admin-rt", "admin", "管理员", true,
                Map.of("PLATFORM_ADMIN", List.of("*")), null, Map.of());
        assertTrue(approvals.page(admin, "pending", 20, null, null).items().isEmpty());
        assertEquals(1, approvals.page(admin, "all", 20, null, null).items().size());
        var decided = approvals.decide(ID, admin, "approve", null);
        assertEquals(true, ((Map<?, ?>) decided.get("decision")).get("onBehalf"));
    }

    @Test
    void theRunnerMayWithdrawWhilePending() {
        var response = resume.resume(ID, Map.of("action", "cancel", "values", Map.of(), "idempotencyKey", "k4"), owner());
        assertEquals("CANCELLED", row().getStatus());
        assertEquals(true, response.get("success"));
        var ex = assertThrows(RuntimeWorkflowApprovalService.ApprovalException.class,
                () -> approvals.decide(ID, approver("z", "zhang", Map.of()), "approve", null));
        assertEquals("WORKFLOW_APPROVAL_CLOSED", ex.code());
    }

    @Test
    void runnerStatusIsScopedToTheStartingConversation() {
        assertThrows(RuntimeWorkflowApprovalService.ApprovalException.class,
                () -> approvals.runnerStatus(ID, "chat-other", null, "orders"));
        assertThrows(RuntimeWorkflowApprovalService.ApprovalException.class,
                () -> approvals.runnerStatus(ID, "chat-a", "someone-else", "orders"));
        assertEquals("PENDING", approvals.runnerStatus(ID, "chat-a", null, "orders").get("status"));
    }

    private static final String NESTED_GATE = """
            {"schemaVersion":2,"entryNodeId":"gate","exitNodeIds":["yes","no","late"],"nodes":[
              {"id":"gate","type":"HUMAN_APPROVAL","config":{"title":"Confirm","prompt":"Check",
                "approverMode":"ASSIGNED","approverUsers":["alice"],"onTimeout":"route_timeout",
                "notifyWebhookUrl":"https://example.invalid/notify","timeoutSeconds":120}},
              {"id":"yes","type":"ANSWER","config":{"template":"YES"}},
              {"id":"no","type":"ANSWER","config":{"template":"NO"}},
              {"id":"late","type":"ANSWER","config":{"template":"TIMEOUT"}}],
              "edges":[{"from":"gate","to":"yes","condition":"route:approved"},
                       {"from":"gate","to":"no","condition":"route:rejected"},
                       {"from":"gate","to":"late","condition":"route:timeout"}]}
            """;
    private final AtomicInteger downstream = new AtomicInteger();

    /** Real nested executors, persisted checkpoints, approval and resume transactions. No outbound calls. */
    private String startNested(String child) {
        String root = """
                {"schemaVersion":2,"entryNodeId":"outer","exitNodeIds":["next"],"nodes":[
                  {"id":"outer","type":"SUB_WORKFLOW","config":{"workflowId":"middle","versionId":4,"allowPause":true}},
                  {"id":"next","type":"SUB_WORKFLOW","config":{"workflowId":"downstream","versionId":5}}],
                  "edges":[{"from":"outer","to":"next","condition":"always"}]}
                """;
        String middle = """
                {"schemaVersion":2,"entryNodeId":"inner","exitNodeIds":["inner"],"nodes":[
                  {"id":"inner","type":"SUB_WORKFLOW","config":{"workflowId":"child","versionId":7,"allowPause":true}}]}
                """;
        var real = new RuntimeGraphSpecExecutor(json, mock(RuntimeModelServiceClient.class),
                mock(RuntimeCapabilityCatalogClient.class), mock(RuntimeControlCatalogClient.class), null, null, null);
        real.setSubWorkflowPort((id, version) -> switch (id + ":" + version) {
            case "middle:4" -> middle;
            case "child:7" -> child;
            case "downstream:5" -> {
                downstream.incrementAndGet();
                yield """
                        {"schemaVersion":2,"entryNodeId":"done","exitNodeIds":["done"],"nodes":[
                          {"id":"done","type":"ANSWER","config":{"template":"DONE"}}]}
                        """;
            }
            default -> throw new AssertionError("Unexpected version " + id + ":" + version);
        });
        resume = transactional(new RuntimeInteractionResumeService(waits, real, json, expiry));
        var paused = real.execute(root, Map.of("message", "test"), owner().trustedIdentity());
        assertTrue(paused.isWaitingUser(), paused::answer);
        var base = new RuntimeWorkflowInteractionSessionService.CreateRequest(
                paused.interactionId(), "WORKFLOW", "run-nested", "trace-nested", "root", 3L, root,
                paused.nodeId(), (String) paused.metadata().get("interactionType"), paused.resumeCheckpoint(),
                paused.uiRequest(), Map.of("conversationId", "test-conv"), "orders", "tenant-a", "chat-a",
                "user-a", (Integer) ((Map<?, ?>) paused.uiRequest()).get("ttlSeconds"));
        waits.createWaitingSession(RuntimeWorkflowApprovalService.assign(base, paused.metadata(),
                Map.of("userId", "user-a"), Map.of("workflowName", "Nested")));
        return paused.interactionId();
    }

    @ParameterizedTest
    @ValueSource(strings = {"approve", "reject", "timeout"})
    void nestedApprovalResumesOnlyWithTheRecordedDecision(String decision) {
        String id = startNested(NESTED_GATE);
        var session = sessions.selectById(id);
        assertEquals("outer", session.getNodeId());
        assertEquals(WorkflowApprovalAssignment.INTERACTION_TYPE, session.getInteractionType());
        var saved = waits.readMap(session.getContinuationJson());
        assertEquals("route_timeout", saved.get("onTimeout"));
        assertTrue(saved.containsKey(RuntimeWorkflowApprovalService.APPROVAL_WEBHOOK_KEY));
        var alice = approver("a", "alice", Map.of());
        assertEquals(1, approvals.page(alice, "count", 0, null, null).count());
        assertThrows(RuntimeWorkflowApprovalService.ApprovalException.class,
                () -> approvals.decide(id, approver("x", "stranger", Map.of()), "approve", null));
        assertEquals(RuntimeWorkflowApprovalService.PENDING_CODE,
                resume.resume(id, Map.of("action", "confirm"), owner()).get("code"));
        assertEquals(0, downstream.get());
        if ("timeout".equals(decision)) {
            assertTrue(expiry.expireOne(session, session.getExpiresAt().plusSeconds(1)));
        } else {
            approvals.decide(id, alice, decision, "reviewed");
        }
        var response = resume.resume(id, Map.of("action", "approve".equals(decision) ? "reject" : "confirm"), owner());
        assertEquals("COMPLETED", response.get("status"), response::toString);
        assertEquals(Map.of("approve", "DONE", "reject", "NO", "timeout", "TIMEOUT").get(decision), response.get("answer"));
        assertEquals("approve".equals(decision) ? 1 : 0, downstream.get());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void nestedApprovalCannotResumeWithADamagedAssignment(boolean missing) {
        String id = startNested(NESTED_GATE);
        approvals.decide(id, approver("a", "alice", Map.of()), "approve", null);
        var damaged = sessions.selectById(id);
        var continuation = waits.readMap(damaged.getContinuationJson());
        if (missing) continuation.remove(WorkflowApprovalAssignment.METADATA_KEY);
        else continuation.put(WorkflowApprovalAssignment.METADATA_KEY, Map.of("roles", List.of("MANAGER")));
        damaged.setContinuationJson(waits.writeJson(continuation));
        sessions.updateById(damaged);
        assertEquals(false, resume.resume(id, Map.of("action", "confirm"), owner()).get("success"));
        assertEquals(0, downstream.get());
    }

    @Test
    void enteringNestedApprovalAfterAnOrdinaryWaitOnlyPresentsThePendingCard() {
        String graph = NESTED_GATE.replace("\"entryNodeId\":\"gate\"", "\"entryNodeId\":\"first\"")
                .replace("\"nodes\":[", """
                        "nodes":[{"id":"first","type":"INTERACTION","config":{
                          "interactionType":"CONFIRM_ACTION","message":"Continue?"}},
                        """)
                .replace("\"edges\":[", """
                        "edges":[{"from":"first","to":"gate","condition":"route:confirm"},
                        """);
        String id = startNested(graph);
        var waiting = resume.resume(id, Map.of("action", "confirm"), owner());
        assertEquals("WAITING_USER", waiting.get("status"), waiting::toString);
        var metadata = (Map<?, ?>) waiting.get("metadata");
        assertEquals(WorkflowApprovalAssignment.INTERACTION_TYPE, metadata.get("interactionType"));
        assertEquals(WorkflowApprovalAssignment.COMPONENT, ((Map<?, ?>) waiting.get("uiRequest")).get("component"));
        assertEquals(waiting.get("uiRequest"), metadata.get("uiRequest"));
        assertFalse(metadata.containsKey(WorkflowApprovalAssignment.POLICY_KEY));
        assertFalse(metadata.containsKey(WorkflowApprovalAssignment.METADATA_KEY));
        String nextId = (String) waiting.get("interactionId");
        assertEquals(RuntimeWorkflowApprovalService.PENDING_CODE,
                resume.resume(nextId, Map.of("action", "confirm"), owner()).get("code"));
        var sameEmployee = new RuntimeWorkflowApprovalService.Approver("platform-account", "alice", "Alice",
                false, Map.of(), null,
                Map.of("orders", new RuntimeWorkflowApprovalService.BusinessActor("tenant-a", "user-a")));
        assertEquals("WORKFLOW_APPROVAL_SELF_FORBIDDEN",
                assertThrows(RuntimeWorkflowApprovalService.ApprovalException.class,
                        () -> approvals.decide(nextId, sameEmployee, "approve", null)).code());
        assertEquals(0, downstream.get());
        approvals.decide(nextId, approver("a", "alice", Map.of()), "approve", null);
        var finished = resume.resume(nextId, Map.of("action", "confirm"), owner());
        assertEquals("DONE", finished.get("answer"));
        assertFalse(((Map<?, ?>) finished.get("continuation")).containsKey(RuntimeWorkflowApprovalService.APPROVAL_WEBHOOK_KEY));
        assertEquals(1, downstream.get());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void ordinaryWaitAfterNestedApprovalKeepsConversationAndExpiresWithoutAnApprovalDecision(boolean assigned) {
        String graph = NESTED_GATE.replace("\"type\":\"ANSWER\",\"config\":{\"template\":\"YES\"}",
                "\"type\":\"INTERACTION\",\"config\":{\"interactionType\":\"CONFIRM_ACTION\",\"message\":\"Next?\"}");
        if (!assigned) graph = graph.replace("\"approverMode\":\"ASSIGNED\",\"approverUsers\":[\"alice\"]", "\"approverMode\":\"RUNNER\"");
        String id = startNested(graph);
        if (assigned) approvals.decide(id, approver("a", "alice", Map.of()), "approve", null);
        else assertEquals("WORKFLOW_APPROVAL_TIMEOUT_INVALID",
                resume.resume(id, Map.of("action", "timeout"), owner()).get("code"));
        var response = resume.resume(id, Map.of("action", "confirm"), owner());
        assertEquals("WAITING_USER", response.get("status"), response::toString);
        var next = sessions.selectById((String) response.get("interactionId"));
        assertNotEquals(id, next.getId());
        assertEquals("CONFIRM_ACTION", next.getInteractionType());
        var continuation = waits.readMap(next.getContinuationJson());
        assertEquals("test-conv", continuation.get("conversationId"));
        for (String key : List.of("onTimeout", "approvalWebhook", "approvalDecision", "approvalAssignment",
                "approvalRunner", "timeoutRouted")) assertFalse(continuation.containsKey(key), key);
        assertTrue(expiry.expireOne(next, next.getExpiresAt().plusSeconds(1)));
        var expired = sessions.selectById(next.getId());
        assertEquals("EXPIRED", expired.getStatus());
        assertFalse(waits.readMap(expired.getContinuationJson()).containsKey(WorkflowApprovalAssignment.DECISION_KEY));
        assertEquals(0, downstream.get());
    }

    private RuntimeWorkflowApprovalService.Approver approver(String runtimeUserId, String username,
                                                             Map<String, List<String>> grants) {
        return new RuntimeWorkflowApprovalService.Approver(runtimeUserId, username,
                "zhang".equals(username) ? "张经理" : null, false, grants, null, Map.of());
    }

    private RuntimeInteractionResumeService.Ownership owner() {
        return new RuntimeInteractionResumeService.Ownership("orders", "chat-a",
                WorkflowExecutionIdentity.fromEmbedSession("tenant-a", null, null, "user-a"));
    }

    @SuppressWarnings("unchecked")
    private <T> T transactional(T target) {
        ProxyFactory proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(db.jdbc().getDataSource()),
                new AnnotationTransactionAttributeSource()));
        return (T) proxy.getProxy();
    }

    private RuntimeInteractionSessionEntity row() { return sessions.selectById(ID); }
}
