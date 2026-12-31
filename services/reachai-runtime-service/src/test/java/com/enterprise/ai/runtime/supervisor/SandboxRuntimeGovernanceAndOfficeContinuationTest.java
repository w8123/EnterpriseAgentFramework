package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentSkillBindingSnapshot;
import com.enterprise.ai.runtime.agent.RuntimeAgentSkillRepositoryFactory.PreparedSkills;
import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.enterprise.ai.runtime.sandbox.OfficeFiles;
import com.enterprise.ai.runtime.sandbox.OfficeWorkspaceStore;
import com.enterprise.ai.runtime.sandbox.RuntimeSandboxAdminService;
import com.enterprise.ai.runtime.sandbox.SandboxAdminConfigStore;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.Overview;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.TaskStatusView;
import com.enterprise.ai.runtime.sandbox.SandboxHmacSigner;
import com.enterprise.ai.runtime.sandbox.SandboxTaskCoordinator;
import com.enterprise.ai.runtime.sandbox.SidecarHttpSkillSandboxExecutor;
import com.enterprise.ai.runtime.sandbox.SkillSandboxAdminProperties;
import com.enterprise.ai.runtime.sandbox.SkillSandboxAdminProperties.ConfiguredWorker;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor;
import com.enterprise.ai.runtime.sandbox.SkillSandboxExecutor.ExecutionResult;
import com.enterprise.ai.runtime.sandbox.SkillSandboxProperties;
import com.enterprise.ai.runtime.sandbox.SkillSandboxWorkerRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SandboxRuntimeGovernanceAndOfficeContinuationTest {
    private static final SupervisorSandboxConfig REVIEWED_SCRIPTS =
            new SupervisorSandboxConfig(true, "", false, false, false, true, true, true);

    private static final String DEFAULT_SECRET = "default-worker-secret-test-123456";
    private static final String OFFICE_SECRET = "office-worker-secret-test-654321";

    @TempDir
    Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private ExecutorService serverExecutor;
    private HttpServer defaultServer;
    private HttpServer officeServer;

    private final AtomicInteger defaultExecCount = new AtomicInteger();
    private final AtomicInteger officeExecCount = new AtomicInteger();
    private final AtomicReference<JsonNode> lastDefaultExecPayload = new AtomicReference<>();
    private final AtomicReference<JsonNode> lastOfficeExecPayload = new AtomicReference<>();
    private volatile int defaultWorkerCapacity = 4;
    private final AtomicReference<CountDownLatch> defaultHoldEntered = new AtomicReference<>();
    private final AtomicReference<CountDownLatch> defaultHoldRelease = new AtomicReference<>();
    private final AtomicBoolean libreOfficeAvailable = new AtomicBoolean(true);

    private Path skillRoot;
    private PreparedSkills preparedSkills;
    private SandboxAdminConfigStore configStore;
    private SkillSandboxWorkerRegistry workerRegistry;
    private SandboxTaskCoordinator taskCoordinator;
    private RuntimeSandboxAdminService adminService;
    private OfficeWorkspaceStore officeStore;
    private SupervisorSkillScriptToolbox toolbox;

    @BeforeEach
    void setUp() throws Exception {
        skillRoot = tempDir.resolve("skills");
        Files.createDirectories(skillRoot.resolve("scripts"));
        byte[] mdBytes = "---\nname: test\n---\n".getBytes(StandardCharsets.UTF_8);
        byte[] pyBytes = "print('ok')\n".getBytes(StandardCharsets.UTF_8);
        byte[] jsBytes = "console.log('ok')\n".getBytes(StandardCharsets.UTF_8);
        Files.write(skillRoot.resolve("SKILL.md"), mdBytes);
        Files.write(skillRoot.resolve("scripts/run.py"), pyBytes);
        Files.write(skillRoot.resolve("scripts/run.js"), jsBytes);

        String manifestJson = objectMapper.writeValueAsString(Map.of(
                "name", "demo",
                "files", List.of(
                        Map.of("path", "SKILL.md", "size", mdBytes.length, "sha256", SandboxHmacSigner.sha256Hex(mdBytes)),
                        Map.of("path", "scripts/run.py", "size", pyBytes.length, "sha256", SandboxHmacSigner.sha256Hex(pyBytes)),
                        Map.of("path", "scripts/run.js", "size", jsBytes.length, "sha256", SandboxHmacSigner.sha256Hex(jsBytes)))));

        RuntimeAgentSkillBindingSnapshot auditBinding = RuntimeAgentSkillBindingSnapshot.builder()
                .skillId(1L).skillVersionId(11L)
                .publisher("company").standardName("order-audit").version("1.0.0")
                .sourceSha256("1".repeat(64)).contentTreeSha256("2".repeat(64))
                .hasScripts(true).scriptPolicy("SANDBOX_REVIEWED").enabled(true)
                .packageManifestJson(manifestJson)
                .build();

        RuntimeAgentSkillBindingSnapshot officeBinding = RuntimeAgentSkillBindingSnapshot.builder()
                .skillId(2L).skillVersionId(22L)
                .publisher("reachai").standardName("office-summary").version("2.0.0")
                .sourceSha256("3".repeat(64)).contentTreeSha256("4".repeat(64))
                .hasScripts(true).scriptPolicy("SANDBOX_REVIEWED").enabled(true)
                .packageManifestJson(manifestJson)
                .build();

        preparedSkills = new PreparedSkills(
                List.of(),
                List.of(auditBinding, officeBinding),
                "",
                List.of(),
                Map.of(
                        "company/order-audit", skillRoot,
                        "reachai/office-summary", skillRoot));

        serverExecutor = Executors.newCachedThreadPool();
        defaultServer = createDefaultWorkerServer();
        officeServer = createOfficeWorkerServer();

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
        officeWorker.setAllowedRuntimes("python");
        workers.put("office", officeWorker);
        adminProps.setWorkers(workers);

        SkillSandboxExecutor primaryExecutor = new SidecarHttpSkillSandboxExecutor(baseProps, objectMapper);
        configStore = new SandboxAdminConfigStore(baseProps, adminProps, objectMapper);
        workerRegistry = new SkillSandboxWorkerRegistry(baseProps, adminProps, primaryExecutor, objectMapper);
        taskCoordinator = new SandboxTaskCoordinator(configStore, workerRegistry);
        adminService = new RuntimeSandboxAdminService(baseProps, adminProps, configStore, workerRegistry, taskCoordinator);
        officeStore = new OfficeWorkspaceStore(objectMapper, tempDir.resolve("office-store").toString(), "local", java.util.Optional.empty());
        toolbox = new SupervisorSkillScriptToolbox(objectMapper, taskCoordinator, new com.enterprise.ai.runtime.sandbox.SandboxConsumerService(taskCoordinator));
        toolbox.setWorkspaceStore(officeStore);
    }

    @AfterEach
    void tearDown() {
        CountDownLatch release = defaultHoldRelease.get();
        if (release != null) {
            release.countDown();
        }
        if (defaultServer != null) {
            defaultServer.stop(0);
        }
        if (officeServer != null) {
            officeServer.stop(0);
        }
        if (serverExecutor != null) {
            serverExecutor.shutdownNow();
        }
    }

    @Test
    void routesSkillsToDedicatedWorkerAppliesTimeoutOutputCallsAndPreservesMultiStepOfficeContinuation()
            throws Exception {
        // Configure policy calls=2 and bind reachai/office-summary to "office" worker (timeout=40s, out=128KB, lang=[python])
        Overview rev2 = adminService.updatePolicy("1", "测试管理员", objectMapper.valueToTree(Map.of(
                "revision", 1,
                "policy", Map.of("limit", 2, "queue", true, "wait", 5, "calls", 2))));
        Overview rev3 = adminService.saveEnvironment("1", "测试管理员", objectMapper.valueToTree(Map.of(
                "revision", rev2.revision(),
                "environment", Map.of(
                        "id", "",
                        "version", 1, "name", "办公环境",
                        "worker", "office",
                        "max", 3,
                        "timeout", 40,
                        "out", 128,
                        "lang", List.of("python"),
                        "skills", List.of("reachai/office-summary"),
                        "required", List.of("openpyxl", "libreoffice")))));
        String officeEnvId = rev3.environments().get(1).id();

        // 1. Unbound skill company/order-audit routes to "default" worker with default timeout=15000, out=262144
        WorkflowExecutionIdentity alice = WorkflowExecutionIdentity.fromEmbedSession("acme", 1L, "erp", "alice");
        var auditSession = toolbox.open(preparedSkills, REVIEWED_SCRIPTS, "agent/test", false, alice, noopHost());
        assertNotNull(auditSession);
        assertEquals(2, auditSession.maxCalls());

        ToolResultBlock auditRes = auditSession.invoke(Map.of(
                "skill", "company/order-audit",
                "scriptPath", "scripts/run.js",
                "stdin", "TOP_SECRET_STDIN_PAYLOAD",
                "args", List.of("SENSITIVE_ARG_VALUE")));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(auditRes));
        assertEquals(1, defaultExecCount.get());
        assertEquals(0, officeExecCount.get());
        assertEquals(15_000, lastDefaultExecPayload.get().path("timeoutMs").asInt());
        assertEquals(262_144, lastDefaultExecPayload.get().path("maxOutputBytes").asInt());

        // 2. Office worker only allows python; node call on reachai/office-summary is rejected before running
        ToolResultBlock deniedNodeOnOffice = auditSession.invoke(Map.of(
                "skill", "reachai/office-summary",
                "scriptPath", "scripts/run.js"));
        assertEquals(ToolResultState.ERROR, deniedNodeOnOffice.getState());
        assertEquals(0, officeExecCount.get());

        // 3. Multi-step Office file continuation on custom "office" worker environment
        var scope = new OfficeWorkspaceStore.Scope("acme", "alice", "erp", "assistant-1", "chat-1", 1L);
        String uploadedId = officeStore.upload(scope, "orders.csv",
                Base64.getEncoder().encodeToString("id,amount\n1,500\n".getBytes(StandardCharsets.UTF_8))).id();

        var officeSession = toolbox.open(preparedSkills, REVIEWED_SCRIPTS, "agent/test", false, alice, noopHost());
        toolbox.bindOffice(officeSession,
                Map.of("sessionId", "chat-1", "officeEpoch", 1L, "officeFileIds", List.of(uploadedId)),
                alice, "assistant-1", "run-office-1");

        // Step 1: generates summary.txt v1 + work/step.json
        ToolResultBlock step1 = officeSession.invoke(Map.of(
                "skill", "reachai/office-summary",
                "scriptPath", "scripts/run.py",
                "args", List.of("step1")));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(step1));
        assertEquals(1, officeExecCount.get());
        assertEquals(40_000, lastOfficeExecPayload.get().path("timeoutMs").asInt());
        assertEquals(128 * 1024, lastOfficeExecPayload.get().path("maxOutputBytes").asInt());
        JsonNode step1Json = objectMapper.readTree(((TextBlock) step1.getOutput().get(0)).getText());
        assertEquals("summary.txt", step1Json.at("/artifacts/0/name").asText());
        assertEquals(1, step1Json.at("/artifacts/0/version").asInt());

        // Step 2: receives orders.csv + summary.txt in inputs and step.json in work, produces summary.txt v2
        ToolResultBlock step2 = officeSession.invoke(Map.of(
                "skill", "reachai/office-summary",
                "scriptPath", "scripts/run.py",
                "args", List.of("step2")));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(step2));
        assertEquals(2, officeExecCount.get());
        JsonNode step2Json = objectMapper.readTree(((TextBlock) step2.getOutput().get(0)).getText());
        assertEquals("summary.txt", step2Json.at("/artifacts/0/name").asText());
        assertEquals(2, step2Json.at("/artifacts/0/version").asInt());

        // Step 3 in same turn exceeds policy.calls=2
        ToolResultBlock step3Exceeded = officeSession.invoke(Map.of(
                "skill", "reachai/office-summary",
                "scriptPath", "scripts/run.py"));
        assertEquals(ToolResultState.ERROR, step3Exceeded.getState());
        assertEquals(2, officeExecCount.get());

        // 4. Required component missing blocks execution with SANDBOX_REQUIRED_COMPONENT_MISSING
        libreOfficeAvailable.set(false);
        adminService.check(); // refresh worker component cache showing libreoffice=false
        var missingCompSession = toolbox.open(preparedSkills, REVIEWED_SCRIPTS, "agent/test", false, alice, noopHost());
        ToolResultBlock blockedComp = missingCompSession.invoke(Map.of(
                "skill", "reachai/office-summary",
                "scriptPath", "scripts/run.py"));
        assertEquals(ToolResultState.ERROR, blockedComp.getState());
        JsonNode blockedJson = parseToolJson(blockedComp);
        assertEquals("SANDBOX_REQUIRED_COMPONENT_MISSING", blockedJson.path("errorCode").asText());

        // 5. Task records show exact envId/version/state and NEVER contain stdin/args/stdout/secrets
        Overview overview = adminService.overview();
        assertFalse(overview.tasks().isEmpty());
        assertTrue(overview.tasks().stream().anyMatch(t -> officeEnvId.equals(t.envId()) && "SUCCESS".equals(t.state())));
        String overviewJsonText = objectMapper.writeValueAsString(overview);
        assertFalse(overviewJsonText.contains("TOP_SECRET_STDIN_PAYLOAD"));
        assertFalse(overviewJsonText.contains("SENSITIVE_ARG_VALUE"));
        assertFalse(overviewJsonText.contains("SENSITIVE_STDOUT_BODY"));
        assertFalse(overviewJsonText.contains(DEFAULT_SECRET));
        assertFalse(overviewJsonText.contains(OFFICE_SECRET));
    }

    @Test
    void sharesWorkerCapacityAcrossDifferentEnvironmentsAndUsers() throws Exception {
        defaultWorkerCapacity = 1;
        Overview policy = adminService.updatePolicy("1", "测试管理员", objectMapper.valueToTree(Map.of(
                "revision", 1, "policy", Map.of("limit", 2, "queue", false, "wait", 0, "calls", 6))));
        adminService.saveEnvironment("1", "测试管理员", objectMapper.valueToTree(Map.of(
                "revision", policy.revision(), "environment", Map.of(
                        "id", "", "version", 1, "name", "共享节点", "worker", "default", "max", 2,
                        "timeout", 15, "out", 256, "lang", List.of("python"),
                        "skills", List.of("reachai/office-summary"), "required", List.of()))));
        var userA = WorkflowExecutionIdentity.fromEmbedSession("acme", 1L, "erp", "user-a");
        var userB = WorkflowExecutionIdentity.fromEmbedSession("acme", 1L, "erp", "user-b");
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        defaultHoldEntered.set(entered);
        defaultHoldRelease.set(release);
        var holder = CompletableFuture.supplyAsync(() -> toolbox.open(preparedSkills, REVIEWED_SCRIPTS, "agent/test", false, userA, noopHost())
                .invoke(Map.of("skill", "company/order-audit", "scriptPath", "scripts/run.py")));
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            var blocked = toolbox.open(preparedSkills, REVIEWED_SCRIPTS, "agent/test", false, userB, noopHost())
                    .invoke(Map.of("skill", "reachai/office-summary", "scriptPath", "scripts/run.py"));
            assertEquals("SANDBOX_CONCURRENCY_LIMIT", parseToolJson(blocked).path("errorCode").asText());
        } finally {
            release.countDown();
        }
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(holder.get(5, TimeUnit.SECONDS)));
        var retry = toolbox.open(preparedSkills, REVIEWED_SCRIPTS, "agent/test", false, userB, noopHost())
                .invoke(Map.of("skill", "reachai/office-summary", "scriptPath", "scripts/run.py"));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(retry));
    }

    @Test
    void enforcesPerUserAndEnvironmentConcurrencyQueueWaitTimeoutSnapshotIsolationAndFinallyRelease()
            throws Exception {
        // Set policy: per-user limit=1, queue=true, wait=3s, calls=6; default env max=2, timeout=20s
        Overview rev2 = adminService.updatePolicy("1", "测试管理员", objectMapper.valueToTree(Map.of(
                "revision", 1,
                "policy", Map.of("limit", 1, "queue", true, "wait", 3, "calls", 6))));
        Overview rev3 = adminService.saveEnvironment("1", "测试管理员", objectMapper.valueToTree(Map.of(
                "revision", rev2.revision(),
                "environment", Map.of(
                        "id", "default",
                        "name", "默认沙箱环境",
                        "worker", "default",
                        "version", 1,
                        "max", 2,
                        "timeout", 20,
                        "out", 256,
                        "lang", List.of("python", "node"),
                        "skills", List.of(),
                        "required", List.of()))));
        assertEquals(2, rev3.environments().get(0).version());

        WorkflowExecutionIdentity userA = WorkflowExecutionIdentity.fromEmbedSession("acme", 1L, "erp", "user-a");
        WorkflowExecutionIdentity userB = WorkflowExecutionIdentity.fromEmbedSession("acme", 1L, "erp", "user-b");

        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch firstRelease = new CountDownLatch(1);
        defaultHoldEntered.set(firstEntered);
        defaultHoldRelease.set(firstRelease);

        // Task 1 (userA) starts and holds the worker under default env version=2 (timeout=20s)
        CompletableFuture<ToolResultBlock> task1 = CompletableFuture.supplyAsync(() -> {
            var s = toolbox.open(preparedSkills, REVIEWED_SCRIPTS, "agent/test", false, userA, noopHost());
            return s.invoke(Map.of("skill", "company/order-audit", "scriptPath", "scripts/run.py"));
        });
        assertTrue(firstEntered.await(5, TimeUnit.SECONDS));

        // Task 2 (same userA) queues because per-user limit=1
        CompletableFuture<ToolResultBlock> task2Queued = CompletableFuture.supplyAsync(() -> {
            var s = toolbox.open(preparedSkills, REVIEWED_SCRIPTS, "agent/test", false, userA, noopHost());
            return s.invoke(Map.of("skill", "company/order-audit", "scriptPath", "scripts/run.py"));
        });

        // Wait briefly for task2Queued to enter QUEUED state
        long deadline = System.currentTimeMillis() + 3_000L;
        boolean sawRunningAndQueued = false;
        while (System.currentTimeMillis() < deadline) {
            List<TaskStatusView> live = taskCoordinator.recentTasks();
            boolean hasRunning = live.stream().anyMatch(t -> "RUNNING".equals(t.state()) && t.version() == 2);
            boolean hasQueued = live.stream().anyMatch(t -> "QUEUED".equals(t.state()) && t.version() == 2);
            if (hasRunning && hasQueued) {
                sawRunningAndQueued = true;
                break;
            }
            Thread.sleep(30L);
        }
        assertTrue(sawRunningAndQueued, "Expected to observe one RUNNING and one QUEUED task for user-a");

        // While Task 1 is RUNNING and Task 2 is QUEUED on snapshot version=2 (timeout=20s),
        // admin updates default environment to version=3 (timeout=35s)
        Overview rev4 = adminService.saveEnvironment("1", "测试管理员", objectMapper.valueToTree(Map.of(
                "revision", rev3.revision(),
                "environment", Map.of(
                        "id", "default",
                        "name", "默认沙箱环境",
                        "worker", "default",
                        "version", 2,
                        "max", 2,
                        "timeout", 35,
                        "out", 256,
                        "lang", List.of("python", "node"),
                        "skills", List.of(),
                        "required", List.of()))));
        assertEquals(3, rev4.environments().get(0).version());

        // In-flight Task 1 MUST still report its bound old snapshot version=2!
        assertTrue(taskCoordinator.recentTasks().stream()
                .anyMatch(t -> "RUNNING".equals(t.state()) && t.version() == 2));

        // Clear hold latches so Task 2 and a new Task 3 (userB) proceed without blocking
        defaultHoldEntered.set(null);
        defaultHoldRelease.set(null);

        // New Task 3 from userB runs immediately (env max=2 allows userB concurrently!) and binds version=3 (timeout=35s)
        var sessionB = toolbox.open(preparedSkills, REVIEWED_SCRIPTS, "agent/test", false, userB, noopHost());
        ToolResultBlock task3 = sessionB.invoke(Map.of("skill", "company/order-audit", "scriptPath", "scripts/run.py"));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(task3));
        assertEquals(35_000, lastDefaultExecPayload.get().path("timeoutMs").asInt());

        // Release Task 1 -> Task 2 wakes from queue and completes using its bound old snapshot (version=2, timeout=20s)
        firstRelease.countDown();
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(task1.get(5, TimeUnit.SECONDS)));
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(task2Queued.get(5, TimeUnit.SECONDS)));
        assertEquals(0, taskCoordinator.activeCountForEnvironment("default"));

        // Test queue timeout: wait=1s while holder blocks for >1.2s -> TIMEOUT (SANDBOX_QUEUE_TIMEOUT)
        Overview rev5 = adminService.updatePolicy("1", "测试管理员", objectMapper.valueToTree(Map.of(
                "revision", rev4.revision(),
                "policy", Map.of("limit", 1, "queue", true, "wait", 1, "calls", 6))));
        CountDownLatch timeoutHoldEntered = new CountDownLatch(1);
        CountDownLatch timeoutHoldRelease = new CountDownLatch(1);
        defaultHoldEntered.set(timeoutHoldEntered);
        defaultHoldRelease.set(timeoutHoldRelease);

        CompletableFuture<ToolResultBlock> holder = CompletableFuture.supplyAsync(() ->
                toolbox.open(preparedSkills, REVIEWED_SCRIPTS, "agent/test", false, userA, noopHost())
                        .invoke(Map.of("skill", "company/order-audit", "scriptPath", "scripts/run.py")));
        assertTrue(timeoutHoldEntered.await(5, TimeUnit.SECONDS));

        ToolResultBlock timedOutWaiter = toolbox.open(preparedSkills, REVIEWED_SCRIPTS, "agent/test", false, userA, noopHost())
                .invoke(Map.of("skill", "company/order-audit", "scriptPath", "scripts/run.py"));
        assertEquals(ToolResultState.ERROR, timedOutWaiter.getState());
        JsonNode timeoutJson = parseToolJson(timedOutWaiter);
        assertEquals("SANDBOX_QUEUE_TIMEOUT", timeoutJson.path("errorCode").asText());
        assertTrue(taskCoordinator.recentTasks().stream()
                .anyMatch(t -> "TIMEOUT".equals(t.state()) && "SANDBOX_QUEUE_TIMEOUT".equals(t.errorCode())));

        // Test queue=false: immediate rejection with SANDBOX_CONCURRENCY_LIMIT
        adminService.updatePolicy("1", "测试管理员", objectMapper.valueToTree(Map.of(
                "revision", rev5.revision(),
                "policy", Map.of("limit", 1, "queue", false, "wait", 0, "calls", 6))));
        ToolResultBlock immediateReject = toolbox.open(preparedSkills, REVIEWED_SCRIPTS, "agent/test", false, userA, noopHost())
                .invoke(Map.of("skill", "company/order-audit", "scriptPath", "scripts/run.py"));
        assertEquals(ToolResultState.ERROR, immediateReject.getState());
        JsonNode rejectJson = parseToolJson(immediateReject);
        assertEquals("SANDBOX_CONCURRENCY_LIMIT", rejectJson.path("errorCode").asText());

        defaultHoldEntered.set(null);
        defaultHoldRelease.set(null);
        timeoutHoldRelease.countDown();
        assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(holder.get(5, TimeUnit.SECONDS)));
        assertEquals(0, taskCoordinator.activeCountForEnvironment("default"));

        // Test guaranteed finally release when underlying executor throws RuntimeException,
        // and bounded task history (<= 50)
        SkillSandboxExecutor throwingExecutor = new SkillSandboxExecutor() {
            final AtomicBoolean shouldThrow = new AtomicBoolean(true);
            @Override public String backendName() { return "SIDECAR"; }
            @Override public boolean available() { return true; }
            @Override public ExecutionResult execute(ExecutionRequest request) {
                if (shouldThrow.getAndSet(false)) {
                    throw new IllegalStateException("simulated worker explosion");
                }
                return new ExecutionResult(true, "SIDECAR", request.runtime(), request.scriptPath(),
                        0, false, 5L, "recovered", "", false, false, null, null);
            }
        };
        SkillSandboxProperties singleProps = new SkillSandboxProperties(
                "sidecar", "http://127.0.0.1:" + defaultServer.getAddress().getPort(), DEFAULT_SECRET, 5_000, 15_000, 65_536, 10,
                "python,node", "", "", "python:3.12-slim", 120);
        SkillSandboxAdminProperties singleAdmin = new SkillSandboxAdminProperties();
        Path subStoreDir = tempDir.resolve("throw-store");
        singleAdmin.setAdminDirectory(subStoreDir.toString());
        SandboxAdminConfigStore subStore = new SandboxAdminConfigStore(singleProps, singleAdmin, objectMapper);
        SkillSandboxWorkerRegistry subReg = new SkillSandboxWorkerRegistry(singleProps, singleAdmin, throwingExecutor, objectMapper);
        SandboxTaskCoordinator subCoord = new SandboxTaskCoordinator(subStore, subReg);
        RuntimeSandboxAdminService subAdmin = new RuntimeSandboxAdminService(singleProps, singleAdmin, subStore, subReg, subCoord);
        subAdmin.updatePolicy("1", "测试管理员", objectMapper.valueToTree(Map.of(
                "revision", 1, "policy", Map.of("limit", 1, "queue", false, "wait", 0, "calls", 50))));
        SupervisorSkillScriptToolbox subToolbox = new SupervisorSkillScriptToolbox(objectMapper, subCoord, new com.enterprise.ai.runtime.sandbox.SandboxConsumerService(subCoord));

        var throwSession = subToolbox.open(preparedSkills, REVIEWED_SCRIPTS, "agent/test", false, userA, noopHost());
        ToolResultBlock exploded = throwSession.invoke(Map.of(
                "skill", "company/order-audit", "scriptPath", "scripts/run.py"));
        assertEquals(ToolResultState.ERROR, exploded.getState());
        assertEquals(0, subCoord.activeCountForEnvironment("default"), "Permit must be released in finally");

        // Subsequent 55 calls succeed (permit was released!) and recentTasks() stays bounded at 50
        for (int i = 0; i < 55; i++) {
            var s = subToolbox.open(preparedSkills, REVIEWED_SCRIPTS, "agent/test", false, userA, noopHost());
            ToolResultBlock ok = s.invoke(Map.of("skill", "company/order-audit", "scriptPath", "scripts/run.py"));
            assertTrue(SupervisorPromptSupport.isSuccessfulToolResult(ok));
        }
        assertEquals(SandboxTaskCoordinator.MAX_VISIBLE_TASKS, subCoord.recentTasks().size());

        // Corrupt the persistent config file on disk -> Skill script execution refuses to run!
        Files.writeString(subStoreDir.resolve(SandboxAdminConfigStore.CONFIG_FILE_NAME),
                "NOT_VALID_JSON", StandardCharsets.UTF_8);
        var corruptedSession = subToolbox.open(preparedSkills, REVIEWED_SCRIPTS, "agent/test", false, userA, noopHost());
        ToolResultBlock corruptedCall = corruptedSession.invoke(Map.of(
                "skill", "company/order-audit", "scriptPath", "scripts/run.py"));
        assertEquals(ToolResultState.ERROR, corruptedCall.getState());
        JsonNode corruptedJson = parseToolJson(corruptedCall);
        assertEquals("SANDBOX_CONFIG_CORRUPTED", corruptedJson.path("errorCode").asText());
    }

    private JsonNode parseToolJson(ToolResultBlock block) throws Exception {
        String raw = ((TextBlock) block.getOutput().get(0)).getText();
        int brace = raw.indexOf('{');
        assertTrue(brace >= 0, "Expected JSON object in ToolResultBlock, got: " + raw);
        return objectMapper.readTree(raw.substring(brace));
    }

    private HttpServer createDefaultWorkerServer() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(serverExecutor);
        server.createContext("/v1/admin/inspect", exchange -> {
            byte[] raw = exchange.getRequestBody().readAllBytes();
            if (!verifyHmac(exchange, DEFAULT_SECRET, "/v1/admin/inspect", raw)) {
                writeJson(exchange, 401, Map.of("ok", false));
                return;
            }
            writeJson(exchange, 200, Map.of(
                    "status", "UP",
                    "profile", "base",
                    "activeExecutions", 0,
                    "maxConcurrency", defaultWorkerCapacity,
                    "allowedRuntimes", List.of("python", "node"),
                    "components", List.of(
                            Map.of("id", "python", "name", "Python", "kind", "language", "version", "3.12", "available", true, "description", "Python"),
                            Map.of("id", "node", "name", "Node", "kind", "language", "version", "20", "available", true, "description", "Node")),
                    "checks", List.of()));
        });
        server.createContext("/v1/skills/execute", exchange -> {
            byte[] raw = exchange.getRequestBody().readAllBytes();
            if (!verifyHmac(exchange, DEFAULT_SECRET, "/v1/skills/execute", raw)) {
                writeJson(exchange, 401, Map.of("ok", false, "code", "SANDBOX_AUTH_FAILED", "message", "bad sig"));
                return;
            }
            JsonNode payload = objectMapper.readTree(raw);
            lastDefaultExecPayload.set(payload);
            int idx = defaultExecCount.incrementAndGet();

            CountDownLatch entered = defaultHoldEntered.get();
            CountDownLatch release = defaultHoldRelease.get();
            if (entered != null && release != null) {
                entered.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            writeJson(exchange, 200, Map.of(
                    "ok", true,
                    "runtime", payload.path("runtime").asText("python"),
                    "scriptPath", payload.path("scriptPath").asText(),
                    "exitCode", 0,
                    "timedOut", false,
                    "durationMs", 10,
                    "stdout", "SENSITIVE_STDOUT_BODY_" + idx,
                    "stderr", ""));
        });
        server.start();
        return server;
    }

    private HttpServer createOfficeWorkerServer() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(serverExecutor);
        server.createContext("/v1/admin/inspect", exchange -> {
            byte[] raw = exchange.getRequestBody().readAllBytes();
            if (!verifyHmac(exchange, OFFICE_SECRET, "/v1/admin/inspect", raw)) {
                writeJson(exchange, 401, Map.of("ok", false));
                return;
            }
            writeJson(exchange, 200, Map.of(
                    "status", "UP",
                    "profile", "office",
                    "activeExecutions", 0,
                    "maxConcurrency", 2,
                    "allowedRuntimes", List.of("python"),
                    "components", List.of(
                            Map.of("id", "python", "name", "Python", "kind", "language", "version", "3.12", "available", true, "description", "Python"),
                            Map.of("id", "openpyxl", "name", "openpyxl", "kind", "python", "version", "3.1.5", "available", true, "description", "Excel"),
                            Map.of("id", "libreoffice", "name", "LibreOffice", "kind", "system",
                                    "version", libreOfficeAvailable.get() ? "24.2" : "",
                                    "available", libreOfficeAvailable.get(), "description", "Office")),
                    "checks", List.of()));
        });
        server.createContext("/v1/skills/execute", exchange -> {
            byte[] raw = exchange.getRequestBody().readAllBytes();
            if (!verifyHmac(exchange, OFFICE_SECRET, "/v1/skills/execute", raw)) {
                writeJson(exchange, 401, Map.of("ok", false, "code", "SANDBOX_AUTH_FAILED", "message", "bad sig"));
                return;
            }
            JsonNode payload = objectMapper.readTree(raw);
            lastOfficeExecPayload.set(payload);
            int stepNum = officeExecCount.incrementAndGet();

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("ok", true);
            response.put("runtime", "python");
            response.put("scriptPath", payload.path("scriptPath").asText());
            response.put("exitCode", 0);
            response.put("timedOut", false);
            response.put("durationMs", 12);
            response.put("stdout", "office-step-" + stepNum);
            response.put("stderr", "");

            JsonNode ws = payload.get("workspace");
            if (ws != null && ws.isObject()) {
                JsonNode inputs = ws.path("inputs");
                JsonNode work = ws.path("work");
                if (stepNum == 1) {
                    assertEquals(1, inputs.size());
                    assertEquals("orders.csv", inputs.get(0).path("name").asText());
                    var out1 = OfficeFiles.upload("summary.txt",
                            Base64.getEncoder().encodeToString("v1-summary".getBytes(StandardCharsets.UTF_8)));
                    var work1 = OfficeFiles.upload("step.json",
                            Base64.getEncoder().encodeToString("{\"step\":1}".getBytes(StandardCharsets.UTF_8)));
                    response.put("workspace", Map.of(
                            "outputs", List.of(Map.of("name", out1.name(), "contentBase64", out1.contentBase64(), "sha256", out1.sha256())),
                            "work", List.of(Map.of("name", work1.name(), "contentBase64", work1.contentBase64(), "sha256", work1.sha256()))));
                } else {
                    assertEquals(2, inputs.size());
                    assertEquals(1, work.size());
                    assertEquals("step.json", work.get(0).path("name").asText());
                    var out2 = OfficeFiles.upload("summary.txt",
                            Base64.getEncoder().encodeToString("v2-summary-continued".getBytes(StandardCharsets.UTF_8)));
                    response.put("workspace", Map.of(
                            "outputs", List.of(Map.of("name", out2.name(), "contentBase64", out2.contentBase64(), "sha256", out2.sha256())),
                            "work", List.of()));
                }
            }
            writeJson(exchange, 200, response);
        });
        server.start();
        return server;
    }

    private static boolean verifyHmac(HttpExchange exchange, String secret, String path, byte[] rawBody) {
        String ts = exchange.getRequestHeaders().getFirst(SandboxHmacSigner.HEADER_TIMESTAMP);
        String nonce = exchange.getRequestHeaders().getFirst(SandboxHmacSigner.HEADER_NONCE);
        String sha = exchange.getRequestHeaders().getFirst(SandboxHmacSigner.HEADER_BODY_SHA256);
        String sig = exchange.getRequestHeaders().getFirst(SandboxHmacSigner.HEADER_SIGNATURE);
        if (ts == null || nonce == null || sha == null || sig == null) {
            return false;
        }
        Map<String, String> expected = SandboxHmacSigner.sign(
                secret, exchange.getRequestMethod(), path, Long.parseLong(ts), nonce, rawBody);
        return sha.equalsIgnoreCase(expected.get(SandboxHmacSigner.HEADER_BODY_SHA256))
                && sig.equalsIgnoreCase(expected.get(SandboxHmacSigner.HEADER_SIGNATURE));
    }

    private void writeJson(HttpExchange exchange, int status, Object payload) throws IOException {
        byte[] bytes = objectMapper.writeValueAsBytes(payload);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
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
