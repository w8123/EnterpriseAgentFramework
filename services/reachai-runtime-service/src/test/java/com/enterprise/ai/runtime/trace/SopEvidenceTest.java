package com.enterprise.ai.runtime.trace;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SopEvidenceTest {
    @Test void onlyAcceptedBoundedListLimitsReachOfflineComparisons() {
        var audit = Map.<String,Object>of("mode", "SMART", "routing", "PREFER", "workflowId", "wf-1",
                "workflowVersionId", 17L, "toolName", "daily_sales", "decisions", List.of(
                Map.of("nodeId", "n1", "action", "ADJUST", "listLimit", 3, "accepted", true),
                Map.of("nodeId", "n2", "action", "ADJUST", "listLimit", 201, "accepted", true),
                Map.of("nodeId", "n3", "action", "ADJUST", "listLimit", 5, "accepted", false),
                Map.of("nodeId", "n4", "action", "ADJUST", "listLimit", "private", "accepted", true)));
        var rows = new ObjectMapper().valueToTree(SopEvidence.summary(SopEvidence.sanitize(audit))).path("decisions");
        assertEquals(3, rows.size());
        assertEquals(3, rows.get(0).path("listLimit").intValue());
        assertFalse(rows.get(1).has("listLimit"));
        assertFalse(rows.get(2).has("listLimit"));
    }

    @Test void finishMetadataKeepsOnlyRecognizedFactsAndRebuildsSuggestionsFromAcceptedActions() throws Exception {
        var audit = Map.<String,Object>of("mode", "SMART", "routing", "PREFER", "workflowId", "wf-1",
                "workflowVersionId", 17L, "toolName", "daily_sales", "extraCalls", 1,
                "issues", List.of("循环中有 3 项未完成，汇总可能不完整。", "private data"),
                "suggestions", List.of("private proposal"),
                "usage", Map.of("inputTokens", 75, "outputTokens", -17, "secret", "private"),
                "decisions", List.of(
                        Map.of("nodeId", "n1", "action", "RETRY", "targetNodeId", "n0", "accepted", true,
                                "reason", "APPLIED", "arguments", Map.of("private", "data")),
                        Map.of("nodeId", "n1", "action", "SKIP", "accepted", false, "reason","private note"),
                        Map.of("nodeId", "n2", "action", "INVALID", "accepted", false, "reason", "DENIED"),
                        Map.of("nodeId", "n3", "action", "FOLLOW", "accepted", true, "reason", "FOLLOW"),
                        Map.of("nodeId", "n4", "action", "INJECT", "accepted", true),
                        Map.of("nodeId", "private content", "action", "ADJUST", "accepted", true)));
        var result = WorkflowTraceSanitizer.sanitizeFinishMetadata(Map.of("sop", audit, "sopRuns", List.of(audit,
                Map.of("mode", "INVALID", "input", "private"))));
        var safe = SopEvidence.sanitize(audit);
        assertEquals(safe, result.get("sop"));
        assertEquals(List.of(safe), result.get("sopRuns"));
        assertEquals(result, WorkflowTraceSanitizer.sanitizeRunMetadata(result));
        assertFalse(new ObjectMapper().writeValueAsString(result).contains("private"));
        assertEquals(Map.of("inputTokens", 75), safe.get("usage"));
        assertEquals(4, ((List<?>) safe.get("decisions")).size());
        assertEquals(List.of(SopEvidence.suggestion("RETRY")), safe.get("suggestions"));
        assertEquals(List.of("循环中有 3 项未完成，汇总可能不完整。"), safe.get("issues"));
        var summary = SopEvidence.summary(safe);
        assertEquals(Map.of("workflowId", "wf-1", "workflowVersionId", 17L, "toolName", "daily_sales",
                "decisions", List.of(Map.of("nodeId","n0","action","RETRY","accepted",true))), summary);
    }

    @Test void suggestionsCannotBeSuppliedByModelAndEvolutionNeverFetchesFullPayloads() throws Exception {
        for (var action : List.of("SKIP", "RETRY", "ADVANCE", "ADJUST", "READ", "PARTIAL", "FALLBACK", "CONTINUE", "FAILED"))
            assertFalse(SopEvidence.suggestion(action).isBlank());
        for (var action : List.of("FOLLOW", "INVALID", "SEARCH", "unknown")) assertNull(SopEvidence.suggestion(action));
        assertNull(SopEvidence.suggestion(null));
        var sql = String.join(" ", RuntimeTraceSpanMapper.class.getMethod("selectEvolutionSpansByTraceIds",
                Collection.class).getAnnotation(Select.class).value());
        assertTrue(sql.contains("'SOP_REVIEW'"));
        assertFalse(sql.contains("metadata_json") || sql.contains("input_summary") || sql.contains("args_json"));
    }
}
