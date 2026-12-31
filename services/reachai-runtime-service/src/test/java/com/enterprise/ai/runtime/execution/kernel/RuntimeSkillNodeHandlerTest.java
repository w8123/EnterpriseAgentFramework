package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.common.workflow.WorkflowSandboxNodeContract.AttestedSkillSnapshot;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowSkillMaterializerPort;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ManifestFileSpec;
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
        return handler.executeSkill(node, new RuntimeNodeExecutionContext(null, Map.of(), null, null, 1)).code();
    }

    private Map<String, Object> snapshot(long version, boolean approved) {
        return new AttestedSkillSnapshot(1L, version, "acme", "report", "Report", "PUBLIC", null,
                "1.0", "a".repeat(64), "b".repeat(64), "", "{}", true, approved).toMap();
    }

    @Test
    void emptyPinnedModelAndFailedRepliesCannotUseRequestOrPartialData(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root) {
        var models = mock(RuntimeModelUsageTap.class);
        var ai = new RuntimeSkillNodeHandler(new ObjectMapper(), new RuntimeNodeValueResolver(), models);
        ai.setSkillMaterializer(materializer);
        var manifest = """
                {"files":[{"path":"SKILL.md","size":10,"sha256":"%s"}]}
                """.formatted("c".repeat(64));
        var snapshot = new AttestedSkillSnapshot(1L, 2L, "acme", "report", "Report", "PUBLIC", null,
                "1.0", "a".repeat(64), "b".repeat(64), "", manifest, false, false);
        when(materializer.prepare(argThat(pin -> pin.skillId() == 1L && pin.skillVersionId() == 2L), isNull())).thenReturn(
                new RuntimeWorkflowSkillMaterializerPort.MaterializedWorkflowSkill(snapshot, root, "report", null));
        var node = GraphSpec.Node.builder().id("report").type("SKILL").config(Map.of(
                "skillId", 1, "skillVersionId", 2, "skillSnapshot", snapshot.toMap(), "mode", "AI", "maxIterations", 1)).build();
        var context = new java.util.LinkedHashMap<String, Object>();
        context.put("workflowDefaultModelInstanceId", null);
        context.put("modelInstanceId", "forged");
        var execution = new RuntimeNodeExecutionContext(null, context, null, null, 1);
        assertEquals("RUNTIME_GRAPH_MODEL_REQUIRED", ai.executeSkill(node, execution).code());
        verifyNoInteractions(models);
        context.put("workflowDefaultModelInstanceId", "pinned");
        var data = new ModelChatData();
        data.setContent("answer");
        when(models.chat(any(), any())).thenReturn(new ModelChatResult(0, "old", data),
                new ModelChatResult(503, "error", data), new ModelChatResult(200, "ok", data));
        assertEquals("RUNTIME_GRAPH_SKILL_AI_MODEL_FAILED", ai.executeSkill(node, execution).code());
        assertEquals("RUNTIME_GRAPH_SKILL_AI_MODEL_FAILED", ai.executeSkill(node, execution).code());
        assertEquals("answer", ai.executeSkill(node, execution).answer());
        verify(models, times(3)).chat(any(), argThat(request -> "pinned".equals(request.getModelInstanceId())));
    }

    @Test
    void bundledReferencesAreLimitedToTheAdvertisedList(@org.junit.jupiter.api.io.TempDir java.nio.file.Path root)
            throws Exception {
        var support = new RuntimeSkillNodeSupport(new ObjectMapper(), new RuntimeNodeValueResolver());
        var files = new java.util.LinkedHashMap<String, ManifestFileSpec>();
        for (int i = 0; i < 33; i++) {
            var path = "ref" + i + ".txt";
            files.put(path, new ManifestFileSpec(path, 2, "a".repeat(64)));
        }
        files.put("SKILL.md", new ManifestFileSpec("SKILL.md", 2, "b".repeat(64)));
        var advertised = RuntimeSkillNodeSupport.resolveReferenceFiles(files);
        assertEquals(32, advertised.size());
        for (var name : java.util.List.of("ref0.txt", "ref32.txt", "SKILL.md")) {
            java.nio.file.Files.writeString(root.resolve(name), "ok");
            var result = new ObjectMapper().readTree(support.readBundledReferenceFile(
                    root, files, advertised, Map.of("path", name)));
            assertEquals("ref0.txt".equals(name), result.path("ok").asBoolean());
        }
        var contract = Map.of("invoice", "file");
        assertNotNull(RuntimeSkillNodeSupport.validateContractOutputTypes(contract,
                Map.of("files", java.util.List.of("other.txt"))));
        assertNull(RuntimeSkillNodeSupport.validateContractOutputTypes(contract, Map.of("invoice", "invoice.pdf")));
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
