package com.enterprise.ai.capability.catalog.scan;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.capability.catalog.scan.ScanProjectEntity;
import com.enterprise.ai.agent.registry.ProjectInstanceEntity;
import com.enterprise.ai.agent.registry.ProjectInstanceMapper;
import org.springframework.util.StringUtils;

import static com.enterprise.ai.common.util.Texts.firstText;

/** The scan request and its readiness evidence must refer to the same callback endpoint. */
record CapabilitySdkCallbackTarget(ProjectInstanceEntity instance, String url) {
    static CapabilitySdkCallbackTarget resolve(ScanProjectEntity project, ProjectInstanceMapper instances) {
        ProjectInstanceEntity online = instances.selectOne(Wrappers.<ProjectInstanceEntity>lambdaQuery()
                .eq(ProjectInstanceEntity::getProjectId, project.getId())
                .eq(ProjectInstanceEntity::getProjectCode, project.getProjectCode())
                .eq(ProjectInstanceEntity::getStatus, "ONLINE")
                .orderByDesc(ProjectInstanceEntity::getLastHeartbeatAt)
                .orderByDesc(ProjectInstanceEntity::getId)
                .last("limit 1"));
        return from(project, online);
    }

    static CapabilitySdkCallbackTarget from(ScanProjectEntity project, ProjectInstanceEntity online) {
        String base = firstText(online == null ? null : online.getBaseUrl(), project.getBaseUrl());
        return new CapabilitySdkCallbackTarget(online, url(base, project.getContextPath()));
    }

    static String url(String baseUrl, String contextPath) {
        if (!StringUtils.hasText(baseUrl)) return null;
        String base = baseUrl.trim().replaceAll("/+$", "");
        String context = contextPath == null ? "" : contextPath.trim().replaceAll("^/+|/+$", "");
        return base + (context.isEmpty() ? "" : "/" + context) + "/reachai/registry/capabilities/sync";
    }
}
