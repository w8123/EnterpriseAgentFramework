package com.enterprise.ai.runtime.managed;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Single-user development only. An operator stages each task outside the application
 * and grants exactly one immutable objective, owner and checkout. No shared sandboxes.
 */
@Component
@ConditionalOnProperty(prefix = "reachai.runtime.managed-executor", name = "sandbox-backend", havingValue = "desktop")
public class DesktopManagedSandboxProvisioner implements ManagedSandboxProvisioner {
    private static final Set<String> INHERITED = Set.of(
            "PATH", "PATHEXT", "SYSTEMROOT", "WINDIR", "COMSPEC", "TEMP", "TMP", "LANG", "LC_ALL");
    private final Map<String, Process> workers = new ConcurrentHashMap<>();
    private final ManagedExecutionMapper executions;
    private final ObjectMapper json;
    private final ManagedExecutorProperties policy;
    private final Path root, node, worker, codex, home;
    private final String runtime;

    public DesktopManagedSandboxProvisioner(ManagedExecutionMapper executions, ObjectMapper json,
            ManagedExecutorProperties policy,
            @Value("${reachai.runtime.managed-executor.desktop.root}") String root,
            @Value("${reachai.runtime.managed-executor.desktop.node}") String node,
            @Value("${reachai.runtime.managed-executor.desktop.worker}") String worker,
            @Value("${reachai.runtime.managed-executor.desktop.codex}") String codex,
            @Value("${reachai.runtime.managed-executor.desktop.home}") String home,
            @Value("${server.port}") int port) throws IOException {
        this.executions = executions;
        this.json = json;
        this.policy = policy;
        this.root = absolute(root);
        this.node = absolute(node);
        this.worker = absolute(worker);
        this.codex = absolute(codex);
        this.home = absolute(home);
        if (port < 1 || port > 65535 || this.home.startsWith(this.root) || this.root.startsWith(this.home)
                || this.node.startsWith(this.root) || this.worker.startsWith(this.root) || this.codex.startsWith(this.root)) {
            throw new IllegalArgumentException("Desktop Worker configuration is not isolated");
        }
        this.runtime = "http://127.0.0.1:" + port;
    }

    private static Path absolute(String value) throws IOException {
        Path path = Path.of(value);
        if (!path.isAbsolute()) throw new IllegalArgumentException("Absolute desktop Worker paths required");
        return path.toRealPath();
    }

    @Override public boolean available() {
        return policy.enabled() && policy.maxClusterConcurrency() == 1 && !policy.autoRouteEnabled()
                && Files.isDirectory(root) && Files.isDirectory(home) && Files.isExecutable(node)
                && Files.isRegularFile(worker) && Files.isRegularFile(codex);
    }

    @Override public void checkWorkflow(String projectCode, String provider) {
        throw denied();
    }

    @Override public void prepare(String executionId, String project, String provider, String acceptanceProfile) {
        binding(executionId);
    }

    private record Permit(String taskId, String ownerUserId, String projectCode, String objectiveSha256, String sourceRevision) {}
    private record Job(Path directory, Permit permit) {}

    private Job binding(String id) {
        if (!available()) throw denied();
        var row = executions.selectOne(new LambdaQueryWrapper<ManagedExecutionEntity>()
                .eq(ManagedExecutionEntity::getExecutionId, id));
        if (row == null || !"QUEUED".equals(row.getStatus()) || !"default".equals(row.getTenantId())
                || !"AI_CODING_TASK".equals(row.getSourceType()) || !"CODEX".equals(row.getExecutorProvider())
                || !"ANALYZE_READONLY".equals(row.getSandboxProfile()) || row.getModelRef() != null
                || !"PROJECT_DEFAULT".equals(row.getAcceptanceProfile()) || !policy.allowsProject(row.getProjectCode())
                || !policy.allowsProvider("CODEX") || !policy.allowsProfile("ANALYZE_READONLY")
                || row.getSourceRef() == null || !row.getSourceRef().matches("ait_[a-f0-9]{24}")) throw denied();
        try {
            Path dir = root.resolve(row.getSourceRef());
            Path approval = dir.resolve("binding.json");
            Path workspace = dir.resolve("workspace");
            if (!dir.toRealPath().equals(dir) || !workspace.toRealPath().equals(workspace)
                    || !Files.isDirectory(workspace, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(approval, LinkOption.NOFOLLOW_LINKS) || Files.size(approval) > 4096
                    || Files.exists(dir.resolve("dispatched"), LinkOption.NOFOLLOW_LINKS)) throw denied();
            var permit = json.readValue(Files.readAllBytes(approval), Permit.class);
            if (permit == null || !row.getSourceRef().equals(permit.taskId())
                    || !row.getRequestedByUserId().equals(permit.ownerUserId())
                    || !row.getProjectCode().equals(permit.projectCode())
                    || !row.getObjectiveSha256().equals(permit.objectiveSha256())
                    || permit.sourceRevision() == null || !permit.sourceRevision().matches("[a-f0-9]{40}([a-f0-9]{24})?")) {
                throw denied();
            }
            return new Job(dir, permit);
        } catch (IOException invalid) {
            throw denied();
        }
    }

    private ManagedExecutionException denied() {
        return new ManagedExecutionException(403, "MANAGED_DESKTOP_NOT_AUTHORIZED",
                "This local read-only task needs a matching operator-staged workspace and binding");
    }

    @Override public SandboxHandle provision(ProvisioningRequest request) throws Exception {
        String id = request.executionId();
        Job job = binding(id);
        Path dir = job.directory();
        var handle = new SandboxHandle("desktop-" + id.replace('_', '-'));
        var builder = new ProcessBuilder(node.toString(), worker.toString()).directory(dir.toFile());
        builder.environment().keySet().removeIf(key -> !INHERITED.contains(key.toUpperCase(Locale.ROOT)));
        builder.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD);
        var input = json.writeValueAsBytes(Map.of("executionId", id, "workerToken", request.workerBootstrapToken(),
                "runtimeBaseUrl", runtime, "workspaceRoot", dir.resolve("workspace").toString(),
                "objectiveSha256", job.permit().objectiveSha256(), "sourceRevision", job.permit().sourceRevision(),
                "codexBinary", codex.toString(), "codexHome", home.toString()));
        Files.createFile(dir.resolve("dispatched"));
        Process process = builder.start();
        workers.put(id, process);
        process.onExit().thenRun(() -> workers.remove(id, process));
        process.onExit().orTimeout(request.lifetimeSeconds(180), TimeUnit.SECONDS)
                .exceptionally(error -> { stop(process); return null; });
        try (var pipe = process.getOutputStream()) {
            pipe.write(input);
        } catch (IOException lost) {
            stop(process);
            throw new ManagedSandboxProvisionOutcomeUnknownException(handle);
        }
        return handle;
    }

    @Override public void cleanup(CleanupRequest request) {
        Process process = workers.get(request.executionId());
        if (process != null && process.isAlive()) {
            try {
                if (!process.waitFor(3, TimeUnit.SECONDS)) stop(process);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                stop(process);
            }
        }
        // The operator owns the checkout. Never recursively delete a user directory.
    }

    private static void stop(Process process) {
        if (!process.isAlive()) return;
        var children = process.descendants().toList();
        process.destroyForcibly();
        for (var child : children) if (child.isAlive()) child.destroyForcibly();
    }

    @PreDestroy void shutdown() { workers.values().forEach(DesktopManagedSandboxProvisioner::stop); }
}
