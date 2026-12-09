package com.enterprise.ai.runtime.agent;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class RuntimeAgentToolReferenceService {

    private final RuntimeAgentMapper mapper;
    private final RuntimeAgentConfigService configService;
    private final RuntimeAgentSkillBindingMapper skillBindingMapper;

    @Autowired
    public RuntimeAgentToolReferenceService(RuntimeAgentMapper mapper,
                                            RuntimeAgentConfigService configService,
                                            RuntimeAgentSkillBindingMapper skillBindingMapper) {
        this.mapper = mapper;
        this.configService = configService;
        this.skillBindingMapper = skillBindingMapper;
    }

    RuntimeAgentToolReferenceService(RuntimeAgentMapper mapper, RuntimeAgentConfigService configService) {
        this(mapper, configService, null);
    }

    public List<AgentToolReference> listAgentToolReferences() {
        return mapper.selectList(Wrappers.<RuntimeAgentEntity>lambdaQuery()).stream()
                .map(entity -> {
                    List<String> workflowTools = configService.resolveActive(entity.getId())
                            .map(config -> configService.resolveActiveTools(entity.getId(), config).stream()
                                    .map(RuntimeAgentWorkflowToolEntity::getToolName)
                                    .toList())
                            .orElse(List.of());
                    return new AgentToolReference(
                            entity.getId(),
                            entity.getName(),
                            workflowTools);
                })
                .toList();
    }

    public List<SkillAgentBindingReference> listActiveSkillBindings(Long skillId) {
        if (skillId == null || skillId <= 0L || skillBindingMapper == null) {
            return List.of();
        }
        List<RuntimeAgentSkillBindingEntity> bindings = skillBindingMapper.selectList(
                Wrappers.<RuntimeAgentSkillBindingEntity>lambdaQuery()
                        .eq(RuntimeAgentSkillBindingEntity::getSkillId, skillId)
                        .orderByAsc(RuntimeAgentSkillBindingEntity::getPriority)
                        .orderByAsc(RuntimeAgentSkillBindingEntity::getId));
        if (bindings.isEmpty()) {
            return List.of();
        }
        List<String> agentIds = bindings.stream()
                .map(RuntimeAgentSkillBindingEntity::getAgentId)
                .distinct()
                .toList();
        Map<String, RuntimeAgentEntity> agents = mapper.selectList(
                        Wrappers.<RuntimeAgentEntity>lambdaQuery().in(RuntimeAgentEntity::getId, agentIds))
                .stream()
                .collect(Collectors.toMap(RuntimeAgentEntity::getId, Function.identity(), (a, b) -> a));

        List<SkillAgentBindingReference> active = new ArrayList<>();
        for (RuntimeAgentSkillBindingEntity binding : bindings) {
            RuntimeAgentEntity agent = agents.get(binding.getAgentId());
            if (agent == null || agent.getActiveConfigVersionId() == null) {
                continue;
            }
            if (!agent.getActiveConfigVersionId().equals(binding.getAgentConfigVersionId())) {
                continue;
            }
            active.add(new SkillAgentBindingReference(
                    agent.getId(),
                    agent.getName(),
                    agent.getProjectCode(),
                    binding.getAgentConfigVersionId(),
                    binding.getSkillVersionId(),
                    binding.getVersion(),
                    binding.getActivationMode(),
                    Boolean.TRUE.equals(binding.getEnabled())));
        }
        return active;
    }

    public record AgentToolReference(String agentId, String agentName, List<String> tools) {
    }

    public record SkillAgentBindingReference(
            String agentId,
            String agentName,
            String projectCode,
            Long agentConfigVersionId,
            Long skillVersionId,
            String version,
            String activationMode,
            boolean enabled) {
    }
}
