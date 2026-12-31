package com.enterprise.ai.runtime.agent;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.runtime.execution.market.MarketBinding;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketConditions;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketConnections.App;
import com.enterprise.ai.runtime.execution.market.RuntimeMarketReferences;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Component
@RequiredArgsConstructor
public class RuntimeMarketAgentReferences implements RuntimeMarketReferences, RuntimeMarketConditions.AgentBindings {
    private final RuntimeAgentConfigVersionMapper versions;
    private final ObjectMapper json;

    @Override public MarketBinding binding(String agentId, long version, long connectionId, boolean review) {
        String config = versions.marketConditionConfig(agentId, version, review ? 1 : 0);
        return MarketBinding.tools(json, config).stream().filter(pin -> pin.connectionId() == connectionId)
                .findFirst().orElseThrow(() -> new IllegalArgumentException("未找到对应版本的市场连接"));
    }

    @Override public List<Reference> references(Set<App> grants) {
        var ids = grants.stream().filter(a -> "AGENT".equals(a.appKind())).map(App::appId).toList();
        if (ids.isEmpty()) return List.of();
        List<Reference> result = new ArrayList<>();
        for (var version : versions.selectList(Wrappers.<RuntimeAgentConfigVersionEntity>lambdaQuery()
                .select(RuntimeAgentConfigVersionEntity::getId, RuntimeAgentConfigVersionEntity::getAgentId,
                        RuntimeAgentConfigVersionEntity::getStatus, RuntimeAgentConfigVersionEntity::getConfigJson)
                .in(RuntimeAgentConfigVersionEntity::getAgentId, ids)
                .in(RuntimeAgentConfigVersionEntity::getStatus, List.of("ACTIVE", "DRAFT"))
                .like(RuntimeAgentConfigVersionEntity::getConfigJson, "marketTools"))) {
            for (var pin : MarketBinding.tools(json, version.getConfigJson())) {
                result.add(new Reference(pin, new Binding("AGENT", version.getAgentId(), version.getStatus(),
                        version.getId(), null)));
            }
        }
        return result;
    }
}
