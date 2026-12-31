package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.runtime.sandbox.ExecutorReleaseStore.*;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.EnvironmentConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Single-runtime installation and activation. Operator trust, version verification and routing are independent. */
@Service
public class ExecutorCatalogService {
    public static final List<String> PROVIDERS = List.of("CODEX", "OPENCODE", "DEEPSEEK_HARNESS", "ANTIGRAVITY");
    private final ExecutorReleaseStore store;
    private final ManagedExecutorPolicyPort policy;
    private final SandboxAdminConfigStore environments;
    private final SkillSandboxWorkerRegistry workers;
    private final String backend;
    private final boolean shared;
    private final AtomicBoolean changing = new AtomicBoolean();

    private java.util.function.Supplier<ManagedExecutorProvisionerSupportPort> provisioner = () -> null;

    @org.springframework.beans.factory.annotation.Autowired
    void bindProvisioner(org.springframework.beans.factory.ObjectProvider<ManagedExecutorProvisionerSupportPort> factory) {
        setProvisioner(factory::getIfAvailable);
    }

    void setProvisioner(java.util.function.Supplier<ManagedExecutorProvisionerSupportPort> provisioner) {
        this.provisioner = provisioner;
    }

    public ExecutorCatalogService(ObjectMapper mapper, ManagedExecutorPolicyPort policy,
                                  SandboxAdminConfigStore environments, SkillSandboxWorkerRegistry workers,
                                  @Value("${REACHAI_EXECUTOR_HOME:}") String directory,
                                  @Value("${reachai.runtime.managed-executor.sandbox-backend:disabled}") String backend) {
        this.policy = policy;
        this.environments = environments;
        this.workers = workers;
        this.backend = backend;
        shared = !directory.isBlank();
        Path configFile = environments.configFile();
        Path fallbackRoot = configFile != null && configFile.getParent() != null
                ? configFile.getParent().resolve("executors")
                : Path.of(System.getProperty("user.home", "."), ".reachai", "runtime-skill-sandbox-admin", "executors");
        store = new ExecutorReleaseStore(shared ? Path.of(directory) : fallbackRoot, mapper);
    }

    record Version(String version, String sha256, boolean installed, boolean available, boolean verified,
                   String environmentId, Integer environmentVersion) {}
    record Provider(String provider, String activeVersion, String previousVersion, boolean enabled,
                    boolean allowed, String reason, List<Version> versions) {}
    record Snapshot(long revision, boolean enabled, String backend, boolean canImport, List<Provider> executors,
                    String actor, String action, String changedAt) {}
    record Choice(String provider, String version, boolean ready, String environment, String reason) {}
    record Options(List<Choice> providers, boolean autoRouteEnabled) {}
    public record Selected(Pin pin, Path binary, OpenSandboxSkillSandboxExecutor executor) {}

    Snapshot snapshot() {
        State state = store.state();
        var catalog = store.catalog();
        var rows = new ArrayList<Provider>();
        for (String provider : PROVIDERS) {
            Track track = state.tracks().get(provider);
            Pin active = track == null ? null : track.active();
            boolean allowed = policy.allowsProvider(provider);
            List<Version> versions = catalog.stream().filter(r -> r.provider().equals(provider)).map(r -> {
                Pin tested = findTest(state.verified(), r);
                return new Version(r.version(), r.sha256(), store.installed(r), store.available(r),
                        tested != null && matches(tested) && store.installed(r),
                        tested == null ? null : tested.environmentId(), tested == null ? null : tested.environmentVersion());
            }).toList();
            String reason = Set.of("ANTIGRAVITY", "DEEPSEEK_HARNESS").contains(provider) ? "仅限专用本地 Worker，平台不托管个人凭据" :
                    !allowed ? "部署策略未授权" :
                    !policy.enabled() ? "托管任务调度已关闭" :
                    !"opensandbox".equals(backend) ? "当前后端不使用独立版本包" :
                    policy.maxClusterConcurrency() <= 0 ? "未分配托管并发容量" :
                    active == null || !track.enabled() ? "尚未启用" :
                    !catalog.contains(active.release()) || !store.installed(active.release()) ||
                    !state.verified().contains(active) || !matches(active) ? "版本或环境已变更，请重新检测并启用" :
                    provisioner.get() == null || !provisioner.get().supports(active)
                            || executor(active) != workers.executor("default") ? "请配置受信任的托管 Worker 镜像和出站授权" : "";
            rows.add(new Provider(provider, version(active), version(track == null ? null : track.previous()),
                    track != null && track.enabled(), allowed, reason, versions));
        }
        return new Snapshot(state.revision(), policy.enabled(), backend, shared, rows,
                state.actor(), state.action(), state.changedAt());
    }

    Options options() {
        var choices = snapshot().executors().stream().map(row -> {
            String env = row.versions().stream().filter(v -> v.version().equals(row.activeVersion()))
                    .map(Version::environmentId).filter(Objects::nonNull).findFirst().orElse("");
            var match = environments.currentSnapshot().environmentsById().get(env);
            boolean legacy = Set.of("docker", "kubernetes").contains(backend) && policy.enabled()
                    && policy.maxClusterConcurrency() > 0 && row.allowed() && Set.of("CODEX", "OPENCODE").contains(row.provider());
            return new Choice(row.provider(), legacy ? "随 Worker 镜像" : row.activeVersion(),
                    legacy || row.reason().isEmpty(), legacy || match == null ? "" : match.name(),
                    legacy ? "" : row.reason());
        }).toList();
        return new Options(choices, policy.enabled() && policy.autoRouteEnabled());
    }

    Snapshot change(String actor, JsonNode body) {
        if (!changing.compareAndSet(false, true)) throw SandboxAdminException.conflict("已有执行器操作正在进行");
        try {
            if (body == null || !body.isObject()) throw SandboxAdminException.badRequest("缺少执行器操作");
            State state = store.state();
            if (!body.path("revision").isIntegralNumber() || state.revision() != body.path("revision").asLong())
                throw SandboxAdminException.conflict("版本已变化，请刷新后再试");
            String provider = body.path("provider").asText("");
            if (!PROVIDERS.contains(provider)) throw SandboxAdminException.badRequest("未知执行器");
            String action = body.path("action").asText("");
            var tracks = new LinkedHashMap<>(state.tracks());
            var tests = new ArrayList<>(state.verified());
            Track old = tracks.getOrDefault(provider, new Track(null, null, false));
            String target = body.path("version").asText("");
            switch (action) {
                case "DISABLE" -> tracks.put(provider, new Track(old.active(), old.previous(), false));
                case "ROLLBACK" -> {
                    requireEnabled(provider, old.previous(), tests);
                    tracks.put(provider, new Track(old.previous(), old.active(), true));
                    target = version(old.previous());
                }
                case "INSTALL", "TEST", "ACTIVATE" -> {
                    String wanted = target;
                    Release release = store.catalog().stream().filter(r -> r.provider().equals(provider) && r.version().equals(wanted))
                            .findFirst().orElseThrow(() -> SandboxAdminException.badRequest("未在可信目录登记此版本"));
                    if ("INSTALL".equals(action)) {
                        store.install(release, body.path("uploadId").asText(null));
                    } else if ("TEST".equals(action)) {
                        Pin pin = pin(release, body.path("environmentId").asText(""));
                        Path path = store.verifiedBinary(release);
                        try {
                            executor(pin).testRelease(pin, path);
                        } catch (Exception failure) {
                            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
                            tests.removeIf(t -> t.equals(pin));
                            store.save(state.revision(), tracks, tests, actor, provider + " TEST_FAILED " + target);
                            throw SandboxAdminException.badRequest("执行器检测失败，请核对系统架构、运行依赖、版本和沙箱服务");
                        }
                        tests.removeIf(t -> t.release().equals(release));
                        tests.add(pin);
                    } else {
                        Pin tested = findTest(tests, release);
                        requireEnabled(provider, tested, tests);
                        tracks.put(provider, new Track(tested, tested.equals(old.active()) ? old.previous() : old.active(), true));
                    }
                }
                default -> throw SandboxAdminException.badRequest("不支持的执行器操作");
            }
            store.save(state.revision(), tracks, tests, actor, provider + " " + action + " " + target);
            return snapshot();
        } finally {
            changing.set(false);
        }
    }

    public Selected select(String provider) {
        State state = store.state();
        Track track = state.tracks().get(provider);
        if (track == null || !track.enabled()) throw SandboxAdminException.conflict("此执行器尚未启用");
        Pin pin = track.active();
        Path binary = requireEnabled(provider, pin, state.verified());
        return new Selected(pin, binary, executor(pin));
    }

    public void reserve(String executionId, Pin pin) {
        store.reserve(executionId, pin);
    }

    public void release(String executionId) {
        store.release(executionId);
    }

    public Selected reserved(String executionId, String provider) {
        Pin pin = store.reserved(executionId);
        State state = store.state();
        Track current = state.tracks().get(provider);
        if (current == null || !current.enabled()) throw SandboxAdminException.conflict("执行器已停用");
        return new Selected(pin, requireEnabled(provider, pin, state.verified()), executor(pin));
    }

    private Path requireEnabled(String provider, Pin pin, List<Pin> tests) {
        if (!policy.allowsProvider(provider)) throw SandboxAdminException.conflict("部署策略未授权该执行器");
        if (pin == null || !provider.equals(pin.release().provider()) || !tests.contains(pin) || !matches(pin))
            throw SandboxAdminException.conflict("没有有效检测结果，请在目标环境重新检测");
        return store.verifiedBinary(pin.release());
    }

    private Pin pin(Release release, String id) {
        EnvironmentConfig env = environments.currentSnapshot().environmentsById().get(id);
        if (env == null) throw SandboxAdminException.badRequest("请选择已发布的运行环境");
        var def = workers.worker(env.worker());
        if (def == null) throw SandboxAdminException.conflict("环境绑定的 Worker 不存在");
        String image = StringUtils.hasText(env.image()) ? env.image() : def.image();
        if (image == null || !image.matches(".+@sha256:[a-f0-9]{64}") || !workers.allowsOpenSandboxImage(image))
            throw SandboxAdminException.badRequest("请使用允许范围内按 SHA256 固定的 OpenSandbox 镜像");
        return new Pin(release, id, env.version(), image);
    }

    private OpenSandboxSkillSandboxExecutor executor(Pin pin) {
        var env = environments.currentSnapshot().environmentsById().get(pin.environmentId());
        if (env == null || !matches(pin) || !(workers.executor(env.worker()) instanceof OpenSandboxSkillSandboxExecutor osb))
            throw SandboxAdminException.conflict("请先连接 OpenSandbox 并重新检测目标环境");
        return osb;
    }

    private boolean matches(Pin p) {
        try { return p.equals(pin(p.release(), p.environmentId())); }
        catch (SandboxAdminException e) { return false; }
    }

    private static String version(Pin p) { return p == null ? "" : p.release().version(); }
    private static Pin findTest(List<Pin> tests, Release r) {
        return tests.stream().filter(p -> r.equals(p.release())).findFirst().orElse(null);
    }
}
