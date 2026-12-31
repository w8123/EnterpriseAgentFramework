package com.enterprise.ai.capability.catalog.scan;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.registry.ProjectInstanceEntity;
import com.enterprise.ai.agent.registry.ProjectInstanceMapper;
import com.enterprise.ai.capability.registry.ServicePartitionSupport;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.time.LocalDateTime;

import static com.enterprise.ai.common.util.Texts.firstText;

/** The scan request and its readiness evidence must refer to the same callback endpoint. */
record CapabilitySdkCallbackTarget(ProjectInstanceEntity instance, String url, String serviceCode) {
    static List<CapabilitySdkCallbackTarget> resolveAll(ScanProjectEntity project, ProjectInstanceMapper instances) {
        return targets(project, onlineInstances(project, instances, LocalDateTime.now()));
    }

    static List<ProjectInstanceEntity> onlineInstances(ScanProjectEntity project, ProjectInstanceMapper instances,
                                                        LocalDateTime now) {
        return instances.selectList(Wrappers.<ProjectInstanceEntity>lambdaQuery()
                .eq(ProjectInstanceEntity::getProjectId, project.getId())
                .eq(ProjectInstanceEntity::getProjectCode, project.getProjectCode())
                .eq(ProjectInstanceEntity::getStatus, "ONLINE")
                .gt(ProjectInstanceEntity::getLastHeartbeatAt,
                        now.minusMinutes(CapabilityProjectInstanceOnlineSupport.HEARTBEAT_ONLINE_MINUTES))
                .orderByDesc(ProjectInstanceEntity::getLastHeartbeatAt)
                .orderByDesc(ProjectInstanceEntity::getId)).stream()
                .filter(instance -> CapabilityProjectInstanceOnlineSupport.isOnline(instance, now))
                .filter(instance -> ServicePartitionSupport.matchesProjectMode(project, instance.getMetadataJson()))
                .filter(instance -> !Boolean.TRUE.equals(project.getSdkPartitioned()) || StringUtils.hasText(instance.getBaseUrl()))
                .toList();
    }

    static List<CapabilitySdkCallbackTarget> targets(ScanProjectEntity project, List<ProjectInstanceEntity> online) {
        var byService = new LinkedHashMap<String, CapabilitySdkCallbackTarget>();
        for (ProjectInstanceEntity instance : online) {
            var target = from(project, instance);
            byService.putIfAbsent(target.serviceCode(), target);
        }
        return List.copyOf(byService.values());
    }

    static CapabilitySdkCallbackTarget from(ScanProjectEntity project, ProjectInstanceEntity online) {
        String base = firstText(online == null ? null : online.getBaseUrl(), project.getBaseUrl());
        String serviceCode = online == null ? null : ServicePartitionSupport.instanceServiceCode(online.getMetadataJson());
        String contextPath = online == null ? project.getContextPath()
                : ServicePartitionSupport.tryExtractContextPath(online.getMetadataJson()).orElse(project.getContextPath());
        return new CapabilitySdkCallbackTarget(online, url(base, contextPath), serviceCode);
    }

    static String url(String baseUrl, String contextPath) {
        if (!StringUtils.hasText(baseUrl)) return null;
        String base = baseUrl.trim().replaceAll("/+$", "");
        String context = contextPath == null ? "" : contextPath.trim().replaceAll("^/+|/+$", "");
        return base + (context.isEmpty() ? "" : "/" + context) + "/reachai/registry/capabilities/sync";
    }

    static String languageHint(ProjectInstanceEntity instance, ObjectMapper json) {
        if (instance == null || !StringUtils.hasText(instance.getMetadataJson())) return null;
        try {
            var language = json.readTree(instance.getMetadataJson()).path("sdkLanguage");
            return language.isTextual() ? language.asText() : null;
        } catch (JsonProcessingException invalidMetadata) {
            return null;
        }
    }
}
