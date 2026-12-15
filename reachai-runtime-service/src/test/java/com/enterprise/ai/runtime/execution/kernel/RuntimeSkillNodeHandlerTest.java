package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.AttestedSkillSnapshot;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowSkillMaterializerPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RuntimeSkillNodeHandlerTest {
    private final RuntimeWorkflowSkillMaterializerPort materializer = mock(RuntimeWorkflowSkillMaterializerPort.class);
    private final RuntimeSkillNodeHandler handler = new RuntimeSkillNodeHandler(new ObjectMapper(), null, null);

    private String result(String mode, Map<String, Object> snapshot) {
        handler.setSkillMaterializer(materializer);
        var node = GraphSpec.Node.builder().id("report").type("SKILL").config(Map.of(
                "skillId", 1, "skillVersionId", 2, "skillSnapshot", snapshot, "mode", mode,
                "scriptPath", "scripts/run.py")).build();
        return handler.executeSkill(node, new RuntimeNodeExecutionContext(null, Map.of(), null, null)).code();
    }

    private Map<String, Object> snapshot(long version, boolean approved) {
        return new AttestedSkillSnapshot(1L, version, "acme", "report", "Report", "PUBLIC", null,
                "1.0", "a".repeat(64), "b".repeat(64), "", "{}", true, approved).toMap();
    }

    @Test
    void missingOrMismatchedSnapshotCannotRun() {
        assertEquals("RUNTIME_GRAPH_SKILL_SNAPSHOT_REQUIRED", result("SCRIPT", Map.of()));
        assertEquals("RUNTIME_GRAPH_SKILL_SNAPSHOT_MISMATCH", result("SCRIPT", snapshot(3L, true)));
        verifyNoInteractions(materializer);
    }

    @Test
    void scriptsRequireApprovalBeforeLoadingPackageInBothModes() {
        for (String mode : new String[] {"SCRIPT", "AI"}) {
            assertEquals("RUNTIME_GRAPH_SKILL_SCRIPT_NOT_APPROVED", result(mode, snapshot(2L, false)));
        }
        verifyNoInteractions(materializer);
    }
}
