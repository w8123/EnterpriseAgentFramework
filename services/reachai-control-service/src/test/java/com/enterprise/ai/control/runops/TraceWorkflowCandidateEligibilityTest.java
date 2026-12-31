package com.enterprise.ai.control.runops;

import com.enterprise.ai.control.client.runtime.RuntimeProxyClient;
import com.enterprise.ai.control.aicoding.provider.AiCodingArtifactApplicationUnconfirmedException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TraceWorkflowCandidateEligibilityTest {

    private final TraceWorkflowCandidateEligibility service =
            new TraceWorkflowCandidateEligibility(
                    mock(RuntimeProxyClient.class),
                    new ObjectMapper());

    @Test
    void acceptsOnlyOneSuccessfulExplicitlyReadOnlyWorkflowPath() {
        var result = service.evaluate(detail(true, "READ", 0, 1), "trace-1");

        assertTrue(result.eligible());
        assertTrue(result.blockers().isEmpty());
        assertEquals("wf-1", result.sourceWorkflowId());
        assertEquals(22L, result.sourceWorkflowVersionId());
    }

    @Test
    void rejectsUntypedOrIncompleteExecutionEvidence() {
        var mapper = new ObjectMapper();
        for (String field : List.of("nodeId", "readOnly", "workflowVersionId", "count", "success")) {
            var trace = mapper.valueToTree(detail(true, "READ", 0, 1));
            switch (field) {
                case "nodeId" -> ((com.fasterxml.jackson.databind.node.ObjectNode) trace.at("/executionPath/0")).remove("nodeId");
                case "readOnly" -> ((com.fasterxml.jackson.databind.node.ObjectNode) trace.at("/guardDecisions/0/metadata")).put("readOnly", "true");
                case "workflowVersionId" -> ((com.fasterxml.jackson.databind.node.ObjectNode) trace.at("/spans/0/metadata")).put("workflowVersionId", 22.5);
                case "count" -> ((com.fasterxml.jackson.databind.node.ObjectNode) trace.at("/summary")).put("planCount", "1");
                case "success" -> ((com.fasterxml.jackson.databind.node.ObjectNode) trace.at("/toolCalls/0")).put("success", "true");
            }
            Map<String, Object> data = mapper.convertValue(trace, new com.fasterxml.jackson.core.type.TypeReference<>() {});
            assertFalse(service.evaluate(data, "trace-1").eligible(), field);
        }
    }

    @Test
    void rejectsPersonalRunEvenWhenTraceHasAnOtherwiseEligiblePath() {
        var trace = new ObjectMapper().valueToTree(detail(true, "READ", 0, 1));
        ((com.fasterxml.jackson.databind.node.ObjectNode) trace.path("summary")).put("entryType", "PERSONAL_APP");
        var result = service.evaluate(new ObjectMapper().convertValue(trace,
                new com.fasterxml.jackson.core.type.TypeReference<java.util.Map<String,Object>>() {}), "trace-1");
        assertFalse(result.eligible());
        assertTrue(result.blockers().stream().anyMatch(reason -> reason.contains("个人应用")));
    }

    @Test
    void rejectsPageActionEvenWhenRunSucceeded() {
        var result = service.evaluate(
                detail(false, "PAGE_ACTION", 0, 1), "trace-1");

        assertFalse(result.eligible());
        assertTrue(result.blockers().stream().anyMatch(message ->
                message.contains("未显式证明") || message.contains("PAGE_ACTION")));
    }

    @Test
    void rejectsReplannedOrMultiWorkflowRun() {
        var result = service.evaluate(detail(true, "READ", 1, 2), "trace-1");

        assertFalse(result.eligible());
        assertTrue(result.blockers().stream().anyMatch(message ->
                message.contains("重规划")));
        assertTrue(result.blockers().stream().anyMatch(message ->
                message.contains("恰好调用一个")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"NULL_RESPONSE", "EMPTY_BODY", "MISSING_ID", "WRONG_ID"})
    void incompleteOrMismatchedTraceResponseIsUnconfirmed(String fault) {
        var runtime = mock(RuntimeProxyClient.class);
        var current = new TraceWorkflowCandidateEligibility(runtime, new ObjectMapper());
        var detail = new LinkedHashMap<>(detail(true, "READ", 0, 1));
        var summary = new LinkedHashMap<>((Map<String, Object>) detail.get("summary"));
        if (fault.equals("MISSING_ID")) summary.remove("traceId");
        if (fault.equals("WRONG_ID")) summary.put("traceId", "another-trace");
        detail.put("summary", summary);
        when(runtime.runOpsDetail("trace-1")).thenReturn(fault.equals("NULL_RESPONSE")
                ? null : ResponseEntity.ok(fault.equals("EMPTY_BODY") ? null : detail));
        assertThrows(AiCodingArtifactApplicationUnconfirmedException.class, () -> current.evaluate("trace-1"));
    }

    private Map<String, Object> detail(
            boolean readOnly,
            String riskLevel,
            int replanCount,
            int workflowCallCount) {
        return Map.of(
                "summary", Map.ofEntries(
                        Map.entry("traceId", "trace-1"),
                        Map.entry("projectCode", "orders"),
                        Map.entry("status", "COMPLETED"),
                        Map.entry("runType", "AGENT"),
                        Map.entry("runtimeType", "AGENTSCOPE"),
                        Map.entry("planCount", 1),
                        Map.entry("replanCount", replanCount),
                        Map.entry("workflowCallCount", workflowCallCount),
                        Map.entry("toolCallCount", 1),
                        Map.entry("approvalCount", 0),
                        Map.entry("guardDenyCount", 0)),
                "toolCalls", List.of(Map.of("success", true)),
                "guardDecisions", List.of(Map.of(
                        "decisionType", "SUPERVISOR_TOOL_POLICY",
                        "targetKind", "WORKFLOW_TOOL",
                        "decision", "ALLOW",
                        "metadata", Map.of(
                                "readOnly", readOnly,
                                "riskLevel", riskLevel))),
                "spans", List.of(Map.of(
                        "spanType", "WORKFLOW_TOOL",
                        "status", "SUCCESS",
                        "toolName", "orders_read",
                        "metadata", Map.of(
                                "workflowId", "wf-1",
                                "workflowVersionId", 22L,
                                "workflowVersion", "v1.0.1"))),
                "executionPath", List.of(Map.of(
                        "spanType", "WORKFLOW_NODE", "nodeId", "read",
                        "status", "SUCCESS")));
    }
}
