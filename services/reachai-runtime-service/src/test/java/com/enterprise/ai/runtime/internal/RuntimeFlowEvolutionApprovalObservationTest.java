package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService.WorkflowToolAttachmentState;
import com.enterprise.ai.runtime.agent.RuntimeAgentService;
import com.enterprise.ai.runtime.agent.RuntimeAgentService.EvolutionAgentSummary;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.eval.RuntimeProjectEvalSettingLookup;
import com.enterprise.ai.runtime.execution.RuntimeFlowConfirmationQuery;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeInteractionResumeService;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowApprovalService;
import com.enterprise.ai.runtime.execution.interaction.WorkflowApprovalAssignment;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.execution.RuntimeInteractionEventMapper;
import com.enterprise.ai.runtime.execution.RuntimeInteractionSessionMapper;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.enterprise.ai.runtime.trace.RuntimeTraceQueryService;
import com.enterprise.ai.runtime.trace.RuntimeTraceSpanMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionService.WorkflowSummary;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real Trace and interaction read models. The current binding and catalog are isolated fixtures. */
class RuntimeFlowEvolutionApprovalObservationTest {
    private static final String REF = "orders:submit";
    private RuntimeQueryTestDatabase db;
    private RuntimeFlowEvolutionService overview;
    private RuntimeWorkflowInteractionSessionService interactions;
    private final RuntimeAgentConfigService configs = mock(RuntimeAgentConfigService.class);
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final RuntimeLearnedFlowService generator = mock(RuntimeLearnedFlowService.class);

    @BeforeEach
    void setUp() throws Exception {
        db = new RuntimeQueryTestDatabase(List.of("runtime_run", "runtime_model_usage", "runtime_trace_span",
                "runtime_interaction_session", "runtime_interaction_event"),
                RuntimeTraceSpanMapper.class, RuntimeInteractionSessionMapper.class, RuntimeInteractionEventMapper.class);
        var sessions = db.mapper(RuntimeInteractionSessionMapper.class);
        interactions = new RuntimeWorkflowInteractionSessionService(sessions, db.mapper(RuntimeInteractionEventMapper.class), json);
        var agents = mock(RuntimeAgentService.class);
        when(agents.listEvolutionAgents(any())).thenReturn(List.of(new EvolutionAgentSummary(
                "assistant", 7L, "orders", "采购助手", 3L, true)));
        when(configs.listWorkflowToolStatesByConfigVersions(anyCollection())).thenReturn(List.of(
                new WorkflowToolAttachmentState("assistant", "wf", true, 23L, false, 3L)));
        var summary = new WorkflowSummary("wf", 7L, RuntimeLearnedFlowService.chainKeySlug("orders", List.of(REF)),
                "提交订单", "ACTIVE", "r1", List.of(REF));
        when(generator.findWorkflowSummariesByIds(anyCollection())).thenReturn(List.of(summary));
        var catalog = mock(RuntimeCapabilityCatalogClient.class);
        when(catalog.listProjectTools(7L)).thenReturn(List.of(Map.of("projectCode", "orders",
                "qualifiedName", REF, "name", "提交订单", "contractHash", "hash", "sideEffect", "WRITE",
                "assetType", "BUSINESS_METHOD", "status", "ACTIVE", "inputSchema", "[]")));
        overview = new RuntimeFlowEvolutionService(new RuntimeTraceQueryService(null, db.mapper(RuntimeTraceSpanMapper.class), json),
                agents, configs, catalog, generator, mock(RuntimeProjectEvalSettingLookup.class), json);
        ReflectionTestUtils.setField(overview, "confirmations", new RuntimeFlowConfirmationQuery(sessions));
    }

    @AfterEach
    void close() {
        if (db != null) db.close();
    }

    @Test
    void separatesDecisionsFromTerminalResumesAndNeverReportsDirectDelivery() {
        run("first");
        confirmation("first", "one", "COMPLETED", "confirm", true);
        confirmation("first", "two", "COMPLETED", "reject", false);
        run("second");
        confirmation("second", "three", "COMPLETED", "confirm", false);
        run("third");
        confirmation("third", "four", "FAILED", "confirm", false);
        run("fourth");
        confirmation("fourth", "five", "WAITING_USER", null, false);
        db.jdbc().update("UPDATE runtime_run SET status='WAITING_USER' WHERE trace_id='fourth'");
        db.jdbc().update("UPDATE runtime_trace_span SET status='WAITING_USER' WHERE trace_id='fourth'");
        // A stale direct-delivery marker cannot turn an approval workflow into a fast-path delivery.
        db.jdbc().update("""
                UPDATE runtime_run SET metadata_json='{"directFlow":true,"directFlowDelivered":true}'
                WHERE trace_id='second'
                """);
        var report = overview.overviewForProjects(java.util.List.of("orders"), 30, true);
        assertEquals(0, report.directRuns());
        assertEquals(0, report.activeDirectFlowCount());
        assertEquals(1, report.hotspots().size());
        var item = report.hotspots().get(0);
        assertEquals("WRITE_BOUND", item.category());
        assertEquals("APPROVAL", item.routeStatus());
        assertFalse(item.readOnly());
        assertNull(item.latencySavedMs());
        assertEquals(0, item.directRunCount());
        var observation = item.approvalObservation();
        assertNotNull(observation);
        assertEquals(4, observation.runCount());
        assertEquals(5, observation.confirmationCount());
        assertEquals(1, observation.waiting());
        assertEquals(3, observation.approved());
        assertEquals(1, observation.rejected());
        assertEquals(1, observation.completedAfterApproval());
        assertEquals(1, observation.failedAfterApproval());
        assertEquals(0, observation.unknown());
        assertEquals(4, observation.sampleTraceIds().size());
        assertFalse(report.toString().contains("private"));
    }

    @Test
    void manualWorkflowNeedsAnExactVersionAndVerifiedApproval() {
        var summary = new WorkflowSummary("wf", 7L, "manual", "人工编排流程", "ACTIVE", "r1", List.of());
        when(generator.findWorkflowSummariesByIds(anyCollection())).thenReturn(List.of(summary));
        assertTrue(overview.overviewForProjects(java.util.List.of("orders"), 30, true).hotspots().isEmpty());
        for (String trace : List.of("last", "prefix", "other")) {
            run(trace);
            confirmation(trace, trace, "WAITING_USER", null, false);
        }
        db.jdbc().update("""
                UPDATE runtime_trace_span SET metadata_json = CASE trace_id
                  WHEN 'last' THEN '{"workflowId":"wf","workflowVersionId":23}'
                  WHEN 'prefix' THEN '{"workflowId":"wf","workflowVersionId":230}'
                  WHEN 'other' THEN '{"workflowId":"wf","workflowVersionId":24,"workflowVersion":"v3"}' END
                WHERE span_type='WORKFLOW_TOOL'
                """);
        var items = overview.overviewForProjects(java.util.List.of("orders"), 30, true).hotspots();
        assertEquals(1, items.size());
        var item = items.get(0);
        assertEquals("WRITE_BOUND", item.category());
        assertEquals("APPROVAL", item.routeStatus());
        assertEquals(List.of("last"), item.approvalObservation().sampleTraceIds());
        assertEquals(1, item.approvalObservation().waiting());
        assertFalse(item.canDraft());
    }

    @Test
    void noEvidenceAndDisabledBindingsAreNotDirectFlows() {
        run("stale");
        db.jdbc().update("""
                UPDATE runtime_run SET metadata_json='{"directFlow":true,"directFlowDelivered":true}'
                WHERE trace_id='stale'
                """);
        var report = overview.overviewForProjects(java.util.List.of("orders"), 30, true);
        assertEquals(0, report.directRuns());
        assertEquals(1, report.reasoningRuns());
        var item = report.hotspots().get(0);
        assertEquals("WRITE_BOUND", item.category());
        assertEquals("APPROVAL", item.routeStatus());
        assertNull(item.approvalObservation());
        when(configs.listWorkflowToolStatesByConfigVersions(anyCollection())).thenReturn(List.of(
                new WorkflowToolAttachmentState("assistant", "wf", false, 23L, false, 3L)));
        assertEquals("DISABLED", overview.overviewForProjects(java.util.List.of("orders"), 30, true).hotspots().get(0).routeStatus());
    }

    @Test
    void excludesOtherVersionsOwnersTenantsAndNonApprovalInteractions() {
        for (String trace : List.of("stale", "wrong-agent", "other-tenant", "debug", "wrong-config",
                "foreign", "wrong-parent", "interaction", "unrelated", "missing", "child-version", "child-workflow",
                "parent-workflow", "other-project", "trusted")) {
            run(trace);
            confirmation(trace, trace, "WAITING_USER", null, false);
        }
        db.jdbc().update("UPDATE runtime_interaction_session SET workflow_version_id=24 WHERE trace_id='stale'");
        db.jdbc().update("UPDATE runtime_trace_span SET agent_id='other' WHERE trace_id='wrong-agent'");
        db.jdbc().update("UPDATE runtime_interaction_session SET tenant_id='other' WHERE trace_id='other-tenant'");
        db.jdbc().update("UPDATE runtime_run SET entry_type='DEBUG' WHERE trace_id='debug'");
        db.jdbc().update("UPDATE runtime_run SET agent_config_version_id=5 WHERE trace_id='wrong-config'");
        db.jdbc().update("UPDATE runtime_interaction_session SET app_id='another' WHERE trace_id='foreign'");
        db.jdbc().update("UPDATE runtime_trace_span SET parent_span_id='other' WHERE trace_id='wrong-parent'");
        db.jdbc().update("UPDATE runtime_trace_span SET project_code='other' WHERE trace_id='other-project' AND span_type='WORKFLOW_NODE'");
        db.jdbc().update("UPDATE runtime_trace_span SET metadata_json=REPLACE(metadata_json,':23',':230') WHERE trace_id='child-version' AND span_type='WORKFLOW_NODE'");
        db.jdbc().update("UPDATE runtime_trace_span SET metadata_json=REPLACE(metadata_json,'\"wf\"','\"other\"') WHERE trace_id='child-workflow' AND span_type='WORKFLOW_NODE'");
        db.jdbc().update("UPDATE runtime_trace_span SET metadata_json=REPLACE(metadata_json,'\"wf\"','\"other\"') WHERE trace_id='parent-workflow' AND span_type='WORKFLOW_TOOL'");
        db.jdbc().update("UPDATE runtime_trace_span SET metadata_json=REPLACE(metadata_json,'HUMAN_APPROVAL','INTERACTION') WHERE trace_id='interaction'");
        db.jdbc().update("UPDATE runtime_trace_span SET metadata_json=REPLACE(metadata_json,'wfi_unrelated','wfi_other') WHERE trace_id='unrelated'");
        db.jdbc().update("DELETE FROM runtime_trace_span WHERE trace_id='missing' AND span_type='WORKFLOW_NODE'");
        var observation = overview.overviewForProjects(java.util.List.of("orders"), 30, true).hotspots().get(0).approvalObservation();
        assertNotNull(observation);
        assertEquals(List.of("trusted"), observation.sampleTraceIds());
        assertEquals(1, observation.confirmationCount());
    }

    @Test
    void assignedDecisionWinsOverTheRunnersOppositeActionAndMissingEventsStayUnknown() {
        var decisions = new RuntimeWorkflowApprovalService(db.mapper(RuntimeInteractionSessionMapper.class), interactions);
        var executor = mock(RuntimeGraphSpecExecutor.class);
        when(executor.executeFromCheckpoint(any(), any(), any(), anyInt(), any(), any())).thenReturn(
                new RuntimeGraphSpecExecutionResult(true, "RUNTIME_GRAPH_EXECUTED", "done", "done", "ANSWER", List.of(), Map.of()));
        var resumes = new RuntimeInteractionResumeService(interactions, executor, json, null);
        var reviewer = new RuntimeWorkflowApprovalService.Approver("reviewer", "reviewer", "审核人", false, Map.of(), null, Map.of());
        var runner = new RuntimeInteractionResumeService.Ownership("orders", "chat",
                WorkflowExecutionIdentity.fromEmbedSession("tenant", null, null, "runner"));
        for (String decision : List.of("reject", "approve")) {
            run(decision);
            String id = "wfi_" + decision;
            var request = new RuntimeWorkflowInteractionSessionService.CreateRequest(id, "WORKFLOW", "run", decision,
                    "wf", 23L, """
                    {"schemaVersion":2,"entryNodeId":"approval","exitNodeIds":["done"],"nodes":[
                      {"id":"approval","type":"HUMAN_APPROVAL"},{"id":"done","type":"ANSWER"}],
                      "edges":[{"from":"approval","to":"done"}]}
                    """, "approval", "CONFIRM_ACTION", Map.of(), Map.of("component", "confirm"),
                    Map.of(), "orders", "tenant", "chat", "runner", null);
            interactions.createWaitingSession(RuntimeWorkflowApprovalService.assign(request,
                    Map.of(WorkflowApprovalAssignment.METADATA_KEY, Map.of("users", List.of(Map.of("username", "reviewer")))),
                    Map.of("userId", "runner"), Map.of()));
            approvalNode(decision, decision, id);
            decisions.decide(id, reviewer, decision, "private comment");
            var before = overview.overviewForProjects(java.util.List.of("orders"), 30, true).hotspots().get(0).approvalObservation();
            assertEquals(1, before.waiting());
            assertEquals(0, before.approved());
            var response = resumes.resume(id, Map.of("action", "reject".equals(decision) ? "confirm" : "reject"), runner);
            assertEquals("COMPLETED", response.get("status"), response.toString());
            var observed = overview.overviewForProjects(java.util.List.of("orders"), 30, true).hotspots().get(0).approvalObservation();
            assertEquals(1, observed.rejected());
            assertEquals("approve".equals(decision) ? 1 : 0, observed.approved());
            assertEquals(observed.approved(), observed.completedAfterApproval());
            assertFalse(observed.toString().contains("private"));
        }
        db.jdbc().update("DELETE FROM runtime_interaction_event WHERE event_type='SUBMITTED'");
        var missing = overview.overviewForProjects(java.util.List.of("orders"), 30, true).hotspots().get(0).approvalObservation();
        assertEquals(2, missing.unknown());
        assertEquals(0, missing.approved());
        assertEquals(0, missing.rejected());
    }

    @Test
    void unknownOutcomesAndIncompleteReceiptsStayUnknown() {
        run("one");
        confirmation("one", "waiting", "EXPIRED", null, false);
        confirmation("one", "unknown", "EXPIRED", "confirm", false);
        db.jdbc().update("UPDATE runtime_interaction_session SET resume_deadline_at=CURRENT_TIMESTAMP WHERE id='wfi_unknown'");
        confirmation("one", "missing", "COMPLETED", null, false);
        confirmation("one", "stop", "CANCELLED", null, false);
        confirmation("one", "busy", "RESUMING", "confirm", false);
        var observation = overview.overviewForProjects(java.util.List.of("orders"), 30, true).hotspots().get(0).approvalObservation();
        assertEquals(1, observation.expired());
        assertEquals(1, observation.cancelled());
        assertEquals(1, observation.resuming());
        assertEquals(2, observation.unknown());
        assertEquals(0, observation.completedAfterApproval());
    }

    private void run(String trace) {
        db.jdbc().update("""
                INSERT INTO runtime_run (trace_id,run_type,entry_type,status,project_code,tenant_id,agent_id,
                    agent_config_version_id,workflow_call_count,started_at)
                VALUES (?, 'AGENT', 'EMBED', 'COMPLETED', 'orders', 'tenant', 'assistant', 3, 1, CURRENT_TIMESTAMP)
                """, trace);
        db.jdbc().update("""
                INSERT INTO runtime_trace_span(trace_id,span_id,span_type,agent_id,project_code,tenant_id,node_id,status,metadata_json)
                VALUES (?, 'parent', 'WORKFLOW_TOOL', 'assistant', 'orders', 'tenant', 'wf', 'SUCCESS',
                   '{"workflowId":"wf","workflowVersionId":23,"workflowVersion":"v3"}')
                """, trace);
    }

    private void confirmation(String trace, String suffix, String status, String action, boolean next) {
        String id = "wfi_" + suffix;
        db.jdbc().update("""
                INSERT INTO runtime_interaction_session(id,trace_id,workflow_id,workflow_version_id,node_id,
                    interaction_type,status,checkpoint_schema_version,execution_engine_version,app_id,tenant_id,
                    submitted_payload_json,result_json,user_id)
                VALUES (?,?,'wf',23,'approval','CONFIRM_ACTION',?,1,'RUNTIME_KERNEL_V2','orders','tenant','private','private','private')
                """, id, trace, status);
        approvalNode(trace, suffix, id);
        if (action != null) interactions.writeEvent(id, "SUBMITTED", Map.of("action", action, "keys", List.of("private")), "private");
        if ("COMPLETED".equals(status)) interactions.writeEvent(id, status,
                next ? Map.of("nextInteractionId", "next") : Map.of("status", "COMPLETED"), "private");
    }

    private void approvalNode(String trace, String suffix, String id) {
        db.jdbc().update("""
                INSERT INTO runtime_trace_span(trace_id,span_id,parent_span_id,span_type,agent_id,project_code,tenant_id,
                    node_id,status,metadata_json)
                VALUES (?,?,'parent','WORKFLOW_NODE','assistant','orders','tenant','approval','SUCCESS',?)
                """, trace, suffix, "{\"nodeType\":\"HUMAN_APPROVAL\",\"interactionId\":\"" + id
                        + "\",\"workflowId\":\"wf\",\"workflowVersionId\":23}");
    }
}
