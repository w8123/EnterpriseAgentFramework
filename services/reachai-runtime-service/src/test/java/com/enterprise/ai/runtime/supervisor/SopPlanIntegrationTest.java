package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContext;
import com.enterprise.ai.runtime.agent.RuntimeAgentExecutionContextResolver;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.agent.RuntimeAgentWorkflowToolSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeResolvedWorkflowTarget;
import com.enterprise.ai.runtime.decision.DecisionEngines;
import com.enterprise.ai.runtime.decision.DecisionEngines.Decision;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryService;
import com.enterprise.ai.runtime.runops.RuntimeGuardDecisionWriter;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionView;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowPublishedVersionView;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SopPlanIntegrationTest {
    private static final String OUTPUT = """
            {"type":"object","properties":{"items":{"type":"array","items":{"type":"object","properties":{
               "capacity":{"type":"integer"},"secret":{"type":"string"}}}}}}
            """;
    private static final String INPUT = """
            {"type":"object","required":["rows"],"properties":{"rows":{"type":"array","items":{"type":"integer"}}}}
            """;
    private static final String ROOM_DATA = """
            {"items":[{"capacity":7381,"secret":"hiddenPayload"},{"capacity":13}]}
            """.trim();
    private final ObjectMapper json = new ObjectMapper();
    private final SupervisorExecutionTraceService trace = mock(SupervisorExecutionTraceService.class);
    private final DecisionEngines engines = mock(DecisionEngines.class);
    private final DecisionEngines.Session session = mock(DecisionEngines.Session.class);
    private final RuntimeWorkflowInteractionSessionService interactions = mock(RuntimeWorkflowInteractionSessionService.class);
    private final List<RuntimeResolvedWorkflowTarget> targets = new ArrayList<>();
    private SupervisorPlatform host;

    @BeforeEach
    void configure() throws Exception {
        var route = new DecisionEngines.Option("test","test","CODEX_CLI","pin",10,5000,1000,1000);
        host = new SupervisorPlatform(null, null, null, null, new RuntimeGraphSpecExecutor(json, null, null, null, null, null, null),
                interactions, RuntimeSessionMemoryService.transientOnly(), new SupervisorToolPolicyService(
                mock(RuntimeGuardDecisionWriter.class), mock(SupervisorApprovalInteractionService.class), json),
                trace, json, null, null,
            new SupervisorMiddlewarePipeline(json, null),
            new SupervisorWorkspaceToolbox(json));
        host.setBusinessMethodRiskGuard(mock(SupervisorBusinessMethodRiskGuard.class));
        host.engines = engines;
        when(trace.beginOrResume(any(),any(),any(),any(),any(),any())).thenReturn(
                new SupervisorExecutionTraceService.TraceHandle("trace-sop", "span-1", 1L, java.time.LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("orders", "tenant", "orders", "AGENTSCOPE")));
        when(trace.resume(any())).thenReturn(
                new SupervisorExecutionTraceService.TraceHandle("trace-sop", "span-1", 1L, java.time.LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("orders", "tenant", "orders", "AGENTSCOPE")));
        when(engines.require(any(),any(),any())).thenReturn(route);
        when(engines.open(any(),any(),any(),any(),any())).thenReturn(session);
        when(session.option()).thenReturn(route);
        when(interactions.createWaitingSession(any())).thenReturn(
                new RuntimeWorkflowInteractionSessionService.WaitingSession("wfi-test","{}"));
        add("source", "ANSWER", ROOM_DATA, null, OUTPUT);
        add("summary", "ANSWER", "summary={{params.rows}}", INPUT, null);
        add("alternative", "ANSWER", "changed={{params.rows}}", INPUT, null);
        add("gate", "HUMAN_APPROVAL", "请核实", null, null);
    }

    private void add(String name, String type, String template, String input, String output) throws Exception {
        long id = 10 + targets.size();
        var tool = RuntimeAgentWorkflowToolSnapshot.builder().agentId("agent-1").agentConfigVersionId(7L)
                .workflowId(name).workflowVersionId(id).toolName(name).permissionKey(name + ":read")
                .riskLevel("READ").readOnly(true).enabled(true).build();
        var graph = json.writeValueAsString(Map.of("entryNodeId","done","exitNodeIds",List.of("done"),
                "nodes", List.of(Map.of("id","done","type",type,"config",Map.of("template",template))),"edges",List.of()));
        String snapshot = json.writeValueAsString(Map.of("id", name, "projectId",7, "projectCode","orders", "defaultModelInstanceId","model-1",
                "inputSchemaJson", input == null ? "{}" : input, "outputSchemaJson", output == null ? "{}" : output));
        var version = RuntimeWorkflowPublishedVersionView.builder().id(id).workflowId(name).status("ACTIVE")
                .version("1.0").snapshotJson(snapshot).graphSpecSnapshotJson(graph).build();
        var workflow = RuntimeWorkflowExecutionView.builder().id(name).projectId(7L).projectCode("orders")
                .keySlug(name).name(name).status("ACTIVE").build();
        targets.add(new RuntimeResolvedWorkflowTarget(tool,workflow,version));
    }

    private SupervisorRuntimeAdapter.SupervisorRequest request() throws Exception {
        var agent = new RuntimeAgentView("agent-1", 7L, "orders", "assistant", "助手", null, "PROJECT", null, true,
                7L, 7L, 1, "ACTIVE", "AGENTSCOPE", 2, null, null, null, null, null, null, null);
        var policies = new java.util.LinkedHashMap<String,Object>();
        for (var t : targets) policies.put(t.workflow().getId(), Map.of("mode","SMART"));
        var config = RuntimeAgentConfigSnapshot.builder().id(7L).agentId("agent-1").versionNo(1)
                .systemPrompt("协同查询").modelInstanceId("model-1").maxPlanSteps(6).maxWorkflowCalls(4)
                .maxReplans(1).totalTimeoutMs(120000).workflowTimeoutMs(4000).pageBridgeTimeoutMs(1000)
                .parallelReadOnly(false).policyProfile("DEV_ALLOW_ALL").toolCatalogMode("ALLOW_LIST")
                .configJson(json.writeValueAsString(Map.of("engineProfile","test","engineBinding","pin",
                        "workflowPolicies", policies))).build();
        return new SupervisorRuntimeAdapter.SupervisorRequest(agent, config, targets.stream().map(
                RuntimeResolvedWorkflowTarget::tool).toList(), Map.of("message","先查询再汇总","sessionId","s-test",
                "projectCode","orders","tenantId","tenant"), null,null,null,
                WorkflowExecutionIdentity.fromEmbedSession("tenant",7L,"orders","employee"), targets,null,List.of(),
                List.of(), null, null, null, null);
    }

    private static Map<String,Object> step(String name) { return Map.of("name",name,"values",Map.of()); }
    private static Map<String,Object> bound(String name) {
        return Map.of("name",name,"values",Map.of(),"bindings",Map.of("rows",Map.of("step",1,"path","items[].capacity")));
    }

    private void planned(List<?> steps, Decision revision) {
        doAnswer(call -> {
            Map<?,?> context = call.getArgument(0);
            assertFalse(context.toString().contains("hiddenPayload"));
            assertFalse(context.toString().contains("7381"));
            if (context.containsKey("sop")) return new Decision("FOLLOW",Map.of(),"");
            if (context.containsKey("progress")) {
                assertTrue(context.toString().contains("items[].capacity=2"));
                return revision;
            }
            return new Decision("workflow",Map.of("steps",steps),"");
        }).when(session).decide(any(),any(),any(),any());
    }

    @Test
    void nativePlannerUsesTheSameServerBoundInputsAndNeverReturnsTheIntermediateAnswer() throws Exception {
        var original = request();
        var cfg = original.config().toBuilder().configJson("""
                {"workflowPolicies":{"source":{"mode":"SMART"},"summary":{"mode":"SMART"}}}
                """).build();
        var nativeRequest = new SupervisorRuntimeAdapter.SupervisorRequest(original.agent(), cfg,
                original.workflowTools(), original.input(), null, null, null, original.identity(), targets, null, List.of(),
                List.of(), null, null, null, null);
        when(engines.openPlatform(any(),any(),any(),any())).thenReturn(session);
        planned(List.of(),null);
        var state = new SupervisorRunState(host,nativeRequest,trace.resume("trace-sop"),targets,
                null,new SupervisorDeadline(30000),"AGENTSCOPE");
        state.allowedTool = name -> true;
        var plan = state.recordPlan(Map.of("sopSteps",List.of(step("source"),bound("summary")),
                "workflowToolNames",List.of("source","summary")));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(plan));
        for (var t : targets.subList(0,2)) {
            var tool = SupervisorToolFactoryAndDelegationRunner.workflowTool(state,t.tool(),t);
            assertEquals(Map.of(), tool.getParameters().get("properties"));
            if ("summary".equals(tool.getName())) {
                var branch = state.sopPlan.decisionContext(state.executionPlan.snapshot().cursor(), "summary");
                assertEquals(Map.of("rows", 2), branch.get("boundArrayCounts"));
                assertEquals("summary", branch.get("selectedWorkflow"));
                assertFalse(branch.toString().contains("7381"));
                assertTrue(state.sopPlan.decisionContext(1, "alternative").isEmpty());
                state.allowedTool = name -> !"source".equals(name);
                assertThrows(IllegalArgumentException.class, () -> state.sopPlan.arguments(state, "summary"));
                state.allowedTool = name -> true;
            }
            var call = mock(io.agentscope.core.tool.ToolCallParam.class);
            when(call.getInput()).thenReturn(Map.of());
            var receipt = tool.callAsync(call).block();
            assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(receipt));
            assertFalse(SupervisorPromptSupport.toolOutputText(receipt).contains("7381"));
        }
        assertTrue(state.policyTerminal);
        assertEquals("summary=[7381,13]",state.delivery.answer());
    }

    @Test
    void bindsOnlyPublicColumnAndRevisesJustTheSuffix() throws Exception {
        var first = Map.of("name","source","values",Map.of(),"reviewAfter",true);
        planned(List.of(first,bound("summary")),new Decision("replan",Map.of("steps",List.of(bound("alternative"))),""));
        var result = host.execute(request());
        assertTrue(result.success(), result.code());
        assertEquals("changed=[7381,13]",result.answer());
        assertEquals(2,result.metadata().get("workflowCallCount"));
        assertEquals(1,result.metadata().get("replanCount"));
        assertEquals(List.of("source","alternative"),result.metadata().get("plannedWorkflowToolNames"));
        assertEquals(2,((List<?>)result.metadata().get("sopRuns")).size());
        assertFalse(result.metadata().toString().contains("hiddenPayload"));
        assertFalse(result.metadata().toString().contains("7381"));
    }

    @Test
    void cannotReplaceApprovalOrIntroduceProtectedSteps() throws Exception {
        var first = Map.of("name","source","values",Map.of(),"reviewAfter",true);
        planned(List.of(first,step("gate")),null);
        var rejected = host.execute(request());
        assertFalse(rejected.success());
        assertEquals(0,rejected.metadata().get("workflowCallCount"));
        planned(List.of(first,bound("summary")),new Decision("replan",Map.of("steps",List.of(step("gate"))),""));
        var stopped = host.execute(request());
        assertFalse(stopped.success());
        assertEquals(1,stopped.metadata().get("workflowCallCount"));
        assertEquals("PARTIAL",stopped.metadata().get("businessOutcome"));
        verify(interactions,never()).createWaitingSession(any());
    }

    @Test
    void missingOrMalformedSourceDoesNotStartDependentWorkflow() throws Exception {
        add("invalid","ANSWER","some prose",null,OUTPUT);
        planned(List.of(step("invalid"),bound("summary")),null);
        var result = host.execute(request());
        assertFalse(result.success());
        assertEquals("SOP_INPUT_UNAVAILABLE", result.code());
        assertEquals(1, result.metadata().get("workflowCallCount"));
        assertEquals("PARTIAL",result.metadata().get("businessOutcome"));
    }

    @Test
    void rejectsPrivateAndForwardReferences() throws Exception {
        for (var ref : List.of(Map.of("step",1,"path","items[].secret"), Map.of("step",2,"path","items[].capacity"))) {
            var last = Map.of("name","summary","values",Map.of(),"bindings",Map.of("rows",ref));
            planned(List.of(step("source"),last), null);
            var result = host.execute(request());
            assertFalse(result.success());
            assertEquals(0,result.metadata().get("workflowCallCount"));
        }
    }

    @Test
    void checkpointResumesBoundSuffixWithoutRepeatingSourceOrReplacingGate() throws Exception {
        planned(List.of(step("source"),step("gate"),bound("summary")),null);
        var req = request();
        var waiting = host.execute(req);
        assertEquals("RUNTIME_GRAPH_INTERACTION_WAITING", waiting.code());
        var capture = ArgumentCaptor.forClass(RuntimeWorkflowInteractionSessionService.CreateRequest.class);
        verify(interactions).createWaitingSession(capture.capture());
        String raw = json.writeValueAsString(capture.getValue().continuation());
        assertFalse(raw.contains("hiddenPayload"));
        assertFalse(waiting.metadata().toString().contains("7381"));
        var saved = json.readValue(raw,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
        assertEquals(4, saved.get("continuationSchemaVersion"));
        assertEquals(List.of(0), saved.get("completedPlanPositions"));
        assertEquals(List.of("source"), saved.get("blockedWorkflowToolNames"));
        assertEquals("gate", saved.get("waitingToolName"));
        assertEquals(saved.get("planNo"), ((Map<?,?>) saved.get("recordedPlan")).get("planNo"));
        var resolver = mock(RuntimeAgentExecutionContextResolver.class);
        var context = new RuntimeAgentExecutionContext(null, req.config(), req.workflowTools(), List.of(),
                List.of(), targets, null);
        when(resolver.resolvePinned("agent-1", 7L)).thenReturn(java.util.Optional.of(context));
        var validator = new SupervisorWorkflowContinuationValidator(resolver, mock(SupervisorRepeatableReadPolicy.class), json);
        validator.validate(saved, "gate", 13L, "trace-sop");
        var sequence = (Map<?, ?>) saved.get(SopPlan.KEY);
        Map<String, Object> invalid = Map.of("continuationSchemaVersion", 3, "completedPlanPositions", List.of(),
                SopPlan.KEY, Map.of("steps", sequence.get("steps"), "versions", List.of(10, 13, 99)),
                "workflowVersionId", 14L, "waitingToolName", "summary", "planNo", 2, "traceId", "another-trace",
                "executionCallCounts", Map.of("workflow", 5, "a2a", 0, "managed", 0, "handoff", 0));
        invalid.forEach((field, wrong) -> {
            var corrupt = new java.util.LinkedHashMap<>(saved);
            corrupt.put(field, wrong);
            assertThrows(IllegalArgumentException.class, () -> validator.validate(corrupt, "gate", 13L, "trace-sop"), field);
        });
        var response = Map.<String,Object>of("success",true,"status","COMPLETED","answer","同意");
        var rejected = new java.util.LinkedHashMap<>(saved);
        rejected.put("sopStopped",true);
        var refused = host.continueAfterWorkflowInteraction(rejected,response,req);
        assertFalse(refused.success());
        assertEquals("SOP_STEP_INCOMPLETE",refused.code());
        var result = host.continueAfterWorkflowInteraction(saved,response,req);
        assertTrue(result.success(),result.code());
        assertEquals("summary=[7381,13]", result.answer());
        assertEquals(3,result.metadata().get("workflowCallCount"));
        assertEquals(1,((Map<?,?>)result.metadata().get("sopPlan")).get("resumes"));
        verify(interactions,times(1)).createWaitingSession(any());
    }
}
