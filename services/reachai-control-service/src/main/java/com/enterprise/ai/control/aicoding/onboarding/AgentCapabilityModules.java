package com.enterprise.ai.control.aicoding.onboarding;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.control.client.capability.CapabilityProjectOnboardingClient;
import com.enterprise.ai.control.mcp.application.port.AgentCapabilityModulePort;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.*;

@Service
@RequiredArgsConstructor
public class AgentCapabilityModules implements AgentCapabilityModulePort {
    private final ProjectOnboardingCheckpointMapper checkpoints;
    private final CapabilityProjectOnboardingClient capability;
    private final ObjectMapper mapper;

    @Override
    public Index index(Long id, String project, boolean catalog, Set<String> rules) {
        if (!StringUtils.hasText(project)) return Index.empty();
        Map<String, Map<String, String>> groups = new LinkedHashMap<>();
        Map<String, String> titles = new LinkedHashMap<>();
        boolean complete = true;
        if (catalog || rules.stream().anyMatch(key -> key.startsWith("module:"))) {
            try {
                var checkpoint = checkpoints.selectOne(Wrappers.<ProjectOnboardingCheckpointEntity>lambdaQuery()
                        .eq(ProjectOnboardingCheckpointEntity::getProjectCode, project)
                        .eq(id != null, ProjectOnboardingCheckpointEntity::getProjectId, id));
                if (checkpoint != null && project.equals(checkpoint.getProjectCode())
                        && (id == null || id.equals(checkpoint.getProjectId()))) {
                    for (var module : mapper.readTree(checkpoint.getCheckpointJson()).path("modules")) {
                        if (!module.path("selected").asBoolean() && !"OPENED".equals(module.path("status").asText())) continue;
                        String key = module.path("moduleKey").asText("").trim();
                        if (key.isEmpty()) continue;
                        for (var item : module.path("capabilities")) {
                            String name = item.path("name").asText("").trim();
                            if (name.isBlank()) continue;
                            String ref = name.startsWith(project + ":") ? name : project + ":" + name;
                            groups.computeIfAbsent(ref, ignored -> new LinkedHashMap<>())
                                    .put(AgentCapabilityScope.module(key), module.path("moduleName").asText(key));
                            String title = item.path("title").asText("").trim();
                            if (!title.isEmpty()) titles.putIfAbsent(ref, title);
                        }
                    }
                }
            } catch (Exception unavailable) {
                if (!catalog) throw new IllegalStateException("无法核对项目接入模块", unavailable);
                complete = false;
            }
        }
        if (catalog || rules.stream().anyMatch(key -> key.startsWith("group:"))) {
            try {
                if (id == null) throw new IllegalStateException("缺少项目标识");
                var labels = capability.capabilityLabels(id);
                if (labels == null || !id.equals(labels.projectId())) throw new IllegalStateException("分类项目不匹配");
                for (var item : labels.items()) {
                    String ref = item.qualifiedName();
                    if (ref == null || !(ref.startsWith(project + ":") || ref.startsWith("http-api:" + project + ":"))) continue;
                    for (var group : item.groups()) groups.computeIfAbsent(ref, ignored -> new LinkedHashMap<>())
                            .put("group:" + group.id(), group.name());
                    if (StringUtils.hasText(item.title())) titles.putIfAbsent(ref, item.title());
                }
            } catch (RuntimeException unavailable) {
                if (!catalog) throw new IllegalStateException("无法核对项目能力分类", unavailable);
                complete = false;
            }
        }
        return new Index(groups, titles, complete);
    }
}
