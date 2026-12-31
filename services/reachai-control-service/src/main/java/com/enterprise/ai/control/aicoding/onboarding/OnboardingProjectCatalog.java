package com.enterprise.ai.control.aicoding.onboarding;

import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import feign.FeignException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

import static com.enterprise.ai.control.aicoding.onboarding.ProjectOnboardingCheckpointService.text;

/** Capability reads happen before locking the checkpoint or after commit when building the view. */
@Slf4j
record OnboardingProjectCatalog(CapabilityProjectOnboardingClient capabilityClient) {
    record ProjectMeta(long projectId, String projectCode, String projectName,
                               boolean sdkBacked, String sdkLanguage,
                               boolean instanceOnline, String lastHeartbeatAt,
                               String businessPageUrl) {
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("projectId", projectId);
            m.put("projectCode", projectCode);
            m.put("projectName", projectName);
            m.put("sdkBacked", sdkBacked);
            m.put("sdkLanguage", sdkLanguage);
            m.put("instanceOnline", instanceOnline);
            m.put("lastHeartbeatAt", lastHeartbeatAt);
            m.put("businessPageUrl", businessPageUrl);
            return m;
        }
    }

    ProjectMeta requireProject(String projectCode) {
        if (!StringUtils.hasText(projectCode)) {
            throw new IllegalArgumentException("projectCode 不能为空");
        }
        String trimmed = projectCode.trim();
        Map<String, Object> raw;
        try {
            raw = capabilityClient.getProjectByCode(trimmed);
        } catch (FeignException.NotFound notFound) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "没有找到项目：" + trimmed);
        }
        Long projectId = CapabilityProjectOnboardingClient.summaryProjectId(raw);
        if (projectId == null || !trimmed.equals(raw.get("projectCode"))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "没有找到项目：" + trimmed);
        }
        String name = firstNonBlank(raw.get("name"), trimmed);
        String regStatus = firstNonBlank(raw.get("sdkRegistrationStatus"), "");
        String sdkLanguage = firstNonBlank(raw.get("sdkLanguage"), "");
        String businessPageUrl = firstNonBlank(raw.get("businessPageUrl"), "");

        Map<String, Object> readiness = Map.of();
        try {
            Map<String, Object> fetched = capabilityClient.getReadinessFacts(projectId);
            if (fetched != null) readiness = fetched;
        } catch (RuntimeException unavailable) {
            log.warn("Onboarding readiness unavailable: projectId={}, cause={}", projectId, unavailable.getClass().getSimpleName());
        }
        if (!StringUtils.hasText(sdkLanguage) && readiness.get("sdkLanguage") != null) {
            sdkLanguage = String.valueOf(readiness.get("sdkLanguage"));
        }
        boolean online = Boolean.TRUE.equals(readiness.get("online"));
        String lastHeartbeat = readiness.get("lastHeartbeatAt") == null ? null : String.valueOf(readiness.get("lastHeartbeatAt"));
        boolean sdkBacked = online
                || StringUtils.hasText(sdkLanguage)
                || StringUtils.hasText(regStatus);

        return new ProjectMeta(projectId, trimmed, name, sdkBacked,
                StringUtils.hasText(sdkLanguage) ? sdkLanguage : null,
                online, lastHeartbeat, businessPageUrl);
    }

    @SuppressWarnings("unchecked")
    List<Map<String, Object>> methods(long projectId, ObjectNode root) {
        if (root == null) return List.of();
        List<String> names = new ArrayList<>();
        for (JsonNode mod : root.path("modules")) {
            if (!mod.path("selected").asBoolean(false)) continue;
            for (JsonNode cap : mod.path("capabilities")) {
                String name = text(cap.get("name"));
                if (!name.isEmpty()) names.add(name);
            }
        }
        List<String> distinct = names.stream().distinct().toList();
        List<Map<String, Object>> result = new ArrayList<>();
        try {
            for (int i = 0; i < distinct.size(); i += 50) {
                List<String> batch = distinct.subList(i, Math.min(i + 50, distinct.size()));
                var response = capabilityClient.getBusinessMethodStates(projectId, batch);
                if (response == null || !(response.get("items") instanceof List<?> rows)) return List.of();
                for (Object item : rows) {
                    if (item instanceof Map<?, ?> row && batch.contains(row.get("name"))
                            && !"REMOVED".equals(row.get("state")) && !"REMOVED".equals(row.get("status")))
                        result.add((Map<String, Object>) row);
                }
            }
            return result;
        } catch (RuntimeException unavailable) {
            log.warn("Onboarding coverage unavailable: projectId={}, cause={}", projectId, unavailable.getClass().getSimpleName());
            return List.of();
        }
    }

    static String firstNonBlank(Object... candidates) {
        for (Object c : candidates) {
            if (c != null) {
                String s = String.valueOf(c).trim();
                if (!s.isEmpty() && !"null".equalsIgnoreCase(s)) return s;
            }
        }
        return null;
    }

}
