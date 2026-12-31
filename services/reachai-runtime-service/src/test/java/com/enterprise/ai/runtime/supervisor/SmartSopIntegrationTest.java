package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot;
import com.enterprise.ai.runtime.decision.DecisionEngines;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.execution.WorkflowSopPolicy;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryService;
import com.enterprise.ai.runtime.runops.RuntimeGuardDecisionWriter;
import com.enterprise.ai.runtime.trace.SopEvidence;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionReader;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionEntity;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SmartSopIntegrationTest {
    private static final String GRAPH = """
            {"entryNodeId":"fixed","exitNodeIds":["done"],"nodes":[
              {"id":"fixed","type":"TEMPLATE","config":{"template":"internal-only","sopRequirement":"FIXED"}},
              {"id":"optional","type":"TEMPLATE","config":{"template":"unused","sopRequirement":"RECOMMENDED"}},
              {"id":"top","type":"LIST_OPERATOR","config":{"source":"[105,106,107]",
                  "operations":[{"type":"limit","count":1}]}},
              {"id":"done","type":"ANSWER","config":{"template":"%s {{nodeOutput.top.count}}"}}],
             "edges":[{"from":"fixed","to":"optional"},{"from":"optional","to":"top"},{"from":"top","to":"done"}]}
            """;

    private final List<RuntimeWorkflowDefinitionEntity> definitions = new ArrayList<>();
    private final List<RuntimeWorkflowVersionEntity> published = new ArrayList<>();
    private final SupervisorExecutionTraceService trace = mock(SupervisorExecutionTraceService.class);
    private final DecisionEngines engines = mock(DecisionEngines.class);
    private final DecisionEngines.Session session = mock(DecisionEngines.Session.class);

    @Test
    void aFailedSupplementIsDisclosedWithoutDiscardingTheOriginalReceipt() {
        var tool = workflow("first", 31L);
        var host = platform();
        var req = request(List.of(tool));
        var targets = host.resolveTargetsOnce(req);
        var state = new SupervisorRunState(host, req, null, targets, null, new SupervisorDeadline(30000), "CODEX_CLI");
        var result = new RuntimeGraphSpecExecutionResult(true, "RUNTIME_GRAPH_EXECUTED",
                "原流程结果", "done", "ANSWER", List.of(), Map.of());
        var decisions = new SopDecisions(state, state.policies.workflows().get("wf-first"));
        decisions.extraDecisions.add(Map.of("nodeId", "optional", "action", "SEARCH", "accepted", true,
                "reason", "READ_COMPLETED"));
        WorkflowDelivery.receive(state, targets.get(0), result, decisions);
        assertEquals(result.answer(), state.delivery.answer());

        decisions.extraDecisions.add(Map.of("nodeId", "optional", "action", "READ", "accepted", false,
                "reason", "READ_UNAVAILABLE"));
        WorkflowDelivery.receive(state, targets.get(0), result, decisions);
        assertTrue(state.delivery.success());
        assertEquals("原流程结果\n\n流程复核\n" + SopEvidence.SUPPLEMENT_UNAVAILABLE, state.delivery.answer());
        var audit = SopEvidence.sanitize(state.sopRuns.get(1));
        assertEquals(List.of(SopEvidence.SUPPLEMENT_UNAVAILABLE), audit.get("issues"));
        assertEquals(List.of(), audit.get("suggestions"));
    }

    @Test
    void retryCanChangeTheTargetLimitInOneDecision() {
        var tool = workflow("first", 31L);
        var host = platform();
        var observations = new ArrayList<Object>();
        when(session.decide(any(), any(), any(), any())).thenAnswer(call -> {
            Map<String,Object> input = call.getArgument(0);
            if (!(input.get("sop") instanceof WorkflowSopPolicy.Step step)) {
                return new DecisionEngines.Decision("workflow", Map.of("steps",
                        List.of(Map.of("name", "first", "values", Map.of()))), "");
            }
            if (step.current().id().equals("done")) {
                var seen = (Map<?, ?>) step.observations().get("top");
                observations.add(seen.get("count"));
                if (observations.size() == 1) {
                    assertTrue(step.retryable().contains("top"));
                    return new DecisionEngines.Decision("RETRY",
                            Map.of("targetNodeId", "top", "values", Map.of("limit", 2)), "");
                }
            }
            return new DecisionEngines.Decision("FOLLOW", Map.of(), "");
        });
        var result = host.execute(request(List.of(tool)));
        assertTrue(result.success(), result.code());
        assertEquals(List.of(1, 2), observations);
        assertEquals("first 2", result.answer());
    }

    @Test
    void reviewedHintsOnlyReachTheMatchingDecisionAndCannotChangeConstraints() {
        var tool = workflow("first", 31L);
        var host = platform();
        var store = mock(SopExperienceStore.class);
        host.sopExperience = store;
        var hint = new SopExperienceStore.Hint(
                "a".repeat(32), "optional", "SKIP", "核对是否需要", 3, 7);
        when(store.active("orders", "agent-1", "wf-first", 31L, "first")).thenReturn(List.of(hint));
        when(session.decide(any(), any(), any(), any())).thenAnswer(call -> {
            Map<String,Object> input = call.getArgument(0);
            if (!(input.get("sop") instanceof WorkflowSopPolicy.Step step)) {
                return new DecisionEngines.Decision("workflow", Map.of("steps",
                        List.of(Map.of("name", "first", "values", Map.of()))), "");
            }
            if ("optional".equals(step.current().id())) {
                assertEquals(List.of(hint), input.get("reviewedExperience"));
                return new DecisionEngines.Decision("SKIP", Map.of(), "");
            }
            assertFalse(input.containsKey("reviewedExperience"));
            return new DecisionEngines.Decision("FOLLOW", Map.of(), "");
        });
        var result = host.execute(request(List.of(tool)));
        assertTrue(result.success(), result.code());
        verify(store).count(hint, true);
        assertEquals(List.of(hint.id()), ((Map<?,?>) ((List<?>) result.metadata().get("sopRuns")).get(0)).get("experienceIds"));
    }

    @Test
    void internalSopNodesAreNotWorkflowCalls() {
        var tool = workflow("first", 31L);
        var host = platform();
        when(session.decide(any(), any(), any(), any())).thenReturn(new DecisionEngines.Decision(
                "workflow", Map.of("steps", List.of(Map.of("name", "top", "values", Map.of()))), ""));
        var result = host.execute(request(List.of(tool)));
        assertFalse(result.success());
        assertEquals("AGENT_DECISION_REJECTED", result.code());
        verify(trace, never()).sop(any(), any());
    }

    @Test
    void twoPublishedSopsApplyOnlyAllowedDecisionsAndKeepSeparateReceipts() {
        var first = workflow("first", 31L);
        var second = workflow("second", 42L);
        var platform = platform();
        var steps = new ArrayList<WorkflowSopPolicy.Step>();
        when(session.decide(any(), any(), any(), any())).thenAnswer(call -> {
            Map<String, Object> input = call.getArgument(0);
            if (!(input.get("sop") instanceof WorkflowSopPolicy.Step step)) {
                assertEquals(2, ((List<?>) input.get("workflows")).size());
                return new DecisionEngines.Decision("workflow", Map.of("steps", List.of(
                        Map.of("name", "first", "values", Map.of()),
                        Map.of("name", "second", "values", Map.of()))), "");
            }
            steps.add(step);
            boolean firstRun = steps.stream().noneMatch(s -> s.current().id().equals("done"));
            return switch (step.current().id()) {
                case "optional" -> new DecisionEngines.Decision("SKIP", Map.of(), "");
                case "top" -> new DecisionEngines.Decision("ADJUST", Map.of("values", firstRun
                        ? Map.of("source", "[999]", "limit", 3) : Map.of("limit", 2)), "private rationale");
                case "done" -> new DecisionEngines.Decision("FOLLOW", Map.of(), "");
                default -> throw new AssertionError("Fixed steps must not be offered to the planner");
            };
        });

        var result = platform.execute(request(List.of(first, second)));
        assertTrue(result.success(), result.code());
        assertEquals("second 2", result.answer());
        assertEquals(List.of("optional", "top", "done", "optional", "top", "done"),
                steps.stream().map(step -> step.current().id()).toList());
        for (var done : List.of(steps.get(2), steps.get(5))) {
            assertEquals(List.of("optional"), done.skipped());
            assertEquals(List.of("fixed", "top"), done.completed());
            assertFalse(done.retryable().contains("fixed"));
        }
        assertEquals(1, ((Map<?, ?>) steps.get(2).observations().get("top")).get("count"));
        assertEquals(2, ((Map<?, ?>) steps.get(5).observations().get("top")).get("count"));
        assertFalse(steps.toString().contains("internal-only"));

        var receipts = (List<?>) result.metadata().get("sopRuns");
        assertEquals(2, receipts.size());
        assertReceipt((Map<?, ?>) receipts.get(0), "first", 31L, false);
        assertReceipt((Map<?, ?>) receipts.get(1), "second", 42L, true);
        assertFalse(result.metadata().containsKey("sop"));
        assertFalse(receipts.toString().contains("999"));
        assertFalse(receipts.toString().contains("private rationale"));
        verify(trace, times(2)).sop(any(), any());
        verify(session).close();
    }

    private static void assertReceipt(Map<?, ?> run, String id, long version, boolean adjusted) {
        assertEquals("SMART", run.get("mode"));
        assertEquals("wf-" + id, run.get("workflowId"));
        assertEquals(version, run.get("workflowVersionId"));
        assertEquals(id, run.get("toolName"));
        var decisions = (List<?>) run.get("decisions");
        assertEquals(Map.of("nodeId", "optional", "targetNodeId", "optional", "action", "SKIP",
                "accepted", true, "reason", "APPLIED"), decisions.get(0));
        var expected = new java.util.LinkedHashMap<String,Object>(Map.of(
                "nodeId", "top", "targetNodeId", "top", "action", "ADJUST",
                "accepted", adjusted, "reason", adjusted ? "APPLIED" : "INVALID_ARGUMENTS"));
        if (adjusted) expected.put("listLimit", 2);
        assertEquals(expected, decisions.get(1));
        assertEquals(adjusted, ((List<?>) run.get("issues")).isEmpty());
        assertEquals(adjusted ? 2 : 1, ((List<?>) run.get("suggestions")).size());
    }

    private RuntimeAgentWorkflowToolSnapshot workflow(String name, long versionId) {
        var definition = new RuntimeWorkflowDefinitionEntity();
        definition.setId("wf-" + name);
        definition.setName(name);
        definition.setProjectId(7L);
        definition.setProjectCode("orders");
        definition.setKeySlug(name);
        definition.setStatus("ACTIVE");
        definition.setInputSchemaJson("{\"type\":\"object\",\"additionalProperties\":true}");
        definition.setGraphSpecJson(GRAPH.formatted("unpublished"));
        definitions.add(definition);
        var version = new RuntimeWorkflowVersionEntity();
        version.setId(versionId);
        version.setWorkflowId(definition.getId());
        version.setStatus("ACTIVE");
        version.setVersion("1.0.0");
        version.setSnapshotJson("{\"id\":\"" + version.getWorkflowId() + "\",\"defaultModelInstanceId\":null,\"projectId\":7,\"projectCode\":\"orders\"}");
        version.setGraphSpecSnapshotJson(GRAPH.formatted(name));
        published.add(version);
        return RuntimeAgentWorkflowToolSnapshot.builder().agentId("agent-1").agentConfigVersionId(7L)
                .workflowId(definition.getId()).workflowVersionId(versionId).toolName(name)
                .riskLevel("READ").permissionKey(name + ":read").readOnly(true).enabled(true).build();
    }

    private SupervisorPlatform platform() {
        var mapper = new ObjectMapper();
        var workflows = mock(RuntimeWorkflowDefinitionMapper.class);
        var versions = mock(RuntimeWorkflowVersionMapper.class);
        when(workflows.selectBatchIds(any())).thenReturn(definitions);
        when(versions.selectBatchIds(any())).thenReturn(published);
        var platform = new SupervisorPlatform(null, null, null, new RuntimeWorkflowExecutionReader(workflows, versions),
                new RuntimeGraphSpecExecutor(mapper, null, null, null, null, null, null), mock(RuntimeWorkflowInteractionSessionService.class),
                RuntimeSessionMemoryService.transientOnly(), new SupervisorToolPolicyService(
                mock(RuntimeGuardDecisionWriter.class), mock(SupervisorApprovalInteractionService.class), mapper),
                trace, mapper, null, null,
            new SupervisorMiddlewarePipeline(mapper, null),
            new SupervisorWorkspaceToolbox(mapper));
        platform.setBusinessMethodRiskGuard(mock(SupervisorBusinessMethodRiskGuard.class));
        when(trace.beginOrResume(any(), any(), any(), any(), any(), any())).thenReturn(
                new SupervisorExecutionTraceService.TraceHandle("trace-sop", "span-1", 1L, LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("orders", "tenant", "orders", "AGENTSCOPE")));
        var option = new DecisionEngines.Option("test", "test", "CODEX_CLI", "pin", 10, 5000, 1000, 1000);
        when(engines.require(any(), any(), any())).thenReturn(option);
        when(session.option()).thenReturn(option);
        when(engines.open(any(), any(), any(), any(), any())).thenReturn(session);
        platform.engines = engines;
        return platform;
    }

    private static SupervisorRuntimeAdapter.SupervisorRequest request(List<RuntimeAgentWorkflowToolSnapshot> tools) {
        var agent = new RuntimeAgentView("agent-1", 7L, "orders", "assistant", "助手", null, "PROJECT", null, true,
                7L, 7L, 1, "ACTIVE", "AGENTSCOPE", 2, null, null, null, null, null, null, null);
        var config = RuntimeAgentConfigSnapshot.builder().id(7L).agentId("agent-1").versionNo(1)
                .systemPrompt("查询订单").modelInstanceId("model-1").maxPlanSteps(6).maxWorkflowCalls(4)
                .maxReplans(1).totalTimeoutMs(120000).workflowTimeoutMs(5000).pageBridgeTimeoutMs(2000)
                .parallelReadOnly(false).policyProfile("DEV_ALLOW_ALL").toolCatalogMode("ALLOW_LIST").configJson("""
                        {"engineProfile":"test","engineBinding":"pin","workflowPolicies":{
                          "wf-first":{"mode":"SMART"},"wf-second":{"mode":"SMART"}}}
                        """).build();
        return new SupervisorRuntimeAdapter.SupervisorRequest(agent, config, tools,
                Map.of("message", "依次执行 first 和 second 查询", "sessionId", "s-test", "projectCode", "orders",
                        "tenantId", "tenant", "sopRuns", List.of(Map.of("workflowId", "forged"))),
                null, null, null, WorkflowExecutionIdentity.fromEmbedSession("tenant", 7L, "orders", "employee"),
                List.of(), null, List.of(), List.of(), null, null, null, null);
    }
}
