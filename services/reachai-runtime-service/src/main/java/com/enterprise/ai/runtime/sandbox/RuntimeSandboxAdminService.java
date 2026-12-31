package com.enterprise.ai.runtime.sandbox;

import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.ChangeRecord;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.CheckItem;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.EnvironmentConfig;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.Overview;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.PolicyConfig;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.SandboxConfigSnapshot;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.WorkerComponentView;
import com.enterprise.ai.runtime.sandbox.SandboxAdminModels.WorkerStatusView;
import com.enterprise.ai.runtime.sandbox.SkillSandboxWorkerRegistry.CachedInspection;
import com.enterprise.ai.runtime.sandbox.SkillSandboxWorkerRegistry.WorkerDefinition;
import com.enterprise.ai.runtime.sandbox.SkillSandboxWorkerRegistry.WorkerInspectionResult;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Application service implementing Runtime sandbox overview, active worker self-check,
 * concurrency policy updates, and multi-worker environment management.
 */
@Service
public class RuntimeSandboxAdminService {

    private static final Pattern ENV_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,47}$");
    private static final Pattern SKILL_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$");
    private static final Pattern COMPONENT_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9._+-]{0,63}$");

    private final SkillSandboxProperties baseProperties;
    private final SkillSandboxAdminProperties adminProperties;
    private final SandboxAdminConfigStore configStore;
    private final SkillSandboxWorkerRegistry workerRegistry;
    private final SandboxTaskCoordinator taskCoordinator;
    private final Clock clock;

    @Autowired
    public RuntimeSandboxAdminService(SkillSandboxProperties baseProperties,
                                      SkillSandboxAdminProperties adminProperties,
                                      SandboxAdminConfigStore configStore,
                                      SkillSandboxWorkerRegistry workerRegistry,
                                      SandboxTaskCoordinator taskCoordinator) {
        this(baseProperties, adminProperties, configStore, workerRegistry, taskCoordinator, configStore.clock());
    }

    public RuntimeSandboxAdminService(SkillSandboxProperties baseProperties,
                                      SkillSandboxAdminProperties adminProperties,
                                      SandboxAdminConfigStore configStore,
                                      SkillSandboxWorkerRegistry workerRegistry,
                                      SandboxTaskCoordinator taskCoordinator,
                                      Clock clock) {
        this.baseProperties = Objects.requireNonNull(baseProperties, "baseProperties");
        this.adminProperties = Objects.requireNonNull(adminProperties, "adminProperties");
        this.configStore = Objects.requireNonNull(configStore, "configStore");
        this.workerRegistry = Objects.requireNonNull(workerRegistry, "workerRegistry");
        this.taskCoordinator = Objects.requireNonNull(taskCoordinator, "taskCoordinator");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public Overview execute(String rawAction, String verifiedActor, String rawActorName, JsonNode payload) {
        if (!StringUtils.hasText(rawAction)) {
            throw SandboxAdminException.badRequest("缺少沙箱管理操作类型 action");
        }
        String actorName = sanitizeActorName(rawActorName);
        String action = rawAction.trim().toUpperCase(Locale.ROOT);
        return switch (action) {
            case "OVERVIEW" -> overview();
            case "CHECK" -> check();
            case "PROBE_IMAGE" -> probeImage(requireActor(verifiedActor), payload);
            case "POLICY" -> updatePolicy(requireActor(verifiedActor), actorName, payload);
            case "ENVIRONMENT" -> saveEnvironment(requireActor(verifiedActor), actorName, payload);
            case "DELETE_ENVIRONMENT" -> deleteEnvironment(requireActor(verifiedActor), actorName, payload);
            default -> throw SandboxAdminException.badRequest("不支持的沙箱管理操作：" + rawAction.trim());
        };
    }

    public Overview overview() {
        SandboxConfigSnapshot snapshot = configStore.currentSnapshot();
        return buildOverview(snapshot, false);
    }

    public Overview check() {
        SandboxConfigSnapshot snapshot = configStore.currentSnapshot();
        return buildOverview(snapshot, true);
    }

    private Overview probeImage(String actor, JsonNode payload) {
        if (!"opensandbox".equals(baseProperties.backend()) || payload == null || !payload.isObject()) {
            throw SandboxAdminException.badRequest("仅 OpenSandbox 可检测指定镜像");
        }
        rejectForbiddenEndpointFields(payload);
        String worker = textField(payload, "worker");
        WorkerDefinition def = StringUtils.hasText(worker) ? workerRegistry.worker(worker) : null;
        if (def == null) throw SandboxAdminException.badRequest("请选择预置镜像模板");
        String override = parseAndValidateEnvironmentImage(payload, "");
        workerRegistry.probeImage(def, override);
        return overview();
    }

    public Overview updatePolicy(String verifiedActor, String actorName, JsonNode payload) {
        String actor = requireActor(verifiedActor);
        String safeActorName = sanitizeActorName(actorName);
        if (payload == null || !payload.isObject()) {
            throw SandboxAdminException.badRequest("缺少并发策略请求参数");
        }
        int expectedRevision = requireInt(payload, "revision", "缺少有效的配置版本号 revision");
        JsonNode policyNode = payload.get("policy");
        if (policyNode == null || !policyNode.isObject()) {
            throw SandboxAdminException.badRequest("缺少并发策略对象 policy");
        }
        PolicyConfig nextPolicy = parseAndValidatePolicy(policyNode);

        SandboxConfigSnapshot updated = configStore.mutate(expectedRevision, current -> {
            int nextRevision = current.revision() + 1;
            String summary = "更新全局并发策略（r" + nextRevision + "）：单用户并发 "
                    + nextPolicy.limit() + "，"
                    + (nextPolicy.queue() ? "开启排队（等待 " + nextPolicy.waitSeconds() + " 秒）" : "关闭排队")
                    + "，单轮最多调用 " + nextPolicy.calls() + " 次";
            List<ChangeRecord> nextChanges = prependChange(current.changes(), actor, safeActorName, summary);
            return new SandboxConfigSnapshot(
                    nextRevision,
                    nextPolicy,
                    current.environments(),
                    nextChanges,
                    true);
        });
        return buildOverview(updated, false);
    }

    public Overview saveEnvironment(String verifiedActor, String actorName, JsonNode payload) {
        String actor = requireActor(verifiedActor);
        String safeActorName = sanitizeActorName(actorName);
        if (payload == null || !payload.isObject()) {
            throw SandboxAdminException.badRequest("缺少沙箱环境请求参数");
        }
        int expectedRevision = requireInt(payload, "revision", "缺少有效的配置版本号 revision");
        JsonNode envNode = payload.get("environment");
        if (envNode == null || !envNode.isObject()) {
            throw SandboxAdminException.badRequest("缺少沙箱环境对象 environment");
        }
        rejectForbiddenEndpointFields(envNode);

        String rawId = envNode.hasNonNull("id") ? envNode.get("id").asText("").trim() : "";
        boolean creating = rawId.isEmpty();
        if (!creating && !ENV_ID_PATTERN.matcher(rawId).matches()) {
            throw SandboxAdminException.badRequest("沙箱环境 ID 格式非法：" + rawId);
        }

        String name = textField(envNode, "name");
        if (!StringUtils.hasText(name) || name.length() > 64 || SandboxAdminConfigStore.hasControlChars(name)) {
            throw SandboxAdminException.badRequest("沙箱环境名称不能为空且长度不能超过 64 个字符");
        }

        String worker = textField(envNode, "worker");
        if (!StringUtils.hasText(worker)) {
            throw SandboxAdminException.badRequest("沙箱环境必须选择部署预置的 Worker");
        }
        if (worker.contains("://") || worker.contains("/") || worker.contains(":")) {
            throw SandboxAdminException.badRequest("仅允许选择部署预置的 Worker 标识，禁止传入地址或密钥");
        }
        WorkerDefinition workerDef = workerRegistry.worker(worker);
        if (workerDef == null) {
            throw SandboxAdminException.badRequest("未找到部署预置的 Worker：" + worker);
        }

        int max = requireInt(envNode, "max", "缺少环境最大并发数 max");
        if (max < 1 || max > 128) {
            throw SandboxAdminException.badRequest("环境最大并发数须在 1 到 128 之间");
        }
        int timeoutSec = requireInt(envNode, "timeout", "缺少脚本超时时间 timeout");
        if (timeoutSec < 1 || timeoutSec > 300) {
            throw SandboxAdminException.badRequest("脚本超时时间须在 1 到 300 秒之间");
        }
        int outKb = requireInt(envNode, "out", "缺少最大输出限制 out");
        if (outKb < 1 || outKb > 4096) {
            throw SandboxAdminException.badRequest("脚本最大输出须在 1 到 4096 KB 之间");
        }

        String image = parseAndValidateEnvironmentImage(envNode, creating ? "" : rawId);
        List<String> required = parseAndValidateRequiredComponents(envNode.get("required"));
        List<String> langs = parseAndValidateLanguages(envNode.get("lang"), workerDef);
        boolean openSandbox = "opensandbox".equals(baseProperties.backend());
        String verifiedImage = "";
        List<String> verifiedComponents = List.of();
        if (openSandbox || (!required.isEmpty() && "sidecar".equals(baseProperties.backend()))) {
            List<String> needed = new ArrayList<>(required);
            if (openSandbox) {
                var verifiedProbe = workerRegistry.cachedImage(workerDef, image);
                if (verifiedProbe == null) {
                    throw SandboxAdminException.badRequest("请先检测所选镜像，检测结果有效期为 15 分钟");
                }
                needed.addAll(langs);
                verifiedImage = StringUtils.hasText(image) ? image : workerDef.image();
                verifiedComponents = verifiedProbe.components().stream()
                        .filter(c -> c != null && c.available() && StringUtils.hasText(c.id()))
                        .map(c -> c.id().trim().toLowerCase(Locale.ROOT))
                        .distinct()
                        .toList();
            }
            List<String> missing = workerRegistry.missingComponents(workerDef, image, needed, true);
            if (!missing.isEmpty()) {
                throw SandboxAdminException.badRequest("当前环境缺少所需组件或语言，请更换运行环境后重新检测：" + String.join("、", missing));
            }
        }
        final String persistedVerifiedImage = verifiedImage;
        final List<String> persistedVerifiedComponents = verifiedComponents;
        CachedInspection cached = workerRegistry.latestCachedInspection(workerDef.id());
        WorkerStatusView live = cached == null ? null : cached.result().view();
        int timeoutLimit = live != null && live.maxTimeoutMs() != null ? live.maxTimeoutMs() : workerDef.maxTimeoutMs();
        int outputLimit = live != null && live.maxOutputBytes() != null ? live.maxOutputBytes() : workerDef.maxOutputBytes();
        if (timeoutSec * 1000 > timeoutLimit || outKb * 1024 > outputLimit) {
            throw SandboxAdminException.badRequest("超出 Worker 部署限制，单次超时最多 " + timeoutLimit / 1000
                    + " 秒，输出最多 " + outputLimit / 1024 + " KB");
        }
        List<String> skills = parseAndValidateSkills(envNode.get("skills"));

        if (!creating && SandboxAdminModels.DEFAULT_ENV_ID.equals(rawId)) {
            if (!SandboxAdminModels.DEFAULT_WORKER_ID.equals(worker)) {
                throw SandboxAdminException.badRequest("默认环境必须绑定 default Worker");
            }
            if (!skills.isEmpty()) {
                throw SandboxAdminException.badRequest("默认环境作为全局兜底环境，不能绑定指定 Skill");
            }
        }

        JsonNode version = envNode.get("version");
        if (version == null || !version.isIntegralNumber() || !version.canConvertToInt() || version.intValue() < 1
                || creating && version.intValue() != 1) {
            throw SandboxAdminException.badRequest("新环境版本必须为 1，编辑必须提供当前正整数版本");
        }
        int submittedEnvVersion = version.intValue();

        SandboxConfigSnapshot updated = configStore.mutate(expectedRevision, current -> {
            EnvironmentConfig existing = creating ? null : current.environmentsById().get(rawId);
            if (!creating && existing == null) {
                throw SandboxAdminException.notFound("未找到指定的沙箱环境：" + rawId);
            }
            if (!creating && submittedEnvVersion != existing.version()) {
                throw SandboxAdminException.conflict("沙箱环境版本已变更，请刷新后重试");
            }
            if (creating && current.environments().size() >= SandboxAdminConfigStore.MAX_ENVIRONMENTS) {
                throw SandboxAdminException.badRequest(
                        "沙箱环境数量已达上限（" + SandboxAdminConfigStore.MAX_ENVIRONMENTS + "）");
            }

            String targetId = creating ? generateUniqueEnvId(current.environmentsById().keySet()) : rawId;
            for (EnvironmentConfig other : current.environments()) {
                if (other.id().equals(targetId)) {
                    continue;
                }
                if (other.name().equalsIgnoreCase(name)) {
                    throw SandboxAdminException.badRequest("沙箱环境名称已存在：" + name);
                }
                Set<String> otherSkillsLower = new LinkedHashSet<>();
                for (String s : other.skills()) {
                    otherSkillsLower.add(s.toLowerCase(Locale.ROOT));
                }
                for (String candidateSkill : skills) {
                    if (otherSkillsLower.contains(candidateSkill.toLowerCase(Locale.ROOT))) {
                        throw SandboxAdminException.badRequest(
                                "Skill " + candidateSkill + " 已绑定到环境「" + other.name() + "」，不能重复绑定");
                    }
                }
            }

            int nextEnvVersion = creating ? 1 : existing.version() + 1;
            EnvironmentConfig savedEnv = new EnvironmentConfig(
                    targetId,
                    name,
                    workerDef.id(),
                    nextEnvVersion,
                    max,
                    timeoutSec,
                    outKb,
                    langs,
                    skills,
                    required,
                    image,
                    persistedVerifiedImage,
                    persistedVerifiedComponents);

            List<EnvironmentConfig> nextEnvironments = new ArrayList<>(current.environments().size() + (creating ? 1 : 0));
            if (creating) {
                nextEnvironments.addAll(current.environments());
                nextEnvironments.add(savedEnv);
            } else {
                for (EnvironmentConfig item : current.environments()) {
                    nextEnvironments.add(item.id().equals(targetId) ? savedEnv : item);
                }
            }

            int nextRevision = current.revision() + 1;
            String actionLabel = creating ? "新建" : "更新";
            String summary = actionLabel + "沙箱环境「" + savedEnv.name() + "」（"
                    + savedEnv.id() + " v" + savedEnv.version()
                    + "，Worker=" + savedEnv.worker()
                    + (StringUtils.hasText(savedEnv.image()) ? "，镜像=" + savedEnv.image() : "")
                    + "，最大并发=" + savedEnv.max()
                    + "，超时=" + savedEnv.timeout() + "s）";
            List<ChangeRecord> nextChanges = prependChange(current.changes(), actor, safeActorName, summary);

            return new SandboxConfigSnapshot(
                    nextRevision,
                    current.policy(),
                    nextEnvironments,
                    nextChanges,
                    true);
        });
        return buildOverview(updated, false);
    }

    public Overview deleteEnvironment(String verifiedActor, String actorName, JsonNode payload) {
        String actor = requireActor(verifiedActor);
        String safeActorName = sanitizeActorName(actorName);
        if (payload == null || !payload.isObject()) {
            throw SandboxAdminException.badRequest("缺少删除沙箱环境请求参数");
        }
        int expectedRevision = requireInt(payload, "revision", "缺少有效的配置版本号 revision");
        String targetId = textField(payload, "id");
        if (!StringUtils.hasText(targetId) || !ENV_ID_PATTERN.matcher(targetId).matches()) {
            throw SandboxAdminException.badRequest("沙箱环境 ID 格式非法");
        }
        if (SandboxAdminModels.DEFAULT_ENV_ID.equals(targetId)) {
            throw SandboxAdminException.badRequest("默认沙箱环境作为全局兜底环境，不能删除");
        }
        if (taskCoordinator.activeCountForEnvironment(targetId) > 0) {
            throw SandboxAdminException.conflict("该沙箱环境当前有正在运行或排队的任务，请等待任务结束后再删除");
        }

        SandboxConfigSnapshot updated = configStore.mutate(expectedRevision, current -> {
            EnvironmentConfig existing = current.environmentsById().get(targetId);
            if (existing == null) {
                throw SandboxAdminException.notFound("未找到指定的沙箱环境：" + targetId);
            }
            if (taskCoordinator.activeCountForEnvironment(targetId) > 0) {
                throw SandboxAdminException.conflict("该沙箱环境当前有正在运行或排队的任务，请等待任务结束后再删除");
            }
            List<EnvironmentConfig> nextEnvironments = current.environments().stream()
                    .filter(item -> !item.id().equals(targetId))
                    .toList();
            int nextRevision = current.revision() + 1;
            String summary = "删除沙箱环境「" + existing.name() + "」（"
                    + existing.id() + " v" + existing.version() + "）";
            List<ChangeRecord> nextChanges = prependChange(current.changes(), actor, safeActorName, summary);
            return new SandboxConfigSnapshot(
                    nextRevision,
                    current.policy(),
                    nextEnvironments,
                    nextChanges,
                    true);
        });
        return buildOverview(updated, false);
    }

    private Overview buildOverview(SandboxConfigSnapshot snapshot, boolean activeCheck) {
        String backend = baseProperties.backend();
        String workflowMode = adminProperties.effectiveWorkflowMode();
        String officeStorage = adminProperties.effectiveOfficeStorage();

        List<WorkerInspectionResult> workerInspections = workerRegistry.inspectAll(activeCheck);
        List<WorkerStatusView> workerViews = workerInspections.stream()
                .map(WorkerInspectionResult::view)
                .toList();
        List<CheckItem> checks = buildChecks(snapshot, backend, workflowMode, officeStorage, workerInspections);
        List<EnvironmentConfig> projectedEnvs = projectEnvironmentsForOverview(snapshot.environments(), backend);

        return new Overview(
                backend,
                workflowMode,
                officeStorage,
                snapshot.revision(),
                snapshot.policy(),
                projectedEnvs,
                workerViews,
                taskCoordinator.recentTasks(),
                snapshot.changes(),
                checks,
                workerRegistry.allowedOpenSandboxImagePrefixes(),
                workerRegistry.imageInspections(),
                taskCoordinator.hourlyMetrics());
    }

    private List<EnvironmentConfig> projectEnvironmentsForOverview(List<EnvironmentConfig> environments, String backend) {
        if (!"opensandbox".equals(backend) || environments == null || environments.isEmpty()) {
            return environments;
        }
        List<EnvironmentConfig> projected = new ArrayList<>(environments.size());
        for (EnvironmentConfig env : environments) {
            WorkerDefinition def = workerRegistry.worker(env.worker());
            String effectiveImage = StringUtils.hasText(env.image())
                    ? env.image()
                    : (def == null || def.image() == null ? "" : def.image().trim());
            if (!StringUtils.hasText(effectiveImage)) {
                projected.add(env);
                continue;
            }
            List<String> attested = workerRegistry.attestedComponents(def, env.image());
            if (!attested.isEmpty()) {
                projected.add(new EnvironmentConfig(
                        env.id(), env.name(), env.worker(), env.version(),
                        env.max(), env.timeout(), env.out(),
                        env.lang(), env.skills(), env.required(), env.image(),
                        effectiveImage, attested));
            } else if (effectiveImage.equals(env.verifiedImage()) && !env.verifiedComponents().isEmpty()) {
                projected.add(env);
            } else {
                projected.add(new EnvironmentConfig(
                        env.id(), env.name(), env.worker(), env.version(),
                        env.max(), env.timeout(), env.out(),
                        env.lang(), env.skills(), env.required(), env.image()));
            }
        }
        return List.copyOf(projected);
    }

    private List<CheckItem> buildChecks(SandboxConfigSnapshot snapshot,
                                        String backend,
                                        String workflowMode,
                                        String officeStorage,
                                        List<WorkerInspectionResult> workerInspections) {
        List<CheckItem> checks = new ArrayList<>();

        if ("disabled".equals(backend)) {
            checks.add(new CheckItem("Skill 沙箱后端", false, "Skill 脚本沙箱未启用（backend=disabled），已审核脚本不会执行"));
        } else if ("sidecar".equals(backend)) {
            if (workerRegistry.anyExecutorAvailable()) {
                checks.add(new CheckItem("Skill 沙箱后端", true,
                        "已启用 sidecar 独立沙箱后端，预置 " + workerInspections.size() + " 个 Worker"));
            } else {
                checks.add(new CheckItem("Skill 沙箱后端", false,
                        "sidecar 后端缺少有效的 Worker 服务地址或共享密钥配置"));
            }
        } else {
            boolean ready = workerRegistry.anyExecutorAvailable();
            checks.add(new CheckItem("Skill 沙箱后端", ready,
                    ready
                            ? "已启用 OpenSandbox 多镜像动态沙箱后端，预置 " + workerInspections.size() + " 个镜像模板"
                            : "OpenSandbox 后端缺少服务地址配置"));
        }

        checks.add(new CheckItem(
                "持久配置存储",
                true,
                snapshot.persistedOnDisk()
                        ? "原子配置文件正常（当前版本 r" + snapshot.revision() + "）"
                        : "当前使用默认初始配置（版本 r" + snapshot.revision() + "，尚未写入变更文件）"));

        Map<String, List<EnvironmentConfig>> envsByWorker = new LinkedHashMap<>();
        for (EnvironmentConfig env : snapshot.environments()) {
            envsByWorker.computeIfAbsent(env.worker(), ignored -> new ArrayList<>()).add(env);
        }

        Map<String, WorkerInspectionResult> inspectionByWorkerId = new LinkedHashMap<>();
        boolean multiWorker = workerInspections.size() > 1;
        for (WorkerInspectionResult wi : workerInspections) {
            WorkerStatusView view = wi.view();
            inspectionByWorkerId.put(view.id(), wi);

            if ("sidecar".equals(backend) || "opensandbox".equals(backend)) {
                List<EnvironmentConfig> boundEnvs = envsByWorker.getOrDefault(view.id(), List.of());
                String checkPrefix = "opensandbox".equals(backend) ? "模板控制面连接：" : "Worker 连通性：";
                if ("UP".equals(view.status())) {
                    StringBuilder msg = new StringBuilder(
                            "opensandbox".equals(backend) ? "控制面已连接" : "Worker 在线");
                    if (StringUtils.hasText(view.image())) {
                        msg.append("（image=").append(view.image()).append("）");
                    } else if (StringUtils.hasText(view.profile())) {
                        msg.append("（profile=").append(view.profile()).append("）");
                    }
                    if (view.maxConcurrency() != null) {
                        msg.append("，物理并发容量 ").append(view.maxConcurrency());
                        if (boundEnvs.size() > 1) {
                            msg.append("（由 ").append(boundEnvs.size()).append(" 个环境共享该物理容量）");
                        }
                    }
                    checks.add(new CheckItem(checkPrefix + view.id(), true, msg.toString()));
                } else {
                    String errMsg = StringUtils.hasText(view.message()) ? view.message() : "Worker 不可用";
                    checks.add(new CheckItem(checkPrefix + view.id(), false, errMsg));
                }
            }

            boolean prefixWorker = multiWorker && !"opensandbox".equals(backend);
            for (CheckItem workerCheck : wi.workerChecks()) {
                String checkName = prefixWorker ? "[" + view.id() + "] " + workerCheck.name() : workerCheck.name();
                checks.add(new CheckItem(checkName, workerCheck.ok(), workerCheck.message()));
            }
        }

        for (EnvironmentConfig env : snapshot.environments()) {
            WorkerDefinition def = workerRegistry.worker(env.worker());
            if (def == null) {
                checks.add(new CheckItem("环境 Worker 绑定：" + env.name(), false,
                        "环境关联的 Worker " + env.worker() + " 未在当前部署中预置"));
                continue;
            }
            if (!"sidecar".equals(backend) && !"opensandbox".equals(backend)) {
                continue;
            }
            if ("opensandbox".equals(backend) && StringUtils.hasText(env.image())
                    && !workerRegistry.allowsOpenSandboxImage(env.image())) {
                checks.add(new CheckItem("环境镜像策略：" + env.name(), false,
                        "环境配置的容器镜像不在部署允许前缀白名单内：" + env.image()));
            }
            WorkerInspectionResult wi = inspectionByWorkerId.get(env.worker());
            if (wi == null) {
                continue;
            }
            WorkerStatusView wv = wi.view();
            if ("UP".equals(wv.status()) && wv.allowedRuntimes() != null) {
                List<String> unsupportedLangs = env.lang().stream()
                        .filter(l -> !wv.allowedRuntimes().contains(l) || !def.allowsRuntime(l))
                        .toList();
                if (!unsupportedLangs.isEmpty()) {
                    checks.add(new CheckItem("环境语言范围：" + env.name(), false,
                            "环境包含超出部署或 Worker 允许上限的语言：" + String.join(", ", unsupportedLangs)));
                }
            }

            if (!env.required().isEmpty() || "opensandbox".equals(backend)) {
                boolean osb = "opensandbox".equals(backend);
                var imageTest = osb ? workerRegistry.cachedImage(def, env.image()) : null;
                List<WorkerComponentView> effectiveComponents = imageTest == null ? wv.components() : imageTest.components();
                boolean reported = osb ? imageTest != null : wi.componentsReported();
                List<String> needed = new ArrayList<>(env.required());
                if (osb) needed.addAll(env.lang());
                if (!"UP".equals(wv.status())) {
                    checks.add(new CheckItem("环境组件依赖：" + env.name(), false,
                            "Worker " + env.worker() + " 未在线，无法验证必需组件："
                                    + String.join(", ", needed)));
                } else if (!reported || effectiveComponents == null) {
                    checks.add(new CheckItem("环境组件依赖：" + env.name(), false,
                            "请先检测环境，尚未确认所需组件和语言："
                                    + String.join(", ", needed)));
                } else {
                    Set<String> availableComponents = new LinkedHashSet<>();
                    for (WorkerComponentView comp : effectiveComponents) {
                        if (comp != null && comp.available() && StringUtils.hasText(comp.id())) {
                            availableComponents.add(comp.id().trim().toLowerCase(Locale.ROOT));
                        }
                    }
                    List<String> missing = needed.stream()
                            .filter(req -> !availableComponents.contains(req.toLowerCase(Locale.ROOT)))
                            .toList();
                    if (missing.isEmpty()) {
                        checks.add(new CheckItem("环境组件依赖：" + env.name(), true,
                                "必需组件均已就绪（" + String.join(", ", needed) + "）"));
                    } else {
                        checks.add(new CheckItem("环境组件依赖：" + env.name(), false,
                                "Worker " + env.worker() + " 缺少必需组件：" + String.join(", ", missing)));
                    }
                }
            }
        }

        String workflowMsg = switch (workflowMode) {
            case "disabled" -> "Workflow Python 代码节点已关闭（disabled）";
            case "http" -> "Workflow Python 代码节点使用独立远程沙箱执行链（http）";
            default -> "Workflow Python 代码节点使用受限隔离子进程执行链（subprocess）";
        };
        checks.add(new CheckItem("Workflow Python 模式", true, workflowMsg));

        String officeMsg = switch (officeStorage) {
            case "s3" -> "办公文件存储已启用 S3 兼容对象存储（s3）";
            case "local" -> "办公文件存储已启用单实例本地工作区目录（local）";
            default -> "办公文件存储未启用（disabled）";
        };
        checks.add(new CheckItem("办公文件存储", true, officeMsg));

        return List.copyOf(checks);
    }

    private PolicyConfig parseAndValidatePolicy(JsonNode policyNode) {
        int limit = requireInt(policyNode, "limit", "缺少单用户并发上限 limit");
        if (limit < 1 || limit > 64) {
            throw SandboxAdminException.badRequest("单用户并发上限须在 1 到 64 之间");
        }
        boolean queue = requireBoolean(policyNode, "queue", "缺少排队开关 queue");
        int wait = requireInt(policyNode, "wait", "缺少排队等待超时秒数 wait");
        if (queue && (wait < 1 || wait > 300)) {
            throw SandboxAdminException.badRequest("开启排队时，等待超时秒数须在 1 到 300 之间");
        }
        if (!queue && (wait < 0 || wait > 300)) {
            throw SandboxAdminException.badRequest("排队等待超时秒数须在 0 到 300 之间");
        }
        int calls = requireInt(policyNode, "calls", "缺少单轮脚本调用次数上限 calls");
        if (calls < 1 || calls > 50) {
            throw SandboxAdminException.badRequest("单轮脚本调用次数上限须在 1 到 50 之间");
        }
        return new PolicyConfig(limit, queue, wait, calls);
    }

    private List<String> parseAndValidateLanguages(JsonNode langNode, WorkerDefinition workerDef) {
        if (langNode == null || !langNode.isArray() || langNode.isEmpty()) {
            throw SandboxAdminException.badRequest("沙箱环境至少需要启用一种脚本语言（python、node 或 shell）");
        }
        CachedInspection cached = workerRegistry.latestCachedInspection(workerDef.id());
        List<String> liveWorkerAllowed = cached != null
                && "UP".equals(cached.result().view().status())
                && cached.result().view().allowedRuntimes() != null
                ? cached.result().view().allowedRuntimes()
                : null;

        List<String> selected = new ArrayList<>();
        for (JsonNode item : langNode) {
            if (item == null || !item.isTextual() || !StringUtils.hasText(item.asText())) {
                throw SandboxAdminException.badRequest("脚本语言项不能为空");
            }
            String normalized = item.asText().trim().toLowerCase(Locale.ROOT);
            if (!SandboxAdminModels.CANONICAL_LANGUAGES.contains(normalized)) {
                throw SandboxAdminException.badRequest("不支持的脚本语言：" + normalized + "（仅支持 python、node、shell）");
            }
            if (!baseProperties.allowsRuntime(normalized)
                    || !workerDef.allowsRuntime(normalized)
                    || (liveWorkerAllowed != null && !liveWorkerAllowed.contains(normalized))) {
                throw SandboxAdminException.badRequest("脚本语言 " + normalized + " 超出了当前部署或 Worker 允许上限");
            }
            if (!selected.contains(normalized)) {
                selected.add(normalized);
            }
        }
        return SandboxAdminModels.CANONICAL_LANGUAGES.stream()
                .filter(selected::contains)
                .toList();
    }

    private static List<String> parseAndValidateSkills(JsonNode skillsNode) {
        if (skillsNode == null || skillsNode.isNull()) {
            return List.of();
        }
        if (!skillsNode.isArray()) {
            throw SandboxAdminException.badRequest("绑定 Skill 列表格式无效");
        }
        List<String> result = new ArrayList<>();
        Set<String> seenLower = new LinkedHashSet<>();
        for (JsonNode item : skillsNode) {
            if (item == null || !item.isTextual() || !StringUtils.hasText(item.asText())) {
                throw SandboxAdminException.badRequest("绑定 Skill 标识不能为空");
            }
            String trimmed = item.asText().trim();
            if (!SKILL_ID_PATTERN.matcher(trimmed).matches()) {
                throw SandboxAdminException.badRequest("Skill 标识格式无效（应为 publisher/name）：" + trimmed);
            }
            if (seenLower.add(trimmed.toLowerCase(Locale.ROOT))) {
                result.add(trimmed);
            }
        }
        return List.copyOf(result);
    }

    private static List<String> parseAndValidateRequiredComponents(JsonNode requiredNode) {
        if (requiredNode == null || requiredNode.isNull()) {
            return List.of();
        }
        if (!requiredNode.isArray()) {
            throw SandboxAdminException.badRequest("必需组件列表格式无效");
        }
        List<String> result = new ArrayList<>();
        for (JsonNode item : requiredNode) {
            if (item == null || !item.isTextual() || !StringUtils.hasText(item.asText())) {
                throw SandboxAdminException.badRequest("必需组件 ID 不能为空");
            }
            String lower = item.asText().trim().toLowerCase(Locale.ROOT);
            if (!COMPONENT_ID_PATTERN.matcher(lower).matches()) {
                throw SandboxAdminException.badRequest("必需组件 ID 格式无效：" + lower);
            }
            if (!result.contains(lower)) {
                result.add(lower);
            }
        }
        return List.copyOf(result);
    }

    private String parseAndValidateEnvironmentImage(JsonNode envNode, String existingId) {
        if (envNode == null || !envNode.hasNonNull("image")) {
            return "";
        }
        if (!envNode.get("image").isTextual()) {
            throw SandboxAdminException.badRequest("容器镜像标识格式无效");
        }
        String raw = envNode.get("image").asText("").trim();
        if (raw.isEmpty()) {
            return "";
        }
        if (!"opensandbox".equals(baseProperties.backend())) {
            throw SandboxAdminException.badRequest("当前沙箱后端不支持在环境中单独指定容器镜像 URI，请选择预置 Worker");
        }
        if (SandboxAdminModels.DEFAULT_ENV_ID.equals(existingId)) {
            throw SandboxAdminException.badRequest("默认环境固定使用 default 预置镜像模板，不能单独覆盖镜像 URI");
        }
        if (SandboxAdminConfigStore.hasControlChars(raw)
                || raw.contains("://")
                || raw.contains("..")
                || raw.contains("//")
                || !SandboxAdminConfigStore.OCI_IMAGE_PATTERN.matcher(raw).matches()) {
            throw SandboxAdminException.badRequest("容器镜像 URI 格式非法（请填写标准仓库镜像标签，禁止传入 HTTP URL）：" + raw);
        }
        if (!workerRegistry.allowsOpenSandboxImage(raw)) {
            throw SandboxAdminException.badRequest(
                    "容器镜像不在部署允许的前缀白名单内：" + raw);
        }
        return raw;
    }

    private static void rejectForbiddenEndpointFields(JsonNode envNode) {
        for (String forbidden : List.of("url", "endpoint", "sharedSecret", "secret", "apiKey")) {
            if (envNode.hasNonNull(forbidden) && StringUtils.hasText(envNode.get(forbidden).asText(""))) {
                throw SandboxAdminException.badRequest("沙箱环境仅可使用部署预置 Worker，禁止传入地址或密钥");
            }
        }
    }

    private List<ChangeRecord> prependChange(List<ChangeRecord> currentChanges,
                                             String actor,
                                             String actorName,
                                             String message) {
        List<ChangeRecord> updated = new ArrayList<>(
                Math.min(SandboxAdminConfigStore.MAX_CHANGES, currentChanges.size() + 1));
        updated.add(new ChangeRecord(clock.millis(), actor, message, actorName));
        for (ChangeRecord existing : currentChanges) {
            if (updated.size() >= SandboxAdminConfigStore.MAX_CHANGES) {
                break;
            }
            updated.add(existing);
        }
        return List.copyOf(updated);
    }

    private static String sanitizeActorName(String rawActorName) {
        if (!StringUtils.hasText(rawActorName)) {
            return "";
        }
        String trimmed = rawActorName.trim();
        if (SandboxAdminConfigStore.hasControlChars(trimmed)) {
            return "";
        }
        return trimmed.length() > 64 ? trimmed.substring(0, 64) : trimmed;
    }

    private static String generateUniqueEnvId(Set<String> existingIds) {
        for (int attempt = 0; attempt < 16; attempt++) {
            String candidate = "env-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            if (!SandboxAdminModels.DEFAULT_ENV_ID.equals(candidate) && !existingIds.contains(candidate)) {
                return candidate;
            }
        }
        throw SandboxAdminException.unavailable("生成沙箱环境唯一标识失败，请重试");
    }

    private static String requireActor(String actor) {
        if (!StringUtils.hasText(actor) || SandboxAdminConfigStore.hasControlChars(actor)) {
            throw SandboxAdminException.unauthorized("缺少已验证的平台管理员身份");
        }
        return actor.trim();
    }

    private static String textField(JsonNode node, String field) {
        if (node == null || !node.hasNonNull(field) || !node.get(field).isTextual()) {
            return "";
        }
        return node.get(field).asText("").trim();
    }

    private static int requireInt(JsonNode node, String field, String missingMessage) {
        if (node == null || !node.hasNonNull(field)) {
            throw SandboxAdminException.badRequest(missingMessage);
        }
        JsonNode value = node.get(field);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw SandboxAdminException.badRequest(missingMessage);
        }
        return value.asInt();
    }

    private static boolean requireBoolean(JsonNode node, String field, String missingMessage) {
        if (node == null || !node.hasNonNull(field) || !node.get(field).isBoolean()) {
            throw SandboxAdminException.badRequest(missingMessage);
        }
        return node.get(field).asBoolean();
    }
}
