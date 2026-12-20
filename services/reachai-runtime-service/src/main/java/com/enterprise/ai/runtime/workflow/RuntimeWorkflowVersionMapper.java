package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface RuntimeWorkflowVersionMapper extends BaseMapper<RuntimeWorkflowVersionEntity> {

    /** A live Agent can remain pinned to a version that is no longer the current release. */
    @Select("""
            SELECT v.id, v.workflow_id, v.version, v.status, v.graph_spec_snapshot_json
              FROM runtime_workflow_version v JOIN runtime_workflow w ON w.id=v.workflow_id
             WHERE (w.status='ACTIVE' AND v.status='ACTIVE')
                OR EXISTS (SELECT 1 FROM runtime_agent_workflow_tool t
                             JOIN runtime_agent a ON a.id=t.agent_id AND a.active_config_version_id=t.agent_config_version_id
                            WHERE t.workflow_id=v.workflow_id AND t.workflow_version_id=v.id AND t.enabled=1)
             ORDER BY v.workflow_id, v.id DESC
            """)
    List<RuntimeWorkflowVersionEntity> listReferencedGraphs();

    default List<RuntimeWorkflowVersionEntity> listByWorkflow(String workflowId) {
        return selectList(Wrappers.<RuntimeWorkflowVersionEntity>lambdaQuery()
                .eq(RuntimeWorkflowVersionEntity::getWorkflowId, workflowId)
                .orderByDesc(RuntimeWorkflowVersionEntity::getCreatedAt)
                .orderByDesc(RuntimeWorkflowVersionEntity::getId));
    }

    default List<RuntimeWorkflowVersionEntity> listActive(String workflowId) {
        return selectList(Wrappers.<RuntimeWorkflowVersionEntity>lambdaQuery()
                .eq(RuntimeWorkflowVersionEntity::getWorkflowId, workflowId)
                .eq(RuntimeWorkflowVersionEntity::getStatus, "ACTIVE")
                .orderByDesc(RuntimeWorkflowVersionEntity::getRolloutPercent)
                .orderByDesc(RuntimeWorkflowVersionEntity::getId));
    }

    default List<RuntimeWorkflowVersionEntity> listActiveByWorkflowIds(List<String> workflowIds) {
        if (workflowIds == null || workflowIds.isEmpty()) return List.of();
        return selectList(Wrappers.<RuntimeWorkflowVersionEntity>lambdaQuery()
                .in(RuntimeWorkflowVersionEntity::getWorkflowId, workflowIds)
                .eq(RuntimeWorkflowVersionEntity::getStatus, "ACTIVE")
                .orderByDesc(RuntimeWorkflowVersionEntity::getRolloutPercent)
                .orderByDesc(RuntimeWorkflowVersionEntity::getId));
    }
}
