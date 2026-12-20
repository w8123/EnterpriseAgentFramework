package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentSkillBindingSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentSkillRepositoryFactory.PreparedSkills;
import com.enterprise.ai.runtime.sandbox.DisabledSkillSandboxExecutor;
import com.enterprise.ai.runtime.sandbox.SandboxHmacSigner;
import com.enterprise.ai.runtime.sandbox.OfficeFiles;
import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ExecutionResult;
import com.enterprise.ai.runtime.sandbox.SkillSandboxProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SupervisorSkillScriptToolboxTest {
    private static final SupervisorSandboxConfig REVIEWED_SCRIPTS =
            new SupervisorSandboxConfig(true, "", false, false, true, true, true);

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void opensOnlyForSandboxReviewedSkillsWhenBackendAvailableAndEnforcesManifestAndCallLimits(@TempDir Path skillDir)
            throws Exception {
        String scriptSha = SandboxHmacSigner.sha256Hex("print(1)".getBytes());
        String mdSha = SandboxHmacSigner.sha256Hex("skill".getBytes());
        String manifestJson = objectMapper.writeValueAsString(Map.of(
                "name", "order-audit",
                "files", List.of(
                        Map.of("path", "SKILL.md", "size", 5, "sha256", mdSha),
                        Map.of("path", "scripts/check.py", "size", 8, "sha256", scriptSha),
                        Map.of("path", "scripts/deploy.sh", "size", 8, "sha256", scriptSha))));

        RuntimeAgentSkillBindingSnapshot deniedBinding = RuntimeAgentSkillBindingSnapshot.builder()
                .skillId(1L).skillVersionId(10L)
                .publisher("company").standardName("denied-skill").version("1.0.0")
                .sourceSha256("a".repeat(64)).contentTreeSha256("b".repeat(64))
                .hasScripts(true).scriptPolicy("DENY").enabled(true)
                .packageManifestJson(manifestJson)
                .build();

        RuntimeAgentSkillBindingSnapshot reviewedBinding = RuntimeAgentSkillBindingSnapshot.builder()
                .skillId(2L).skillVersionId(20L)
                .publisher("company").standardName("order-audit").version("1.2.0")
                .sourceSha256("c".repeat(64)).contentTreeSha256("d".repeat(64))
                .hasScripts(true).scriptPolicy("SANDBOX_REVIEWED").enabled(true)
                .packageManifestJson(manifestJson)
                .build();

        PreparedSkills onlyDenied = new PreparedSkills(
                List.of(), List.of(deniedBinding), "", List.of(),
                Map.of("company/denied-skill", skillDir));
        PreparedSkills withReviewed = new PreparedSkills(
                List.of(), List.of(deniedBinding, reviewedBinding), "", List.of(),
                Map.of("company/denied-skill", skillDir, "company/order-audit", skillDir));

        SkillSandboxProperties propsNoShell = new SkillSandboxProperties(
                "sidecar", "http://127.0.0.1:18608", "secret", 5_000, 15_000, 65_536, 2,
                "python,node", "", "", "python:3.12-slim", 120);

        // 1. Disabled backend never exposes tool
        SupervisorSkillScriptToolbox disabledToolbox = new SupervisorSkillScriptToolbox(
                new DisabledSkillSandboxExecutor(), propsNoShell, objectMapper);
        assertNull(disabledToolbox.open(withReviewed, REVIEWED_SCRIPTS, "agent/test", false, com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity.untrustedDebug(), noopHost()));

        // 2. Enabled backend still returns null when all skills have scriptPolicy=DENY or during evaluation
        AtomicInteger backendInvocations = new AtomicInteger();
        SkillSandboxExecutor stubBackend = new SkillSandboxExecutor() {
            @Override public String backendName() { return "SIDECAR"; }
            @Override public boolean available() { return true; }
            @Override public ExecutionResult execute(ExecutionRequest request) {
                if (request.workspace() != null) {
                    assertEquals("orders.csv", request.workspace().inputs().get(0).name());
                    return new ExecutionResult(true, "SIDECAR", request.runtime(), request.scriptPath(),
                            0, false, 15L, "", "", false, false, null, null,
                            new WorkspaceOutput(List.of(OfficeFiles.upload("report.txt", "b2ZmaWNl")), List.of()));
                }
                int n = backendInvocations.incrementAndGet();
                return new ExecutionResult(true, "SIDECAR", request.runtime(), request.scriptPath(),
                        0, false, 15L, "{\"checked\":" + n + "}", "", false, false, null, null);
            }
        };

        SupervisorSkillScriptToolbox toolbox = new SupervisorSkillScriptToolbox(
                stubBackend, propsNoShell, objectMapper);
        SandboxTestConsumer.enable(toolbox, 2);
        assertNull(toolbox.open(onlyDenied, REVIEWED_SCRIPTS, "agent/test", false, com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity.untrustedDebug(), noopHost()));
        assertNull(toolbox.open(withReviewed, REVIEWED_SCRIPTS, "agent/test", true, com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity.untrustedDebug(), noopHost()));

        // 3. Opens strictly for SANDBOX_REVIEWED skills
        List<String> tracedScripts = new ArrayList<>();
        SupervisorSkillScriptToolbox.Session session = toolbox.open(withReviewed, REVIEWED_SCRIPTS, "agent/test", false, com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity.untrustedDebug(), new SupervisorSkillScriptToolbox.Host() {
            @Override public String blockedReason() { return null; }
            @Override public void throwIfCancelled() { }
            @Override public void phase(String stepId, String state, String title, String detail) { }
            @Override public void trace(RuntimeAgentSkillBindingSnapshot binding, String scriptPath, int argCount,
                                        ExecutionResult result, long elapsedMs) {
                tracedScripts.add(binding.getPublisher() + "/" + binding.getStandardName() + ":" + scriptPath);
            }
        });
        assertNotNull(session);
        assertEquals(List.of("company/order-audit"), session.approvedSkillIdentities());

        // Rejects DENY skill
        ToolResultBlock deniedCall = session.invoke(Map.of(
                "skill", "company/denied-skill",
                "scriptPath", "scripts/check.py"));
        assertEquals(ToolResultState.ERROR, deniedCall.getState());

        // Rejects unlisted file and path traversal
        ToolResultBlock unlistedCall = session.invoke(Map.of(
                "skill", "company/order-audit",
                "scriptPath", "scripts/unlisted.py"));
        assertEquals(ToolResultState.ERROR, unlistedCall.getState());

        ToolResultBlock traversalCall = session.invoke(Map.of(
                "skill", "company/order-audit",
                "scriptPath", "../etc/passwd"));
        assertEquals(ToolResultState.ERROR, traversalCall.getState());

        // Rejects shell script when allowedRuntimes excludes shell
        ToolResultBlock disabledRuntimeCall = session.invoke(Map.of(
                "skill", "company/order-audit",
                "scriptPath", "scripts/deploy.sh"));
        assertEquals(ToolResultState.ERROR, disabledRuntimeCall.getState());

        // Allows attested Python script up to maxCallsPerTurn=2
        ToolResultBlock ok1 = session.invoke(Map.of(
                "skill", "company/order-audit",
                "scriptPath", "./scripts/check.py",
                "args", List.of("ORD-1")));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(ok1));
        JsonNode payload1 = objectMapper.readTree(((TextBlock) ok1.getOutput().get(0)).getText());
        assertTrue(payload1.path("ok").asBoolean());
        assertEquals("{\"checked\":1}", payload1.path("stdout").asText());

        ToolResultBlock ok2 = session.invoke(Map.of(
                "skill", "order-audit",
                "scriptPath", "scripts/check.py"));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(ok2));

        // 3rd call exceeds maxCallsPerTurn=2
        ToolResultBlock limitExceeded = session.invoke(Map.of(
                "skill", "company/order-audit",
                "scriptPath", "scripts/check.py"));
        assertEquals(ToolResultState.ERROR, limitExceeded.getState());
        assertEquals(2, backendInvocations.get());
        assertEquals(List.of("company/order-audit:scripts/check.py", "company/order-audit:scripts/check.py"),
                tracedScripts);

        var store = new OfficeWorkspaceStore(objectMapper, skillDir.resolve("office").toString());
        toolbox.setWorkspaceStore(store);
        var scope = new OfficeWorkspaceStore.Scope("acme", "user", "erp", "reports", "chat", 2L);
        String fileId = store.upload(scope, "orders.csv", "b3JkZXJz").id();
        var office = toolbox.open(withReviewed, REVIEWED_SCRIPTS, "agent/test", false, com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity.untrustedDebug(), noopHost());
        Map<String, Object> input = Map.of("sessionId", "chat", "officeEpoch", 2, "officeFileIds", List.of(fileId));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () ->
                toolbox.bindOffice(office, input, WorkflowExecutionIdentity.fromAgent(1L, "erp"), "reports", "trace"));
        toolbox.bindOffice(office, input, WorkflowExecutionIdentity.fromEmbedSession("acme", 1L, "erp", "user"),
                "reports", "trace");
        assertTrue(SupervisorSkillScriptToolbox.systemPrompt(office).contains("orders.csv"));
        assertEquals("", SupervisorSkillScriptToolbox.systemPrompt(office, name -> false));
        ToolResultBlock generated = office.invoke(Map.of("skill", "company/order-audit", "scriptPath", "scripts/check.py"));
        String response = ((TextBlock) generated.getOutput().get(0)).getText();
        assertEquals("report.txt", objectMapper.readTree(response).at("/artifacts/0/name").asText());
        assertTrue(!response.contains("b2ZmaWNl") && !response.contains("contentBase64"));
        assertEquals(2, store.list(scope).size());
    }

    private static SupervisorSkillScriptToolbox.Host noopHost() {
        return new SupervisorSkillScriptToolbox.Host() {
            @Override public String blockedReason() { return null; }
            @Override public void throwIfCancelled() { }
            @Override public void phase(String stepId, String state, String title, String detail) { }
            @Override public void trace(RuntimeAgentSkillBindingSnapshot binding, String scriptPath, int argCount,
                                        ExecutionResult result, long elapsedMs) { }
        };
    }
}
