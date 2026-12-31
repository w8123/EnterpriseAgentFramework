package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.enterprise.ai.agent.graph.GraphSpec;
import com.enterprise.ai.runtime.execution.market.MarketBinding;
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
public class RuntimeMarketWorkflowReferences implements RuntimeMarketReferences {
    private final RuntimeWorkflowDefinitionMapper drafts;
    private final RuntimeWorkflowVersionMapper versions;
    private final ObjectMapper json;

    @Override public List<Reference> references(Set<App> grants) {
        var ids = grants.stream().filter(a -> "WORKFLOW".equals(a.appKind())).map(App::appId).toList();
        if (ids.isEmpty()) return List.of();
        List<Reference> result = new ArrayList<>();
        for (var draft : drafts.selectList(Wrappers.<RuntimeWorkflowDefinitionEntity>lambdaQuery()
                .select(RuntimeWorkflowDefinitionEntity::getId, RuntimeWorkflowDefinitionEntity::getGraphSpecJson)
                .in(RuntimeWorkflowDefinitionEntity::getId, ids)
                .like(RuntimeWorkflowDefinitionEntity::getGraphSpecJson, "marketBinding"))) {
            collect(result, draft.getId(), null, draft.getGraphSpecJson());
        }
        for (var active : versions.selectList(Wrappers.<RuntimeWorkflowVersionEntity>lambdaQuery()
                .select(RuntimeWorkflowVersionEntity::getId, RuntimeWorkflowVersionEntity::getWorkflowId,
                        RuntimeWorkflowVersionEntity::getGraphSpecSnapshotJson)
                .in(RuntimeWorkflowVersionEntity::getWorkflowId, ids)
                .eq(RuntimeWorkflowVersionEntity::getStatus, "ACTIVE")
                .like(RuntimeWorkflowVersionEntity::getGraphSpecSnapshotJson, "marketBinding"))) {
            collect(result, active.getWorkflowId(), active.getId(), active.getGraphSpecSnapshotJson());
        }
        return result;
    }

    private void collect(List<Reference> result, String id, Long version, String graph) {
        try {
            var spec = json.readValue(graph, GraphSpec.class);
            for (var node : spec.getNodes()) {
                if (!"HTTP_REQUEST".equals(node.getType()) || !MarketBinding.present(node.getConfig())) continue;
                result.add(new Reference(MarketBinding.workflow(json, node.getConfig()), new Binding("WORKFLOW", id,
                        version == null ? "DRAFT" : "ACTIVE", version, node.getId())));
            }
        } catch (java.io.IOException invalid) {
            throw new IllegalStateException("工作流市场操作绑定不可读");
        }
    }
}
