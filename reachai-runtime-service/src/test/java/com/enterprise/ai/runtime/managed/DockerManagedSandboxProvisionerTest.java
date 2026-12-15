package com.enterprise.ai.runtime.managed;

import com.enterprise.ai.runtime.managed.ManagedDockerEngineClient.DockerApiException;
import com.enterprise.ai.runtime.managed.ManagedDockerEngineClient.TarEntry;
import com.enterprise.ai.runtime.managed.ManagedSandboxProvisioner.CleanupRequest;
import com.enterprise.ai.runtime.managed.ManagedSandboxProvisioner.ProvisioningRequest;
import com.enterprise.ai.runtime.managed.ManagedSandboxProvisioner.SandboxHandle;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

class DockerManagedSandboxProvisionerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void provisionsHardenedIsolatedDockerContainerWithTarInjectedTokenAndOpenCodeProvider() throws Exception {
        ManagedDockerEngineClient docker = mock(ManagedDockerEngineClient.class);
        DockerManagedSandboxProvisioner provisioner = new DockerManagedSandboxProvisioner(
                docker,
                properties(),
                registry(),
                objectMapper);
        ProvisioningRequest request = new ProvisioningRequest(
                "mex_1234567890abcdef",
                "secret-worker-bootstrap-token-do-not-leak-in-env",
                "tenant-1",
                "ORDER_SERVICE",
                "AGENT_DELEGATION",
                "acv:1:trace:abc",
                "OPENCODE",
                "ANALYZE_READONLY",
                "PROJECT_DEFAULT",
                900);

        SandboxHandle handle = provisioner.provision(request);
        assertThat(handle.sandboxRef()).startsWith("reachai-mex-");

        ArgumentCaptor<JsonNode> specCaptor = ArgumentCaptor.forClass(JsonNode.class);
        verify(docker).createContainer(eq(handle.sandboxRef()), specCaptor.capture());
        JsonNode spec = specCaptor.getValue();

        assertThat(spec.path("User").asText()).isEqualTo("65532:65532");
        assertThat(spec.path("Env").toString())
                .contains("REACHAI_MANAGED_EXECUTOR_PROVIDER=OPENCODE")
                .doesNotContain(request.workerBootstrapToken());
        assertThat(spec.at("/HostConfig/ReadonlyRootfs").asBoolean()).isTrue();
        assertThat(spec.at("/HostConfig/Privileged").asBoolean(true)).isFalse();
        assertThat(spec.at("/HostConfig/NetworkMode").asText()).isEqualTo("reachai-sandbox-net");
        assertThat(spec.at("/HostConfig/CapDrop/0").asText()).isEqualTo("ALL");
        assertThat(spec.at("/HostConfig/SecurityOpt/0").asText()).isEqualTo("no-new-privileges:true");
        assertThat(spec.at("/HostConfig/PidsLimit").asInt()).isEqualTo(256);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, TarEntry>> archiveCaptor = ArgumentCaptor.forClass(Map.class);
        assertThat(spec.path("Volumes").path("/app/.reachai-bootstrap").isObject()).isTrue();
        verify(docker).putArchive(eq(handle.sandboxRef()), eq("/app/.reachai-bootstrap"), archiveCaptor.capture());
        Map<String, TarEntry> files = archiveCaptor.getValue();
        assertThat(files).containsOnlyKeys("token", "acceptance-commands.json");
        assertThat(new String(files.get("token").content(), StandardCharsets.UTF_8))
                .isEqualTo(request.workerBootstrapToken());
        assertThat(files.get("token").mode()).isEqualTo(0400);

        byte[] tarBytes = ManagedDockerEngineClient.buildPosixTar(files);
        assertThat(tarBytes.length).isGreaterThan(1536);
        assertThat(new String(tarBytes, StandardCharsets.ISO_8859_1)).contains("ustar");

        verify(docker).startContainer(handle.sandboxRef());

        provisioner.cleanup(new CleanupRequest(request.executionId(), handle.sandboxRef()));
        verify(docker).removeContainerForce(handle.sandboxRef());
    }

    @Test
    void rejectsHostNetworkModeAndDoesNotRemoveAConflictingContainer() {
        ManagedDockerSandboxProperties invalidProps = properties();
        invalidProps.setIsolatedNetwork("host");
        ManagedDockerEngineClient docker = mock(ManagedDockerEngineClient.class);
        assertThatThrownBy(() -> new DockerManagedSandboxProvisioner(
                docker, invalidProps, registry(), objectMapper))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("never host");

        doThrow(new DockerApiException(409, "DOCKER_CONTAINER_CONFLICT"))
                .when(docker).createContainer(any(), any());
        DockerManagedSandboxProvisioner provisioner = new DockerManagedSandboxProvisioner(
                docker, properties(), registry(), objectMapper);
        ProvisioningRequest request = new ProvisioningRequest(
                "mex_retry_409",
                "secret-worker-bootstrap-token-409-recovery",
                "tenant-1",
                "ORDER_SERVICE",
                "AGENT_DELEGATION",
                "acv:1:trace:def",
                "CODEX",
                "ANALYZE_READONLY",
                "PROJECT_DEFAULT",
                600);
        assertThatThrownBy(() -> provisioner.provision(request)).hasMessage("DOCKER_CONTAINER_CONFLICT");
        verify(docker, never()).removeContainerForce(any());
        verify(docker, never()).putArchive(any(), any(), anyMap());
        verify(docker, never()).startContainer(any());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "REACHAI_DOCKER_TEST_IMAGE", matches = ".+")
    void realEngineBootstrapsReadOnlyContainerAndDeletesIt() throws Exception {
        var props = properties();
        props.setWorkerImage(System.getenv("REACHAI_DOCKER_TEST_IMAGE"));
        props.setIsolatedNetwork("none");
        var client = new ManagedDockerEngineClient(props, objectMapper);
        var registry = registry();
        var provisioner = new DockerManagedSandboxProvisioner(client, props, registry, objectMapper);
        String execution = "smoke-" + java.util.UUID.randomUUID();
        String name = DockerManagedSandboxProvisioner.containerName(execution);
        var request = new ProvisioningRequest(execution, "sample", "tenant-1", "ORDER_SERVICE",
                "AGENT_DELEGATION", "sample", "CODEX", "ANALYZE_READONLY", "PROJECT_DEFAULT", 60);
        var spec = provisioner.containerSpec(request, registry.requireWorkspaceSource(request.projectCode()), name);
        spec.putArray("Entrypoint").add("/bin/sh").add("-ec").add("""
                test "$(cat "$REACHAI_MANAGED_WORKER_TOKEN_FILE")" = sample
                test "$(cat "$REACHAI_MANAGED_ACCEPTANCE_COMMANDS_FILE")" = '[]'
                exec sleep 30
                """);
        client.createContainer(name, spec);
        try {
            client.putArchive(name, "/app/.reachai-bootstrap", Map.of(
                    "token", new TarEntry("sample".getBytes(StandardCharsets.UTF_8), 0400, 65532, 65532),
                    "acceptance-commands.json", new TarEntry("[]".getBytes(StandardCharsets.UTF_8), 0444, 65532, 65532)));
            client.startContainer(name);
            Thread.sleep(1000);
            assertThat(client.isRunning(name)).isTrue();
        } finally {
            provisioner.cleanup(new CleanupRequest(execution, name));
        }
        assertThat(client.isRunning(name)).isFalse();
    }

    @Test
    void reconcilesFailedStartUsingRunningStateNotExistence() throws Exception {
        ManagedDockerEngineClient docker = mock(ManagedDockerEngineClient.class);
        var provisioner = new DockerManagedSandboxProvisioner(docker, properties(), registry(), objectMapper);
        var request = new ProvisioningRequest("mex_start", "test-token", "tenant-1", "ORDER_SERVICE",
                "AGENT_DELEGATION", "example", "CODEX", "ANALYZE_READONLY", "PROJECT_DEFAULT", 600);
        String name = DockerManagedSandboxProvisioner.containerName(request.executionId());
        doThrow(new DockerApiException(500, "DOCKER_START_FAILED")).when(docker).startContainer(name);
        when(docker.isRunning(name)).thenReturn(false, true).thenThrow(new DockerApiException(500, "INSPECT_FAILED"));
        assertThatThrownBy(() -> provisioner.provision(request)).hasMessage("DOCKER_START_FAILED");
        assertThat(provisioner.provision(request).sandboxRef()).isEqualTo(name);
        assertThatThrownBy(() -> provisioner.provision(request))
                .isInstanceOf(ManagedSandboxProvisionOutcomeUnknownException.class);
        verify(docker).removeContainerForce(name);
    }

    private ManagedDockerSandboxProperties properties() {
        ManagedDockerSandboxProperties props = new ManagedDockerSandboxProperties();
        props.setApiEndpoint("unix:///var/run/docker.sock");
        props.setWorkerImage("ghcr.io/w8123/reachai-managed-worker:dev");
        props.setIsolatedNetwork("reachai-sandbox-net");
        props.setRuntimeBaseUrl("http://reachai-runtime:18604");
        props.setAllowPlaintextInternalUrl(true);
        props.setCpus(1.0D);
        props.setMemoryMb(2048);
        props.setPidsLimit(256);
        return props;
    }

    private ManagedSandboxPolicyRegistry registry() {
        String sources = """
                {
                  "ORDER_SERVICE": {
                    "type": "GIT",
                    "repositoryUrl": "https://git-proxy.internal/company/order-service.git",
                    "revision": "0123456789abcdef0123456789abcdef01234567"
                  }
                }
                """;
        String acceptance = """
                {
                  "PROJECT_DEFAULT": [
                    { "name": "unit-tests", "argv": ["mvn", "test"], "timeoutMs": 60000 }
                  ]
                }
                """;
        return new ManagedSandboxPolicyRegistry(objectMapper, sources, acceptance);
    }
}
