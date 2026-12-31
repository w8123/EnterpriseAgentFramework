package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentSkillBindingSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentSkillRepositoryFactory;
import com.enterprise.ai.runtime.agent.RuntimeAgentSkillRepositoryFactory.PreparedSkills;
import com.enterprise.ai.runtime.agent.RuntimeAgentView;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelUsage;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionEventSink;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryService;
import com.enterprise.ai.runtime.runops.RuntimeGuardDecisionWriter;
import com.enterprise.ai.runtime.sandbox.DisabledSkillSandboxExecutor;
import com.enterprise.ai.runtime.sandbox.OfficeFiles;
import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore;
import com.enterprise.ai.runtime.sandbox.OpenSandboxSkillSandboxExecutor;
import com.enterprise.ai.runtime.sandbox.SandboxHmacSigner;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ExecutionResult;
import com.enterprise.ai.runtime.sandbox.SkillSandboxProperties;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionMapper;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionReader;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowVersionMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OpenSandboxOfficeBindingTest {
    private static final SupervisorSandboxConfig REVIEWED_SCRIPTS =
            new SupervisorSandboxConfig(true, "", false, false, false, true, true, true);

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    @SuppressWarnings("unchecked")
    void openSandboxBackendBindsAuthorizedScriptAndOfficeFileIdsAndArchivesTurnArtifacts(@TempDir Path tempDir)
            throws Exception {
        SkillSandboxProperties props = openSandboxProps();
        OpenSandboxSkillSandboxExecutor realOpenSandbox = new OpenSandboxSkillSandboxExecutor(props, objectMapper);
        String actualBackend = realOpenSandbox.backendName();
        assertEquals("OPENSANDBOX", actualBackend);
        assertTrue(realOpenSandbox.available());

        OfficeWorkspaceStore store = new OfficeWorkspaceStore(objectMapper, tempDir.resolve("office").toString(), "local", java.util.Optional.empty());
        OfficeWorkspaceStore.Scope scope = new OfficeWorkspaceStore.Scope(
                "tenant-a", "emp-1", "demoqa", "team-assistant", "s-osb-1", 2L);
        String uploadedId = store.upload(scope, "orders.csv", encodeUtf8("order_no,amount\nSO-1,100")).id();

        PreparedSkills withReviewed = preparedReviewedSkills(tempDir);
        WorkflowExecutionIdentity trustedEmbed = WorkflowExecutionIdentity.fromEmbedSession(
                "tenant-a", 7L, "demoqa", "emp-1");
        Map<String, Object> officeInput = Map.of(
                "sessionId", "s-osb-1",
                "officeEpoch", 2L,
                "officeFileIds", List.of(uploadedId));

        // 1. Direct binding against real OpenSandboxSkillSandboxExecutor (no external HTTP calls)
        SupervisorSkillScriptToolbox realToolbox = SandboxTestConsumer.toolbox(realOpenSandbox, objectMapper, 10);
        realToolbox.setWorkspaceStore(store);
        SupervisorSkillScriptToolbox.Session realSession = realToolbox.open(
                withReviewed, REVIEWED_SCRIPTS, "agent/test", false, trustedEmbed, noopHost());
        assertNotNull(realSession);
        assertEquals(actualBackend, realSession.backendName());

        realToolbox.bindOffice(realSession, officeInput, trustedEmbed, "team-assistant", "run-osb-real");
        String sysPrompt = SupervisorSkillScriptToolbox.systemPrompt(realSession, name -> true);
        assertTrue(sysPrompt.contains("backend=" + actualBackend));
        assertTrue(sysPrompt.contains("orders.csv"));

        // Auto-bind turn without officeFileIds also archives outputs under OPENSANDBOX when writeFiles=true
        SupervisorSkillScriptToolbox.Session autoSession = realToolbox.open(
                withReviewed, REVIEWED_SCRIPTS, "agent/test", false, trustedEmbed, noopHost());
        realToolbox.bindOffice(autoSession, Map.of("sessionId", "s-osb-1", "officeEpoch", 2L),
                trustedEmbed, "team-assistant", "run-osb-auto");
        Optional<String> autoPublishedId = autoSession.officeArtifactBridge()
                .publishDocument("汇总草稿.txt", "OpenSandbox 自动绑定归档");
        assertTrue(autoPublishedId.isPresent());

        // 2. Reviewed script execution + Supervisor workspace bridge using in-memory stub with actual backend value
        String reportContent = "OpenSandbox 对账汇总完成";
        String reportBase64 = encodeUtf8(reportContent);
        SkillSandboxExecutor openSandboxStub = new SkillSandboxExecutor() {
            @Override public String backendName() { return actualBackend; }
            @Override public boolean available() { return true; }
            @Override public ExecutionResult execute(ExecutionRequest request) {
                assertNotNull(request.workspace());
                assertEquals("orders.csv", request.workspace().inputs().get(0).name());
                return new ExecutionResult(
                        true, actualBackend, request.runtime(), request.scriptPath(),
                        0, false, 12L, "{\"ok\":true}", "", false, false, null, null,
                        new WorkspaceOutput(List.of(OfficeFiles.upload("report.txt", reportBase64)), List.of()));
            }
        };

        SupervisorSkillScriptToolbox stubToolbox = SandboxTestConsumer.toolbox(openSandboxStub, objectMapper, 10);
        stubToolbox.setWorkspaceStore(store);
        SupervisorSkillScriptToolbox.Session scriptSession = stubToolbox.open(
                withReviewed, REVIEWED_SCRIPTS, "agent/test", false, trustedEmbed, noopHost());
        stubToolbox.bindOffice(scriptSession, officeInput, trustedEmbed, "team-assistant", "run-osb-script");

        ToolResultBlock scriptOut = scriptSession.invoke(Map.of(
                "skill", "corp/order-audit",
                "scriptPath", "scripts/check.py"));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(scriptOut));
        String rawResponse = ((TextBlock) scriptOut.getOutput().get(0)).getText();
        JsonNode parsed = objectMapper.readTree(rawResponse);
        assertEquals(actualBackend, parsed.path("sandboxBackend").asText());
        assertEquals("report.txt", parsed.at("/artifacts/0/name").asText());
        assertFalse(rawResponse.contains(reportBase64));
        assertFalse(rawResponse.contains("contentBase64"));

        // 3. Full Supervisor workspace turn archives created document via OfficeTurnWorkspace
        RuntimeAgentSkillRepositoryFactory skillRepoFactory = mock(RuntimeAgentSkillRepositoryFactory.class);
        when(skillRepoFactory.prepare(any(), any())).thenReturn(withReviewed);
        RuntimeAgentConfigSnapshot officeEnabledConfig = config().toBuilder()
                .configJson("{\"sandbox\":{\"enabled\":true,\"readFiles\":true,\"writeFiles\":true,\"reuseFiles\":true}}")
                .build();

        String docText = "OpenSandbox 经营月报正式稿（UTF-8 中文校验）";
        List<ModelChatData> seq = List.of(
                calls(call("c1", SupervisorWorkspaceToolbox.CREATE_DOCUMENT_TOOL, Map.of(
                        "content", docText,
                        "fileName", "经营月报.txt"))),
                calls(call("c2", "begin_final_answer", Map.of())),
                text("已通过 OpenSandbox 工作区归档正式月报。"));
        AtomicInteger round = new AtomicInteger();
        AgentScopeSupervisorRuntimeAdapter adapter = buildAdapter(
                req -> new ModelChatResult(200, "success", seq.get(round.getAndIncrement())),
                skillRepoFactory);
        adapter.setSkillScriptToolbox(stubToolbox);

        var turnResult = adapter.execute(new SupervisorRuntimeAdapter.SupervisorRequest(
                agent(),
                officeEnabledConfig,
                List.of(),
                Map.of("agentId", "team-assistant",
                        "sessionId", "s-osb-1",
                        "officeEpoch", 2L,
                        "officeFileIds", List.of(uploadedId),
                        "message", "生成正式月报",
                        "workspace", Map.of(
                                "type", "document",
                                "documentId", "doc-osb-1",
                                "revision", 1,
                                "title", "月报提纲",
                                "mode", "auto",
                                "blocks", List.of(Map.of("id", "b1", "kind", "paragraph", "text", "原始提纲")))),
                null,
                RuntimeAgentExecutionEventSink.NOOP,
                RuntimeAgentExecutionCancellation.NOOP,
                trustedEmbed,
                List.of(), null, List.of(), List.of(), null, null, null, null));

        assertTrue(turnResult.success(), turnResult.code() + ": " + turnResult.answer());
        assertEquals(actualBackend, turnResult.metadata().get("skillSandboxBackend"));
        Map<String, Object> wsResult = (Map<String, Object>) turnResult.metadata().get("workspaceResult");
        assertEquals(docText, wsResult.get("content"));
        String artifactId = (String) wsResult.get("artifactId");
        assertNotNull(artifactId);
        assertNotEquals(uploadedId, artifactId);
        assertEquals(docText, decodeUtf8(store.download(scope, artifactId).contentBase64()));
    }

    @Test
    void rejectsUnauthorizedIdentityCrossScopeFileIdsDeniedSkillsAndDisabledReadPermission(@TempDir Path tempDir)
            throws Exception {
        SkillSandboxProperties props = openSandboxProps();
        OpenSandboxSkillSandboxExecutor realOpenSandbox = new OpenSandboxSkillSandboxExecutor(props, objectMapper);
        SupervisorSkillScriptToolbox toolbox = SandboxTestConsumer.toolbox(realOpenSandbox, objectMapper, 10);
        OfficeWorkspaceStore store = new OfficeWorkspaceStore(objectMapper, tempDir.resolve("office").toString(), "local", java.util.Optional.empty());
        toolbox.setWorkspaceStore(store);

        OfficeWorkspaceStore.Scope ownerScope = new OfficeWorkspaceStore.Scope(
                "tenant-a", "emp-owner", "demoqa", "team-assistant", "s-owner", 2L);
        String ownerFileId = store.upload(ownerScope, "salary.csv", encodeUtf8("emp,pay\n1,5000")).id();
        Map<String, Object> ownerInput = Map.of(
                "sessionId", "s-owner",
                "officeEpoch", 2L,
                "officeFileIds", List.of(ownerFileId));

        PreparedSkills withReviewed = preparedReviewedSkills(tempDir);
        WorkflowExecutionIdentity ownerEmbed = WorkflowExecutionIdentity.fromEmbedSession(
                "tenant-a", 7L, "demoqa", "emp-owner");

        // 1. Non-EMBED_SESSION or untrusted identities must be rejected
        SupervisorSkillScriptToolbox.Session agentCallerSession = toolbox.open(
                withReviewed, REVIEWED_SCRIPTS, "agent/test", false, WorkflowExecutionIdentity.fromAgent("tenant-a", 7L, "demoqa", "emp-owner"), noopHost());
        assertThrows(IllegalStateException.class, () -> toolbox.bindOffice(
                agentCallerSession, ownerInput,
                WorkflowExecutionIdentity.fromAgent("tenant-a", 7L, "demoqa", "emp-owner"),
                "team-assistant", "run-agent-id"));
        assertThrows(IllegalStateException.class, () -> toolbox.bindOffice(
                agentCallerSession, ownerInput,
                WorkflowExecutionIdentity.untrustedDebug(),
                "team-assistant", "run-untrusted"));

        // 2. Cross-user, cross-tenant, and cross-session officeFileIds reads must fail closed
        WorkflowExecutionIdentity otherUser = WorkflowExecutionIdentity.fromEmbedSession(
                "tenant-a", 7L, "demoqa", "emp-attacker");
        SupervisorSkillScriptToolbox.Session attackerSession = toolbox.open(
                withReviewed, REVIEWED_SCRIPTS, "agent/test", false, otherUser, noopHost());
        assertThrows(IllegalArgumentException.class, () -> toolbox.bindOffice(
                attackerSession, ownerInput, otherUser, "team-assistant", "run-cross-user"));
        assertFalse(SupervisorSkillScriptToolbox.systemPrompt(attackerSession, name -> true).contains("salary.csv"));

        WorkflowExecutionIdentity otherTenant = WorkflowExecutionIdentity.fromEmbedSession(
                "tenant-other", 7L, "demoqa", "emp-owner");
        SupervisorSkillScriptToolbox.Session crossTenantSession = toolbox.open(
                withReviewed, REVIEWED_SCRIPTS, "agent/test", false, otherTenant, noopHost());
        assertThrows(IllegalArgumentException.class, () -> toolbox.bindOffice(
                crossTenantSession, ownerInput, otherTenant, "team-assistant", "run-cross-tenant"));

        SupervisorSkillScriptToolbox.Session crossSession = toolbox.open(
                withReviewed, REVIEWED_SCRIPTS, "agent/test", false, ownerEmbed, noopHost());
        assertThrows(IllegalArgumentException.class, () -> toolbox.bindOffice(
                crossSession,
                Map.of("sessionId", "s-other-session", "officeEpoch", 2L, "officeFileIds", List.of(ownerFileId)),
                ownerEmbed, "team-assistant", "run-cross-session"));

        // 3. Unapproved skill (scriptPolicy=DENY) opens null session and rejects Office binding
        RuntimeAgentSkillBindingSnapshot deniedBinding = RuntimeAgentSkillBindingSnapshot.builder()
                .skillId(1L).skillVersionId(10L)
                .publisher("corp").standardName("denied-skill").version("1.0.0")
                .sourceSha256("a".repeat(64)).contentTreeSha256("b".repeat(64))
                .hasScripts(true).scriptPolicy("DENY").enabled(true)
                .packageManifestJson(reviewedManifestJson())
                .build();
        PreparedSkills onlyDenied = new PreparedSkills(
                List.of(), List.of(deniedBinding), "", List.of(), Map.of("corp/denied-skill", tempDir));
        SupervisorSkillScriptToolbox.Session deniedSession = toolbox.open(onlyDenied, REVIEWED_SCRIPTS, "agent/test", false, ownerEmbed, noopHost());
        assertNull(deniedSession);
        assertThrows(IllegalStateException.class, () -> toolbox.bindOffice(
                deniedSession, ownerInput, ownerEmbed, "team-assistant", "run-denied-skill"));

        // 4. Agent sandbox config with readFiles=false rejects uploaded officeFileIds
        SupervisorSandboxConfig noReadConfig = SupervisorSandboxConfig.parse(
                objectMapper,
                "{\"sandbox\":{\"enabled\":true,\"readFiles\":false,\"writeFiles\":true,\"reuseFiles\":true}}");
        SupervisorSkillScriptToolbox.Session noReadSession = toolbox.open(
                withReviewed, noReadConfig, "agent/team-assistant", false, ownerEmbed, noopHost());
        assertNotNull(noReadSession);
        assertThrows(IllegalStateException.class, () -> toolbox.bindOffice(
                noReadSession, ownerInput, ownerEmbed, "team-assistant", "run-no-read"));
    }

    @Test
    void rejectsDisabledAndUnsupportedSandboxBackends(@TempDir Path tempDir) throws Exception {
        OfficeWorkspaceStore store = new OfficeWorkspaceStore(objectMapper, tempDir.resolve("office").toString(), "local", java.util.Optional.empty());
        OfficeWorkspaceStore.Scope scope = new OfficeWorkspaceStore.Scope(
                "tenant-a", "emp-1", "demoqa", "team-assistant", "s-unsupported", 1L);
        String fileId = store.upload(scope, "orders.csv", encodeUtf8("id\n1")).id();
        Map<String, Object> input = Map.of(
                "sessionId", "s-unsupported",
                "officeEpoch", 1L,
                "officeFileIds", List.of(fileId));

        PreparedSkills withReviewed = preparedReviewedSkills(tempDir);
        WorkflowExecutionIdentity trustedEmbed = WorkflowExecutionIdentity.fromEmbedSession(
                "tenant-a", 7L, "demoqa", "emp-1");
        SkillSandboxProperties props = openSandboxProps();

        // 1. Disabled backend
        SupervisorSkillScriptToolbox disabledToolbox = SandboxTestConsumer.toolbox(new DisabledSkillSandboxExecutor(), objectMapper, 10);
        disabledToolbox.setWorkspaceStore(store);
        SupervisorSkillScriptToolbox.Session disabledSession = disabledToolbox.open(
                withReviewed, REVIEWED_SCRIPTS, "agent/test", false, trustedEmbed, noopHost());
        assertNull(disabledSession);
        assertThrows(IllegalStateException.class, () -> disabledToolbox.bindOffice(
                disabledSession, input, trustedEmbed, "team-assistant", "run-disabled"));

        // 2. Ordinary available backend that is neither SIDECAR nor OPENSANDBOX
        SkillSandboxExecutor unsupportedBackend = new SkillSandboxExecutor() {
            @Override public String backendName() { return "LOCAL"; }
            @Override public boolean available() { return true; }
            @Override public ExecutionResult execute(ExecutionRequest request) {
                return new ExecutionResult(true, "LOCAL", request.runtime(), request.scriptPath(),
                        0, false, 1L, "{}", "", false, false, null, null);
            }
        };
        SupervisorSkillScriptToolbox unsupportedToolbox = SandboxTestConsumer.toolbox(unsupportedBackend, objectMapper, 10);
        unsupportedToolbox.setWorkspaceStore(store);
        SupervisorSkillScriptToolbox.Session unsupportedSession = unsupportedToolbox.open(
                withReviewed, REVIEWED_SCRIPTS, "agent/test", false, trustedEmbed, noopHost());
        assertNotNull(unsupportedSession);
        assertEquals("LOCAL", unsupportedSession.backendName());
        assertThrows(IllegalStateException.class, () -> unsupportedToolbox.bindOffice(
                unsupportedSession, input, trustedEmbed, "team-assistant", "run-local"));
    }

    private static SkillSandboxProperties openSandboxProps() {
        return new SkillSandboxProperties(
                "opensandbox", "http://127.0.0.1:18608", "", 5_000, 15_000, 65_536, 4,
                "python", "http://127.0.0.1:18080", "test-key", "python:3.12-slim", 120);
    }

    private String reviewedManifestJson() throws Exception {
        String scriptSha = SandboxHmacSigner.sha256Hex("print(1)".getBytes(StandardCharsets.UTF_8));
        return objectMapper.writeValueAsString(Map.of(
                "name", "order-audit",
                "files", List.of(Map.of("path", "scripts/check.py", "size", 8, "sha256", scriptSha))));
    }

    private PreparedSkills preparedReviewedSkills(Path skillDir) throws Exception {
        RuntimeAgentSkillBindingSnapshot reviewed = RuntimeAgentSkillBindingSnapshot.builder()
                .skillId(2L).skillVersionId(20L)
                .publisher("corp").standardName("order-audit").version("1.0.0")
                .sourceSha256("c".repeat(64)).contentTreeSha256("d".repeat(64))
                .hasScripts(true).scriptPolicy("SANDBOX_REVIEWED").enabled(true)
                .packageManifestJson(reviewedManifestJson())
                .build();
        return new PreparedSkills(
                List.of(), List.of(reviewed), "", List.of(), Map.of("corp/order-audit", skillDir));
    }

    private AgentScopeSupervisorRuntimeAdapter buildAdapter(
            RuntimeModelServiceClient modelClient,
            RuntimeAgentSkillRepositoryFactory skillRepositoryFactory) {
        SupervisorExecutionTraceService traceService = mock(SupervisorExecutionTraceService.class);
        SupervisorExecutionTraceService.TraceHandle handle =
                new SupervisorExecutionTraceService.TraceHandle("trace-osb-1", "span-osb-1", 1L, LocalDateTime.now(),
                new com.enterprise.ai.runtime.trace.RuntimeTraceRootService.Scope("demoqa", "tenant-a", "demoqa", "AGENTSCOPE"));
        when(traceService.begin(any(), any(), any(), any(), any())).thenReturn(handle);
        when(traceService.beginOrResume(any(), any(), any(), any(), any())).thenReturn(handle);
        when(traceService.resume(any())).thenReturn(handle);

        SupervisorToolPolicyService policy = new SupervisorToolPolicyService(
                mock(RuntimeGuardDecisionWriter.class), mock(SupervisorApprovalInteractionService.class), objectMapper);
        AgentScopeSupervisorRuntimeAdapter adapter = new AgentScopeSupervisorRuntimeAdapter(
                modelClient,
                null,
                null,
                new RuntimeWorkflowExecutionReader(
                        mock(RuntimeWorkflowDefinitionMapper.class),
                        mock(RuntimeWorkflowVersionMapper.class)),
                mock(RuntimeGraphSpecExecutor.class),
                mock(RuntimeWorkflowInteractionSessionService.class),
                RuntimeSessionMemoryService.transientOnly(),
                policy,
                traceService,
                objectMapper,
                null,
                skillRepositoryFactory,
            new SupervisorMiddlewarePipeline(objectMapper, null),
            new SupervisorWorkspaceToolbox(objectMapper));
        adapter.setBusinessMethodRiskGuard(mock(SupervisorBusinessMethodRiskGuard.class));
        return adapter;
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

    private static String encodeUtf8(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String decodeUtf8(String base64) {
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }

    private static ModelChatData text(String content) {
        return new ModelChatData(content, "test", "test", new ModelUsage(10, 5, 15),
                null, null, "stop");
    }

    @SafeVarargs
    private final ModelChatData calls(Map<String, Object>... calls) {
        return new ModelChatData(null, "test", "test", new ModelUsage(10, 5, 15),
                null, objectMapper.valueToTree(List.of(calls)), "tool_calls");
    }

    private Map<String, Object> call(String id, String name, Map<String, Object> args) throws Exception {
        return Map.of(
                "id", id,
                "type", "function",
                "function", Map.of("name", name, "arguments", objectMapper.writeValueAsString(args)));
    }

    private static RuntimeAgentConfigSnapshot config() {
        return RuntimeAgentConfigSnapshot.builder()
                .id(7L)
                .agentId("agent-1")
                .versionNo(1)
                .status("ACTIVE")
                .systemPrompt("你是企业文档与办公文件助手")
                .modelInstanceId("model-1")
                .maxPlanSteps(6)
                .maxWorkflowCalls(4)
                .maxReplans(1)
                .totalTimeoutMs(10_000)
                .workflowTimeoutMs(5_000)
                .pageBridgeTimeoutMs(2_000)
                .parallelReadOnly(true)
                .policyProfile("DEV_ALLOW_ALL")
                .toolCatalogMode("ALLOW_LIST")
                .configJson("{}")
                .build();
    }

    private static RuntimeAgentView agent() {
        return new RuntimeAgentView(
                "agent-1", 7L, "demoqa", "team-assistant", "班组助手", null,
                "PROJECT", null, true,
                7L, 7L, 1, "ACTIVE", "AGENTSCOPE", 1, null, null, null, null, null, null, null);
    }
}
