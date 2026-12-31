package com.enterprise.ai.runtime.execution;

import com.enterprise.ai.runtime.client.capability.CapabilityResponses;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.execution.WorkflowSopPolicy.Decision;
import com.enterprise.ai.runtime.execution.checkpoint.WorkflowCheckpointCodec;
import com.enterprise.ai.runtime.execution.interaction.WorkflowInteractionCodes;
import com.enterprise.ai.runtime.execution.policy.RuntimeEvalExecutionContext;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.workflow.RuntimeCapabilityContractPins;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeWorkflowSopExecutionTest {
    private static final String CHAIN = """
            {"entryNodeId":"a","exitNodeIds":["done"],"nodes":[
              {"id":"done","type":"ANSWER","config":{"template":"Result {{lastOutput}}"}},
              {"id":"a","type":"TEMPLATE","config":{"template":"private-a","sopRequirement":"RECOMMENDED"}},
              {"id":"b","type":"TEMPLATE","config":{"template":"private-b"}}],
             "edges":[{"from":"a","to":"b","condition":"always"},{"from":"b","to":"done"}]}
            """;
    private static final String METHOD = """
            {"id":"search","type":"TOOL","ref":{"kind":"TOOL","qualifiedName":"orders:search"},
             "config":{"inputMapping":{"keyword":"{{params.keyword}}","orgId":"{{params.orgId}}"}}}
            """;
    private static final String QUERY = """
            {"entryNodeId":"search","exitNodeIds":["done"],"nodes":[%s,
             {"id":"done","type":"ANSWER","config":{"template":"{{nodeOutput.search.total}}"}}],
             "edges":[{"from":"search","to":"done"}]}
            """.formatted(METHOD);
    private static final String APPROVAL = """
            {"entryNodeId":"build","exitNodeIds":["done","denied"],"nodes":[
              {"id":"build","type":"TEMPLATE","config":{"template":"{{params.keyword}}"}},
              {"id":"review","type":"HUMAN_APPROVAL","config":{"title":"请核实"}},
              %s,
              {"id":"done","type":"ANSWER","config":{"template":"已完成"}},
              {"id":"denied","type":"ANSWER","config":{"template":"已拒绝"}}],
             "edges":[{"from":"build","to":"review"},{"from":"review","to":"search","condition":"route:approved"},
                     {"from":"review","to":"denied","condition":"route:rejected"},{"from":"search","to":"done"}]}
            """.formatted(METHOD);

    private final ObjectMapper json = new ObjectMapper();
    private final RuntimeCapabilityCatalogClient catalog = mock(RuntimeCapabilityCatalogClient.class);
    private final RuntimeGraphSpecExecutor executor = new RuntimeGraphSpecExecutor(json, null, catalog, null, null, null, null);
    private final WorkflowExecutionIdentity identity = WorkflowExecutionIdentity.fromAgent("default", 41L, "orders", "runner");
    private final Map<String, Object> input = Map.of("params", Map.of("orgId", 51, "keyword", "原始搜索"));
    private final List<Map<String, Object>> calls = new ArrayList<>();

    private RuntimeGraphSpecExecutionResult run(String graph, Map<String, Object> input, WorkflowSopPolicy policy) {
        return executor.executeSop(graph, input, RuntimeGraphSpecExecutionEventSink.NOOP,
                RuntimeGraphSpecExecutionCancellation.none(), identity, RuntimeEvalExecutionContext.none(), policy);
    }

    private static Decision action(String action, String target) {
        return new Decision(action, target, Map.of(), "discard-private-rationale");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> decisions(RuntimeGraphSpecExecutionResult result) {
        return (List<Map<String, Object>>) result.metadata().get("sopDecisions");
    }

    private static List<?> executed(RuntimeGraphSpecExecutionResult result) {
        return ((List<?>) result.metadata().get("workflowNodeTraces")).stream()
                .map(row -> ((Map<?, ?>) row).get("nodeId")).toList();
    }

    @Test void optionalWorkCanBeSkippedButARequiredProducerCannotBeDropped() {
        var description = WorkflowSopPolicy.describe(CHAIN);
        assertEquals(List.of("a", "b", "done"), description.stream().map(WorkflowSopPolicy.Node::id).toList());
        assertEquals(List.of("RECOMMENDED", "REQUIRED", "FIXED"),
                description.stream().map(WorkflowSopPolicy.Node::requirement).toList());
        var result = run(CHAIN, input, step -> action("SKIP", step.current().id()));
        assertTrue(result.success(), result.code());
        assertEquals(List.of("b", "done"), executed(result));
        assertEquals("Result private-b", result.answer());
        assertFalse(result.resumeCheckpoint().containsKey("nodeOutput.a"));
        assertEquals(true, decisions(result).get(0).get("accepted"));
        assertEquals(false, decisions(result).get(1).get("accepted"));
        assertFalse(decisions(result).toString().contains("private"));
        assertFalse(result.resumeCheckpoint().containsKey("sopDecisions"));
    }

    @Test void advanceActuallyExecutesEarlyOnceButKeepsPositionalOutputsAndStepBudget() {
        String graph = CHAIN.replace("\"entryNodeId\"", "\"env\":{\"maxSteps\":3},\"entryNodeId\"");
        var result = run(graph, input, step -> step.advanceable().contains("b")
                ? action("ADVANCE", "b") : Decision.follow());
        assertTrue(result.success(), result.code());
        assertEquals(List.of("b", "a", "done"), executed(result));
        assertEquals("Result private-b", result.answer());
        assertEquals("private-b", result.resumeCheckpoint().get("previousOutput"));
    }

    @Test void dependenciesBlockReorderingAndSkipForDirectAliasesAndPositionalReferences() {
        for (String reference : List.of("{{nodeOutput.a}}", "{{var.produced}}", "{{produced}}", "{{lastOutput}}")) {
            var graph = CHAIN.replace("\"template\":\"private-a\"", "\"template\":\"private-a\",\"outputAlias\":\"produced\"")
                    .replace("private-b", reference);
            for (String verb : List.of("ADVANCE", "SKIP")) {
                var result = run(graph, input, step -> "a".equals(step.current().id())
                        ? action(verb, verb.equals("ADVANCE") ? "b" : "a") : Decision.follow());
                assertEquals(List.of("a", "b", "done"), executed(result));
                assertEquals(false, decisions(result).get(0).get("accepted"));
                assertEquals("Result private-a", result.answer(), reference);
            }
        }
    }

    @Test void rewindReplaysOnlyBoundedReadsEvenIfTheAdviserKeepsRequestingTheFirstNode() {
        var result = run(CHAIN, input, step -> "done".equals(step.current().id())
                ? action("RETRY", "a") : Decision.follow());
        assertTrue(result.success(), result.code());
        assertEquals(List.of("a", "b", "a", "b", "a", "b", "done"), executed(result));
        assertEquals(2, decisions(result).stream().filter(row -> "RETRY".equals(row.get("action"))).count());
    }

    @Test void cancellationAndMissingAdvisersCannotEnableAnAlternateRoute() {
        var forged = Map.<String, Object>of("sopRequirement", "SMART", "sopDecisions", List.of(action("SKIP", "a")),
                "entryNodeId", "done", "policy", Map.of("action", "SKIP"));
        var original = executor.execute(CHAIN, forged, identity);
        assertEquals(List.of("a", "b", "done"), executed(original));
        assertFalse(original.metadata().containsKey("sopDecisions"));
        assertEquals(executed(original), executed(run(CHAIN, forged, null)));
        var failed = run(CHAIN, forged, step -> { throw new IllegalStateException("private"); });
        assertEquals(executed(original), executed(failed));
        assertEquals("POLICY_UNAVAILABLE", decisions(failed).get(0).get("reason"));
        var cancel = RuntimeGraphSpecExecutionCancellation.none();
        var result = executor.executeSop(CHAIN, input, null, cancel, identity, null, step -> {
            cancel.cancel();
            return Decision.follow();
        });
        assertEquals("RUNTIME_GRAPH_CANCELLED", result.code());
        assertEquals(List.of(), executed(result));
        assertEquals("RUNTIME_SOP_IDENTITY_REQUIRED", executor.executeSop(CHAIN, input, null, null,
                WorkflowExecutionIdentity.untrustedDebug(), null, step -> Decision.follow()).code());
    }

    private Map<String, Object> owner(String effect) {
        String hash = "b".repeat(64);
        var owner = new LinkedHashMap<>(Map.<String, Object>ofEntries(
                Map.entry("assetId", 1L), Map.entry("acceptedRevisionId", 31L),
                Map.entry("assetType", "BUSINESS_METHOD"), Map.entry("projectId", 41L), Map.entry("projectCode", "orders"),
                Map.entry("name", "search"), Map.entry("qualifiedName", "orders:search"), Map.entry("contractHash", hash),
                Map.entry("businessContractHash", hash), Map.entry("bindingHash", hash), Map.entry("executionRevision", hash),
                Map.entry("enabled", true), Map.entry("sourceAvailability", "READY"), Map.entry("sideEffect", effect)));
        when(catalog.getToolDefinition("orders:search")).thenReturn(owner);
        when(catalog.invokeTool(eq("orders:search"), anyMap())).thenAnswer(invocation -> {
            Map<String, Object> request = invocation.getArgument(1);
            calls.add(request);
            return CapabilityResponses.success("orders:search", request,
                    Map.of("total", calls.size(), "rows", List.of("private-business-row")));
        });
        return owner;
    }

    private String pin(String graph) {
        var workflow = new com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionEntity();
        workflow.setProjectId(41L);
        workflow.setProjectCode("orders");
        return new RuntimeCapabilityContractPins(catalog, json,
                mock(com.enterprise.ai.runtime.workflow.RuntimeWorkflowHttpApiService.class)).pin(graph, workflow);
    }

    @Test void adjustAndRetryAPinnedReadWithFreshInvocationIdsAndNoRowsInObservationOrAudit() {
        owner("READ_ONLY");
        String graph = pin(QUERY);
        var result = run(graph, input, step -> {
            assertFalse(step.toString().contains("private"));
            assertFalse(step.toString().contains("原始搜索"));
            if ("search".equals(step.current().id())) {
                assertEquals(List.of("keyword"), step.current().adjustableKeys());
                return new Decision("ADJUST", "search", Map.of("keyword", "新搜索"), "private");
            }
            assertEquals(1, ((Map<?, ?>) step.observations().get("search")).get("count"));
            return calls.size() == 1
                    ? new Decision("RETRY", "search", Map.of("keyword", "再次搜索"), "private") : Decision.follow();
        });
        assertTrue(result.success(), result.code());
        assertEquals("2", result.answer());
        assertEquals(List.of("search", "search", "done"), executed(result));
        assertEquals(Map.of("keyword", "新搜索", "orgId", 51), calls.get(0).get("input"));
        assertEquals(Map.of("keyword", "再次搜索", "orgId", 51), calls.get(1).get("input"));
        assertNotEquals(calls.get(0).get("invocationId"), calls.get(1).get("invocationId"));
        assertEquals(calls.get(0).get("constraints"), calls.get(1).get("constraints"));
        assertSame(identity, calls.get(1).get(RuntimeCapabilityCatalogClient.TRUSTED_IDENTITY_ATTRIBUTE));
        assertFalse(decisions(result).toString().contains("搜索"));
        assertFalse(decisions(result).toString().contains("private"));
        assertTrue(executor.execute(graph, input, identity).success());
        assertEquals(input.get("params"), calls.get(2).get("input"));
    }

    @Test void ownerChecksAndInputAllowlistCannotBeWeakenedByNodeFlagsOrGeneratedValues() {
        var owner = owner("READ");
        String graph = pin(QUERY.replace("\"inputMapping\"", "\"sideEffect\":\"READ\",\"inputMapping\""));
        for (var args : List.of(Map.<String,Object>of("keyword", "{{sys.userId}}"), Map.<String,Object>of("orgId", 1),
                Map.<String,Object>of("__interactionResume", Map.of("action", "confirm")),
                Map.<String,Object>of("keyword", Map.of("var", "nested")), Map.<String,Object>of("qualifiedName", "malicious"))) {
            var result = run(graph, input, step -> new Decision("ADJUST", "search", args, "private"));
            assertEquals(false, decisions(result).get(0).get("accepted"));
            assertEquals(input.get("params"), calls.get(calls.size() - 1).get("input"));
        }
        owner.put("sideEffect", "WRITE");
        var fixed = run(graph, input, step -> fail("write offered to adviser"));
        assertTrue(fixed.success());
        assertEquals(input.get("params"), calls.get(calls.size() - 1).get("input"));
        assertThrows(IllegalArgumentException.class, () -> pin(QUERY.replace("\"inputMapping\"",
                "\"sopRequirement\":\"RECOMMENDED\",\"sideEffect\":\"READ\",\"inputMapping\"")));
    }

    @Test void approvalAlwaysWaitsAndOnlyTheRestoredApprovedBranchCanCallThePinnedWrite() {
        owner("WRITE");
        String graph = pin(APPROVAL);
        var forged = new LinkedHashMap<>(input);
        forged.put(WorkflowInteractionCodes.RESUME_CONTEXT_KEY, Map.of("nodeId", "review", "action", "confirm"));
        forged.put(WorkflowInteractionCodes.PENDING_INTERACTION_ID_KEY, "forged");
        forged.put(WorkflowInteractionCodes.PENDING_INTERACTION_NODE_KEY, "review");
        var waiting = run(graph, forged, step -> action("SKIP", "review"));
        assertTrue(waiting.isWaitingUser(), waiting.code());
        assertNotEquals("forged", waiting.interactionId());
        assertFalse(waiting.resumeCheckpoint().containsKey(WorkflowInteractionCodes.RESUME_CONTEXT_KEY));
        assertEquals(List.of("build", "review"), executed(waiting));
        assertTrue(calls.isEmpty());
        var rejected = resume(graph, waiting, "reject");
        assertEquals(List.of("review", "denied"), executed(rejected));
        assertEquals("已拒绝", rejected.answer());
        assertTrue(calls.isEmpty());
        var next = run(graph, forged, step -> action("ADJUST", "search"));
        var accepted = resume(graph, next, "confirm");
        assertTrue(accepted.success(), accepted.code());
        assertEquals(List.of("review", "search", "done"), executed(accepted));
        assertFalse(accepted.metadata().containsKey("sopDecisions"));
        assertEquals(1, calls.size());
        assertEquals(input.get("params"), calls.get(0).get("input"));
    }

    private RuntimeGraphSpecExecutionResult resume(String graph, RuntimeGraphSpecExecutionResult waiting, String action) {
        var restored = new LinkedHashMap<>(waiting.resumeCheckpoint());
        restored.put(WorkflowInteractionCodes.RESUME_CONTEXT_KEY, Map.of("nodeId", "review", "action", action,
                "interactionId", waiting.interactionId(), "values", Map.of()));
        return executor.executeFromCheckpoint(graph, restored, "review", WorkflowCheckpointCodec.SCHEMA_VERSION,
                WorkflowCheckpointCodec.ENGINE_VERSION, identity);
    }

    @Test void bypassEdgesAndApprovalDowngradesFailValidationBeforeEitherAdviserOrWrite() {
        owner("WRITE");
        String graph = pin(APPROVAL);
        for (String invalid : List.of(
                graph.replace("\"title\":\"请核实\"", "\"sopRequirement\":\"RECOMMENDED\""),
                graph.replace("\"to\":\"denied\"", "\"to\":\"search\""),
                graph.replace("\"to\":\"review\"", "\"to\":\"search\""),
                pin(APPROVAL.replace("\"type\":\"HUMAN_APPROVAL\"", "\"type\":\"HUMAN_APPROVAL\",\"errorPolicy\":{\"strategy\":\"CONTINUE\"}")),
                graph.replace("\"route:approved\"", "\"error\""),
                CHAIN.replace("RECOMMENDED", "MAYBE"),
                CHAIN.replace("RECOMMENDED", "REQUIRED").replace("\"entryNodeId\":\"a\"", "\"entryNodeId\":\"b\""),
                QUERY)) {
            assertThrows(IllegalArgumentException.class, () -> WorkflowSopPolicy.validate(invalid));
            var denied = run(invalid, input, step -> fail("invalid plan offered to adviser"));
            assertEquals("RUNTIME_SOP_PLAN_INVALID", denied.code());
            assertFalse(denied.success());
        }
        assertTrue(calls.isEmpty());
    }

    @Test void mandatoryFailuresTerminateAndNeverDispatchDependentNodes() {
        var graph = CHAIN.replace("RECOMMENDED", "REQUIRED").replace("\"template\":\"private-a\",", "");
        var failed = run(graph, input, step -> action("SKIP", "a"));
        assertFalse(failed.success());
        assertEquals("RUNTIME_GRAPH_TEMPLATE_REQUIRED", failed.code());
        assertEquals(List.of("a"), executed(failed));
        assertEquals(false, decisions(failed).get(0).get("accepted"));
    }

    @Test void aNonMatchingEdgeCannotReturnSuccessWithoutCompletingAnAuthoredRequirement() {
        var graph = CHAIN.replace("\"template\":\"private-b\"", "\"template\":\"private-b\",\"sopRequirement\":\"REQUIRED\"")
                .replace("\"always\"", "\"empty\"");
        var result = run(graph, input, step -> Decision.follow());
        assertEquals(List.of("a"), executed(result));
        assertEquals("RUNTIME_SOP_REQUIRED_STEP_MISSING", result.code());
        assertFalse(result.success());
    }

    @Test void authorSuppliedReadFlagCannotMoveAnOwnerDeclaredWriteBeforeApproval() {
        var owner = owner("WRITE");
        var graph = pin("""
                {"entryNodeId":"search","exitNodeIds":["done"],"nodes":[%s,
                  {"id":"review","type":"HUMAN_APPROVAL"},{"id":"done","type":"ANSWER"}],
                 "edges":[{"from":"search","to":"review"},{"from":"review","to":"done","condition":"approved"}]}
                """.formatted(METHOD.replace("\"inputMapping\"", "\"sideEffect\":\"READ\",\"inputMapping\"")));
        var denied = run(graph, input, step -> fail("unsafe path offered to adviser"));
        assertEquals("RUNTIME_SOP_PLAN_INVALID", denied.code());
        assertTrue(calls.isEmpty());
        owner.put("sideEffect", "READ_ONLY");
        var accepted = run(graph, input, step -> action("SKIP", "review"));
        assertTrue(accepted.isWaitingUser(), accepted.code());
        assertEquals(List.of("search", "review"), executed(accepted));
        assertEquals(1, calls.size());
    }

    @Test void retryCannotCrossFixedStepsAndListAdjustmentLeavesSourceAndSortUntouched() {
        var graph = """
                {"entryNodeId":"fixed","exitNodeIds":["done"],"nodes":[
                  {"id":"fixed","type":"TEMPLATE","config":{"template":"preserved","sopRequirement":"FIXED"}},
                  {"id":"top","type":"LIST_OPERATOR","config":{"source":"params.rows",
                      "operations":[{"type":"sort","field":"id"},{"type":"limit","count":1}]}},
                  {"id":"done","type":"ANSWER","config":{"template":"{{nodeOutput.top.count}} {{nodeOutput.top.first.id}}"}}],
                 "edges":[{"from":"fixed","to":"top"},{"from":"top","to":"done"}]}
                """;
        var args = Map.<String, Object>of("params", Map.of("rows", List.of(Map.of("id", 8), Map.of("id", 4))));
        var result = run(graph, args, step -> {
            assertFalse(step.retryable().contains("fixed"));
            return "top".equals(step.current().id())
                    ? new Decision("ADJUST", "top", Map.of("limit", 2), "") : action("RETRY", "fixed");
        });
        assertTrue(result.success(), result.code());
        assertEquals("2 4", result.answer());
        assertEquals(List.of("fixed", "top", "done"), executed(result));
        assertEquals("1 4", executor.execute(graph, args, identity).answer());
    }

    @Test void toolPinChangedDuringDecisionStopsBeforeTheCall() {
        var owner = owner("READ_ONLY");
        var result = run(pin(QUERY), input, step -> {
            owner.put("bindingHash", "d".repeat(64));
            return new Decision("ADJUST", "search", Map.of("keyword", "智能查询"), null);
        });
        assertEquals("RUNTIME_SOP_READ_PIN_INVALID", result.code());
        assertEquals(false, decisions(result).get(0).get("accepted"));
        assertTrue(calls.isEmpty());
    }

    @Test void ownerCannotChangeAnInitiallyReadOnlyFixedStepIntoAPreApprovalWrite() {
        var lookup = owner("READ");
        String graph = pin("""
                {"entryNodeId":"search","exitNodeIds":["review"],"nodes":[%s,{"id":"review","type":"HUMAN_APPROVAL"}],
                 "edges":[{"from":"search","to":"review"}]}
                """.formatted(METHOD));
        var write = new LinkedHashMap<>(lookup);
        write.put("sideEffect", "WRITE");
        when(catalog.getToolDefinition("orders:search")).thenReturn(lookup).thenReturn(write);
        var blocked = run(graph, input, step -> fail("pre-approval input must remain fixed"));
        assertEquals("RUNTIME_SOP_READ_PIN_INVALID", blocked.code());
        assertTrue(calls.isEmpty());
    }

    @Test void budgetExhaustionContinuesOnThePublishedRoute() throws Exception {
        var nodes = new ArrayList<Map<String, Object>>();
        var edges = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < 28; i++) {
            nodes.add(Map.of("id", "n" + i, "type", "TEMPLATE", "config", Map.of("template", "step-" + i)));
            edges.add(Map.of("from", "n" + i, "to", "n" + (i + 1)));
        }
        nodes.add(Map.of("id", "n28", "type", "ANSWER", "config", Map.of("template", "OK")));
        var graph = json.writeValueAsString(Map.of("nodes", nodes, "edges", edges,
                "entryNodeId", "n0", "exitNodeIds", List.of("n28")));
        var attempts = new AtomicInteger();
        var result = run(graph, input, step -> {
            attempts.incrementAndGet();
            return action("SKIP", null);
        });
        assertEquals(24, attempts.get());
        assertEquals("BUDGET_EXHAUSTED", decisions(result).get(24).get("reason"));
        assertEquals(List.of("n24", "n25", "n26", "n27", "n28"), executed(result));
        assertEquals("OK", result.answer());
    }
}
