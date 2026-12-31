package com.enterprise.ai.control.runtime;

import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProjectWorkflowExecutionsControllerTest {
    @Test
    void auditUsesTheSameWorkflowSelectorAsRuntime() {
        assertEquals("wf_1", ProjectWorkflowExecutionsController.auditTarget(
                Map.of("workflowCode", "different", "workflowId", "wf_1")));
        assertEquals("wf_1", ProjectWorkflowExecutionsController.auditTarget(Map.of("workflowId", "wf_1")));
        assertEquals("orders", ProjectWorkflowExecutionsController.auditTarget(Map.of("workflowCode", "orders")));
    }
}
