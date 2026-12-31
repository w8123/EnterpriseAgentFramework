package com.enterprise.ai.control.runtime;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface ControlWorkflowApiAccessMapper extends BaseMapper<ControlWorkflowApiAccessEntity> {

    // InnoDB must take an exclusive lock even on a duplicate. A plain INSERT followed by
    // SELECT FOR UPDATE can deadlock when several first writers upgrade shared duplicate locks.
    @Insert(databaseId = "mysql", value = """
            INSERT INTO control_workflow_api_access (workflow_id, enabled) VALUES (#{workflowId}, 0)
            ON DUPLICATE KEY UPDATE workflow_id = workflow_id
            """)
    @Insert("INSERT INTO control_workflow_api_access (workflow_id, enabled) VALUES (#{workflowId}, 0)")
    void reserve(@Param("workflowId") String workflowId);

    @Select("SELECT * FROM control_workflow_api_access WHERE workflow_id = #{workflowId} FOR UPDATE")
    ControlWorkflowApiAccessEntity lockById(@Param("workflowId") String workflowId);

    @Select("<script>"
            + "SELECT * FROM control_workflow_api_access "
            + "WHERE enabled = 1 AND project_code IN "
            + "<foreach collection='projectCodes' item='code' open='(' separator=',' close=')'>"
            + "#{code}"
            + "</foreach> "
            + "ORDER BY updated_at DESC LIMIT 50"
            + "</script>")
    List<ControlWorkflowApiAccessEntity> listEnabledByProjectCodes(@Param("projectCodes") List<String> projectCodes);
}
