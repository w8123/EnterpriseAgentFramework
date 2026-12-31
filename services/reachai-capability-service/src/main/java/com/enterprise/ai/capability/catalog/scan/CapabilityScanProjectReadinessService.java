package com.enterprise.ai.capability.catalog.scan;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.registry.CapabilitySyncLogEntity;
import com.enterprise.ai.agent.registry.CapabilitySyncLogMapper;
import com.enterprise.ai.agent.registry.ProjectInstanceEntity;
import com.enterprise.ai.agent.registry.ProjectInstanceMapper;
import com.enterprise.ai.agent.registry.RegistryCredentialEntity;
import com.enterprise.ai.agent.registry.RegistrySecurityService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reads current instance and signed callback evidence; configured endpoints are never treated as proof. */
@Service
@RequiredArgsConstructor
public class CapabilityScanProjectReadinessService {
    private final ProjectInstanceMapper projectInstanceMapper;
    private final RegistrySecurityService registrySecurityService;
    private final ObjectMapper objectMapper;
    private final CapabilitySyncLogMapper syncLogMapper;

    public Map<String, Object> readinessFacts(ScanProjectEntity project) {
        return readinessFacts(project, inspectInstances(project));
    }

    private record InstanceCheck(ProjectInstanceEntity latest, int count, int onlineCount, CallbackCheck callback,
                                 boolean uniqueOnlineTarget, LocalDateTime checkedAt) { }

    private InstanceCheck inspectInstances(ScanProjectEntity project) {
        LocalDateTime now = LocalDateTime.now();
        var online = CapabilitySdkCallbackTarget.onlineInstances(project, projectInstanceMapper, now);
        var targets = CapabilitySdkCallbackTarget.targets(project, online);
        if (targets.isEmpty()) {
            var latest = latestInstance(project);
            var configured = CapabilitySdkCallbackTarget.from(project, null);
            var check = new CallbackCheck(new SdkAccessCheckItem("SDK_SYNC_CALLBACK", "SDK 同步回调", "WARN",
                    "CONFIGURED_NOT_PROBED: 当前没有有效在线心跳，请启动业务服务后同步"
                            + (configured.url() != null && isLoopbackUrl(configured.url()) ? "（回环地址）" : ""), configured.url()), null);
            return new InstanceCheck(latest, latest == null ? 0 : 1, online.size(), check, false, now);
        }
        var target = targets.get(0);
        var check = targets.size() > 1 ? multiServiceCallbackCheck(project, targets) : sdkSyncCallbackCheck(project, target);
        boolean unique = online.size() == 1 && StringUtils.hasText(target.instance().getInstanceId())
                && StringUtils.hasText(target.url());
        return new InstanceCheck(target.instance(), targets.size(), online.size(), check, unique, now);
    }

    private Map<String, Object> readinessFacts(ScanProjectEntity project, InstanceCheck instances) {
        ProjectInstanceEntity latest = instances.latest();
        CallbackCheck callback = instances.callback();
        SdkAccessCheckItem callbackCheck = callback.item();
        boolean instanceExists = latest != null;
        boolean online = CapabilityProjectInstanceOnlineSupport.isOnline(latest, instances.checkedAt());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("schema", "capability.project-readiness-facts.v1");
        body.put("projectId", project.getId());
        body.put("projectCode", project.getProjectCode());
        body.put("instanceExists", instanceExists);
        body.put("latestInstanceId", latest == null ? null : latest.getInstanceId());
        body.put("latestInstanceStatus", CapabilityProjectInstanceOnlineSupport.statusOrNull(latest, instances.checkedAt()));
        // Instance metadata is supplied by the SDK; this is only a presentation hint,
        // never evidence of authorization or platform approval of an SDK.
        String language = CapabilitySdkCallbackTarget.languageHint(latest, objectMapper);
        body.put("sdkLanguage", language);
        body.put("lastHeartbeatAt", latest == null || latest.getLastHeartbeatAt() == null
                ? null
                : latest.getLastHeartbeatAt().toString());
        body.put("online", online);
        body.put("heartbeatOnlineThresholdMinutes", CapabilityProjectInstanceOnlineSupport.HEARTBEAT_ONLINE_MINUTES);
        body.put("instanceCount", instances.count());
        body.put("onlineInstanceCount", instances.onlineCount());
        body.put("sdkCallbackStatus", callbackCheck.status());
        body.put("sdkCallbackMessage", callbackCheck.message());
        body.put("sdkCallbackEvidence", callbackCheck.evidence());
        body.put("sdkCallbackVerifiedAt", callback.verifiedAt());
        if (instances.uniqueOnlineTarget() && online && StringUtils.hasText(language)
                && "PASS".equals(callbackCheck.status()) && callback.verifiedAt() != null) {
            addInstanceCallback(body, project, latest, language, callback);
        }
        return body;
    }

    /** URL-only and historical snapshot evidence remains valid solely at project scope. */
    private void addInstanceCallback(Map<String, Object> body, ScanProjectEntity project,
                                     ProjectInstanceEntity latest, String language, CallbackCheck callback) {
        var log = syncLogMapper.selectOne(Wrappers.<CapabilitySyncLogEntity>query()
                .select("created_at", "summary_json")
                .eq("project_id", project.getId()).eq("project_code", project.getProjectCode())
                .eq("source", "PLATFORM_CALLBACK").eq("status", "VERIFIED")
                .orderByDesc("created_at", "id").last("LIMIT 1"));
        if (log == null || log.getCreatedAt() == null || !log.getCreatedAt().toString().equals(callback.verifiedAt())
                || latest.getCreatedAt() != null && log.getCreatedAt().isBefore(latest.getCreatedAt())
                || !StringUtils.hasText(log.getSummaryJson())) return;
        try {
            JsonNode proof = objectMapper.readTree(log.getSummaryJson());
            if (!latest.getInstanceId().equals(proof.path("instanceId").textValue())
                    || !language.equals(proof.path("sdkLanguage").textValue())
                    || !callback.item().evidence().equals(proof.path("targetUrl").textValue())
                    || !StringUtils.hasText(proof.path("snapshotSyncId").textValue())) return;
            body.put("sdkCallbackInstanceId", latest.getInstanceId());
            body.put("sdkCallbackLanguage", language);
            body.put("sdkCallbackSnapshotSyncId", proof.path("snapshotSyncId").textValue());
        } catch (JsonProcessingException malformed) {
            // Never promote an unreadable project record to instance-scoped proof.
        }
    }

    public SdkAccessCheckResponse sdkAccessCheck(ScanProjectEntity entity) {
        RegistryCredentialEntity credential = registrySecurityService.findPrimaryActiveCredential(entity.getProjectCode()).orElse(null);
        boolean credentialConfigured = credential != null;
        boolean aiCodingEnabled = Boolean.TRUE.equals(entity.getAiCodingAccessEnabled())
                && StringUtils.hasText(entity.getAiCodingAccessKey());
        InstanceCheck instances = inspectInstances(entity);
        SdkAccessCheckItem sdkSyncCallbackCheck = instances.callback().item();
        Map<String, Object> facts = readinessFacts(entity, instances);
        boolean instanceExists = Boolean.TRUE.equals(facts.get("instanceExists"));
        boolean online = Boolean.TRUE.equals(facts.get("online"));
        String lastHeartbeatAt = facts.get("lastHeartbeatAt") == null ? null : String.valueOf(facts.get("lastHeartbeatAt"));
        List<SdkAccessCheckItem> checks = List.of(
                new SdkAccessCheckItem(
                        "PROJECT",
                        "项目识别",
                        "PASS",
                        "已读取项目 " + entity.getProjectCode(),
                        null),
                new SdkAccessCheckItem(
                        "REGISTRY_CREDENTIAL",
                        "注册凭据",
                        credentialConfigured ? "PASS" : "WARN",
                        credentialConfigured ? "已配置启用中的注册凭据" : "尚未配置启用中的注册凭据",
                        null),
                new SdkAccessCheckItem(
                        "AI_CODING_ACCESS",
                        "AI Coding 接入",
                        aiCodingEnabled ? "PASS" : "WARN",
                        aiCodingEnabled ? "已启用 AI Coding 接入" : "AI Coding 接入未启用",
                        null),
                sdkSyncCallbackCheck,
                new SdkAccessCheckItem(
                        "INSTANCE_HEARTBEAT",
                        "业务实例心跳",
                        online ? "PASS" : (instanceExists ? "WARN" : "FAIL"),
                        online
                                ? "业务实例在线，且最近心跳有效"
                                : (instanceExists
                                ? "业务实例已注册，但没有有效的在线心跳；请启动或重启业务服务"
                                : "尚无业务实例注册；请使用 ReachAI Starter 启动业务服务"),
                        lastHeartbeatAt));
        String codeReady;
        if (!credentialConfigured) {
            codeReady = "WARN";
        } else if (!instanceExists) {
            codeReady = "PENDING";
        } else {
            codeReady = "PASS";
        }
        String runtimeReady = online ? "PASS" : (instanceExists ? "WARN" : "FAIL");
        String sdkCallbackReady = "PASS".equals(sdkSyncCallbackCheck.status()) ? "PASS" : "PENDING";
        // Manual and AI-assisted registration share the same system checks. Sync is a resource diagnostic.
        String overall = "FAIL".equals(runtimeReady) ? "FAIL"
                : ("PASS".equals(codeReady) && "PASS".equals(runtimeReady) ? "PASS" : "WARN");
        return new SdkAccessCheckResponse(
                entity.getId(),
                entity.getProjectCode(),
                overall,
                List.of(
                        new SdkAccessReadiness("CODE_READY", "代码接入", codeReady,
                                "PASS".equals(codeReady)
                                        ? "项目接入配置已启用，且已观测到业务实例通过 ReachAI Starter 注册"
                                        : (instanceExists
                                        ? "业务实例已注册，但项目凭据尚未配置完整"
                                        : "尚未观测到业务实例通过 ReachAI Starter 注册")),
                        new SdkAccessReadiness("RUNTIME_READY", "Runtime 就绪", runtimeReady,
                                online
                                        ? "业务实例在线，且最近心跳有效"
                                        : "业务服务当前没有有效的在线心跳；请启动服务并等待心跳"),
                        new SdkAccessReadiness("SDK_CALLBACK_READY", "SDK 回调闭环", sdkCallbackReady,
                                "PASS".equals(sdkCallbackReady)
                                        ? "ReachAI 已完成签名 SDK 回调并收到能力快照"
                                        : "尚无签名 SDK 回调证据；仅配置回调地址不能视为通过")),
                checks);
    }

    private ProjectInstanceEntity latestInstance(ScanProjectEntity project) {
        return projectInstanceMapper.selectOne(
                Wrappers.<ProjectInstanceEntity>lambdaQuery()
                        .eq(ProjectInstanceEntity::getProjectId, project.getId())
                        .eq(ProjectInstanceEntity::getProjectCode, project.getProjectCode())
                        .orderByDesc(ProjectInstanceEntity::getLastHeartbeatAt)
                        .orderByDesc(ProjectInstanceEntity::getId)
                        .last("LIMIT 1"));
    }

    private record CallbackCheck(SdkAccessCheckItem item, String verifiedAt) { }

    private CallbackCheck sdkSyncCallbackCheck(ScanProjectEntity project, CapabilitySdkCallbackTarget target) {
        String targetUrl = target.url();
        if (targetUrl == null) {
            return new CallbackCheck(new SdkAccessCheckItem(
                    "SDK_SYNC_CALLBACK",
                    "SDK 同步回调",
                    "WARN",
                    "尚未配置 ReachAI 服务端可访问的 reachai.project.base-url",
                    null), null);
        }
        // Only the platform's verified outbound exchange proves that the current URL is reachable.
        var confirmed = syncLogMapper.lastVerifiedCallback(project.getId(), targetUrl);
        if (confirmed != null) {
            return new CallbackCheck(new SdkAccessCheckItem("SDK_SYNC_CALLBACK", "SDK 同步回调", "PASS",
                    "ReachAI 已核对签名回调的项目、实例和同步回执，验证时间：" + confirmed, targetUrl), confirmed.toString());
        }
        boolean loopback = isLoopbackUrl(targetUrl);
        String message = "CONFIGURED_NOT_PROBED: "
                + (loopback
                ? "已推导同步回调目标（回环地址），未主动探测可达性"
                : "已推导同步回调目标，未主动探测可达性/鉴权");
        return new CallbackCheck(new SdkAccessCheckItem(
                "SDK_SYNC_CALLBACK",
                "SDK 同步回调",
                "WARN",
                message,
                targetUrl), null);
    }

    private CallbackCheck multiServiceCallbackCheck(ScanProjectEntity project, List<CapabilitySdkCallbackTarget> targets) {
        LocalDateTime latest = null;
        Set<String> missing = new LinkedHashSet<>();
        for (CapabilitySdkCallbackTarget target : targets) {
            String url = target.url();
            if (url == null) {
                return new CallbackCheck(new SdkAccessCheckItem("SDK_SYNC_CALLBACK", "SDK 同步回调", "WARN",
                        "尚未配置 ReachAI 服务端可访问的 reachai.project.base-url", null), null);
            }
            LocalDateTime verified = syncLogMapper.lastVerifiedCallback(project.getId(), url);
            if (verified == null) missing.add(url);
            else if (latest == null || verified.isAfter(latest)) latest = verified;
        }
        if (!missing.isEmpty()) {
            return new CallbackCheck(new SdkAccessCheckItem("SDK_SYNC_CALLBACK", "SDK 同步回调", "WARN",
                    "尚无当前微服务回调地址的签名回调证据，请重新执行 SDK 同步验证", missing.iterator().next()), null);
        }
        String evidence = String.join(", ", targets.stream().map(CapabilitySdkCallbackTarget::url).toList());
        return new CallbackCheck(new SdkAccessCheckItem("SDK_SYNC_CALLBACK", "SDK 同步回调", "PASS",
                "ReachAI 已核对全部在线微服务的签名回调和同步回执", evidence),
                latest == null ? null : latest.toString());
    }

    private boolean isLoopbackUrl(String value) {
        try {
            String host = URI.create(value).getHost();
            return host != null && ("localhost".equalsIgnoreCase(host)
                    || "127.0.0.1".equals(host)
                    || "::1".equals(host));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    public record SdkAccessCheckResponse(
            Long projectId,
            String projectCode,
            String overallStatus,
            List<SdkAccessReadiness> readiness,
            List<SdkAccessCheckItem> checks
    ) {
    }

    public record SdkAccessReadiness(String key, String label, String status, String message) {
    }

    public record SdkAccessCheckItem(String key, String label, String status, String message, String evidence) {
    }

}
