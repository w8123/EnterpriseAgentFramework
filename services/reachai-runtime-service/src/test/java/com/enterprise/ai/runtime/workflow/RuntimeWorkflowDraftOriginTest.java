package com.enterprise.ai.runtime.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeWorkflowDraftOriginTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void singleAndMultiStepFlowsUseOneOrderedContract() throws Exception {
        for (var refs : List.of(List.of("erp:submit"), List.of("erp:find", "erp:update"))) {
            var data = RuntimeWorkflowDraftOrigin.encode(refs);
            assertEquals(Map.of("source", "FLOW_NEW", "sourceRefs", refs), data);
            assertEquals(refs, RuntimeWorkflowDraftOrigin.refs(json.writeValueAsString(data)));
        }
    }

    @Test void untrustedOrRetiredMarkersNeverEstablishAChain() throws Exception {
        for (var marker : List.of(Map.of("source", "LEARNED_FLOW", "sourceRef", "erp:submit"),
                Map.of("source", "LEARNED_FLOW", "sourceRefs", List.of("erp:submit")),
                Map.of("source", "FLOW_NEW", "sourceRef", "erp:submit"),
                Map.of("source", "FLOW_NEW", "sourceRefs", List.of("erp:submit", "erp:submit")),
                Map.of("source", "FLOW_NEW", "sourceRefs", List.of("erp:submit", 4)))) {
            assertTrue(RuntimeWorkflowDraftOrigin.refs(json.writeValueAsString(marker)).isEmpty());
        }
        assertTrue(RuntimeWorkflowDraftOrigin.refs("{").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> RuntimeWorkflowDraftOrigin.encode(List.of()));
        var tooMany = List.of("a", "b", "c", "d", "e");
        assertThrows(IllegalArgumentException.class, () -> RuntimeWorkflowDraftOrigin.encode(tooMany));
        assertTrue(RuntimeWorkflowDraftOrigin.refs(json.writeValueAsString(
                Map.of("source", "FLOW_NEW", "sourceRefs", tooMany))).isEmpty());
    }
}
