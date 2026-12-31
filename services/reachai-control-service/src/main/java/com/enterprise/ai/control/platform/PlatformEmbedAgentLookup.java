package com.enterprise.ai.control.platform;

import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Finds the enabled Runtime Agent an embed request names, by id or key slug, within the project. */
final class PlatformEmbedAgentLookup {

    private PlatformEmbedAgentLookup() {
    }

    static Optional<Map<?, ?>> find(Object listAgentsBody, String projectCode, String agentId) {
        if (!(listAgentsBody instanceof List<?> agents) || !StringUtils.hasText(agentId)) {
            return Optional.empty();
        }
        for (Object item : agents) {
            if (!(item instanceof Map<?, ?> map)) {
                continue;
            }
            if ((agentId.equals(map.get("id")) || agentId.equals(map.get("keySlug")))
                    && !Boolean.FALSE.equals(map.get("enabled"))) {
                Object agentProjectCode = map.get("projectCode");
                if (StringUtils.hasText(projectCode) && agentProjectCode != null
                        && Objects.equals(projectCode, String.valueOf(agentProjectCode))) {
                    return Optional.of(map);
                }
            }
        }
        return Optional.empty();
    }
}
