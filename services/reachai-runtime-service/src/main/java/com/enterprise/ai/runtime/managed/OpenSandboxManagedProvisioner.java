package com.enterprise.ai.runtime.managed;

import com.enterprise.ai.runtime.sandbox.ExecutorCatalogService;
import com.enterprise.ai.runtime.sandbox.ExecutorReleaseStore;
import com.enterprise.ai.runtime.sandbox.ManagedExecutorProvisionerSupportPort;
import com.enterprise.ai.runtime.sandbox.OpenSandboxSkillSandboxExecutor;
import com.enterprise.ai.runtime.sandbox.SandboxAdminException;
import com.enterprise.ai.runtime.sandbox.SkillSandboxWorkerRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.util.*;
import java.util.stream.Collectors;

/** Only operator-approved Worker images may receive a scoped bootstrap token. */
@Component
@ConditionalOnProperty(prefix = "reachai.runtime.managed-executor", name = "sandbox-backend", havingValue = "opensandbox")
public class OpenSandboxManagedProvisioner implements ManagedSandboxProvisioner, ManagedExecutorProvisionerSupportPort {
    private static final String BOOTSTRAP = """
            set -eu
            umask 077
            mkdir -p "$HOME" /tmp/reachai-job /tmp/reachai-output
            test -r /app/dist/src/remote-cli.js
            git clone --no-checkout --filter=blob:none -- "$REACHAI_REPOSITORY_URL" /workspace
            git -C /workspace fetch --depth=1 origin "$REACHAI_REPOSITORY_REVISION"
            git -C /workspace checkout --detach "$REACHAI_REPOSITORY_REVISION"
            test "$(git -C /workspace rev-parse HEAD)" = "$REACHAI_REPOSITORY_REVISION"
            exec node /app/dist/src/remote-cli.js
            """;
    private final ExecutorCatalogService catalog;
    private final ManagedSandboxPolicyRegistry policies;
    private final SkillSandboxWorkerRegistry workers;
    private final String runtime;
    private final String relay;
    private final Set<String> images;
    private final Set<String> hosts;

    public OpenSandboxManagedProvisioner(ExecutorCatalogService catalog, ManagedSandboxPolicyRegistry policies,
            SkillSandboxWorkerRegistry workers,
            @Value("${REACHAI_MANAGED_EXECUTOR_RUNTIME_BASE_URL:}") String runtime,
            @Value("${REACHAI_MANAGED_EXECUTOR_MODEL_RELAY_BASE_URL:}") String relay,
            @Value("${REACHAI_MANAGED_EXECUTOR_APPROVED_IMAGES:}") String images,
            @Value("${REACHAI_MANAGED_EXECUTOR_EGRESS:}") String hosts) {
        this.catalog = catalog;
        this.policies = policies;
        this.workers = workers;
        this.runtime = runtime.trim();
        this.relay = relay.trim();
        this.images = csv(images);
        this.hosts = csv(hosts.toLowerCase(Locale.ROOT));
    }

    private static Set<String> csv(String value) {
        return Arrays.stream(value.split(",")).map(String::trim).filter(StringUtils::hasText).collect(Collectors.toUnmodifiableSet());
    }

    private String requireUrl(String value) {
        URI uri;
        try { uri = URI.create(value); }
        catch (IllegalArgumentException e) { throw unavailable(); }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getRawQuery() != null || uri.getFragment() != null
                || !hosts.contains(uri.getHost().toLowerCase(Locale.ROOT))) throw unavailable();
        return uri.getHost().toLowerCase(Locale.ROOT);
    }

    @Override public boolean available() {
        try {
            requireUrl(runtime);
            requireUrl(relay);
            return !images.isEmpty() && workers.executor("default") instanceof OpenSandboxSkillSandboxExecutor;
        } catch (ManagedExecutionException unavailable) { return false; }
    }

    @Override public boolean supports(ExecutorReleaseStore.Pin pin) {
        return available() && images.contains(pin.image()) && Set.of("CODEX", "OPENCODE").contains(pin.release().provider())
                && pin.image().matches(".+@sha256:[a-f0-9]{64}");
    }

    private ManagedSandboxPolicyRegistry.GitWorkspaceSource validate(ExecutorCatalogService.Selected selected, String project) {
        if (!supports(selected.pin()) || selected.executor() != workers.executor("default")) throw unavailable();
        var source = policies.requireWorkspaceSource(project);
        requireUrl(source.repositoryUrl());
        if (StringUtils.hasText(source.credentialSecretName())) throw unavailable();
        return source;
    }

    @Override public void checkWorkflow(String projectCode, String provider) {
        try {
            validate(catalog.select(provider), projectCode);
            policies.acceptanceCommandsJson(projectCode, "PROJECT_DEFAULT");
        } catch (SandboxAdminException e) { throw unavailable(); }
    }

    @Override public void prepare(String executionId, String projectCode, String provider, String acceptanceProfile) {
        try {
            var selected = catalog.select(provider);
            validate(selected, projectCode);
            policies.acceptanceCommandsJson(projectCode, acceptanceProfile);
            catalog.reserve(executionId, selected.pin());
        } catch (SandboxAdminException e) { throw unavailable(); }
    }

    @Override public SandboxHandle provision(ProvisioningRequest request) throws Exception {
        var selected = catalog.reserved(request.executionId(), request.executorProvider());
        var source = validate(selected, request.projectCode());
        var egress = java.util.stream.Stream.of(runtime, relay, source.repositoryUrl()).map(this::requireUrl)
                .distinct().sorted().map(host -> Map.of("action", "allow", "target", host)).toList();
        var env = new LinkedHashMap<String, String>();
        env.put("REACHAI_RUNTIME_BASE_URL", runtime);
        env.put("REACHAI_MODEL_RELAY_BASE_URL", relay);
        env.put("REACHAI_MANAGED_EXECUTION_ID", request.executionId());
        env.put("REACHAI_MANAGED_WORKER_ID", "osb-" + request.executionId());
        env.put("REACHAI_MANAGED_EXECUTOR_PROVIDER", request.executorProvider());
        env.put("REACHAI_MANAGED_WORKER_TOKEN_FILE", "/tmp/reachai-bin/token");
        env.put("REACHAI_MANAGED_ACCEPTANCE_COMMANDS_FILE", "/tmp/reachai-bin/acceptance.json");
        env.put("REACHAI_EXECUTOR_BINARY", "/tmp/reachai-bin/executor");
        env.put("REACHAI_OPENCODE_BINARY", "/tmp/reachai-bin/executor");
        env.put("REACHAI_MANAGED_WORKSPACE_ROOT", "/workspace");
        env.put("REACHAI_MANAGED_STATE_DIRECTORY", "/tmp/reachai-job");
        env.put("REACHAI_MANAGED_OUTPUT_DIRECTORY", "/tmp/reachai-output");
        env.put("REACHAI_REPOSITORY_URL", source.repositoryUrl());
        env.put("REACHAI_REPOSITORY_REVISION", source.revision());
        env.put("HOME", "/tmp/reachai-home");
        env.put("GIT_TERMINAL_PROMPT", "0");
        var commands = policies.acceptanceCommandsJson(request.projectCode(), request.acceptanceProfile());
        String id = selected.executor().startManagedWorker(selected, request.lifetimeSeconds(180),
                egress, env, request.workerBootstrapToken(), commands, BOOTSTRAP);
        return new SandboxHandle(id);
    }

    @Override public void cleanup(CleanupRequest request) throws Exception {
        if (StringUtils.hasText(request.sandboxRef())) {
            if (!(workers.executor("default") instanceof OpenSandboxSkillSandboxExecutor osb)) throw unavailable();
            osb.destroyManagedWorker(request.sandboxRef());
        }
        if (StringUtils.hasText(request.executionId())) {
            catalog.release(request.executionId());
        }
    }

    private static ManagedExecutionException unavailable() {
        return new ManagedExecutionException(503, "MANAGED_OPENSANDBOX_NOT_READY",
                "请检查托管 Worker 镜像、执行器版本、项目来源和 HTTPS 出站授权");
    }
}
