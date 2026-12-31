package com.enterprise.ai.runtime.supervisor;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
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
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.enterprise.ai.runtime.execution.RuntimeWorkflowInteractionSessionService;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.memory.RuntimeSessionMemoryService;
import com.enterprise.ai.runtime.runops.RuntimeGuardDecisionWriter;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.sandbox.OfficeFiles;
import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore;
import com.enterprise.ai.runtime.sandbox.RuntimeSandboxAdminService;
import com.enterprise.ai.runtime.sandbox.SandboxAdminConfigStore;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.Overview;
import com.enterprise.ai.runtime.sandbox.SandboxConsumerService;
import com.enterprise.ai.runtime.sandbox.SandboxHmacSigner;
import com.enterprise.ai.runtime.sandbox.SandboxTaskCoordinator;
import com.enterprise.ai.runtime.sandbox.SidecarHttpSkillSandboxExecutor;
import com.enterprise.ai.runtime.sandbox.SkillSandboxAdminProperties;
import com.enterprise.ai.runtime.sandbox.SkillSandboxAdminProperties.ConfiguredWorker;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor;
import com.enterprise.ai.runtime.sandbox.SkillSandboxProperties;
import com.enterprise.ai.runtime.sandbox.SkillSandboxWorkerRegistry;
import com.enterprise.ai.runtime.trace.RuntimeToolCallLogMapper;
import com.enterprise.ai.runtime.trace.RuntimeTraceEvidenceWriter;
import com.enterprise.ai.runtime.trace.RuntimeTraceRootService;
import com.enterprise.ai.runtime.trace.RuntimeTraceSpanEntity;
import com.enterprise.ai.runtime.trace.RuntimeTraceSpanMapper;
import com.enterprise.ai.runtime.trace.RuntimeTraceSpanTerminationService;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowExecutionQuery;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.tool.AgentTool;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SupervisorSandboxExecutionTest {

    private static final String DEFAULT_SECRET = "default-sandbox-secret-test-123456";
    private static final String OFFICE_SECRET = "office-sandbox-secret-test-654321";

    @TempDir
    Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ExecutorService serverExecutor;
    private HttpServer defaultServer;
    private HttpServer officeServer;

    private final AtomicInteger defaultSkillExecCount = new AtomicInteger();
    private final AtomicInteger defaultCodeExecCount = new AtomicInteger();
    private final AtomicInteger officeSkillExecCount = new AtomicInteger();
    private final AtomicInteger officeCodeExecCount = new AtomicInteger();
    private final AtomicReference<JsonNode> lastCodePayload = new AtomicReference<>();
    private final AtomicReference<JsonNode> lastSkillPayload = new AtomicReference<>();
    private final AtomicBoolean produceWorkspaceOutput = new AtomicBoolean(false);
    private final AtomicReference<String> nextOutputFileName = new AtomicReference<>("季度汇总.xlsx");
    private final AtomicReference<Runnable> onCodeExecuteHook = new AtomicReference<>();

    private Path skillRoot;
    private PreparedSkills preparedSkills;
    private PreparedSkills pandasPreparedSkills;
    private SandboxAdminConfigStore configStore;
    private SkillSandboxWorkerRegistry workerRegistry;
    private SandboxTaskCoordinator taskCoordinator;
    private SandboxConsumerService consumerService;
    private RuntimeSandboxAdminService adminService;
    private OfficeWorkspaceStore officeStore;
    private SupervisorSkillScriptToolbox toolbox;

    @BeforeAll
    static void initializeTraceLambdaMetadata() {
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                RuntimeTraceSpanEntity.class);
    }

    @BeforeEach
    void setUp() throws Exception {
        skillRoot = tempDir.resolve("skills");
        Files.createDirectories(skillRoot.resolve("scripts"));
        byte[] mdBytes = "---\nname: sales-skill\n---\n".getBytes(StandardCharsets.UTF_8);
        byte[] pyBytes = "print('skill-py')\n".getBytes(StandardCharsets.UTF_8);
        Files.write(skillRoot.resolve("SKILL.md"), mdBytes);
        Files.write(skillRoot.resolve("scripts/analyze.py"), pyBytes);

        List<Map<String, Object>> filesManifest = List.of(
                Map.of("path", "SKILL.md", "size", mdBytes.length, "sha256", SandboxHmacSigner.sha256Hex(mdBytes)),
                Map.of("path", "scripts/analyze.py", "size", pyBytes.length, "sha256", SandboxHmacSigner.sha256Hex(pyBytes)));

        String plainManifest = objectMapper.writeValueAsString(Map.of(
                "name", "sales-skill",
                "files", filesManifest));
        String pandasManifest = objectMapper.writeValueAsString(Map.of(
                "name", "pandas-report",
                "files", filesManifest,
                "sandbox", Map.of("required", List.of("pandas"))));

        RuntimeAgentSkillBindingSnapshot plainBinding = RuntimeAgentSkillBindingSnapshot.builder()
                .skillId(1L).skillVersionId(11L)
                .publisher("company").standardName("sales-skill").version("1.0.0")
                .sourceSha256("1".repeat(64)).contentTreeSha256("2".repeat(64))
                .hasScripts(true).scriptPolicy("SANDBOX_REVIEWED").enabled(true)
                .packageManifestJson(plainManifest)
                .build();

        RuntimeAgentSkillBindingSnapshot pandasBinding = RuntimeAgentSkillBindingSnapshot.builder()
                .skillId(2L).skillVersionId(22L)
                .publisher("reachai").standardName("pandas-report").version("1.2.0")
                .sourceSha256("3".repeat(64)).contentTreeSha256("4".repeat(64))
                .hasScripts(true).scriptPolicy("SANDBOX_REVIEWED").enabled(true)
                .packageManifestJson(pandasManifest)
                .build();

        preparedSkills = new PreparedSkills(
                List.of(), List.of(plainBinding), "", List.of(),
                Map.of("company/sales-skill", skillRoot));
        pandasPreparedSkills = new PreparedSkills(
                List.of(), List.of(pandasBinding), "", List.of(),
                Map.of("reachai/pandas-report", skillRoot));

        serverExecutor = Executors.newCachedThreadPool();
        defaultServer = createWorkerServer(false);
        officeServer = createWorkerServer(true);

        String defaultUrl = "http://127.0.0.1:" + defaultServer.getAddress().getPort();
        String officeUrl = "http://127.0.0.1:" + officeServer.getAddress().getPort();

        SkillSandboxProperties baseProps = new SkillSandboxProperties(
                "sidecar", defaultUrl, DEFAULT_SECRET,
                15_000, 60_000, 262_144, 6,
                "python,node", "", "", "python:3.12-slim", 120);

        SkillSandboxAdminProperties adminProps = new SkillSandboxAdminProperties();
        adminProps.setAdminDirectory(tempDir.resolve("admin-store").toString());
        adminProps.setOfficeStorage("local");
        adminProps.setWorkspaceRoot(tempDir.resolve("office-store").toString());
        Map<String, ConfiguredWorker> workers = new LinkedHashMap<>();
        var officeWorker = new ConfiguredWorker();
        officeWorker.setUrl(officeUrl);
        officeWorker.setSharedSecret(OFFICE_SECRET);
        officeWorker.setAllowedRuntimes("python,node");
        workers.put("office", officeWorker);
        adminProps.setWorkers(workers);

        SkillSandboxExecutor primaryExecutor = new SidecarHttpSkillSandboxExecutor(baseProps, objectMapper);
        configStore = new SandboxAdminConfigStore(baseProps, adminProps, objectMapper);
        workerRegistry = new SkillSandboxWorkerRegistry(baseProps, adminProps, primaryExecutor, objectMapper);
        taskCoordinator = new SandboxTaskCoordinator(configStore, workerRegistry);
        consumerService = new SandboxConsumerService(taskCoordinator);
        adminService = new RuntimeSandboxAdminService(baseProps, adminProps, configStore, workerRegistry, taskCoordinator);
        officeStore = new OfficeWorkspaceStore(objectMapper, tempDir.resolve("office-store").toString(), "local", java.util.Optional.empty());

        toolbox = new SupervisorSkillScriptToolbox(objectMapper, taskCoordinator, consumerService);
        toolbox.setWorkspaceStore(officeStore);
    }

    @AfterEach
    void tearDown() {
        if (defaultServer != null) defaultServer.stop(0);
        if (officeServer != null) officeServer.stop(0);
        if (serverExecutor != null) serverExecutor.shutdownNow();
    }

    @Test
    void adapterExposesDynamicCodeToolByLanguageGrantCallsConsumerServiceAndRecordsRedactedTrace() throws Exception {
        produceWorkspaceOutput.set(true);
        nextOutputFileName.set("季度汇总.csv");

        WorkflowExecutionIdentity employee = WorkflowExecutionIdentity.fromEmbedSession(
                "acme", 7L, "demoqa", "alice");
        var scope = new OfficeWorkspaceStore.Scope("acme", "alice", "demoqa", "team-assistant", "chat-01", 3L);
        String uploadedId = officeStore.upload(scope, "销售明细.csv",
                Base64.getEncoder().encodeToString("部门,金额\n研发,1200\n".getBytes(StandardCharsets.UTF_8))).id();

        String configJson = objectMapper.writeValueAsString(Map.of(
                "sandbox", Map.of(
                        "enabled", true,
                        "environmentId", "",
                        "python", true,
                        "javascript", false,
                        "readFiles", true,
                        "writeFiles", true,
                        "reuseFiles", true)));

        List<RuntimeTraceSpanEntity> insertedSpans = new CopyOnWriteArrayList<>();
        SupervisorExecutionTraceService traceService = buildCapturingTraceService(insertedSpans);

        List<JsonNode> capturedToolsPerRound = new CopyOnWriteArrayList<>();
        List<ModelChatData> scriptedResponses = List.of(
                // Round 1: unauthorized JS attempt must be rejected without calling sidecar
                calls(call("c-js", SupervisorSkillScriptToolbox.CODE_TOOL_NAME, Map.of(
                        "language", "javascript",
                        "code", "console.log('should-not-run')"))),
                // Round 2: shell attempt must be rejected without calling sidecar
                calls(call("c-sh", SupervisorSkillScriptToolbox.CODE_TOOL_NAME, Map.of(
                        "language", "shell",
                        "code", "id"))),
                // Round 3: authorized Python runs via SandboxConsumerService.executeCode with Office workspace
                calls(call("c-py", SupervisorSkillScriptToolbox.CODE_TOOL_NAME, Map.of(
                        "language", "python",
                        "code", "SECRET_PYTHON_SOURCE = 42\nprint('done')",
                        "stdin", "SECRET_STDIN_ROWS"))),
                calls(call("c-final", "begin_final_answer", Map.of())),
                text("已完成销售明细分析并生成季度汇总报表。"));

        AtomicInteger roundIdx = new AtomicInteger();
        RuntimeModelServiceClient modelClient = req -> {
            capturedToolsPerRound.add(objectMapper.valueToTree(req.getTools()));
            int idx = roundIdx.getAndIncrement();
            return new ModelChatResult(200, "success", scriptedResponses.get(idx));
        };

        AgentScopeSupervisorRuntimeAdapter adapter = buildAdapter(modelClient, traceService, null);
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("message", "分析销售明细并导出汇总文件");
        input.put("sessionId", "chat-01");
        input.put("agentId", "team-assistant");
        input.put("officeEpoch", 3L);
        input.put("officeFileIds", List.of(uploadedId));

        SupervisorRuntimeAdapter.SupervisorResult result = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), configWithJson(configJson), List.of(), input,
                        null, null, null, employee, List.of(), null, List.of(), List.of(),
                null, null, null, null));

        assertTrue(result.success(), result.answer());
        assertEquals("已完成销售明细分析并生成季度汇总报表。", result.answer());
        assertEquals(true, result.metadata().get("sandboxCodeExecutionEnabled"));
        assertEquals(false, result.metadata().get("skillScriptExecutionEnabled"));
        assertEquals(1, result.metadata().get("sandboxCodeCallCount"));

        // Verify visible tool list: execute_sandbox_code present with enum=["python"], no shell or skill tool
        JsonNode firstRoundTools = capturedToolsPerRound.get(0);
        List<String> toolNames = new ArrayList<>();
        JsonNode codeToolSchema = null;
        for (JsonNode toolNode : firstRoundTools) {
            String name = toolNode.path("function").path("name").asText();
            toolNames.add(name);
            if (SupervisorSkillScriptToolbox.CODE_TOOL_NAME.equals(name)) {
                codeToolSchema = toolNode.path("function").path("parameters");
            }
        }
        assertTrue(toolNames.contains(SupervisorSkillScriptToolbox.CODE_TOOL_NAME));
        assertFalse(toolNames.contains(SupervisorSkillScriptToolbox.TOOL_NAME));
        assertFalse(toolNames.stream().anyMatch(n -> n.toLowerCase().contains("shell")));
        assertNotNull(codeToolSchema);
        assertEquals(List.of("python"),
                objectMapper.convertValue(codeToolSchema.at("/properties/language/enum"), List.class));

        // Only the 1 authorized Python execution hit sidecar /v1/code/execute
        assertEquals(1, defaultCodeExecCount.get());
        JsonNode sidecarPayload = lastCodePayload.get();
        assertNotNull(sidecarPayload);
        // The dynamic endpoint accepts source, while Runtime owns attribution and the Worker chooses the path.
        assertFalse(sidecarPayload.has("skill"));
        assertFalse(sidecarPayload.has("scriptPath"));
        assertEquals("SECRET_PYTHON_SOURCE = 42\nprint('done')", sidecarPayload.path("code").asText());
        assertEquals("python", sidecarPayload.path("runtime").asText());
        assertEquals("销售明细.csv", sidecarPayload.at("/workspace/inputs/0/name").asText());
        assertFalse(sidecarPayload.has("files"));

        // Office artifact published into session workspace
        List<OfficeWorkspaceStore.Artifact> storedFiles = officeStore.list(scope);
        assertEquals(2, storedFiles.size());
        assertTrue(storedFiles.stream().anyMatch(a ->
                "季度汇总.csv".equals(a.name())
                        && "OUTPUT".equals(a.kind())
                        && "agent/team-assistant".equals(a.skill())));

        // Trace recorded SANDBOX_CODE span without persisting raw source code, stdin, or stdout
        RuntimeTraceSpanEntity codeSpan = insertedSpans.stream()
                .filter(s -> "SANDBOX_CODE".equals(s.getSpanType()))
                .findFirst()
                .orElseThrow();
        assertEquals("SUCCESS", codeSpan.getStatus());
        assertEquals(SupervisorSkillScriptToolbox.CODE_TOOL_NAME, codeSpan.getToolName());
        for (String text : List.of(codeSpan.getInputSummary(), codeSpan.getOutputSummary(), codeSpan.getMetadataJson())) {
            assertFalse(text.contains("SECRET_PYTHON_SOURCE"));
            assertFalse(text.contains("SECRET_STDIN_ROWS"));
            assertFalse(text.contains("SENSITIVE_CODE_STDOUT"));
        }
    }

    @Test
    void onlyExplicitlyEnabledSandboxExposesReviewedSkillsWithoutGrantingDynamicCode() throws Exception {
        WorkflowExecutionIdentity caller = WorkflowExecutionIdentity.fromEmbedSession("acme", 7L, "demoqa", "alice");

        // 1. Master switch disabled (sandbox.enabled = false): neither Skill scripts nor dynamic code open or run
        SupervisorSandboxConfig disabledCfg = SupervisorSandboxConfig.parse(objectMapper, objectMapper.writeValueAsString(
                Map.of("sandbox", Map.of(
                        "enabled", false,
                        "environmentId", "",
                        "python", true,
                        "javascript", true,
                        "readFiles", true,
                        "writeFiles", true,
                        "reuseFiles", true))));
        assertNull(toolbox.open(preparedSkills, disabledCfg, "agent/team-assistant", false, caller, noopHost()));
        assertThrows(IllegalStateException.class, () -> toolbox.bindOffice(
                null,
                Map.of("sessionId", "chat-disabled", "officeEpoch", 1L, "officeFileIds", List.of()),
                caller, "team-assistant", "run-disabled"));

        // Missing and non-boolean settings cannot grant execution.
        for (String json : List.of("{}", "{\"sandbox\":{\"enabled\":\"true\"}}")) {
            var missing = SupervisorSandboxConfig.parse(objectMapper, json);
            assertFalse(missing.allowsSkillExecution());
            assertNull(toolbox.open(preparedSkills, missing, "agent/team-assistant", false, caller, noopHost()));
        }
        var reviewedCfg = SupervisorSandboxConfig.parse(objectMapper, "{\"sandbox\":{\"enabled\":true}}");
        SupervisorSkillScriptToolbox.Session reviewedSession = toolbox.open(
                preparedSkills, reviewedCfg, "agent/team-assistant", false, caller, noopHost());
        assertNotNull(reviewedSession);
        assertEquals(List.of(SupervisorSkillScriptToolbox.TOOL_NAME),
                reviewedSession.tools().stream().map(AgentTool::getName).toList());
        assertFalse(reviewedSession.hasCodeTool());

        ToolResultBlock deniedDynamic = reviewedSession.invokeCode(Map.of(
                "language", "python",
                "code", "print(1)"));
        assertEquals(ToolResultState.ERROR, deniedDynamic.getState());
        assertEquals(0, defaultCodeExecCount.get());

        ToolResultBlock okReviewedSkill = reviewedSession.invoke(Map.of(
                "skill", "company/sales-skill",
                "scriptPath", "scripts/analyze.py"));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(okReviewedSkill));
        assertEquals("scripts/analyze.py", lastSkillPayload.get().path("scriptPath").asText());
        assertEquals("python", lastSkillPayload.get().path("runtime").asText());
        assertEquals(1, defaultSkillExecCount.get());
    }

    @Test
    void skillUsesSandboxConsumerVerifyForExplicitEnvironmentAndRequiredContractComponents() throws Exception {
        Overview saved = adminService.saveEnvironment("1", "测试管理员", objectMapper.valueToTree(Map.of(
                "revision", 1,
                "environment", Map.of(
                        "id", "",
                        "version", 1, "name", "办公数据分析环境",
                        "worker", "office",
                        "max", 2,
                        "timeout", 20,
                        "out", 128,
                        "lang", List.of("python", "node"),
                        "skills", List.of(),
                        "required", List.of("pandas")))));
        String officeEnvId = saved.environments().stream()
                .filter(e -> "office".equals(e.worker()))
                .findFirst().orElseThrow().id();

        WorkflowExecutionIdentity caller = WorkflowExecutionIdentity.fromEmbedSession("acme", 7L, "demoqa", "alice");

        // 1. Auto environment (""): SandboxConsumerService.verify matches shared "office" env satisfying required=["pandas"]
        SupervisorSandboxConfig autoCfg = SupervisorSandboxConfig.parse(objectMapper, objectMapper.writeValueAsString(
                Map.of("sandbox", Map.of(
                        "enabled", true, "environmentId", "",
                        "python", false, "javascript", false,
                        "readFiles", true, "writeFiles", true, "reuseFiles", true))));
        var autoSession = toolbox.open(pandasPreparedSkills, autoCfg, "agent/team-assistant", false, caller, noopHost());
        ToolResultBlock autoRes = autoSession.invoke(Map.of(
                "skill", "reachai/pandas-report",
                "scriptPath", "scripts/analyze.py"));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(autoRes));
        assertEquals(0, defaultSkillExecCount.get());
        assertEquals(1, officeSkillExecCount.get());

        // 2. Explicit "default" environment lacks pandas -> strictly fails without falling back to "office"
        SupervisorSandboxConfig explicitDefaultCfg = SupervisorSandboxConfig.parse(objectMapper, objectMapper.writeValueAsString(
                Map.of("sandbox", Map.of(
                        "enabled", true, "environmentId", "default",
                        "python", false, "javascript", false,
                        "readFiles", true, "writeFiles", true, "reuseFiles", true))));
        var explicitDefaultSession = toolbox.open(
                pandasPreparedSkills, explicitDefaultCfg, "agent/team-assistant", false, caller, noopHost());
        ToolResultBlock failedDefault = explicitDefaultSession.invoke(Map.of(
                "skill", "reachai/pandas-report",
                "scriptPath", "scripts/analyze.py"));
        assertEquals(ToolResultState.ERROR, failedDefault.getState());
        JsonNode failJson = parseToolJson(failedDefault);
        assertEquals("SANDBOX_REQUIRED_COMPONENT_MISSING", failJson.path("errorCode").asText());
        assertEquals(1, officeSkillExecCount.get());

        // 3. Explicit officeEnvId routes even a plain Skill without contract.required directly to "office"
        SupervisorSandboxConfig explicitOfficeCfg = SupervisorSandboxConfig.parse(objectMapper, objectMapper.writeValueAsString(
                Map.of("sandbox", Map.of(
                        "enabled", true, "environmentId", officeEnvId,
                        "python", true, "javascript", false,
                        "readFiles", true, "writeFiles", true, "reuseFiles", true))));
        var explicitOfficeSession = toolbox.open(
                preparedSkills, explicitOfficeCfg, "agent/team-assistant", false, caller, noopHost());
        ToolResultBlock explicitSkillRes = explicitOfficeSession.invoke(Map.of(
                "skill", "company/sales-skill",
                "scriptPath", "scripts/analyze.py"));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(explicitSkillRes));
        assertEquals(2, officeSkillExecCount.get());

        ToolResultBlock explicitCodeRes = explicitOfficeSession.invokeCode(Map.of(
                "language", "python",
                "code", "print('on-office-env')"));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(explicitCodeRes));
        assertEquals(1, officeCodeExecCount.get());
        assertEquals(0, defaultCodeExecCount.get());
    }

    @Test
    void enforcesReadWriteAndReuseFilePermissionsAcrossTurnsOnSharedOfficeWorkspace() throws Exception {
        WorkflowExecutionIdentity caller = WorkflowExecutionIdentity.fromEmbedSession("acme", 7L, "demoqa", "alice");
        var scope = new OfficeWorkspaceStore.Scope("acme", "alice", "demoqa", "team-assistant", "chat-files", 1L);
        String uploadedId = officeStore.upload(scope, "原始订单.csv",
                Base64.getEncoder().encodeToString("id,total\n1,100\n".getBytes(StandardCharsets.UTF_8))).id();

        // 1. readFiles=false rejects selecting user-uploaded file
        SupervisorSandboxConfig noReadCfg = sandboxCfg(true, "", true, false, false, true, false);
        var noReadSession = toolbox.open(null, noReadCfg, "agent/team-assistant", false, caller, noopHost());
        assertThrows(IllegalStateException.class, () -> toolbox.bindOffice(
                noReadSession,
                Map.of("sessionId", "chat-files", "officeEpoch", 1L, "officeFileIds", List.of(uploadedId)),
                caller, "team-assistant", "run-1"));

        // 2. readFiles=true, writeFiles=false allows reading input for stdout analysis, but blocks producing output files
        SupervisorSandboxConfig readOnlyCfg = sandboxCfg(true, "", true, false, true, false, false);
        var readOnlySession = toolbox.open(null, readOnlyCfg, "agent/team-assistant", false, caller, noopHost());
        toolbox.bindOffice(
                readOnlySession,
                Map.of("sessionId", "chat-files", "officeEpoch", 1L, "officeFileIds", List.of(uploadedId)),
                caller, "team-assistant", "run-2");

        produceWorkspaceOutput.set(false);
        ToolResultBlock stdoutOnly = readOnlySession.invokeCode(Map.of(
                "language", "python",
                "code", "print('count=1')"));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(stdoutOnly));

        produceWorkspaceOutput.set(true);
        nextOutputFileName.set("违规导出.csv");
        ToolResultBlock writeBlocked = readOnlySession.invokeCode(Map.of(
                "language", "python",
                "code", "open('违规导出.csv', 'w').write('x')"));
        assertEquals(ToolResultState.ERROR, writeBlocked.getState());
        assertEquals("SANDBOX_WRITE_FILES_DISABLED", parseToolJson(writeBlocked).path("errorCode").asText());
        assertEquals(1, officeStore.list(scope).size(), "No OUTPUT artifact may be persisted when writeFiles=false");

        // 3. writeFiles=true generates OUTPUT artifact v1; next turn checks reuseFiles=false vs reuseFiles=true
        produceWorkspaceOutput.set(true);
        nextOutputFileName.set("复盘报告.txt");
        SupervisorSandboxConfig writeNoReuseCfg = sandboxCfg(true, "", true, false, false, true, false);
        var turn1Session = toolbox.open(null, writeNoReuseCfg, "agent/team-assistant", false, caller, noopHost());
        toolbox.bindOffice(
                turn1Session,
                Map.of("sessionId", "chat-files", "officeEpoch", 1L, "officeFileIds", List.of()),
                caller, "team-assistant", "run-3");
        ToolResultBlock turn1Out = turn1Session.invokeCode(Map.of(
                "language", "python",
                "code", "print('write v1')"));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(turn1Out));
        JsonNode turn1Json = parseToolJson(turn1Out);
        String generatedId = turn1Json.at("/artifacts/0/id").asText();
        assertEquals("复盘报告.txt", turn1Json.at("/artifacts/0/name").asText());
        assertEquals(1, turn1Json.at("/artifacts/0/version").asInt());

        // Turn 2 with reuseFiles=false rejects selecting generated OUTPUT artifact
        var turn2DeniedSession = toolbox.open(null, writeNoReuseCfg, "agent/team-assistant", false, caller, noopHost());
        assertThrows(IllegalStateException.class, () -> toolbox.bindOffice(
                turn2DeniedSession,
                Map.of("sessionId", "chat-files", "officeEpoch", 1L, "officeFileIds", List.of(generatedId)),
                caller, "team-assistant", "run-4"));

        // Turn 2 with reuseFiles=true allows reading generated OUTPUT artifact and publishing v2
        SupervisorSandboxConfig writeAndReuseCfg = sandboxCfg(true, "", true, false, false, true, true);
        var turn2AllowedSession = toolbox.open(null, writeAndReuseCfg, "agent/team-assistant", false, caller, noopHost());
        toolbox.bindOffice(
                turn2AllowedSession,
                Map.of("sessionId", "chat-files", "officeEpoch", 1L, "officeFileIds", List.of(generatedId)),
                caller, "team-assistant", "run-5");
        ToolResultBlock turn2Out = turn2AllowedSession.invokeCode(Map.of(
                "language", "python",
                "code", "print('write v2')"));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(turn2Out));
        assertEquals(2, parseToolJson(turn2Out).at("/artifacts/0/version").asInt());
    }

    @Test
    void sharesSingleTurnCallQuotaBetweenSkillScriptsAndDynamicCodeAndPropagatesCancellation() throws Exception {
        produceWorkspaceOutput.set(false);
        adminService.updatePolicy("1", "测试管理员", objectMapper.valueToTree(Map.of(
                "revision", 1,
                "policy", Map.of("limit", 2, "queue", true, "wait", 5, "calls", 2))));

        WorkflowExecutionIdentity caller = WorkflowExecutionIdentity.fromEmbedSession("acme", 7L, "demoqa", "alice");
        SupervisorSandboxConfig bothCfg = sandboxCfg(true, "", true, true, true, true, true);
        var sharedSession = toolbox.open(preparedSkills, bothCfg, "agent/team-assistant", false, caller, noopHost());
        assertNotNull(sharedSession);
        assertEquals(List.of(SupervisorSkillScriptToolbox.TOOL_NAME, SupervisorSkillScriptToolbox.CODE_TOOL_NAME),
                sharedSession.tools().stream().map(AgentTool::getName).toList());

        // Call 1: Skill script consumes 1 of 2 shared calls
        for (String invalid : List.of("js", "py", "node", "nodejs")) {
            assertEquals(ToolResultState.ERROR,
                    sharedSession.invokeCode(Map.of("language", invalid, "code", "1")).getState());
        }
        assertEquals(ToolResultState.ERROR,
                sharedSession.invokeCode(Map.of("runtime", "python", "code", "1")).getState());
        assertEquals(0, defaultCodeExecCount.get());
        ToolResultBlock call1 = sharedSession.invoke(Map.of(
                "skill", "company/sales-skill",
                "scriptPath", "scripts/analyze.py"));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(call1));

        // Call 2: JavaScript dynamic code consumes 2 of 2 shared calls
        ToolResultBlock call2 = sharedSession.invokeCode(Map.of(
                "language", "javascript",
                "code", "console.log('js-ok')"));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(call2));
        assertEquals("node", parseToolJson(call2).path("runtime").asText());

        // Call 3: Both dynamic code and Skill script are rejected by shared quota (calls=2)
        ToolResultBlock call3Code = sharedSession.invokeCode(Map.of(
                "language", "python",
                "code", "print('over-quota')"));
        assertEquals(ToolResultState.ERROR, call3Code.getState());
        ToolResultBlock call3Skill = sharedSession.invoke(Map.of(
                "skill", "company/sales-skill",
                "scriptPath", "scripts/analyze.py"));
        assertEquals(ToolResultState.ERROR, call3Skill.getState());
        assertEquals(1, defaultSkillExecCount.get());
        assertEquals(1, defaultCodeExecCount.get());

        // Cancellation during sandbox execution aborts run cleanly without publishing artifacts
        produceWorkspaceOutput.set(true);
        nextOutputFileName.set("取消不应保存.txt");
        RuntimeAgentExecutionCancellation cancellation = new RuntimeAgentExecutionCancellation();
        onCodeExecuteHook.set(cancellation::cancel);

        var scope = new OfficeWorkspaceStore.Scope("acme", "alice", "demoqa", "team-assistant", "chat-cancel", 1L);
        String cancelConfigJson = objectMapper.writeValueAsString(Map.of(
                "sandbox", Map.of(
                        "enabled", true, "environmentId", "",
                        "python", true, "javascript", false,
                        "readFiles", true, "writeFiles", true, "reuseFiles", true)));

        var cancelledCall = calls(call("c-cancel", SupervisorSkillScriptToolbox.CODE_TOOL_NAME, Map.of(
                        "language", "python",
                        "code", "print('cancelling')")));
        RuntimeModelServiceClient cancelModel = req -> new ModelChatResult(200, "success", cancelledCall);
        AgentScopeSupervisorRuntimeAdapter adapter = buildAdapter(
                cancelModel, buildCapturingTraceService(new CopyOnWriteArrayList<>()), null);

        Map<String, Object> cancelInput = new LinkedHashMap<>();
        cancelInput.put("message", "生成文件但中途取消");
        cancelInput.put("sessionId", "chat-cancel");
        cancelInput.put("agentId", "team-assistant");
        cancelInput.put("officeEpoch", 1L);
        cancelInput.put("officeFileIds", List.of());

        SupervisorRuntimeAdapter.SupervisorResult cancelledResult = adapter.execute(
                new SupervisorRuntimeAdapter.SupervisorRequest(
                        agent(), configWithJson(cancelConfigJson), List.of(), cancelInput,
                        null, null, cancellation, caller, List.of(), null, List.of(), List.of(),
                null, null, null, null));
        assertFalse(cancelledResult.success());
        assertEquals("SUPERVISOR_CANCELLED", cancelledResult.code());
        assertTrue(officeStore.list(scope).isEmpty(), "Cancelled turn must not publish Office artifacts");
        assertEquals(0, taskCoordinator.activeCountForEnvironment("default"));
    }

    private SupervisorSandboxConfig sandboxCfg(boolean enabled, String envId, boolean py, boolean js,
                                               boolean read, boolean write, boolean reuse) throws Exception {
        return SupervisorSandboxConfig.parse(objectMapper, objectMapper.writeValueAsString(Map.of(
                "sandbox", Map.of(
                        "enabled", enabled,
                        "environmentId", envId,
                        "python", py,
                        "javascript", js,
                        "readFiles", read,
                        "writeFiles", write,
                        "reuseFiles", reuse))));
    }

    private AgentScopeSupervisorRuntimeAdapter buildAdapter(
            RuntimeModelServiceClient modelClient,
            SupervisorExecutionTraceService traceService,
            RuntimeAgentSkillRepositoryFactory skillRepoFactory) {
        SupervisorToolPolicyService policy = new SupervisorToolPolicyService(
                mock(RuntimeGuardDecisionWriter.class),
                mock(SupervisorApprovalInteractionService.class),
                objectMapper);
        AgentScopeSupervisorRuntimeAdapter adapter = new AgentScopeSupervisorRuntimeAdapter(
                modelClient,
                null,
                null,
                mock(RuntimeWorkflowExecutionQuery.class),
                mock(RuntimeGraphSpecExecutor.class),
                mock(RuntimeWorkflowInteractionSessionService.class),
                RuntimeSessionMemoryService.transientOnly(),
                policy,
                traceService,
                objectMapper,
                null,
                skillRepoFactory,
            new SupervisorMiddlewarePipeline(objectMapper, null),
            new SupervisorWorkspaceToolbox(objectMapper));
        adapter.setBusinessMethodRiskGuard(mock(SupervisorBusinessMethodRiskGuard.class));
        adapter.setSkillScriptToolbox(toolbox);
        return adapter;
    }

    private SupervisorExecutionTraceService buildCapturingTraceService(List<RuntimeTraceSpanEntity> spans) {
        RuntimeTraceSpanMapper spanMapper = mock(RuntimeTraceSpanMapper.class);
        doAnswer(invocation -> {
            RuntimeTraceSpanEntity entity = invocation.getArgument(0);
            if (entity.getId() == null) entity.setId((long) (spans.size() + 1));
            spans.add(entity);
            return 1;
        }).when(spanMapper).insert(any(RuntimeTraceSpanEntity.class));
        RuntimeTraceSpanEntity root = new RuntimeTraceSpanEntity();
        root.setId(1L);
        root.setTraceId("trace-sandbox-test");
        root.setSpanId("root-span");
        root.setSpanType("SUPERVISOR");
        root.setMetadataJson("{}");
        when(spanMapper.selectByIdForUpdate(any())).thenReturn(root);
        when(spanMapper.update(any(), any())).thenReturn(1);
        return new SupervisorExecutionTraceService(
                new RuntimeTraceEvidenceWriter(spanMapper, mock(RuntimeToolCallLogMapper.class)),
                mock(RuntimeRunLifecycleService.class),
                objectMapper,
                new RuntimeTraceRootService(spanMapper, objectMapper),
                new RuntimeTraceSpanTerminationService(spanMapper));
    }

    private RuntimeAgentView agent() {
        return new RuntimeAgentView(
                "agent-1", 7L, "demoqa", "team-assistant", "班组助手", "企业数据分析助手",
                "PROJECT", null, true,
                7L, 7L, 1, "ACTIVE", "AGENTSCOPE", 0, null, null, null, null, null, null, null);
    }

    private RuntimeAgentConfigSnapshot configWithJson(String configJson) {
        return RuntimeAgentConfigSnapshot.builder()
                .id(7L)
                .agentId("agent-1")
                .versionNo(1)
                .systemPrompt("你是企业办公与数据分析助手")
                .modelInstanceId("model-1")
                .maxPlanSteps(6)
                .maxWorkflowCalls(4)
                .maxReplans(1)
                .totalTimeoutMs(10_000)
                .workflowTimeoutMs(5_000)
                .pageBridgeTimeoutMs(2_000)
                .parallelReadOnly(false)
                .policyProfile("DEV_ALLOW_ALL")
                .toolCatalogMode("ALLOW_LIST")
                .configJson(configJson)
                .build();
    }

    @SafeVarargs
    private final ModelChatData calls(Map<String, Object>... toolCalls) {
        return new ModelChatData(null, "test", "test", new ModelUsage(1, 1, 2),
                null, objectMapper.valueToTree(List.of(toolCalls)), "tool_calls");
    }

    private Map<String, Object> call(String id, String name, Map<String, Object> args) throws Exception {
        return Map.of(
                "id", id,
                "type", "function",
                "function", Map.of("name", name, "arguments", objectMapper.writeValueAsString(args)));
    }

    private ModelChatData text(String content) {
        return new ModelChatData(content, "test", "test", new ModelUsage(1, 1, 2),
                null, null, "stop");
    }

    private JsonNode parseToolJson(ToolResultBlock block) throws Exception {
        String raw = ((TextBlock) block.getOutput().get(0)).getText();
        int brace = raw.indexOf('{');
        assertTrue(brace >= 0, "Expected JSON object in ToolResultBlock, got: " + raw);
        return objectMapper.readTree(raw.substring(brace));
    }

    @Test
    void missingSignedInspectionCannotFallBackToAnUnsignedWorkerHealthCheck() {
        officeServer.removeContext("/v1/admin/inspect");
        AtomicInteger publicProbes = new AtomicInteger();
        officeServer.createContext("/healthz", exchange -> {
            publicProbes.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        var result = workerRegistry.inspect("office", true);
        assertEquals("DOWN", result.view().status());
        assertTrue(result.view().message().contains("404"));
        assertEquals(0, publicProbes.get());
    }

    private HttpServer createWorkerServer(boolean officeWorker) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(serverExecutor);
        server.createContext("/v1/admin/inspect", exchange -> {
            exchange.getRequestBody().readAllBytes();
            List<Map<String, Object>> components = new ArrayList<>();
            components.add(Map.of("id", "python", "kind", "language", "name", "Python", "available", true));
            components.add(Map.of("id", "node", "kind", "language", "name", "Node.js", "available", true));
            components.add(Map.of("id", "pandas", "kind", "python", "name", "pandas", "available", officeWorker));
            respondJson(exchange, 200, Map.of(
                    "status", "UP",
                    "dynamicCode", true,
                    "maxConcurrency", 4,
                    "allowedRuntimes", List.of("python", "node"),
                    "components", components));
        });
        server.createContext("/v1/skills/execute", exchange -> {
            JsonNode body = objectMapper.readTree(exchange.getRequestBody());
            lastSkillPayload.set(body);
            if (officeWorker) officeSkillExecCount.incrementAndGet();
            else defaultSkillExecCount.incrementAndGet();
            respondJson(exchange, 200, buildWorkerExecResponse(body, "SENSITIVE_SKILL_STDOUT"));
        });
        server.createContext("/v1/code/execute", exchange -> {
            JsonNode body = objectMapper.readTree(exchange.getRequestBody());
            lastCodePayload.set(body);
            if (officeWorker) officeCodeExecCount.incrementAndGet();
            else defaultCodeExecCount.incrementAndGet();
            Runnable hook = onCodeExecuteHook.getAndSet(null);
            if (hook != null) {
                hook.run();
            }
            respondJson(exchange, 200, buildWorkerExecResponse(body, "SENSITIVE_CODE_STDOUT"));
        });
        server.start();
        return server;
    }

    private Map<String, Object> buildWorkerExecResponse(JsonNode requestBody, String stdoutText) {
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("ok", true);
        resp.put("exitCode", 0);
        resp.put("timedOut", false);
        resp.put("durationMs", 12);
        resp.put("stdout", stdoutText);
        resp.put("stderr", "");
        if (requestBody.has("workspace") && !requestBody.get("workspace").isNull()) {
            List<SkillSandboxExecutor.WorkspaceFile> outputs = produceWorkspaceOutput.get()
                    ? List.of(OfficeFiles.upload(
                            nextOutputFileName.get(),
                            Base64.getEncoder().encodeToString("汇总,1200\n".getBytes(StandardCharsets.UTF_8))))
                    : List.of();
            resp.put("workspace", Map.of("outputs", outputs, "work", List.of()));
        }
        return resp;
    }

    private void respondJson(HttpExchange exchange, int status, Object payload) throws IOException {
        byte[] bytes = objectMapper.writeValueAsBytes(payload);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static SupervisorSkillScriptToolbox.Host noopHost() {
        return new SupervisorSkillScriptToolbox.Host() {
            @Override public String blockedReason() { return null; }
            @Override public void throwIfCancelled() { }
            @Override public void phase(String stepId, String state, String title, String detail) { }
            @Override public void trace(RuntimeAgentSkillBindingSnapshot binding, String scriptPath, int argCount,
                                        SkillSandboxExecutor.ExecutionResult result, long elapsedMs) { }
        };
    }
}
