package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.runtime.identity.WorkflowExecutionIdentity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class SandboxConsumerServiceTest {
    @Test
    void skillBackendRequiresCanonicalNameAndSeparateOpenSandboxEndpoint() {
        for (String alias : java.util.List.of("http", "sidecar-http")) {
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> new SkillSandboxProperties(alias, "http://sidecar", "", 15000, 60000,
                            262144, 6, "python", "", "", "python", 120));
        }
        var config = new SkillSandboxProperties("opensandbox", "http://sidecar", "", 15000, 60000,
                262144, 6, "python", "", "", "python", 120);
        org.junit.jupiter.api.Assertions.assertEquals("", config.openSandboxUrl());
    }

    @TempDir Path dir;
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicReference<JsonNode> received = new AtomicReference<>();
    private HttpServer worker;
    private SandboxConsumerService consumer;
    private SandboxTaskCoordinator coordinator;
    private RuntimeSandboxAdminService admin;
    private volatile boolean dynamic = true;

    private volatile Map<String, Object> inspectionOverride;

    @Test void incompleteWorkerReportsNeverGrantExecutionCapacity() {
        var registry = coordinator.workerRegistry();
        for (var invalid : List.<Map<String, Object>>of(
                Map.of("status", "OK", "maxConcurrency", 2, "allowedRuntimes", List.of("python")),
                Map.of("maxConcurrency", 2, "allowedRuntimes", List.of("python")),
                Map.of("status", "UP", "maxConcurrency", 2),
                Map.of("status", "UP", "allowedRuntimes", List.of("python")))) {
            inspectionOverride = invalid;
            registry.inspect("office", true);
            assertEquals(0, registry.capacity("office", "python"));
        }
        inspectionOverride = null;
        registry.inspect("office", true);
        assertEquals(3, registry.capacity("office", "python"));
        assertEquals(0, registry.capacity("office", "node"));
    }

    @BeforeEach void createWorker() throws Exception {
        worker = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        com.sun.net.httpserver.HttpHandler inspect = exchange -> {
            exchange.getRequestBody().readAllBytes();
            boolean office = exchange.getRequestURI().getPath().startsWith("/office/");
            var body = mapper.writeValueAsBytes(inspectionOverride != null ? inspectionOverride : Map.of("status", "UP", "dynamicCode", dynamic,
                    "maxConcurrency", 3, "allowedRuntimes", List.of("python", "node"),
                    "components", List.of(Map.of("id", "python", "kind", "language", "name", "Python", "available", true),
                            Map.of("id", "pandas", "kind", "python", "name", "pandas", "available", office))));
            exchange.sendResponseHeaders(200, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        };
        worker.createContext("/v1/admin/inspect", inspect);
        worker.createContext("/office/v1/admin/inspect", inspect);
        worker.createContext("/v1/code/execute", exchange -> {
            received.set(mapper.readTree(exchange.getRequestBody()));
            var body = mapper.writeValueAsBytes(Map.of("ok", true, "stdout", "42", "exitCode", 0));
            exchange.sendResponseHeaders(200, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        worker.start();
        String url = "http://127.0.0.1:" + worker.getAddress().getPort();
        String key = "temporary-worker-credential-for-fixture";
        var base = new SkillSandboxProperties("sidecar", url, key, 15000, 60000, 262144, 6,
                "python,node", "", "", "python", 120);
        var cfg = new SkillSandboxAdminProperties();
        cfg.setAdminDirectory(dir.toString());
            var configuredWorker = new SkillSandboxAdminProperties.ConfiguredWorker();
            configuredWorker.setUrl(url + "/office");
            configuredWorker.setSharedSecret(key);
            configuredWorker.setAllowedRuntimes("python");
            cfg.setWorkers(Map.of("office", configuredWorker));
        var store = new SandboxAdminConfigStore(base, cfg, mapper);
        var workers = new SkillSandboxWorkerRegistry(base, cfg, new SidecarHttpSkillSandboxExecutor(base, mapper), mapper);
        coordinator = new SandboxTaskCoordinator(store, workers);
        admin = new RuntimeSandboxAdminService(base, cfg, store, workers, coordinator);
        consumer = new SandboxConsumerService(coordinator);
    }

    @AfterEach void stop() { worker.stop(0); }

    @Test void selectsCompatibleSharedEnvironmentButNeverOverridesAnExplicitChoice() {
        var contract = SandboxSkillContract.parse("""
                {"sandbox":{"required":["pandas"],"entrypoints":[{"path":"scripts/report.py"}]}}
                """);
        assertEquals(List.of("scripts/report.py"), contract.entrypoints().get(0).steps());
        admin.saveEnvironment("42", "operator", mapper.valueToTree(Map.of("revision", 1, "environment", Map.of(
                "id", "", "version", 1, "worker", "office", "name", "办公分析", "max", 1, "timeout", 15, "out", 128,
                "required", List.of("pandas"), "lang", List.of("python"), "skills", List.of()))));
        assertEquals("office", consumer.verify("example/report", "", "python", contract.required()).environment().worker());
        assertThrows(SandboxAdminException.class, () -> consumer.verify("example/report", "default", "python", contract.required()));
        assertThrows(SandboxAdminException.class, () -> consumer.verify("example/report", "gone", "python", List.of()));
        assertThrows(SandboxAdminException.class, () -> consumer.verify("example/report", "", "shell", List.of()));
    }

    @Test void dynamicProgramUsesSeparateEndpointAndGovernanceWithoutRetainingSource() throws Exception {
        var caller = WorkflowExecutionIdentity.fromEmbedSession("test", 1L, "report", "alice");
        var result = consumer.executeCode(caller, "agent/sales", "", "python", "print(42)", "输入", null, () -> {});
        assertTrue(result.ok(), result.errorMessage());
        assertEquals("42", result.stdout());
        assertEquals("print(42)", received.get().path("code").asText());
        assertEquals("输入", received.get().path("stdin").asText());
        assertFalse(received.get().has("files"));
        assertFalse(received.get().has("packageSha256"));
        assertEquals(0, coordinator.activeCountForEnvironment("default"));
        assertEquals("SUCCESS", coordinator.recentTasks().get(0).state());
        assertFalse(mapper.writeValueAsString(coordinator.recentTasks()).contains("print(42)"));
        dynamic = false;
        admin.check();
        received.set(null);
        assertThrows(SandboxAdminException.class, () -> consumer.executeCode(caller, "agent/sales", "",
                "node", "console.log(1)", null, null, null));
        assertNull(received.get());
    }
}
