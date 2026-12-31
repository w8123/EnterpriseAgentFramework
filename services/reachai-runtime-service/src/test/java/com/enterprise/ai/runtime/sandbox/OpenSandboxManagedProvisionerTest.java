package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.runtime.managed.ManagedExecutionException;
import com.enterprise.ai.runtime.managed.ManagedSandboxPolicyRegistry;
import com.enterprise.ai.runtime.managed.ManagedSandboxProvisioner.*;
import com.enterprise.ai.runtime.managed.OpenSandboxManagedProvisioner;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OpenSandboxManagedProvisionerTest {
    static final String IMAGE = "registry.example/worker@sha256:" + "a".repeat(64);
    static final String ID = "mex_" + "f".repeat(32);
    private final ExecutorCatalogService catalog = mock(ExecutorCatalogService.class);
    private final ManagedSandboxPolicyRegistry policies = mock(ManagedSandboxPolicyRegistry.class);
    private final SkillSandboxWorkerRegistry workers = mock(SkillSandboxWorkerRegistry.class);
    private final OpenSandboxSkillSandboxExecutor osb = mock(OpenSandboxSkillSandboxExecutor.class);
    private final ExecutorReleaseStore.Pin pin = new ExecutorReleaseStore.Pin(
            new ExecutorReleaseStore.Release("CODEX", "1.0.0", "a".repeat(64)), "default", 1, IMAGE);

    private OpenSandboxManagedProvisioner provisioner(String allowedImage) {
        when(workers.executor("default")).thenReturn(osb);
        var selected = new ExecutorCatalogService.Selected(pin, Path.of("binary"), osb);
        when(catalog.select("CODEX")).thenReturn(selected);
        when(catalog.reserved(ID, "CODEX")).thenReturn(selected);
        when(policies.requireWorkspaceSource("A")).thenReturn(new ManagedSandboxPolicyRegistry.GitWorkspaceSource(
                "https://git.example/project", "1".repeat(40), null));
        when(policies.acceptanceCommandsJson("A", "PROJECT_DEFAULT")).thenReturn("[]");
        return new OpenSandboxManagedProvisioner(catalog, policies, workers,
                "https://runtime.example", "https://relay.example/v1", allowedImage, "runtime.example,relay.example,git.example");
    }

    @Test void rejectsOrdinarySkillImageBeforeDisclosingWorkerToken() {
        var p = provisioner("registry.example/worker@sha256:" + "b".repeat(64));
        assertThatThrownBy(() -> p.prepare(ID, "A", "CODEX", "PROJECT_DEFAULT"))
                .isInstanceOf(ManagedExecutionException.class);
        verifyNoInteractions(osb);
    }

    @Test void usesReservationAndOnlyApprovedEndpoints() throws Exception {
        var p = provisioner(IMAGE);
        p.prepare(ID, "A", "CODEX", "PROJECT_DEFAULT");
        verify(catalog).reserve(ID, pin);
        when(osb.startManagedWorker(any(), anyInt(), anyList(), anyMap(), anyString(), anyString(), anyString()))
                .thenReturn("box-id");
        var req = new ProvisioningRequest(ID,"test-token","t","A","WORKFLOW_NODE","r","CODEX",
                "ANALYZE_READONLY","PROJECT_DEFAULT",600);
        assertThat(p.provision(req).sandboxRef()).isEqualTo("box-id");
        verify(osb).startManagedWorker(any(), eq(600 + 7200 + 180), eq(List.of(
                Map.of("action","allow","target","git.example"),
                Map.of("action","allow","target","relay.example"),
                Map.of("action","allow","target","runtime.example"))),
                argThat(env -> "/tmp/reachai-bin/executor".equals(env.get("REACHAI_EXECUTOR_BINARY"))
                        && !env.containsValue("test-token")), eq("test-token"), eq("[]"), contains("remote-cli.js"));
        p.cleanup(new CleanupRequest(ID, "box-id"));
        verify(osb).destroyManagedWorker("box-id");
    }
}
