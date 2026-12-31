package com.enterprise.ai.runtime.agent;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketRecipients;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

@Component
@RequiredArgsConstructor
final class RuntimeMarketAgentDirectory implements RuntimeMarketRecipients {
    private final RuntimeAgentMapper agents;

    @Override public Owner agent(String id) {
        var row = agents.marketOwner(id);
        return row != null && id.equals(row.getId()) ? owner(row) : null;
    }

    @Override public Map<String,Owner> agents(Set<Long> projectIds, boolean enterprise) {
        if (!enterprise && projectIds.isEmpty()) return Map.of();
        var result = new LinkedHashMap<String,Owner>();
        for (var row : agents.selectList(Wrappers.<RuntimeAgentEntity>lambdaQuery()
                .select(RuntimeAgentEntity::getId, RuntimeAgentEntity::getProjectId, RuntimeAgentEntity::getProjectCode)
                .in(!enterprise, RuntimeAgentEntity::getProjectId, projectIds))) {
            var owner = owner(row);
            if (owner != null) result.put(row.getId(), owner);
        }
        return result;
    }

    private static Owner owner(RuntimeAgentEntity row) {
        if (!StringUtils.hasText(row.getId()) || row.getId().startsWith("@") || "*".equals(row.getId())) return null;
        boolean project = row.getProjectId() != null && row.getProjectId() > 0 && StringUtils.hasText(row.getProjectCode());
        return project || RuntimeAgentDependencyGuard.independent(row.getId(), row.getProjectId(), row.getProjectCode())
                ? new Owner(row.getProjectId()) : null;
    }
}
