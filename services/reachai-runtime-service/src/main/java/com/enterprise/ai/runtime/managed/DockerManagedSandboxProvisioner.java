package com.enterprise.ai.runtime.managed;

import com.enterprise.ai.runtime.managed.ManagedDockerEngineClient.DockerApiException;
import com.enterprise.ai.runtime.managed.ManagedDockerEngineClient.DockerTransportException;
import com.enterprise.ai.runtime.managed.ManagedDockerEngineClient.TarEntry;
import com.enterprise.ai.runtime.managed.ManagedSandboxPolicyRegistry.GitWorkspaceSource;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Docker sandbox backend for Managed Executions ({@code sandbox-backend=docker}).
 *
 * <p>Enables lightweight single-host / Docker Compose private deployments to run isolated
 * {@code CODEX} or {@code OPENCODE} execution containers with the same security posture
 * ({@code User=65532:65532}, {@code ReadonlyRootfs=true}, {@code CapDrop=ALL},
 * {@code no-new-privileges}, isolated bridge network, bounded memory/CPUs/PIDs, and file-injected
 * bootstrap token absent from {@code docker inspect} environment variables) as
 * {@link KubernetesManagedSandboxProvisioner}.</p>
 */
@Component
@ConditionalOnProperty(prefix = "reachai.runtime.managed-executor", name = "sandbox-backend",
        havingValue = "docker")
public class DockerManagedSandboxProvisioner implements ManagedSandboxProvisioner {

    private static final int WORKER_UID = 65_532;
    private static final int WORKER_GID = 65_532;
    private static final String BOOTSTRAP_DIR = "/app/.reachai-bootstrap";
    private static final String TOKEN_CONTAINER_PATH = BOOTSTRAP_DIR + "/token";
    private static final String ACCEPTANCE_CONTAINER_PATH = BOOTSTRAP_DIR + "/acceptance-commands.json";

    private static final String CONTAINER_STARTUP_SCRIPT = """
            set -eu
            umask 0077
            mkdir -p /run/reachai/job /run/reachai/output /run/reachai/home
            if [ -n "${REACHAI_REPOSITORY_URL:-}" ] && [ -n "${REACHAI_REPOSITORY_REVISION:-}" ]; then
              git clone --no-checkout --filter=blob:none -- "$REACHAI_REPOSITORY_URL" /workspace
              git -C /workspace fetch --depth=1 origin "$REACHAI_REPOSITORY_REVISION"
              git -C /workspace checkout --detach "$REACHAI_REPOSITORY_REVISION"
              test "$(git -C /workspace rev-parse HEAD)" = "$REACHAI_REPOSITORY_REVISION"
            fi
            exec node /app/dist/src/remote-cli.js
            """;

    private final ManagedDockerEngineClient dockerClient;
    private final ManagedDockerSandboxProperties properties;
    private final ManagedSandboxPolicyRegistry policyRegistry;
    private final ObjectMapper objectMapper;

    public DockerManagedSandboxProvisioner(ManagedDockerEngineClient dockerClient,
                                           ManagedDockerSandboxProperties properties,
                                           ManagedSandboxPolicyRegistry policyRegistry,
                                           ObjectMapper objectMapper) {
        this.dockerClient = dockerClient;
        this.properties = properties;
        this.policyRegistry = policyRegistry;
        this.objectMapper = objectMapper;
        validateConfiguration();
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public SandboxHandle provision(ProvisioningRequest request) throws Exception {
        GitWorkspaceSource source = policyRegistry.requireWorkspaceSource(request.projectCode());
        String acceptanceCommands = policyRegistry.acceptanceCommandsJson(
                request.projectCode(), request.acceptanceProfile());
        String containerName = containerName(request.executionId());
        SandboxHandle handle = new SandboxHandle(containerName);

        dockerClient.createContainer(containerName, containerSpec(request, source, containerName));
        boolean startAttempted = false;
        try {
            Map<String, TarEntry> files = new LinkedHashMap<>();
            files.put("token", new TarEntry(
                    request.workerBootstrapToken().getBytes(StandardCharsets.UTF_8),
                    0400, WORKER_UID, WORKER_GID));
            files.put("acceptance-commands.json", new TarEntry(
                    acceptanceCommands.getBytes(StandardCharsets.UTF_8),
                    0444, WORKER_UID, WORKER_GID));
            dockerClient.putArchive(containerName, BOOTSTRAP_DIR, files);
            startAttempted = true;
            dockerClient.startContainer(containerName);
            return handle;
        } catch (RuntimeException failure) {
            return resolveFailure(handle, containerName, startAttempted, failure);
        }
    }

    @Override
    public void cleanup(CleanupRequest request) {
        String name = dnsLabel(request.sandboxRef(), "sandboxRef");
        if (!name.equals(containerName(request.executionId()))) {
            throw new IllegalArgumentException("Managed Docker Sandbox cleanup reference does not match execution");
        }
        dockerClient.removeContainerForce(name);
    }

    private SandboxHandle resolveFailure(SandboxHandle handle,
                                         String containerName,
                                         boolean startAttempted,
                                         RuntimeException failure)
            throws ManagedSandboxProvisionOutcomeUnknownException {
        if (!startAttempted) {
            safeRemove(containerName);
            throw failure;
        }
        boolean running;
        try {
            running = dockerClient.isRunning(containerName);
        } catch (DockerApiException | DockerTransportException inspectFailure) {
            throw new ManagedSandboxProvisionOutcomeUnknownException(handle);
        }
        if (running) {
            return handle;
        }
        safeRemove(containerName);
        throw failure;
    }

    private void safeRemove(String containerName) {
        try {
            dockerClient.removeContainerForce(containerName);
        } catch (RuntimeException ignored) {
            // Preserve original provisioning error; cleanup scheduler will retry if needed.
        }
    }

    ObjectNode containerSpec(ProvisioningRequest request, GitWorkspaceSource source, String containerName) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("Image", validatedImage(properties.getWorkerImage()));
        root.put("User", WORKER_UID + ":" + WORKER_GID);
        root.put("WorkingDir", "/workspace");
        root.putObject("Volumes").putObject(BOOTSTRAP_DIR);
        root.put("AttachStdin", false);
        root.put("AttachStdout", false);
        root.put("AttachStderr", false);
        root.put("Tty", false);
        root.put("OpenStdin", false);

        root.putArray("Entrypoint").add("/bin/sh").add("-ec").add(CONTAINER_STARTUP_SCRIPT);

        String provider = StringUtils.hasText(request.executorProvider())
                ? request.executorProvider().trim().toUpperCase(Locale.ROOT)
                : "CODEX";

        ArrayNode env = root.putArray("Env");
        env.add("REACHAI_RUNTIME_BASE_URL=" + validatedRuntimeUrl(
                properties.getRuntimeBaseUrl(), properties.isAllowPlaintextInternalUrl()));
        env.add("REACHAI_MANAGED_EXECUTION_ID=" + request.executionId());
        env.add("REACHAI_MANAGED_WORKER_ID=" + containerName);
        env.add("REACHAI_MANAGED_EXECUTOR_PROVIDER=" + provider);
        env.add("REACHAI_MANAGED_WORKER_TOKEN_FILE=" + TOKEN_CONTAINER_PATH);
        env.add("REACHAI_MANAGED_ACCEPTANCE_COMMANDS_FILE=" + ACCEPTANCE_CONTAINER_PATH);
        env.add("REACHAI_MANAGED_WORKSPACE_ROOT=/workspace");
        env.add("REACHAI_MANAGED_STATE_DIRECTORY=/run/reachai/job");
        env.add("REACHAI_MANAGED_OUTPUT_DIRECTORY=/run/reachai/output");
        env.add("REACHAI_REPOSITORY_URL=" + source.repositoryUrl());
        env.add("REACHAI_REPOSITORY_REVISION=" + source.revision());
        env.add("HOME=/run/reachai/home");
        if (properties.isAllowPlaintextInternalUrl()) {
            env.add("REACHAI_ALLOW_PLAINTEXT_INTERNAL=true");
        }
        if (StringUtils.hasText(properties.getModelRelayBaseUrl())) {
            env.add("REACHAI_MODEL_RELAY_BASE_URL=" + properties.getModelRelayBaseUrl().trim());
        }

        ObjectNode labels = root.putObject("Labels");
        labels.put("app.kubernetes.io/name", "reachai-managed-executor");
        labels.put("app.kubernetes.io/component", "worker");
        labels.put("reachai.ai/managed-execution", sha256(request.executionId()).substring(0, 32));
        labels.put("reachai.ai/executor-provider", provider.toLowerCase(Locale.ROOT));

        ObjectNode hostConfig = root.putObject("HostConfig");
        hostConfig.put("ReadonlyRootfs", true);
        hostConfig.put("Privileged", false);
        hostConfig.put("NetworkMode", validatedNetwork(properties.getIsolatedNetwork()));
        hostConfig.putArray("CapDrop").add("ALL");
        hostConfig.putArray("SecurityOpt").add("no-new-privileges:true");

        long memoryBytes = Math.max(256L, Math.min(32_768L, properties.getMemoryMb())) * 1024L * 1024L;
        long nanoCpus = (long) (Math.max(0.25D, Math.min(16.0D, properties.getCpus())) * 1_000_000_000L);
        int pidsLimit = Math.max(32, Math.min(4_096, properties.getPidsLimit()));
        long workspaceBytes = Math.max(256L, Math.min(32_768L, properties.getWorkspaceTmpfsMb())) * 1024L * 1024L;

        hostConfig.put("Memory", memoryBytes);
        hostConfig.put("MemorySwap", memoryBytes);
        hostConfig.put("NanoCpus", nanoCpus);
        hostConfig.put("PidsLimit", pidsLimit);
        hostConfig.put("AutoRemove", false);

        ObjectNode tmpfs = hostConfig.putObject("Tmpfs");
        tmpfs.put("/workspace", "rw,nosuid,nodev,size=" + workspaceBytes + ",uid=" + WORKER_UID + ",gid=" + WORKER_GID);
        tmpfs.put("/run/reachai", "rw,noexec,nosuid,nodev,size=268435456,uid=" + WORKER_UID + ",gid=" + WORKER_GID);
        tmpfs.put("/tmp", "rw,nosuid,nodev,size=536870912,uid=" + WORKER_UID + ",gid=" + WORKER_GID);
        return root;
    }

    private void validateConfiguration() {
        validatedImage(properties.getWorkerImage());
        validatedNetwork(properties.getIsolatedNetwork());
        validatedRuntimeUrl(properties.getRuntimeBaseUrl(), properties.isAllowPlaintextInternalUrl());
    }

    private static String validatedImage(String raw) {
        if (!StringUtils.hasText(raw) || raw.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Managed Docker workerImage is required");
        }
        return raw.trim();
    }

    private static String validatedNetwork(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw new IllegalArgumentException("Managed Docker isolatedNetwork is required");
        }
        String trimmed = raw.trim();
        if (Set.of("host", "container", "default").contains(trimmed.toLowerCase(Locale.ROOT))
                || trimmed.toLowerCase(Locale.ROOT).startsWith("container:")
                || !trimmed.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}")) {
            throw new IllegalArgumentException(
                    "Managed Docker isolatedNetwork must be an explicit isolated bridge network (never host)");
        }
        return trimmed;
    }

    private static String validatedRuntimeUrl(String raw, boolean allowPlaintext) {
        if (!StringUtils.hasText(raw)) {
            throw new IllegalArgumentException("Managed Docker runtimeBaseUrl is required");
        }
        URI uri = URI.create(raw.trim());
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"https".equals(scheme) && !(allowPlaintext && "http".equals(scheme))) {
            throw new IllegalArgumentException(
                    "Managed Docker runtimeBaseUrl must use https:// (or explicit allowPlaintextInternalUrl for internal Docker network)");
        }
        if (!StringUtils.hasText(uri.getHost()) || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Managed Docker runtimeBaseUrl is invalid");
        }
        return raw.trim();
    }

    static String containerName(String executionId) {
        return "reachai-mex-" + sha256(executionId).substring(0, 24);
    }

    private static String dnsLabel(String value, String field) {
        if (value == null || !value.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")) {
            throw new IllegalArgumentException(field + " is not a valid container identifier");
        }
        return value;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
