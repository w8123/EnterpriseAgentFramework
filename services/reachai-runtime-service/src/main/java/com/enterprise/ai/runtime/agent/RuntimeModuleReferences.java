package com.enterprise.ai.runtime.agent;

import com.enterprise.ai.common.agent.AgentCapabilityScope;
import com.enterprise.ai.common.agent.AgentBusinessSystem;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.ReferenceQuery;
import com.enterprise.ai.common.capability.ProjectModuleCatalog.References;
import com.enterprise.ai.runtime.client.capability.RuntimeModuleClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class RuntimeModuleReferences {
    private final RuntimeAgentConfigVersionMapper configs;
    private final RuntimeModuleClient catalog;
    private final ObjectMapper mapper;

    // A locking read waits for in-flight saves. A later writer must check the key *after* its SQL write.
    @Transactional
    public References inspect(ReferenceQuery query) {
        if (query == null || query.projectId() == null || query.projectId() < 1 || query.projectCode() == null
                || query.projectCode().isBlank() || query.moduleKey() == null || !query.moduleKey().matches("m_[0-9a-f]{32}")) {
            throw new IllegalArgumentException("模块身份无效");
        }
        var rows = configs.lockModuleScopes(query.projectId(), query.projectCode());
        for (var row : rows) {
            if (!query.projectId().equals(row.projectId()) && !query.projectCode().equals(row.projectCode())) {
                try {
                    var systems = AgentBusinessSystem.read(mapper.readTree(row.configJson()).path("businessDiscovery"));
                    for (var system : systems) {
                        if (system.projectId() == query.projectId() && system.projectCode().equals(query.projectCode())
                                && system.scope().modules().containsKey(AgentCapabilityScope.PROJECT_MODULE + query.moduleKey()))
                            return new References(query, true);
                    }
                } catch (java.io.IOException invalid) {
                    throw new IllegalStateException("无法检查挂载的业务系统", invalid);
                }
                continue;
            }
            if (row.projectId() != null && !query.projectId().equals(row.projectId())
                    || !query.projectCode().equals(row.projectCode())) throw new IllegalStateException("项目身份不一致");
            if (keys(row.configJson(), row.projectCode()).contains(query.moduleKey())) return new References(query, true);
        }
        return new References(query, false);
    }

    void checkSaved(RuntimeAgentEntity agent, String config) {
        var keys = keys(config, agent.getProjectCode());
        if (keys.isEmpty()) return;
        var id = Objects.requireNonNull(agent.getProjectId());
        checkActive(id, keys);
    }

    void checkSaved(AgentBusinessSystem system) {
        checkActive(system.projectId(), system.scope().modules().keySet().stream()
                .map(key -> key.substring(AgentCapabilityScope.PROJECT_MODULE.length())).collect(Collectors.toSet()));
    }

    private void checkActive(Long id, Set<String> keys) {
        var active = catalog.activeModuleKeys(id);
        if (active == null || !id.equals(active.projectId()) || active.keys() == null || !active.keys().containsAll(keys)) {
            throw new RuntimeAgentDraftConflictException();
        }
    }

    private Set<String> keys(String raw, String project) {
        if (raw == null || raw.isBlank()) return Set.of();
        try {
            var root = mapper.readTree(raw);
            if (root == null || !root.isObject()) throw new IllegalStateException("配置无效");
            var scope = root.at("/businessDiscovery/scope");
            if (scope.isMissingNode()) return Set.of();
            var parsed = AgentCapabilityScope.parse(scope);
            if (parsed == null || !parsed.projectCode().equals(project)) throw new IllegalStateException("订阅范围无法确认");
            return parsed.modules().keySet().stream().filter(key -> key.startsWith(AgentCapabilityScope.PROJECT_MODULE))
                    .map(key -> key.substring(AgentCapabilityScope.PROJECT_MODULE.length())).collect(Collectors.toSet());
        } catch (java.io.IOException ex) {
            throw new IllegalStateException("无法检查智能体配置", ex);
        }
    }
}
