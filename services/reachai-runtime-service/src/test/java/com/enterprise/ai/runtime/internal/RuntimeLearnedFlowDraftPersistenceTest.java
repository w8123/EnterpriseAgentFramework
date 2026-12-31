package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigVersionMapper;
import com.enterprise.ai.runtime.agent.RuntimeAgentMapper;
import com.enterprise.ai.runtime.agent.RuntimeAgentService;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolMapper;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.eval.RuntimeProjectEvalSettingLookup;
import com.enterprise.ai.runtime.eval.RuntimeProjectEvalSettingMapper;
import com.enterprise.ai.runtime.internal.RuntimeLearnedFlowService.ChainFlowRequest;
import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.enterprise.ai.runtime.trace.RuntimeTraceQueryService;
import com.enterprise.ai.runtime.trace.RuntimeTraceSpanMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowImprovementReview;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowManagementService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowToolCatalogQuery;
import com.enterprise.ai.runtime.workflow.aicoding.RuntimeWorkflowAiCodingService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real Agent bindings and policy locks; the trace sample, capability and Workflow catalogs are fixtures. */
class RuntimeLearnedFlowDraftPersistenceTest {
    private static final String REF = "orders:listOrders";
    private final RuntimeWorkflowManagementService workflows = mock(RuntimeWorkflowManagementService.class);
    private final RuntimeWorkflowAiCodingService creator = mock(RuntimeWorkflowAiCodingService.class);
    private final RuntimeWorkflowImprovementReview review = mock(RuntimeWorkflowImprovementReview.class);
    private final RuntimeCapabilityCatalogClient catalog = mock(RuntimeCapabilityCatalogClient.class);
    private RuntimeQueryTestDatabase db;
    private RuntimeLearnedFlowService flows;
    private TransactionTemplate tx;

    @BeforeEach
    void setUp() throws Exception {
        db = new RuntimeQueryTestDatabase(List.of("runtime_agent", "runtime_agent_config_version",
                "runtime_agent_workflow_tool", "runtime_project_eval_setting", "runtime_run", "runtime_trace_span"),
                RuntimeAgentMapper.class, RuntimeAgentConfigVersionMapper.class, RuntimeAgentWorkflowToolMapper.class,
                RuntimeProjectEvalSettingMapper.class, RuntimeTraceSpanMapper.class);
        tx = new TransactionTemplate(new DataSourceTransactionManager(db.jdbc().getDataSource()));
        db.jdbc().update("""
                INSERT INTO runtime_agent (id,key_slug,name,project_id,project_code,enabled,active_config_version_id)
                VALUES ('agent','orders-assistant','Orders',7,'orders',true,3)
                """);
        db.jdbc().update("""
                INSERT INTO runtime_agent_config_version (id,agent_id,version_no,status,model_instance_id)
                VALUES (3,'agent',3,'ACTIVE','model')
                """);
        db.jdbc().update("INSERT INTO runtime_project_eval_setting (project_code,auto_draft_readonly_flows) VALUES ('orders',true)");
        var toolCatalog = mock(RuntimeWorkflowToolCatalogQuery.class);
        when(toolCatalog.pinned(anyList())).thenReturn(Map.of(new RuntimeWorkflowToolCatalogQuery.Reference("wf", 8L),
                new RuntimeWorkflowToolCatalogQuery.Entry(null, null)));
        var json = new ObjectMapper();
        var agents = db.mapper(RuntimeAgentMapper.class);
        var configs = new RuntimeAgentConfigService(db.mapper(RuntimeAgentConfigVersionMapper.class),
                db.mapper(RuntimeAgentWorkflowToolMapper.class), null, null, agents, toolCatalog, json);
        var settings = new RuntimeProjectEvalSettingLookup(db.mapper(RuntimeProjectEvalSettingMapper.class));
        var traces = new RuntimeTraceQueryService(null, db.mapper(RuntimeTraceSpanMapper.class), json);
        for (int i = 1; i <= 3; i++) {
            db.jdbc().update("""
                    INSERT INTO runtime_run (trace_id,agent_id,project_code,run_type,entry_type,status,agent_config_version_id)
                    VALUES (?, 'agent', 'orders', 'AGENT', 'EMBED', 'COMPLETED', 3)
                    """, "trace-" + i);
            db.jdbc().update("""
                    INSERT INTO runtime_trace_span (trace_id,span_id,agent_id,project_code,span_type,status,tool_name,output_summary,started_at)
                    VALUES (?, 'call', 'agent', 'orders', 'PROJECT_CAPABILITY', 'SUCCESS', 'listOrders', ?, CURRENT_TIMESTAMP)
                    """, "trace-" + i, """
                    {"sourceKind":"CAPABILITY","sourceRef":"orders:listOrders","readOnly":true,"approvalPending":false}
                    """);
        }
        when(catalog.getToolDefinition(REF)).thenReturn(Map.of("projectId", 7L, "projectCode", "orders",
                "qualifiedName", REF, "name", "listOrders", "parametersJson", "[]", "sideEffect", "READ_ONLY",
                "assetType", "BUSINESS_METHOD", "sourceAvailability", "READY", "enabled", true, "contractHash", "hash"));
        flows = new RuntimeLearnedFlowService(new RuntimeAgentService(agents, configs), configs,
                traces, catalog, workflows, creator, settings, json, review);
    }

    @Test
    void staleForeignOrMixedTracesDoNotCountTowardsThreshold() {
        db.jdbc().update("UPDATE runtime_run SET agent_config_version_id=2 WHERE trace_id='trace-1'");
        assertTrue(flows.automaticCandidates("orders").isEmpty());
        db.jdbc().update("UPDATE runtime_run SET agent_config_version_id=3,workflow_call_count=1 WHERE trace_id='trace-1'");
        assertTrue(flows.automaticCandidates("orders").isEmpty());
        db.jdbc().update("UPDATE runtime_run SET workflow_call_count=0, project_code='another' WHERE trace_id='trace-1'");
        assertTrue(flows.automaticCandidates("orders").isEmpty());
        verifyNoInteractions(creator, review);
    }

    @AfterEach
    void close() {
        if (db != null) db.close();
    }

    @Test
    void disabledBindingIsNotACandidateAndPreexistingManualDraftIsNeverPublished() {
        db.jdbc().update("""
                INSERT INTO runtime_agent_workflow_tool (agent_id,agent_config_version_id,workflow_id,workflow_version_id,tool_name,enabled)
                VALUES ('agent',3,'wf',8,'orders',false)
                """);
        when(workflows.findByKeySlug(anyString())).thenReturn(Optional.of(
                RuntimeWorkflowDefinitionView.builder().id("wf").projectId(7L).status("ACTIVE").build()));
        assertTrue(flows.automaticCandidates("orders").isEmpty());
        when(workflows.findByKeySlug(anyString())).thenReturn(Optional.of(
                RuntimeWorkflowDefinitionView.builder().id("edited").projectId(7L).status("DRAFT").build()));
        assertTrue(flows.automaticCandidates("orders").isEmpty());
        assertEquals(0, db.jdbc().queryForObject("SELECT enabled FROM runtime_agent_workflow_tool", Integer.class));
        assertEquals(3L, db.jdbc().queryForObject("SELECT active_config_version_id FROM runtime_agent", Long.class));
        verifyNoInteractions(creator, review);
        verify(workflows, never()).publish(any(), any(), any(), any(), any());
    }

    @Test
    void policyPersistsOnlyTheReviewedDraftSwitchAndAudit() {
        var policy = new RuntimeProjectEvalSettingLookup(db.mapper(RuntimeProjectEvalSettingMapper.class));
        assertThrows(IllegalArgumentException.class, () -> policy.updateAutoDraftReadonlyFlows("orders", false, ""));
        assertFalse(policy.updateAutoDraftReadonlyFlows("orders", false, "operator"));
        assertTrue(policy.autoDraftProjects().isEmpty());
        var row = db.mapper(RuntimeProjectEvalSettingMapper.class).selectById("orders");
        assertEquals("orders", row.getProjectCode());
        org.junit.jupiter.api.Assertions.assertNotNull(row.getUpdatedAt());
        assertEquals("operator", row.getUpdatedBy());
        assertFalse(row.getAutoDraftReadonlyFlows());
        assertTrue(policy.updateAutoDraftReadonlyFlows("new-project", true, "operator"));
        assertEquals(List.of("new-project"), policy.autoDraftProjects());
    }

    @Test
    void rechecksPolicyAndAgentVersionAfterTheScan() {
        var pending = flows.automaticCandidates("orders").get(0);
        db.jdbc().update("UPDATE runtime_project_eval_setting SET auto_draft_readonly_flows=false");
        assertEquals(false, tx.execute(status -> flows.draftAutomatically(pending)));
        db.jdbc().update("UPDATE runtime_project_eval_setting SET auto_draft_readonly_flows=true");
        db.jdbc().update("UPDATE runtime_agent SET enabled=false");
        assertEquals(false, tx.execute(status -> flows.draftAutomatically(pending)));
        db.jdbc().update("UPDATE runtime_agent SET enabled=true,active_config_version_id=4");
        assertEquals(false, tx.execute(status -> flows.draftAutomatically(pending)));
        assertThrows(IllegalArgumentException.class, () -> tx.execute(status -> flows.draftChain("agent",
                new ChainFlowRequest(List.of(REF), null, 3L, Map.of(REF, "hash")))));
        verifyNoInteractions(creator, review);
    }

    @Test
    void staleContractOrAnInterveningStudioDraftStopsCreation() {
        var pending = flows.automaticCandidates("orders").get(0);
        assertThrows(IllegalArgumentException.class, () -> tx.execute(status -> flows.draftChain("agent",
                new ChainFlowRequest(List.of(REF), null, 3L, Map.of(REF, "old")))));
        when(workflows.findByKeySlug(anyString())).thenReturn(Optional.of(
                RuntimeWorkflowDefinitionView.builder().id("edited").projectId(7L).status("DRAFT").build()));
        assertEquals(false, tx.execute(status -> flows.draftAutomatically(pending)));
        verifyNoInteractions(creator, review);
    }

    private RuntimeWorkflowDefinitionView stubNewDraft() {
        var context = mock(RuntimeWorkflowAiCodingService.ContextView.class);
        var snapshot = mock(RuntimeWorkflowAiCodingService.WorkflowSnapshot.class);
        when(snapshot.id()).thenReturn("wf");
        when(context.workflow()).thenReturn(snapshot);
        when(creator.createWorkflow(any())).thenReturn(context);
        var draft = RuntimeWorkflowDefinitionView.builder().id("wf").projectId(7L).projectCode("orders")
                .status("DRAFT").updatedAt(LocalDateTime.now()).build();
        when(workflows.findById("wf")).thenReturn(Optional.of(draft));
        return draft;
    }

    @Test
    void manualDraftIsBoundToTheActiveVersionAndReturnsTheSavedRevision() throws Exception {
        var draft = stubNewDraft();
        var input = new ChainFlowRequest(List.of(REF), "订单", 3L, Map.of(REF, "hash"));
        var generated = tx.execute(status -> flows.draftChain("agent", input));
        assertNotNull(generated);
        assertTrue(generated.created());
        assertEquals(draft, generated.workflow());
        var created = ArgumentCaptor.forClass(RuntimeWorkflowAiCodingService.CreateRequest.class);
        verify(creator).createWorkflow(created.capture());
        assertEquals("model", created.getValue().defaultModelInstanceId());
        assertEquals(3L, created.getValue().extra().get("agentConfigVersionId"));
        assertEquals("FLOW_NEW", created.getValue().extra().get("source"));
        assertEquals(List.of(REF), created.getValue().extra().get("sourceRefs"));
        assertFalse(created.getValue().extra().containsKey("sourceRef"));
        verify(review).recordNew(draft, "agent");

        // An editable provenance marker alone cannot stand in for the separate source receipt.
        var json = new ObjectMapper();
        var existing = RuntimeWorkflowDefinitionView.builder().id("wf").projectId(7L).projectCode("orders")
                .status("DRAFT").updatedAt(draft.getUpdatedAt())
                .extraJson(json.writeValueAsString(created.getValue().extra()))
                .graphSpecJson(json.writeValueAsString(created.getValue().graphSpec())).build();
        when(workflows.findByKeySlug(anyString())).thenReturn(Optional.of(existing));
        assertThrows(IllegalArgumentException.class, () -> tx.execute(status -> flows.draftChain("agent", input)));
        verify(review).pending(existing);
        verify(workflows, never()).publish(any(), any(), any(), any(), any());
    }

    @Test
    void manualWriteDraftHasNoModelDependencyAndCannotBeCreatedByTheAutomaticScan() {
        var pending = flows.automaticCandidates("orders").get(0);
        var definition = new java.util.LinkedHashMap<>(catalog.getToolDefinition(REF));
        definition.put("sideEffect", "WRITE");
        when(catalog.getToolDefinition(REF)).thenReturn(definition);
        assertTrue(flows.automaticCandidates("orders").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> tx.execute(status -> flows.draftAutomatically(pending)));
        verifyNoInteractions(creator, review);
        db.jdbc().update("UPDATE runtime_agent_config_version SET model_instance_id='' WHERE id=3");
        var draft = stubNewDraft();
        var result = tx.execute(status -> flows.draftChain("agent",
                new ChainFlowRequest(List.of(REF), "提交订单", 3L, Map.of(REF, "hash"))));
        assertNotNull(result);
        assertTrue(result.created());
        var request = ArgumentCaptor.forClass(RuntimeWorkflowAiCodingService.CreateRequest.class);
        verify(creator).createWorkflow(request.capture());
        assertNull(request.getValue().defaultModelInstanceId());
        assertEquals(false, request.getValue().extra().get("readOnly"));
        assertEquals(false, request.getValue().extra().get("automatic"));
        var types = request.getValue().graphSpec().getNodes().stream().map(node -> node.getType()).toList();
        assertTrue(types.contains("HUMAN_APPROVAL"));
        assertFalse(types.contains("LLM"));
        verify(review).recordNew(draft, "agent");
        verify(workflows, never()).publish(any(), any(), any(), any(), any());
    }

    @Test
    void qualifyingAutomaticCandidateCreatesOnlyAReviewDraft() {
        var pending = flows.automaticCandidates("orders").get(0);
        var draft = stubNewDraft();
        assertEquals(true, tx.execute(status -> flows.draftAutomatically(pending)));
        var request = ArgumentCaptor.forClass(RuntimeWorkflowAiCodingService.CreateRequest.class);
        verify(creator).createWorkflow(request.capture());
        assertEquals(true, request.getValue().extra().get("automatic"));
        assertEquals(Map.of(REF, "hash"), request.getValue().extra().get("contractHashes"));
        assertEquals(List.of("question"), request.getValue().graphSpec().getInputSchema().get("required"));
        verify(review).recordNew(draft, "agent");
        verify(workflows, never()).publish(any(), any(), any(), any(), any());
        assertEquals(3L, db.jdbc().queryForObject("SELECT active_config_version_id FROM runtime_agent", Long.class));
        assertEquals(0, db.jdbc().queryForObject("SELECT COUNT(*) FROM runtime_agent_workflow_tool", Integer.class));
    }
}
