package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.AgentExecutionPolicies;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.decision.DecisionEngines;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryService;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.supervisor.SupervisorRuntimeAdapter.SupervisorRequest;
import com.enterprise.ai.runtime.trace.WorkflowTraceSanitizer;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class WorkflowTurnEvidenceTest {
    private static final Map<String,Object> COUNTS = Map.of("requests", 1L, "inputTokens", 100L,
            "cachedInputTokens", 25L, "outputTokens", 12L, "reasoningTokens", 5L, "processStarts", 1L);
    private static final Map<String,Object> CHILD = Map.of("mode", "SUPERVISED", "routing", "AUTO",
            "workflowId", "wf", "workflowVersionId", 10L, "toolName", "daily",
            "usage", COUNTS, "payload", "private", "decisions", List.of(
                    Map.of("action", "RETRY", "nodeId", "r1", "accepted", true, "values", "private")));

    private SupervisorRunState state(boolean external, boolean personal) {
        var adapter = new SupervisorPlatform(null, null, null, null, null, null,
                RuntimeSessionMemoryService.transientOnly(), null, null, new ObjectMapper(), null, null,
            new SupervisorMiddlewarePipeline(new ObjectMapper(), null),
            new SupervisorWorkspaceToolbox(new ObjectMapper()));
        adapter.engines = mock(DecisionEngines.class);
        var agent = new RuntimeAgentView("a", personal ? null : 3L, personal ? null : "orders",
                "assistant", "助手", null, "PROJECT", null, true, 5L, 5L, 1, "ACTIVE", "AGENTSCOPE",
                0, null, null, null, "SDK", null, null, null);
        var config = RuntimeAgentConfigSnapshot.builder().id(5L).agentId(agent.id()).maxWorkflowCalls(4)
                .modelInstanceId("m").maxPlanSteps(6).maxReplans(2).toolCatalogMode("ALLOW_LIST")
                .configJson(external ? """
                        {"engineProfile":"test","engineBinding":"pin"}
                        """ : "{}").build();
        var request = new SupervisorRequest(agent, config, List.of(), Map.of("message", "private question"),
                null, null, null, personal ? WorkflowExecutionIdentity.personalAgent("platform-user:7", "a", 7L)
                : WorkflowExecutionIdentity.fromAgent(null, null), List.of(), null, List.of(), List.of(),
                null, null, null, null);
        var trace = new SupervisorExecutionTraceService.TraceHandle("t", "root", 1L, LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope(agent.projectCode(), null, agent.projectCode(), "AGENTSCOPE"));
        return new SupervisorRunState(adapter, request, trace, List.of(), null, new SupervisorDeadline(30_000),
                external ? "CODEX_CLI" : "AGENTSCOPE");
    }

    @Test void sharedSessionDoesNotCreateASecondBillableReceiptButIndependentSessionsDo() {
        var policy = new AgentExecutionPolicies.Policy(AgentExecutionPolicies.Mode.SUPERVISED,
                AgentExecutionPolicies.Routing.AUTO, AgentExecutionPolicies.Scope.WORKFLOW, 4, 0);
        for (boolean shared : List.of(true, false)) {
            var state = state(shared, false);
            var session = mock(DecisionEngines.Session.class);
            when(session.usage()).thenReturn(COUNTS);
            when(session.decide(any(), any(), any(), any())).thenReturn(new DecisionEngines.Decision("OK", Map.of(), ""));
            if (shared) state.decisionSession = session;
            else when(state.adapter.engines.openPlatform("orders", "assistant", "m", "t")).thenReturn(session);
            try (var review = new SopDecisions(state, policy)) {
                var issues = new LinkedHashSet<String>();
                review.review(new RuntimeGraphSpecExecutionResult(true, "OK", "", null, null, List.of(), Map.of()), issues);
                assertTrue(issues.isEmpty());
                assertEquals(shared ? Map.of() : COUNTS, review.usage());
                assertEquals(shared ? COUNTS : Map.of(), WorkflowTurnEvidence.usage(state));
            }
            verify(session).decide(any(), any(), any(), any());
            verify(session, times(shared ? 0 : 1)).close();
        }
    }

    @Test void cumulativeReceiptsSurviveRepeatedWaitsWithoutRecountingThePreviousSession() throws Exception {
        var first = state(true, false);
        first.extraReads.set(2);
        first.sopRuns.add(CHILD);
        first.decisionSession = mock(DecisionEngines.Session.class);
        when(first.decisionSession.usage()).thenReturn(COUNTS);
        var checkpoint = new LinkedHashMap<String,Object>();
        WorkflowTurnEvidence.save(first, checkpoint);
        assertEquals("CODEX_CLI", checkpoint.get("engine"));
        assertEquals("pin", checkpoint.get("engineBinding"));
        var mapper = new ObjectMapper();
        String serialized = mapper.writeValueAsString(checkpoint);
        assertFalse(serialized.contains("private"));
        var saved = mapper.readValue(serialized, Map.class);
        var next = state(true, false);
        WorkflowTurnEvidence.restore(next, saved);
        WorkflowTurnEvidence.restore(next, saved);
        assertEquals(1, next.sopRuns.size());
        assertEquals(2, next.extraReads.get());
        assertEquals(COUNTS, next.priorUsage);
        next.decisionSession = mock(DecisionEngines.Session.class);
        when(next.decisionSession.usage()).thenReturn(Map.of("requests", 1, "inputTokens", 20,
                "outputTokens", 6, "cachedInputTokens", 9, "processStarts", 1, "threadId", "private"));
        var cumulative = WorkflowTurnEvidence.usage(next);
        assertEquals(120L, cumulative.get("inputTokens"));
        assertEquals(18L, cumulative.get("outputTokens"));
        assertEquals(34L, cumulative.get("cachedInputTokens"));
        assertEquals(2L, cumulative.get("processStarts"));
        assertEquals(5L, cumulative.get("reasoningTokens"));
        assertFalse(cumulative.containsKey("threadId"));
        WorkflowTurnEvidence.save(next, checkpoint);
        assertEquals(cumulative, checkpoint.get("plannerUsage"));
        var metadata = new LinkedHashMap<String,Object>();
        WorkflowTurnEvidence.attach(metadata, WorkflowTurnEvidence.runs(checkpoint), checkpoint.get("plannerUsage"), false);
        assertEquals(138, metadata.get("tokenCost"));
        assertEquals(138, RuntimeRunLifecycleService.resolveTokenCost(WorkflowTraceSanitizer.sanitizeFinishMetadata(metadata)));
    }

    @Test void nativeModelKeepsAllRoundsInsteadOfOnlyTheLastChatReceipt() {
        var model = Map.<String,Object>of("tokenCost", 6607L, "_chat_usage", Map.of("totalTokens", 2253),
                "supervisor.modelRounds", List.of(Map.of("promptTokens", 2062, "completionTokens", 74),
                        Map.of("promptTokens", 2145, "completionTokens", 73),
                        Map.of("promptTokens", 2239, "completionTokens", 14)));
        for (boolean personal : List.of(false, true)) {
            var metadata = new LinkedHashMap<String,Object>();
            metadata.put("model", model);
            WorkflowTurnEvidence.attach(metadata, List.of(), Map.of(), personal);
            assertEquals(6607, RuntimeRunLifecycleService.resolveTokenCost(metadata));
            assertEquals(Map.of("tokenCost", 6607), WorkflowTraceSanitizer.sanitizeFinishMetadata(metadata));
        }
    }

    @Test void nativeRoundTotalAndSopReceiptsAreCountedOnceUnlessAFullLedgerIsAvailable() {
        var metadata = new LinkedHashMap<String,Object>();
        metadata.put("model", Map.of("tokenCost", 200L, "usage", Map.of("totalTokens", 50)));
        WorkflowTurnEvidence.attach(metadata, List.of(CHILD), null, false);
        WorkflowTurnEvidence.attach(metadata, List.of(CHILD), null, false);
        assertEquals(312, metadata.get("tokenCost"));
        metadata.remove("tokenCost");
        WorkflowTurnEvidence.attach(metadata, List.of(CHILD), Map.of("inputTokens", 300, "outputTokens", 90), false);
        assertEquals(390, metadata.get("tokenCost"));
    }

    @Test void nativeRoundReceiptsKeepZeroDistinctFromMissingAndCapOverflow() {
        var metadata = new LinkedHashMap<String,Object>();
        metadata.put("model", Map.of("tokenCost", -1L));
        WorkflowTurnEvidence.attach(metadata, List.of(), null, false);
        assertFalse(metadata.containsKey("tokenCost"));
        metadata.put("model", Map.of("tokenCost", 0L));
        WorkflowTurnEvidence.attach(metadata, List.of(), null, false);
        assertEquals(0, metadata.remove("tokenCost"));
        metadata.put("model", Map.of("tokenCost", Long.MAX_VALUE));
        WorkflowTurnEvidence.attach(metadata, List.of(CHILD), null, false);
        assertEquals(Integer.MAX_VALUE, metadata.get("tokenCost"));
    }

    @Test void nativeUsageAddsIndependentRunsOnceAndHonorsAnExistingTraceLedger() {
        var reviews = List.of(CHILD, CHILD);
        var meta = new LinkedHashMap<String,Object>();
        meta.put("model", Map.of("usage", Map.of("inputTokens", 10, "outputTokens", 5)));
        WorkflowTurnEvidence.attach(meta, reviews, Map.of(), false);
        assertEquals(239, meta.get("tokenCost"));
        assertEquals(239, RuntimeRunLifecycleService.resolveTokenCost(meta));
        WorkflowTurnEvidence.attach(meta, reviews, Map.of(), false);
        assertEquals(239, meta.get("tokenCost"));
        assertEquals(2, ((List<?>) meta.get("sopRuns")).size());
        assertFalse(meta.containsKey("sop"));
        assertFalse(meta.toString().contains("private"));
        meta.put("tokenCost", 256L);
        meta.put("plannerUsage", Map.of("requests", 3, "inputTokens", 220, "outputTokens", 36));
        WorkflowTurnEvidence.attach(meta, reviews, Map.of(), false);
        assertEquals(256L, meta.get("tokenCost"));
        assertEquals(256, RuntimeRunLifecycleService.resolveTokenCost(meta));
    }

    @Test void personalTurnsOmitWorkflowFactsFromMemoryAndMetadataAndRejectBrokenReadCounters() {
        var state = state(false, true);
        state.sopRuns.add(CHILD);
        var checkpoint = new LinkedHashMap<String,Object>();
        checkpoint.put("sopRuns", List.of(CHILD));
        WorkflowTurnEvidence.save(state, checkpoint);
        assertFalse(checkpoint.containsKey("sopRuns"));
        var meta = new LinkedHashMap<String,Object>();
        meta.put("sop", CHILD);
        WorkflowTurnEvidence.attach(meta, state.sopRuns, null, true);
        assertEquals(Map.of("tokenCost", 112), meta);
        WorkflowTurnEvidence.restore(state, Map.of("sopRuns", List.of(CHILD)));
        assertTrue(state.sopRuns.isEmpty());
        for (Object broken : List.of("2", -1, 1.2, 5L, Long.MAX_VALUE)) {
            assertThrows(IllegalArgumentException.class, () -> WorkflowTurnEvidence.restore(state, Map.of("extraReads", broken)));
        }
    }
}
