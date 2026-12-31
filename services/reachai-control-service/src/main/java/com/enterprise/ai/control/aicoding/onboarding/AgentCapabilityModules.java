package com.enterprise.ai.control.aicoding.onboarding;

import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.mcp.application.port.AgentCapabilityModulePort;
import com.enterprise.ai.control.runtime.AgentProjectModulePort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.*;

@Service
@RequiredArgsConstructor
public class AgentCapabilityModules implements AgentCapabilityModulePort {
    private final CapabilityProjectOnboardingClient capability;
    private final AgentProjectModulePort projectModules;

    @Override
    public Index index(Long id, String project, boolean catalog, Set<String> rules) {
        if (!StringUtils.hasText(project)) return Index.empty();
        Map<String, Map<String, String>> groups = new LinkedHashMap<>();
        Map<String, Map<String, String>> pageGroups = new LinkedHashMap<>();
        Map<String, String> titles = new LinkedHashMap<>();
        boolean complete = true;
        if (rules.stream().anyMatch(key -> !key.startsWith(AgentCapabilityScope.PROJECT_MODULE)))
            throw new IllegalArgumentException("请按正式业务模块选择能力");
        if (catalog || !rules.isEmpty()) {
            try {
                if (id == null) throw new IllegalStateException("缺少项目模块目录");
                projectModules.groups(id, project).forEach((key, labels) -> {
                    if (labels.size() != 1 || !labels.keySet().iterator().next().startsWith(AgentCapabilityScope.PROJECT_MODULE))
                        throw new IllegalStateException("项目模块归属不明确");
                    if (key.startsWith("PAGE:")) pageGroups.put(key, Map.copyOf(labels));
                    else if (key.startsWith("CAPABILITY:" + project + ":") || key.startsWith("CAPABILITY:http-api:" + project + ":"))
                        groups.put(key.substring("CAPABILITY:".length()), new LinkedHashMap<>(labels));
                });
            } catch (RuntimeException unavailable) {
                if (!catalog) throw new IllegalStateException("无法核对项目业务模块", unavailable);
                groups.clear();
                pageGroups.clear();
                complete = false;
            }
        }
        if (catalog) {
            try {
                if (id == null) throw new IllegalStateException("缺少项目标识");
                for (var item : capability.listProjectTools(id)) {
                    if (!project.equals(item.get("projectCode")) || !(item.get("qualifiedName") instanceof String ref)) continue;
                    if (!ref.startsWith(project + ":") && !ref.startsWith("http-api:" + project + ":")) continue;
                    if (item.get("title") instanceof String title && StringUtils.hasText(title)) titles.putIfAbsent(ref, title);
                }
            } catch (RuntimeException unavailable) {
                // Display titles do not affect project module membership.
            }
        }
        return new Index(groups, titles, complete, pageGroups);
    }
}
