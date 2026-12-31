package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentService;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.eval.RuntimeProjectEvalSettingLookup;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.internal.RuntimeFlowEvolutionService;
import com.enterprise.ai.runtime.internal.RuntimeLearnedFlowService;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryService;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorRequest;
import com.enterprise.ai.runtime.support.RuntimeQueryTestDatabase;
import com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter;
import com.enterprise.ai.runtime.trace.RuntimeTraceQueryService;
import com.enterprise.ai.runtime.trace.RuntimeTraceSpanMapper;
import com.enterprise.ai.runtime.trace.WorkflowTraceSanitizer;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SupervisorSopEvidenceTest {
    @Test void evolutionReadsOnlyTypedSupervisorDeliveryReceipts() throws Exception {
        var json = new ObjectMapper();
        var safe = WorkflowTraceSanitizer.sanitizeFinishMetadata(Map.of(
                "directFlow", true, "directFlowDelivered", true, "raw", "sensitive"));
        assertEquals(Map.of("directFlow", true, "directFlowDelivered", true), safe);
        assertEquals(safe, WorkflowTraceSanitizer.sanitizeRunMetadata(safe));
        assertEquals(Map.of("directFlow", false, "directFlowDelivered", false),
                WorkflowTraceSanitizer.sanitizeFinishMetadata(Map.of("directFlow", false, "directFlowDelivered", true)));
        assertTrue(WorkflowTraceSanitizer.sanitizeFinishMetadata(
                Map.of("directFlow", "true", "directFlowDelivered", true)).isEmpty());
        try (var db = new RuntimeQueryTestDatabase(List.of("runtime_trace_span", "runtime_run", "runtime_model_usage"),
                RuntimeTraceSpanMapper.class)) {
            var evidence = List.of(json.writeValueAsString(safe), "{}",
                    "{\"directFlow\":true,\"directFlowDelivered\":\"true\"}",
                    "{\"private\":\"sensitive\",\"nested\":{\"directFlow\":true,\"directFlowDelivered\":true}}",
                    "{\"directFlow\":true,\"directFlowDelivered\":true,\"directFlowDelivered\":false}",
                    json.writeValueAsString(safe) + " trailing",
                    json.writeValueAsString(safe) + " ".repeat(8200),
                    "{\"directFlow\":true,\"directFlowDelivered\":false}");
            for (int i = 0; i < evidence.size(); i++) {
                db.jdbc().update("""
                        INSERT INTO runtime_run (trace_id, run_type, entry_type, status, agent_id, project_code,
                                                 workflow_call_count, agent_config_version_id, metadata_json)
                        VALUES (?, 'AGENT', 'EMBED', 'COMPLETED', 'a', 'orders', 1, 3, ?)
                        """, "trace-" + i, evidence.get(i));
            }
            var query = new RuntimeTraceQueryService(null, db.mapper(RuntimeTraceSpanMapper.class), json);
            var rows = query.findEvolutionEmbedRuns(List.of("orders"), LocalDateTime.now().minusDays(1), 3000);
            assertEquals(evidence.size(), rows.size());
            assertEquals(1, rows.stream().filter(r -> Boolean.TRUE.equals(r.get("directFlowDelivered"))).count());
            assertFalse(rows.toString().contains("sensitive"));
            assertFalse(rows.toString().toLowerCase().contains("routeevidence"));
            var configs = mock(RuntimeAgentConfigService.class);
            var service = new RuntimeFlowEvolutionService(query, mock(RuntimeAgentService.class),
                    configs, mock(RuntimeCapabilityCatalogClient.class),
                    mock(RuntimeLearnedFlowService.class), mock(RuntimeProjectEvalSettingLookup.class), json);
            // A typed receipt alone does not establish the execution or the workflow version.
            assertEquals(0, service.overviewForProjects(List.of("orders"), 7, false).directRuns());
            for (int i = 0; i < evidence.size(); i++) {
                db.jdbc().update("""
                        INSERT INTO runtime_trace_span(trace_id, span_id, span_type, agent_id, project_code, node_id, status)
                        VALUES (?, ?, 'WORKFLOW_TOOL', 'a', 'orders', 'wf', 'SUCCESS')
                        """, "trace-" + i, "span-" + i);
            }
            assertEquals(0, service.overviewForProjects(List.of("orders"), 7, true).directRuns());
            when(configs.listWorkflowToolStatesByConfigVersions(java.util.Set.of(3L))).thenReturn(List.of(
                    new RuntimeAgentConfigService.WorkflowToolAttachmentState("a", "wf", true, 23L, false, 3L)));
            var overview = service.overviewForProjects(List.of("orders"), 7, true);
            assertEquals(1, overview.directRuns());
            assertEquals(evidence.size() - 1, overview.reasoningRuns());
        }
    }

    @Test void indexedEvolutionQueryUsesOnlySanitizedEmbedsFromTheAuthorizedProject() throws Exception {
        var json = new ObjectMapper();
        try (var db = new RuntimeQueryTestDatabase(List.of("runtime_trace_span", "runtime_run", "runtime_model_usage"),
                RuntimeTraceSpanMapper.class)) {
            var spans = db.mapper(RuntimeTraceSpanMapper.class);
            var trace = new SupervisorExecutionTraceService(new RuntimeTraceEvidenceWriter(spans, null),
                    null, json, null, null);
            var platform = new SupervisorPlatform(null, null, null, null, null, null,
                    RuntimeSessionMemoryService.transientOnly(), null, trace, json, null, null,
                new SupervisorMiddlewarePipeline(json, null),
                new SupervisorWorkspaceToolbox(json));
            for (String id : List.of("live", "debug", "outside")) {
                String project = "outside".equals(id) ? "other" : "orders";
                db.jdbc().update("""
                        INSERT INTO runtime_run (trace_id, run_type, entry_type, status, agent_id, project_code)
                        VALUES (?, 'AGENT', ?, 'COMPLETED', 'a', ?)
                        """, id, "debug".equals(id) ? "DEBUG" : "EMBED", project);
                var agent = new RuntimeAgentView("a", 3L, project, "assistant", "助手", null, "PROJECT", null,
                        true, 5L, 5L, 1, "ACTIVE", "AGENTSCOPE", 0, null, null, null, "SDK", null, null, null);
                var config = RuntimeAgentConfigSnapshot.builder().id(5L).agentId(agent.id()).maxWorkflowCalls(4)
                        .maxPlanSteps(6).maxReplans(2).toolCatalogMode("ALLOW_LIST").configJson("{}").build();
                var request = new SupervisorRequest(agent, config, List.of(), Map.of("message", "private input"),
                        null, null, null, WorkflowExecutionIdentity.fromAgent(null, null), List.of(), null, List.of(), List.of(),
                null, null, null, null);
                var handle = new SupervisorExecutionTraceService.TraceHandle(id, "root", 1L, LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope(project, null, project, "AGENTSCOPE"));
                var state = new SupervisorRunState(platform, request, handle, List.of(), null, new SupervisorDeadline(30_000));
                trace.sop(state, Map.of("mode","SMART", "routing","PREFER", "workflowId","wf",
                        "workflowVersionId", 8L, "toolName","daily", "decisions", List.of(Map.of(
                                "nodeId","n1", "action","READ", "accepted",true, "reason","READ_COMPLETED",
                                "values", Map.of("private","data")))));
            }
            var stored = spans.selectList(null);
            assertEquals(3, stored.size());
            for (var span : stored) {
                assertEquals("SOP_REVIEW", span.getSpanType());
                assertEquals("root", span.getParentSpanId());
                assertNull(span.getInputSummary());
                assertFalse(span.getOutputSummary().contains("private"));
                assertFalse(span.getMetadataJson().contains("private"));
                assertFalse(span.getOutputSummary().contains("reason"));
            }
            var service = new RuntimeFlowEvolutionService(new RuntimeTraceQueryService(null, spans, json),
                    mock(RuntimeAgentService.class), mock(RuntimeAgentConfigService.class),
                    mock(RuntimeCapabilityCatalogClient.class), mock(RuntimeLearnedFlowService.class),
                    mock(RuntimeProjectEvalSettingLookup.class), json);
            var overview = service.overviewForProjects(List.of("orders"), 7, false);
            assertEquals(1, overview.totalConversations());
            assertEquals(1, overview.sopSuggestions().size());
            var review = overview.sopSuggestions().get(0);
            assertEquals("live", review.traceId());
            assertEquals("READ", review.action());
            assertEquals(1, review.count());
        }
    }
}
