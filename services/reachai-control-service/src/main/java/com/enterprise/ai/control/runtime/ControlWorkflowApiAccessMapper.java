package com.enterprise.ai.control.runtime;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface ControlWorkflowApiAccessMapper extends BaseMapper<ControlWorkflowApiAccessEntity> {

    @Update("UPDATE control_workflow_api_access SET last_used_at = #{now} "
            + "WHERE workflow_id = #{workflowId} AND enabled = 1 AND secret_hash = #{secretHash}")
    int touchLastUsed(@Param("workflowId") String workflowId,
                      @Param("secretHash") String secretHash,
                      @Param("now") LocalDateTime now);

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
