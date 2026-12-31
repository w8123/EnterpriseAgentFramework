package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.common.internalauth.InternalServiceAuthHeaders;
import com.enterprise.ai.common.internalauth.InternalServiceHmac;
import com.enterprise.ai.runtime.internalauth.InMemoryInternalAuthNonceStore;
import com.enterprise.ai.runtime.internalauth.InternalServiceAuthFilter;
import com.enterprise.ai.runtime.internalauth.InternalServiceAuthProperties;
import com.enterprise.ai.runtime.internalauth.InternalServiceAuthVerifier;
import com.enterprise.ai.runtime.execution.kernel.RuntimePluginToolRunner;
import com.enterprise.ai.runtime.sandbox.SkillSandboxAdminProperties.ConfiguredWorker;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RuntimeSandboxAdminInternalControllerTest {

    private static final String INTERNAL_SECRET = "runtime-sandbox-admin-internal-secret-32bytes";
    private static final String DEFAULT_WORKER_SECRET = "worker-default-hmac-secret-123456";
    private static final String OFFICE_WORKER_SECRET = "worker-office-hmac-secret-654321";

    @TempDir
    Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer defaultWorkerServer;
    private HttpServer officeWorkerServer;

    private final AtomicReference<JsonNode> lastDefaultInspectBody = new AtomicReference<>();
    private final AtomicReference<JsonNode> lastOfficeInspectBody = new AtomicReference<>();
    private final AtomicBoolean libreOfficeInstalledOnOfficeWorker = new AtomicBoolean(false);

    private Path adminDir;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() throws Exception {
        adminDir = tempDir.resolve("sandbox-admin");
        defaultWorkerServer = startMockWorker(
                DEFAULT_WORKER_SECRET,
                "base",
                4,
                List.of("python", "node"),
                lastDefaultInspectBody,
                () -> List.of(
                        component("python", "Python 3", "language", "3.12.4", true, "Python 运行时"),
                        component("node", "Node.js", "language", "20.15.0", true, "Node 运行时"),
                        component("shell", "POSIX Shell", "language", "", false, "已禁用"),
                        component("openpyxl", "openpyxl", "python", "", false, "Excel 读写")));

        officeWorkerServer = startMockWorker(
                OFFICE_WORKER_SECRET,
                "office",
                2,
                List.of("python", "node"),
                lastOfficeInspectBody,
                () -> List.of(
                        component("python", "Python 3", "language", "3.12.4", true, "Python 运行时"),
                        component("openpyxl", "openpyxl", "python", "3.1.5", true, "Excel 读写"),
                        component("libreoffice", "LibreOffice", "system",
                                libreOfficeInstalledOnOfficeWorker.get() ? "24.2" : "",
                                libreOfficeInstalledOnOfficeWorker.get(), "文档转换")));

        String defaultUrl = "http://127.0.0.1:" + defaultWorkerServer.getAddress().getPort();
        String officeUrl = "http://127.0.0.1:" + officeWorkerServer.getAddress().getPort();

        SkillSandboxProperties baseProps = new SkillSandboxProperties(
                "sidecar", defaultUrl, DEFAULT_WORKER_SECRET,
                15_000, 60_000, 262_144, 6, "python,node",
                "", "", "python:3.12-slim", 120);

        SkillSandboxAdminProperties adminProps = new SkillSandboxAdminProperties();
        adminProps.setAdminDirectory(adminDir.toString());
        adminProps.setOfficeStorage("local");
        adminProps.setWorkspaceRoot(tempDir.resolve("office-ws").toString());
        adminProps.setWorkflowPythonMode("http");
        adminProps.setWorkflowPythonUrl(defaultUrl + "/v1/code/python");
        Map<String, ConfiguredWorker> extraWorkers = new LinkedHashMap<>();
        extraWorkers.put("office", officeWorker(officeUrl, OFFICE_WORKER_SECRET, "python,node"));
        adminProps.setWorkers(extraWorkers);

        mockMvc = buildMockMvc(baseProps, adminProps);
    }

    @AfterEach
    void tearDown() {
        if (defaultWorkerServer != null) {
            defaultWorkerServer.stop(0);
        }
        if (officeWorkerServer != null) {
            officeWorkerServer.stop(0);
        }
    }

    @Test
    void runsLightPluginOnlyUnderTheSignedActorAndEnforcesResultShape() throws Exception {
        String source = InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION;
        String program = "function main(x) {return {result:x.boxes*x.units+x.loose}}";
        byte[] body = pluginRequest(program);
        mockMvc.perform(signedPost(body, source, "default", "999", "plugin-actor"))
                .andExpect(status().isForbidden());
        var response = mockMvc.perform(signedPost(body, source, "default", "1001", "plugin-ok"))
                .andExpect(status().isOk()).andReturn();
        assertEquals(objectMapper.readTree("{\"result\":51}"),
                objectMapper.readTree(response.getResponse().getContentAsByteArray()));
        for (String invalid : List.of("function main(){return {result:'51'}}", "function main(){return 51}",
                "function main(){while(true){}}", "function main(){return {result:require('fs')}}")) {
            mockMvc.perform(signedPost(pluginRequest(invalid), source, "default", "1001", UUID.randomUUID().toString()))
                    .andExpect(status().isBadRequest());
        }
    }

    private byte[] pluginRequest(String code) throws IOException {
        return objectMapper.writeValueAsBytes(Map.of("action", "PLUGIN_TOOL_TEST", "actor", "1001",
                "payload", Map.of("code", code, "output", "number", "inputs", Map.of("boxes", 4, "units", 12, "loose", 3))));
    }

    @Test
    void enforcesInternalPlatformSessionAuthAndActorBindingWithChineseErrorResponses() throws Exception {
        byte[] overviewBody = objectMapper.writeValueAsBytes(Map.of(
                "action", "OVERVIEW",
                "actor", "1001",
                "payload", Map.of()));

        // 1. Unsigned request -> 401 with Chinese message
        MvcResult unsigned = mockMvc.perform(post(RuntimeSandboxAdminInternalController.PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(overviewBody))
                .andExpect(status().isUnauthorized())
                .andReturn();
        assertChineseMessage(unsigned);

        // 2. Non-platform identity source (EMBED_SESSION) -> 401
        MvcResult wrongSource = mockMvc.perform(signedPost(
                        overviewBody, "EMBED_SESSION", "default", "1001", "nonce-embed"))
                .andExpect(status().isUnauthorized())
                .andReturn();
        assertChineseMessage(wrongSource);

        // 3. Body actor mismatch against signed header userId -> 403 Chinese message
        MvcResult mismatchedActor = mockMvc.perform(signedPost(
                        overviewBody,
                        InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                        "default",
                        "9999",
                        "nonce-actor-mismatch"))
                .andExpect(status().isForbidden())
                .andReturn();
        assertChineseMessage(mismatchedActor);

        // 4. Valid platform admin signature -> 200 bare Overview, replay rejected -> 401
        mockMvc.perform(signedPost(
                        overviewBody,
                        InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                        "default",
                        "1001",
                        "nonce-valid-once"))
                .andExpect(status().isOk());

        mockMvc.perform(signedPost(
                        overviewBody,
                        InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                        "default",
                        "1001",
                        "nonce-valid-once"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void supportsOverviewCheckPolicyAndEnvironmentMutationsPersistenceAndSharedWorkerPhysicalCapacity()
            throws Exception {
        // 1. Initial OVERVIEW before any config file is persisted
        JsonNode initial = callAdmin(200, "1", Map.of("action", "OVERVIEW", "actor", "1", "payload", Map.of()));
        assertEquals("sidecar", initial.path("backend").asText());
        assertEquals("http", initial.path("workflowMode").asText());
        assertEquals("local", initial.path("officeStorage").asText());
        assertEquals(1, initial.path("revision").asInt());
        assertEquals(2, initial.path("policy").path("limit").asInt());
        assertTrue(initial.path("policy").path("queue").asBoolean());
        assertEquals(15, initial.path("policy").path("wait").asInt());
        assertFalse(initial.path("policy").has("waitSeconds"));
        assertEquals(6, initial.path("policy").path("calls").asInt());
        assertEquals(1, initial.path("environments").size());
        assertEquals("default", initial.path("environments").get(0).path("id").asText());
        assertEquals("default", initial.path("environments").get(0).path("worker").asText());
        assertEquals(2, initial.path("workers").size());
        assertEquals("UP", initial.path("workers").get(0).path("status").asText());
        assertEquals("UP", initial.path("workers").get(1).path("status").asText());
        assertFalse(lastDefaultInspectBody.get().path("check").asBoolean(false));
        assertFalse(initial.toString().contains(DEFAULT_WORKER_SECRET));
        assertFalse(initial.toString().contains(OFFICE_WORKER_SECRET));
        assertFalse(initial.toString().contains("127.0.0.1"));

        // 2. Active CHECK sends {"check":true} with valid HMAC and returns worker checks
        JsonNode checked = callAdmin(200, "1", Map.of("action", "CHECK", "actor", "1", "payload", Map.of()));
        assertTrue(lastDefaultInspectBody.get().path("check").asBoolean(false));
        assertTrue(lastOfficeInspectBody.get().path("check").asBoolean(false));
        assertTrue(checked.path("checks").isArray() && !checked.path("checks").isEmpty());

        // 3. POLICY update increments revision, persists atomically, and rejects stale revision with 409
        JsonNode afterPolicy = callAdmin(200, "42", Map.of(
                "action", "POLICY",
                "actor", "42",
                "payload", Map.of(
                        "revision", 1,
                        "policy", Map.of("limit", 3, "queue", true, "wait", 20, "calls", 8))));
        assertEquals(2, afterPolicy.path("revision").asInt());
        assertEquals(3, afterPolicy.path("policy").path("limit").asInt());
        assertEquals(8, afterPolicy.path("policy").path("calls").asInt());
        assertEquals(1, afterPolicy.path("changes").size());
        assertEquals("42", afterPolicy.path("changes").get(0).path("actor").asText());
        assertTrue(Files.isRegularFile(adminDir.resolve(SandboxAdminConfigStore.CONFIG_FILE_NAME)));

        JsonNode stalePolicy = callAdmin(409, "42", Map.of(
                "action", "POLICY",
                "actor", "42",
                "payload", Map.of(
                        "revision", 1,
                        "policy", Map.of("limit", 1, "queue", false, "wait", 0, "calls", 4))));
        assertTrue(stalePolicy.path("message").asText().contains("刷新"));

        // 4. Create new environment on "office" worker requiring openpyxl + libreoffice (libreoffice missing initially)
        Map<String, Object> officeRequest = Map.of(
                "action", "ENVIRONMENT",
                "actor", "42",
                "payload", Map.of(
                        "revision", 2,
                        "environment", Map.of(
                                "id", "",
                                "name", "办公文档环境",
                                "worker", "office",
                                "version", 1,
                                "max", 3,
                                "timeout", 45,
                                "out", 256,
                                "lang", List.of("python"),
                                "skills", List.of("reachai/office-summary"),
                                "required", List.of("openpyxl", "libreoffice"))));
        callAdmin(400, "42", officeRequest);
        libreOfficeInstalledOnOfficeWorker.set(true);
        JsonNode afterCreateOffice = callAdmin(200, "42", officeRequest);
        assertEquals(3, afterCreateOffice.path("revision").asInt());
        assertEquals(2, afterCreateOffice.path("environments").size());
        JsonNode createdEnv = afterCreateOffice.path("environments").get(1);
        String officeEnvId = createdEnv.path("id").asText();
        assertTrue(officeEnvId.startsWith("env-"));
        assertEquals(1, createdEnv.path("version").asInt());
        var versionRequest = objectMapper.valueToTree(officeRequest);
        var versionPayload = (com.fasterxml.jackson.databind.node.ObjectNode) versionRequest.path("payload");
        versionPayload.put("revision", 3);
        var versionEnv = (com.fasterxml.jackson.databind.node.ObjectNode) versionPayload.path("environment");
        versionEnv.put("id", officeEnvId);
        versionEnv.remove("version");
        callAdmin(400, "42", objectMapper.convertValue(versionRequest, Map.class));
        versionEnv.put("version", "1");
        callAdmin(400, "42", objectMapper.convertValue(versionRequest, Map.class));
        versionEnv.put("version", 0);
        callAdmin(400, "42", objectMapper.convertValue(versionRequest, Map.class));
        versionEnv.put("version", 2);
        callAdmin(409, "42", objectMapper.convertValue(versionRequest, Map.class));
        assertEquals("office", createdEnv.path("worker").asText());

        // Missing libreoffice is surfaced as a failing check
        libreOfficeInstalledOnOfficeWorker.set(false);
        JsonNode afterLoss = callAdmin(200, "42", Map.of("action", "CHECK", "actor", "42", "payload", Map.of()));
        assertTrue(hasCheck(afterLoss.path("checks"), "环境组件依赖：办公文档环境", false));
        libreOfficeInstalledOnOfficeWorker.set(true);
        JsonNode afterLibreOfficeReady = callAdmin(200, "42",
                Map.of("action", "CHECK", "actor", "42", "payload", Map.of()));
        assertTrue(hasCheck(afterLibreOfficeReady.path("checks"), "环境组件依赖：办公文档环境", true));

        // 5. Create another environment sharing "default" worker: allowed, and worker physical maxConcurrency stays 4
        JsonNode afterSharedWorkerEnv = callAdmin(200, "42", Map.of(
                "action", "ENVIRONMENT",
                "actor", "42",
                "payload", Map.of(
                        "revision", 3,
                        "environment", Map.of(
                                "id", "", "version", 1,
                                "name", "财务审计环境",
                                "worker", "default",
                                "max", 6,
                                "timeout", 30,
                                "out", 256,
                                "lang", List.of("python", "node"),
                                "skills", List.of("company/finance-audit"),
                                "required", List.of()))));
        assertEquals(4, afterSharedWorkerEnv.path("revision").asInt());
        assertEquals(3, afterSharedWorkerEnv.path("environments").size());
        // default env max=4 + finance env max=6 = 10 logical, but default worker physical capacity MUST remain 4
        assertEquals(4, afterSharedWorkerEnv.path("workers").get(0).path("maxConcurrency").asInt());

        // 6. Rejects duplicate skill binding, unknown/URL worker, shell expansion beyond deployment ceiling,
        //    and binding skills to default environment
        JsonNode duplicateSkill = callAdmin(400, "42", Map.of(
                "action", "ENVIRONMENT",
                "actor", "42",
                "payload", Map.of(
                        "revision", 4,
                        "environment", Map.of(
                                "id", "", "version", 1,
                                "name", "重复绑定环境",
                                "worker", "default",
                                "max", 2,
                                "timeout", 15,
                                "out", 128,
                                "lang", List.of("python"),
                                "skills", List.of("reachai/office-summary"),
                                "required", List.of()))));
        assertFalse(duplicateSkill.path("message").asText().isBlank());

        JsonNode urlAsWorker = callAdmin(400, "42", Map.of(
                "action", "ENVIRONMENT",
                "actor", "42",
                "payload", Map.of(
                        "revision", 4,
                        "environment", Map.of(
                                "id", "", "version", 1,
                                "name", "非法地址环境",
                                "worker", "http://127.0.0.1:9999",
                                "max", 2,
                                "timeout", 15,
                                "out", 128,
                                "lang", List.of("python"),
                                "skills", List.of(),
                                "required", List.of()))));
        assertFalse(urlAsWorker.path("message").asText().isBlank());

        JsonNode disallowedShell = callAdmin(400, "42", Map.of(
                "action", "ENVIRONMENT",
                "actor", "42",
                "payload", Map.of(
                        "revision", 4,
                        "environment", Map.of(
                                "id", officeEnvId,
                                "name", "办公文档环境",
                                "worker", "office",
                                "version", 1,
                                "max", 3,
                                "timeout", 45,
                                "out", 256,
                                "lang", List.of("python", "shell"),
                                "skills", List.of("reachai/office-summary"),
                                "required", List.of("openpyxl")))));
        assertTrue(disallowedShell.path("message").asText().contains("shell"));

        JsonNode defaultWithSkill = callAdmin(400, "42", Map.of(
                "action", "ENVIRONMENT",
                "actor", "42",
                "payload", Map.of(
                        "revision", 4,
                        "environment", Map.of(
                                "id", "default",
                                "name", "默认沙箱环境",
                                "worker", "default",
                                "version", 1,
                                "max", 4,
                                "timeout", 15,
                                "out", 256,
                                "lang", List.of("python"),
                                "skills", List.of("company/illegal-on-default"),
                                "required", List.of()))));
        assertFalse(defaultWithSkill.path("message").asText().isBlank());

        // 7. Reloading from persisted file into a fresh store preserves revision, environments, and changes
        SkillSandboxProperties reloadBase = new SkillSandboxProperties(
                "sidecar", "http://127.0.0.1:" + defaultWorkerServer.getAddress().getPort(),
                DEFAULT_WORKER_SECRET, 15_000, 60_000, 262_144, 6, "python,node",
                "", "", "python:3.12-slim", 120);
        SkillSandboxAdminProperties reloadAdmin = new SkillSandboxAdminProperties();
        reloadAdmin.setAdminDirectory(adminDir.toString());
        Map<String, ConfiguredWorker> reloadWorkers = new LinkedHashMap<>();
        reloadWorkers.put("office", officeWorker(
                "http://127.0.0.1:" + officeWorkerServer.getAddress().getPort(),
                OFFICE_WORKER_SECRET, "python,node"));
        reloadAdmin.setWorkers(reloadWorkers);
        MockMvc reloadedMvc = buildMockMvc(reloadBase, reloadAdmin);
        MvcResult reloadedRes = reloadedMvc.perform(signedPost(
                        objectMapper.writeValueAsBytes(Map.of("action", "OVERVIEW", "actor", "1", "payload", Map.of())),
                        InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                        "default",
                        "1",
                        "reload-nonce"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode reloadedJson = objectMapper.readTree(reloadedRes.getResponse().getContentAsByteArray());
        assertEquals(4, reloadedJson.path("revision").asInt());
        assertEquals(3, reloadedJson.path("environments").size());
        assertEquals(3, reloadedJson.path("changes").size());

        // 8. Default environment cannot be deleted; custom environment deletes cleanly with revision check
        JsonNode rejectDefaultDelete = callAdmin(400, "42", Map.of(
                "action", "DELETE_ENVIRONMENT",
                "actor", "42",
                "payload", Map.of("revision", 4, "id", "default")));
        assertTrue(rejectDefaultDelete.path("message").asText().contains("默认"));

        callAdmin(409, "42", Map.of(
                "action", "DELETE_ENVIRONMENT",
                "actor", "42",
                "payload", Map.of("revision", 3, "id", officeEnvId)));

        JsonNode afterDeleteOffice = callAdmin(200, "42", Map.of(
                "action", "DELETE_ENVIRONMENT",
                "actor", "42",
                "payload", Map.of("revision", 4, "id", officeEnvId)));
        assertEquals(5, afterDeleteOffice.path("revision").asInt());
        assertEquals(2, afterDeleteOffice.path("environments").size());
        assertTrue(afterDeleteOffice.path("changes").get(0).path("message").asText().contains("删除沙箱环境「办公文档环境」"));

        callAdmin(404, "42", Map.of(
                "action", "DELETE_ENVIRONMENT",
                "actor", "42",
                "payload", Map.of("revision", 5, "id", officeEnvId)));
    }

    @Test
    void supportsDisabledBackendAndRefusesExecutionWhenConfigFileIsCorrupted() throws Exception {
        Path disabledDir = tempDir.resolve("disabled-admin");
        SkillSandboxProperties disabledProps = new SkillSandboxProperties(
                "disabled", "http://127.0.0.1:18608", "", 15_000, 60_000, 262_144, 6,
                "python,node,shell", "", "", "python:3.12-slim", 120);
        SkillSandboxAdminProperties disabledAdminProps = new SkillSandboxAdminProperties();
        disabledAdminProps.setAdminDirectory(disabledDir.toString());
        MockMvc disabledMvc = buildMockMvc(disabledProps, disabledAdminProps);

        MvcResult disabledRes = disabledMvc.perform(signedPost(
                        objectMapper.writeValueAsBytes(Map.of("action", "OVERVIEW", "actor", "1", "payload", Map.of())),
                        InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                        "default",
                        "1",
                        "disabled-overview"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode disabledOverview = objectMapper.readTree(disabledRes.getResponse().getContentAsByteArray());
        assertEquals("disabled", disabledOverview.path("backend").asText());
        assertEquals("disabled", disabledOverview.path("officeStorage").asText());
        assertEquals("subprocess", disabledOverview.path("workflowMode").asText());
        assertEquals("UNKNOWN", disabledOverview.path("workers").get(0).path("status").asText());

        // Corrupt the config file on disk and verify fail-closed HTTP 500 with Chinese message
        Files.createDirectories(disabledDir);
        Files.writeString(disabledDir.resolve(SandboxAdminConfigStore.CONFIG_FILE_NAME),
                "{corrupted-json", StandardCharsets.UTF_8);

        MvcResult corruptedRes = disabledMvc.perform(signedPost(
                        objectMapper.writeValueAsBytes(Map.of("action", "OVERVIEW", "actor", "1", "payload", Map.of())),
                        InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                        "default",
                        "1",
                        "corrupted-overview"))
                .andExpect(status().isInternalServerError())
                .andReturn();
        JsonNode err = assertChineseMessage(corruptedRes);
        assertTrue(err.path("message").asText().contains("损坏"));
    }

    @Test
    void supportsOpenSandboxMultiImagePresetsControlPlaneCheckAndAllowedPrefixImageOverrides() throws Exception {
        HttpServer osbServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var creates = new java.util.concurrent.atomic.AtomicInteger();
        var deletes = new java.util.concurrent.atomic.AtomicInteger();
        var failProbe = new java.util.concurrent.atomic.AtomicBoolean();
        var createdImage = new java.util.concurrent.atomic.AtomicReference<String>();
        osbServer.createContext("/directories", exchange -> writeJson(exchange, 200, Map.of()));
        osbServer.createContext("/command", exchange -> {
            String command = objectMapper.readTree(exchange.getRequestBody()).path("command").asText();
            if (!OpenSandboxImageProbe.COMMAND.equals(command)) {
                writeJson(exchange, 400, Map.of());
                return;
            }
            String output = "REACHAI_PROBE_BEGIN\nREACHAI:python:3.12\nREACHAI:node:22\n"
                    + "REACHAI:chromium:122\nREACHAI:openpyxl:3.1\n"
                    + (failProbe.get() ? "" : "REACHAI_PROBE_END\n");
            writeJson(exchange, 200, Map.of("exitCode", 0, "stdout", output));
        });
        osbServer.createContext("/v1/sandboxes", exchange -> {
            String key = exchange.getRequestHeaders().getFirst(OpenSandboxSkillSandboxExecutor.HEADER_API_KEY);
            if (!"osb-admin-key".equals(key)) {
                writeJson(exchange, 401, Map.of("code", "UNAUTHORIZED", "message", "bad key"));
                return;
            }
            if ("POST".equals(exchange.getRequestMethod())) {
                creates.incrementAndGet();
                createdImage.set(objectMapper.readTree(exchange.getRequestBody()).path("image").path("uri").asText());
                writeJson(exchange, 202, Map.of("id", "test-id", "status", Map.of("state", "Running")));
            } else if ("DELETE".equals(exchange.getRequestMethod())) {
                deletes.incrementAndGet();
                writeJson(exchange, 200, Map.of());
            } else if (exchange.getRequestURI().getPath().endsWith("/endpoints/44772")) {
                writeJson(exchange, 200, Map.of("endpoint", "http://127.0.0.1:" + osbServer.getAddress().getPort()));
            } else {
                writeJson(exchange, 200, Map.of("items", List.of(), "total", 0));
            }
        });
        osbServer.start();
        try {
            Path osbAdminDir = tempDir.resolve("opensandbox-admin");
            String osbUrl = "http://127.0.0.1:" + osbServer.getAddress().getPort();
            SkillSandboxProperties osbProps = new SkillSandboxProperties(
                    "opensandbox", "", "", 15_000, 60_000, 262_144, 6,
                    "python,node,shell", osbUrl, "osb-admin-key",
                    "ghcr.io/w8123/reachai-sandbox-full:v1.0.0", 120,
                    "1000m", "1024Mi", "deny", 12, false,
                    "ghcr.io/w8123/reachai-sandbox,harbor.internal/ai/");
            SkillSandboxAdminProperties osbAdminProps = new SkillSandboxAdminProperties();
            osbAdminProps.setAdminDirectory(osbAdminDir.toString());
            osbAdminProps.setWorkersJson(
                    "{\"bi\":{\"image\":\"harbor.internal/ai/bi-sandbox:v2\",\"profile\":\"full\",\"allowedRuntimes\":\"python,node\"}}");
            MockMvc osbMvc = buildMockMvc(osbProps, osbAdminProps);

            MvcResult overviewRes = osbMvc.perform(signedPost(
                            objectMapper.writeValueAsBytes(Map.of("action", "CHECK", "actor", "7", "payload", Map.of())),
                            InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                            "default",
                            "7",
                            "osb-check-1"))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode overview = objectMapper.readTree(overviewRes.getResponse().getContentAsByteArray());
            assertEquals("opensandbox", overview.path("backend").asText());
            // Auto-materialized default (full) + office + lite + explicit bi = 4 image templates
            assertEquals(4, overview.path("workers").size());
            assertEquals("UP", overview.path("workers").get(0).path("status").asText());
            assertEquals("ghcr.io/w8123/reachai-sandbox-full:v1.0.0",
                    overview.path("workers").get(0).path("image").asText());
            assertTrue(hasCheck(overview.path("checks"), "OpenSandbox 控制面", true));
            assertTrue(overview.path("allowedImagePrefixes").isArray()
                    && overview.path("allowedImagePrefixes").size() >= 2);

            // Allowed custom image under whitelisted prefix succeeds and persists
            byte[] validEnvBody = objectMapper.writeValueAsBytes(Map.of(
                    "action", "ENVIRONMENT",
                    "actor", "7",
                    "actorName", "alice",
                    "payload", Map.of(
                            "revision", 1,
                            "environment", newEnvironment(Map.of(
                                    "id", "",
                                    "name", "网页渲染与归档环境",
                                    "worker", "office",
                                    "image", "harbor.internal/ai/browser-render:2026.12",
                                    "max", 4,
                                    "timeout", 45,
                                    "out", 256,
                                    "lang", List.of("python", "node"),
                                    "skills", List.of("ops/page-snapshot"),
                                    "required", List.of("chromium", "openpyxl"))))));
            String source = InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION;
            assertEquals(0, creates.get(), "The control plane check must not launch images");
            assertFalse(overview.has("imageInspections"));
            assertFalse(overview.path("workers").get(0).path("components").get(0).path("available").asBoolean());
            osbMvc.perform(signedPost(validEnvBody, source, "default", "7", "unverified"))
                    .andExpect(status().isBadRequest());
            byte[] probeRequest = objectMapper.writeValueAsBytes(Map.of("action", "PROBE_IMAGE", "actor", "7",
                    "payload", Map.of("worker", "office", "image", "harbor.internal/ai/browser-render:2026.12")));
            var probe = osbMvc.perform(signedPost(probeRequest, source, "default", "7", "probe-ok"))
                    .andExpect(status().isOk()).andReturn();
            JsonNode inspected = objectMapper.readTree(probe.getResponse().getContentAsByteArray());
            assertEquals("harbor.internal/ai/browser-render:2026.12", createdImage.get());
            assertEquals(1, deletes.get());
            assertEquals(1, inspected.path("imageInspections").size());
            assertEquals("3.12", inspected.path("imageInspections").get(0).path("components").get(0).path("version").asText());
            byte[] missing = new String(validEnvBody, StandardCharsets.UTF_8)
                    .replace("chromium", "ffmpeg").getBytes(StandardCharsets.UTF_8);
            osbMvc.perform(signedPost(missing, source, "default", "7", "missing-dependency"))
                    .andExpect(status().isBadRequest());
            MvcResult savedRes = osbMvc.perform(signedPost(
                            validEnvBody,
                            InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                            "default",
                            "7",
                            "osb-save-valid"))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode saved = objectMapper.readTree(savedRes.getResponse().getContentAsByteArray());
            assertEquals(2, saved.path("revision").asInt());
            assertEquals("harbor.internal/ai/browser-render:2026.12",
                    saved.path("environments").get(1).path("image").asText());
            assertEquals("harbor.internal/ai/browser-render:2026.12",
                    saved.path("environments").get(1).path("verifiedImage").asText());
            assertEquals("alice", saved.path("changes").get(0).path("actorName").asText());

            // Simulate Runtime restart: live 15-min imageInspections cache is empty,
            // yet persisted verifiedImage / verifiedComponents / actorName survive on disk.
            MockMvc restartedOsbMvc = buildMockMvc(osbProps, osbAdminProps);
            MvcResult restartedRes = restartedOsbMvc.perform(signedPost(
                            objectMapper.writeValueAsBytes(Map.of("action", "OVERVIEW", "actor", "7")),
                            source, "default", "7", "osb-after-restart"))
                    .andExpect(status().isOk())
                    .andReturn();
            JsonNode restartedOverview = objectMapper.readTree(restartedRes.getResponse().getContentAsByteArray());
            assertFalse(restartedOverview.has("imageInspections"));
            assertEquals("harbor.internal/ai/browser-render:2026.12",
                    restartedOverview.path("environments").get(1).path("verifiedImage").asText());
            assertTrue(restartedOverview.path("environments").get(1).path("verifiedComponents").toString()
                    .contains("chromium"));
            assertEquals("alice", restartedOverview.path("changes").get(0).path("actorName").asText());

            // Unauthorized external registry prefix is rejected fail-closed with 400
            byte[] evilImageBody = objectMapper.writeValueAsBytes(Map.of(
                    "action", "ENVIRONMENT",
                    "actor", "7",
                    "payload", Map.of(
                            "revision", 2,
                            "environment", newEnvironment(Map.of(
                                    "id", "",
                                    "name", "未授权外部镜像",
                                    "worker", "default",
                                    "image", "docker.io/attacker/backdoor:latest",
                                    "max", 2,
                                    "timeout", 30,
                                    "out", 128,
                                    "lang", List.of("python"),
                                    "skills", List.of("ops/bad"),
                                    "required", List.of())))));
            MvcResult rejected = osbMvc.perform(signedPost(
                            evilImageBody,
                            InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                            "default",
                            "7",
                            "osb-save-evil"))
                    .andExpect(status().isBadRequest())
                    .andReturn();
            assertChineseMessage(rejected);
            assertEquals(1, creates.get());
            failProbe.set(true);
            osbMvc.perform(signedPost(probeRequest, source, "default", "7", "probe-incomplete"))
                    .andExpect(status().isBadRequest());
            assertEquals(2, deletes.get(), "A failed probe must also release the sandbox");
            var refreshed = osbMvc.perform(signedPost(objectMapper.writeValueAsBytes(Map.of(
                    "action", "OVERVIEW", "actor", "7")), source, "default", "7", "after-failure"))
                    .andExpect(status().isOk()).andReturn();
            assertFalse(objectMapper.readTree(refreshed.getResponse().getContentAsByteArray()).has("imageInspections"));
        } finally {
            osbServer.stop(0);
        }
    }

    private static ConfiguredWorker officeWorker(String url, String secret, String runtimes) {
        var worker = new ConfiguredWorker();
        worker.setUrl(url);
        worker.setSharedSecret(secret);
        worker.setAllowedRuntimes(runtimes);
        return worker;
    }

    private static Map<String, Object> newEnvironment(Map<String, Object> fields) {
        var env = new LinkedHashMap<>(fields);
        env.put("version", 1);
        return env;
    }

    private JsonNode callAdmin(int expectedStatus, String actor, Map<String, Object> bodyMap) throws Exception {
        byte[] raw = objectMapper.writeValueAsBytes(bodyMap);
        MvcResult res = mockMvc.perform(signedPost(
                        raw,
                        InternalServiceAuthHeaders.IDENTITY_SOURCE_PLATFORM_SESSION,
                        "default",
                        actor,
                        UUID.randomUUID().toString()))
                .andExpect(status().is(expectedStatus))
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsByteArray());
    }

    private MockMvc buildMockMvc(SkillSandboxProperties baseProps, SkillSandboxAdminProperties adminProps) {
        SkillSandboxConfiguration cfg = new SkillSandboxConfiguration();
        SkillSandboxExecutor primaryExecutor = cfg.skillSandboxExecutor(baseProps, objectMapper);
        SandboxAdminConfigStore store = new SandboxAdminConfigStore(baseProps, adminProps, objectMapper);
        SkillSandboxWorkerRegistry registry = new SkillSandboxWorkerRegistry(
                baseProps, adminProps, primaryExecutor, objectMapper);
        SandboxTaskCoordinator coordinator = new SandboxTaskCoordinator(store, registry);
        RuntimeSandboxAdminService service = new RuntimeSandboxAdminService(
                baseProps, adminProps, store, registry, coordinator);
        RuntimeSandboxAdminInternalController controller =
                new RuntimeSandboxAdminInternalController(service, new RuntimePluginToolRunner());

        InternalServiceAuthProperties authProps = new InternalServiceAuthProperties(
                INTERNAL_SECRET, "", 300, 600, 1000, 1_048_576, new org.springframework.mock.env.MockEnvironment());
        InternalServiceAuthFilter filter = new InternalServiceAuthFilter(
                new InternalServiceAuthVerifier(authProps, new InMemoryInternalAuthNonceStore()), authProps);
        return MockMvcBuilders.standaloneSetup(controller)
                .addFilters(filter)
                .build();
    }

    private static MockHttpServletRequestBuilder signedPost(byte[] body,
                                                            String identitySource,
                                                            String tenantId,
                                                            String userId,
                                                            String nonce) {
        String path = RuntimeSandboxAdminInternalController.PATH;
        String timestamp = String.valueOf(System.currentTimeMillis());
        String digest = InternalServiceHmac.bodySha256Hex(body);
        String canonical = InternalServiceHmac.canonical(
                "POST", path, InternalServiceAuthHeaders.CALLER_CONTROL,
                identitySource, tenantId, userId, timestamp, nonce, digest);
        String signature = InternalServiceHmac.sign(INTERNAL_SECRET, canonical);
        return post(path)
                .contentType(MediaType.APPLICATION_JSON)
                .header(InternalServiceAuthHeaders.CALLER, InternalServiceAuthHeaders.CALLER_CONTROL)
                .header(InternalServiceAuthHeaders.IDENTITY_SOURCE, identitySource)
                .header(InternalServiceAuthHeaders.IDENTITY_TENANT_ID, tenantId)
                .header(InternalServiceAuthHeaders.IDENTITY_USER_ID, userId)
                .header(InternalServiceAuthHeaders.TIMESTAMP, timestamp)
                .header(InternalServiceAuthHeaders.NONCE, nonce)
                .header(InternalServiceAuthHeaders.BODY_SHA256, digest)
                .header(InternalServiceAuthHeaders.SIGNATURE, signature)
                .content(body);
    }

    private JsonNode assertChineseMessage(MvcResult result) throws Exception {
        String text = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode json = objectMapper.readTree(text);
        String message = json.path("message").asText("");
        assertNotNull(message);
        assertFalse(message.isBlank(), "Expected non-blank Chinese message, got: " + text);
        assertTrue(message.codePoints().anyMatch(cp -> cp >= 0x4E00 && cp <= 0x9FFF),
                "Expected Chinese characters in error message, got: " + message);
        return json;
    }

    private static boolean hasCheck(JsonNode checks, String name, boolean expectedOk) {
        for (JsonNode item : checks) {
            if (name.equals(item.path("name").asText()) && item.path("ok").asBoolean() == expectedOk) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> component(String id,
                                                 String name,
                                                 String kind,
                                                 String version,
                                                 boolean available,
                                                 String description) {
        return Map.of(
                "id", id,
                "name", name,
                "kind", kind,
                "version", version,
                "available", available,
                "description", description);
    }

    private HttpServer startMockWorker(String expectedSecret,
                                       String profile,
                                       int maxConcurrency,
                                       List<String> allowedRuntimes,
                                       AtomicReference<JsonNode> capturedBody,
                                       java.util.function.Supplier<List<Map<String, Object>>> componentsSupplier)
            throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/admin/inspect", exchange -> {
            byte[] rawBody = exchange.getRequestBody().readAllBytes();
            if (!verifyWorkerHmac(exchange, expectedSecret, "/v1/admin/inspect", rawBody)) {
                writeJson(exchange, 401, Map.of("ok", false, "message", "invalid signature"));
                return;
            }
            JsonNode parsed = objectMapper.readTree(rawBody);
            capturedBody.set(parsed);
            boolean activeCheck = parsed.path("check").asBoolean(false);
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("status", "UP");
            response.put("profile", profile);
            response.put("activeExecutions", 0);
            response.put("maxConcurrency", maxConcurrency);
            response.put("allowedRuntimes", allowedRuntimes);
            response.put("components", componentsSupplier.get());
            response.put("checks", activeCheck
                    ? List.of(Map.of("name", "Python 隔离执行自检", "ok", true, "message", "自检通过"))
                    : List.of());
            writeJson(exchange, 200, response);
        });
        server.start();
        return server;
    }

    private static boolean verifyWorkerHmac(HttpExchange exchange, String secret, String path, byte[] rawBody) {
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

    private void writeJson(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = objectMapper.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
