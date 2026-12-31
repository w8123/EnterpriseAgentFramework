package com.enterprise.ai.runtime.trace.usage;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** Small projections only. The draft selection matches RuntimeAgentConfigService.resolveDisplayConfig. */
@Mapper
public interface RuntimeModelReferenceMapper {
    record AgentBinding(String id, String name, String projectCode, String modelId, String configJson) {}
    record WorkflowBinding(String id, String name, String projectCode, String defaultModelId,
                           String resources, String graph, String snapshot) {}

    @Select("""
            SELECT a.id, a.name, a.project_code, v.model_instance_id, v.config_json
              FROM runtime_agent a JOIN runtime_agent_config_version v ON v.agent_id=a.id
             WHERE v.model_instance_id IS NOT NULL AND (
                    (v.status='ACTIVE' AND a.active_config_version_id=v.id)
                 OR (v.status='DRAFT' AND v.version_no=(
                        SELECT MAX(d.version_no) FROM runtime_agent_config_version d
                         WHERE d.agent_id=a.id AND d.status='DRAFT')))
             ORDER BY a.id
            """)
    List<AgentBinding> agents();

    @Select("""
            SELECT id, name, project_code, default_model_instance_id, default_resource_config_json,
                   graph_spec_json, NULL AS snapshot_data
              FROM runtime_workflow WHERE status IN ('DRAFT','ACTIVE')
             ORDER BY id
            """)
    List<WorkflowBinding> workingCopies();

    // A published Agent may still be pinned to an older release. Match listReferencedGraphs.
    @Select("""
            SELECT w.id, w.name, w.project_code, NULL AS model_id, NULL AS resources_json,
                   v.graph_spec_snapshot_json, v.snapshot_json
              FROM runtime_workflow_version v JOIN runtime_workflow w ON w.id=v.workflow_id
             WHERE (w.status='ACTIVE' AND v.status='ACTIVE')
                OR EXISTS (SELECT 1 FROM runtime_agent_workflow_tool t
                             JOIN runtime_agent a ON a.id=t.agent_id AND a.active_config_version_id=t.agent_config_version_id
                            WHERE t.workflow_id=v.workflow_id AND t.workflow_version_id=v.id AND t.enabled=1)
             ORDER BY w.id, v.id DESC
            """)
    List<WorkflowBinding> releases();
}
