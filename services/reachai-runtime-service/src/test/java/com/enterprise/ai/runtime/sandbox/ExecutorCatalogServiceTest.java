package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.runtime.managed.ManagedExecutorProperties;
import com.enterprise.ai.runtime.sandbox.ExecutorCatalogService.Choice;
import com.enterprise.ai.runtime.sandbox.ExecutorCatalogService.Provider;
import com.enterprise.ai.runtime.sandbox.ExecutorCatalogService.Selected;
import com.enterprise.ai.runtime.sandbox.ExecutorCatalogService.Snapshot;
import com.enterprise.ai.runtime.sandbox.ExecutorCatalogService.Version;
import com.enterprise.ai.runtime.sandbox.ExecutorReleaseStore.Pin;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.EnvironmentConfig;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.PolicyConfig;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.SandboxConfigSnapshot;
import com.enterprise.ai.runtime.sandbox.SkillSandboxWorkerRegistry.WorkerDefinition;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ExecutorCatalogServiceTest {

    private static final String IMAGE_V1 = "registry.example.com/reachai-sandbox@sha256:" + "a".repeat(64);
    private static final String IMAGE_V2 = "registry.example.com/reachai-sandbox@sha256:" + "b".repeat(64);
    private static final byte[] BIN_V1 = "#!/bin/sh\necho codex-1.0.0\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] BIN_V2 = "#!/bin/sh\necho codex-1.1.0\n".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path home;

    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private ManagedExecutorProperties policy;
    private SandboxAdminConfigStore environments;
    private SkillSandboxWorkerRegistry workers;
    private OpenSandboxSkillSandboxExecutor executor;
    private SandboxConfigSnapshot envSnapshot;
    private ExecutorCatalogService service;
    private String shaV1;
    private String shaV2;

    @BeforeEach
    void setUp() throws Exception {
        shaV1 = sha256(BIN_V1);
        shaV2 = sha256(BIN_V2);
        writeTrustedCatalog(List.of(
                Map.of("provider", "CODEX", "version", "1.0.0", "sha256", shaV1),
                Map.of("provider", "CODEX", "version", "1.1.0", "sha256", shaV2)));

        policy = mock(ManagedExecutorProperties.class);
        when(policy.enabled()).thenReturn(true);
        when(policy.maxClusterConcurrency()).thenReturn(4);
        when(policy.allowsProvider(anyString())).thenReturn(true);

        envSnapshot = snapshotWithImage(IMAGE_V1);
        environments = mock(SandboxAdminConfigStore.class);
        when(environments.currentSnapshot()).thenAnswer(inv -> envSnapshot);

        executor = mock(OpenSandboxSkillSandboxExecutor.class);
        workers = mock(SkillSandboxWorkerRegistry.class);
        when(workers.worker("default")).thenReturn(new WorkerDefinition(
                "default", "", "", Set.of("python", "node", "shell"),
                60_000, 262_144, IMAGE_V1, "full", Set.of(), "2", "4Gi"));
        when(workers.allowsOpenSandboxImage(anyString())).thenReturn(true);
        when(workers.executor("default")).thenReturn(executor);

        service = new ExecutorCatalogService(
                mapper, policy, environments, workers, home.toString(), "opensandbox");
        var provisioner = mock(ManagedExecutorProvisionerSupportPort.class);
        when(provisioner.supports(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        service.setProvisioner(() -> provisioner);
    }

    @Test
    void installTestActivateRollbackAndDisableLifecycle() throws Exception {
        Snapshot initial = service.snapshot();
        assertThat(initial.enabled()).isTrue();
        assertThat(initial.backend()).isEqualTo("opensandbox");
        assertThat(initial.canImport()).isTrue();
        Provider initialCodex = provider(initial, "CODEX");
        assertThat(initialCodex.enabled()).isFalse();
        assertThat(initialCodex.reason()).isEqualTo("尚未启用");
        assertThat(initialCodex.versions()).extracting(Version::version).containsExactly("1.0.0", "1.1.0");
        assertThat(version(initial, "CODEX", "1.0.0").sha256()).isEqualTo(shaV1);
        assertThat(version(initial, "CODEX", "1.1.0").sha256()).isEqualTo(shaV2);
        assertThat(version(initial, "CODEX", "1.0.0").installed()).isFalse();

        // Install v1 from incoming offline UUID
        String uploadV1 = stageIncoming(BIN_V1);
        Snapshot installedV1 = service.change("ops", request(initial.revision(), "CODEX", "INSTALL")
                .put("version", "1.0.0")
                .put("uploadId", uploadV1));
        assertThat(installedV1.revision()).isEqualTo(initial.revision() + 1);
        assertThat(installedV1.actor()).isEqualTo("ops");
        assertThat(installedV1.action()).isEqualTo("CODEX INSTALL 1.0.0");
        assertThat(version(installedV1, "CODEX", "1.0.0").installed()).isTrue();
        assertThat(version(installedV1, "CODEX", "1.0.0").verified()).isFalse();

        // Activation requires a prior passing test
        assertThatThrownBy(() -> service.change("ops", request(installedV1.revision(), "CODEX", "ACTIVATE")
                .put("version", "1.0.0")))
                .isInstanceOf(SandboxAdminException.class)
                .hasMessageContaining("没有有效检测结果");

        // Test v1 via mocked OpenSandbox executor
        Snapshot testedV1 = service.change("ops", request(installedV1.revision(), "CODEX", "TEST")
                .put("version", "1.0.0")
                .put("environmentId", "env-1"));
        ArgumentCaptor<Pin> pinCaptor = ArgumentCaptor.forClass(Pin.class);
        ArgumentCaptor<Path> binaryCaptor = ArgumentCaptor.forClass(Path.class);
        verify(executor).testRelease(pinCaptor.capture(), binaryCaptor.capture());
        assertThat(pinCaptor.getValue().release().version()).isEqualTo("1.0.0");
        assertThat(pinCaptor.getValue().environmentId()).isEqualTo("env-1");
        assertThat(pinCaptor.getValue().environmentVersion()).isEqualTo(1);
        assertThat(pinCaptor.getValue()).isEqualTo(new Pin(pinCaptor.getValue().release(), "env-1", 1, IMAGE_V1));
        assertThat(Files.readAllBytes(binaryCaptor.getValue())).isEqualTo(BIN_V1);
        Version testedV1View = version(testedV1, "CODEX", "1.0.0");
        assertThat(testedV1View.verified()).isTrue();
        assertThat(testedV1View.environmentId()).isEqualTo("env-1");
        assertThat(testedV1View.environmentVersion()).isEqualTo(1);

        // Activate v1
        Snapshot activatedV1 = service.change("ops", request(testedV1.revision(), "CODEX", "ACTIVATE")
                .put("version", "1.0.0"));
        Provider activeCodexV1 = provider(activatedV1, "CODEX");
        assertThat(activeCodexV1.enabled()).isTrue();
        assertThat(activeCodexV1.activeVersion()).isEqualTo("1.0.0");
        assertThat(activeCodexV1.previousVersion()).isEmpty();
        assertThat(activeCodexV1.reason()).isEmpty();
        Selected selectedV1 = service.select("CODEX");
        assertThat(selectedV1.pin().release().version()).isEqualTo("1.0.0");
        assertThat(selectedV1.executor()).isSameAs(executor);
        assertThat(Files.readAllBytes(selectedV1.binary())).isEqualTo(BIN_V1);
        Choice readyChoice = choice(service.options(), "CODEX");
        assertThat(readyChoice.ready()).isTrue();
        assertThat(readyChoice.version()).isEqualTo("1.0.0");
        assertThat(readyChoice.environment()).isEqualTo("OpenSandbox Env");

        // Install, test and activate v2
        String reserved = "mex_" + "d".repeat(32);
        service.reserve(reserved, selectedV1.pin());
        Snapshot activatedV2 = installTestActivate(activatedV1.revision(), "CODEX", "1.1.0", BIN_V2);
        Provider activeCodexV2 = provider(activatedV2, "CODEX");
        assertThat(activeCodexV2.activeVersion()).isEqualTo("1.1.0");
        assertThat(activeCodexV2.previousVersion()).isEqualTo("1.0.0");
        assertThat(service.select("CODEX").pin().release().version()).isEqualTo("1.1.0");

        // Rollback to v1
        assertThat(service.reserved(reserved, "CODEX").pin()).isEqualTo(selectedV1.pin());
        assertThat(Files.isRegularFile(home.resolve("jobs").resolve(reserved + ".json"))).isTrue();
        service.release(reserved);
        assertThat(Files.exists(home.resolve("jobs").resolve(reserved + ".json"))).isFalse();
        Snapshot rolledBack = service.change("ops", request(activatedV2.revision(), "CODEX", "ROLLBACK"));
        Provider rolledBackCodex = provider(rolledBack, "CODEX");
        assertThat(rolledBackCodex.enabled()).isTrue();
        assertThat(rolledBackCodex.activeVersion()).isEqualTo("1.0.0");
        assertThat(rolledBackCodex.previousVersion()).isEqualTo("1.1.0");
        assertThat(rolledBack.action()).isEqualTo("CODEX ROLLBACK 1.0.0");
        assertThat(service.select("CODEX").pin().release().version()).isEqualTo("1.0.0");

        // Disable
        Snapshot disabled = service.change("ops", request(rolledBack.revision(), "CODEX", "DISABLE"));
        Provider disabledCodex = provider(disabled, "CODEX");
        assertThat(disabledCodex.enabled()).isFalse();
        assertThat(disabledCodex.activeVersion()).isEqualTo("1.0.0");
        assertThat(disabledCodex.previousVersion()).isEqualTo("1.1.0");
        assertThat(disabledCodex.reason()).isEqualTo("尚未启用");
        assertThatThrownBy(() -> service.select("CODEX"))
                .isInstanceOf(SandboxAdminException.class)
                .hasMessageContaining("尚未启用");
    }

    @Test
    void rejectsStaleRevision() throws Exception {
        long staleRevision = service.snapshot().revision();
        String uploadV1 = stageIncoming(BIN_V1);
        Snapshot afterInstall = service.change("ops", request(staleRevision, "CODEX", "INSTALL")
                .put("version", "1.0.0")
                .put("uploadId", uploadV1));

        assertThatThrownBy(() -> service.change("ops", request(staleRevision, "CODEX", "DISABLE")))
                .isInstanceOf(SandboxAdminException.class)
                .hasMessageContaining("版本已变化");
        assertThat(service.snapshot().revision()).isEqualTo(afterInstall.revision());
    }

    @Test
    void rejectsDigestMismatchOnInstallAndTamperedBinary() throws Exception {
        long rev = service.snapshot().revision();
        String badUpload = stageIncoming("mismatched-binary-content".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.change("ops", request(rev, "CODEX", "INSTALL")
                .put("version", "1.0.0")
                .put("uploadId", badUpload)))
                .isInstanceOf(SandboxAdminException.class);
        Snapshot afterRejected = service.snapshot();
        assertThat(afterRejected.revision()).isEqualTo(rev);
        assertThat(version(afterRejected, "CODEX", "1.0.0").installed()).isFalse();

        // Install, test and activate valid binary, then corrupt it on disk
        installTestActivate(rev, "CODEX", "1.0.0", BIN_V1);
        Path installedBinary = service.select("CODEX").binary();
        installedBinary.getParent().toFile().setWritable(true);
        installedBinary.toFile().setWritable(true);
        Files.write(installedBinary, "tampered-binary".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> service.select("CODEX"))
                .isInstanceOf(SandboxAdminException.class);
    }

    @Test
    void invalidatesActiveReleaseWhenEnvironmentImageChanges() throws Exception {
        Snapshot activated = installTestActivate(service.snapshot().revision(), "CODEX", "1.0.0", BIN_V1);
        Selected beforeChange = service.select("CODEX");
        assertThat(beforeChange.pin()).isEqualTo(new Pin(beforeChange.pin().release(), "env-1", 1, IMAGE_V1));

        // Update environment to a new pinned image digest
        envSnapshot = snapshotWithImage(IMAGE_V2);

        Snapshot staleSnapshot = service.snapshot();
        assertThat(provider(staleSnapshot, "CODEX").reason()).isEqualTo("版本或环境已变更，请重新检测并启用");
        assertThat(version(staleSnapshot, "CODEX", "1.0.0").verified()).isFalse();
        assertThat(choice(service.options(), "CODEX").ready()).isFalse();
        assertThatThrownBy(() -> service.select("CODEX"))
                .isInstanceOf(SandboxAdminException.class)
                .hasMessageContaining("没有有效检测结果");
        assertThatThrownBy(() -> service.change("ops", request(activated.revision(), "CODEX", "ACTIVATE")
                .put("version", "1.0.0")))
                .isInstanceOf(SandboxAdminException.class)
                .hasMessageContaining("没有有效检测结果");

        // Re-test and re-activate against the updated image
        Snapshot retested = service.change("ops", request(activated.revision(), "CODEX", "TEST")
                .put("version", "1.0.0")
                .put("environmentId", "env-1"));
        assertThat(version(retested, "CODEX", "1.0.0").verified()).isTrue();
        Snapshot reactivated = service.change("ops", request(retested.revision(), "CODEX", "ACTIVATE")
                .put("version", "1.0.0"));
        assertThat(provider(reactivated, "CODEX").reason()).isEmpty();
        Selected afterChange = service.select("CODEX");
        assertThat(afterChange.pin()).isEqualTo(new Pin(beforeChange.pin().release(), "env-1", 1, IMAGE_V2));
        assertThat(afterChange.pin()).isNotEqualTo(beforeChange.pin());
    }

    private Snapshot installTestActivate(long rev, String provider, String version, byte[] binary) throws Exception {
        String uploadId = stageIncoming(binary);
        Snapshot installed = service.change("ops", request(rev, provider, "INSTALL")
                .put("version", version)
                .put("uploadId", uploadId));
        Snapshot tested = service.change("ops", request(installed.revision(), provider, "TEST")
                .put("version", version)
                .put("environmentId", "env-1"));
        return service.change("ops", request(tested.revision(), provider, "ACTIVATE")
                .put("version", version));
    }

    private void writeTrustedCatalog(List<Map<String, String>> releases) throws Exception {
        String json = mapper.writeValueAsString(releases);
        Files.writeString(home.resolve("releases.json"), json);
    }

    private String stageIncoming(byte[] bytes) throws Exception {
        String uploadId = UUID.randomUUID().toString();
        Path incoming = home.resolve("inbox");
        Files.createDirectories(incoming);
        Files.write(incoming.resolve(uploadId + ".upload"), bytes);
        return uploadId;
    }

    private ObjectNode request(long revision, String provider, String action) {
        return mapper.createObjectNode()
                .put("revision", revision)
                .put("provider", provider)
                .put("action", action);
    }

    private static SandboxConfigSnapshot snapshotWithImage(String image) {
        EnvironmentConfig env = new EnvironmentConfig(
                "env-1", "OpenSandbox Env", "default", 1,
                4, 60, 256,
                List.of("python", "node", "shell"), List.of(), List.of(),
                image);
        return new SandboxConfigSnapshot(
                1, new PolicyConfig(2, true, 15, 10), List.of(env), List.of(), true);
    }

    private static Provider provider(Snapshot snapshot, String name) {
        return snapshot.executors().stream()
                .filter(p -> p.provider().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static Version version(Snapshot snapshot, String providerName, String version) {
        return provider(snapshot, providerName).versions().stream()
                .filter(v -> v.version().equals(version))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void doesNotThrowWhenUnsharedAndConfigStoreHasNullConfigFile() {
        SandboxAdminConfigStore memoryOnlyStore = mock(SandboxAdminConfigStore.class);
        when(memoryOnlyStore.configFile()).thenReturn(null);
        when(memoryOnlyStore.currentSnapshot()).thenReturn(envSnapshot);

        ExecutorCatalogService unsharedService = new ExecutorCatalogService(
                mapper, policy, memoryOnlyStore, workers, "", "disabled");
        assertThat(unsharedService.snapshot().canImport()).isFalse();
    }

    @Test
    void optionsReportEffectivePlatformRoutingWithoutExposingPolicy() {
        assertThat(service.options().autoRouteEnabled()).isFalse();
        when(policy.autoRouteEnabled()).thenReturn(true);
        var view = mapper.valueToTree(service.options());
        assertThat(view.path("autoRouteEnabled").asBoolean()).isTrue();
        assertThat(view.path("providers").isArray()).isTrue();
        assertThat(view.size()).isEqualTo(2);
        when(policy.enabled()).thenReturn(false);
        assertThat(service.options().autoRouteEnabled()).isFalse();
    }

    private static Choice choice(ExecutorCatalogService.Options options, String providerName) {
        return options.providers().stream()
                .filter(c -> c.provider().equals(providerName))
                .findFirst()
                .orElseThrow();
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
