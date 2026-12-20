package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface RuntimeWorkflowHttpApiPinMapper extends BaseMapper<RuntimeWorkflowHttpApiPinEntity> {

    /** Active release pins only; never touches archived/superseded historical workflow versions. */
    @Select("SELECT p.* FROM runtime_workflow_http_api_pin p "
            + "JOIN runtime_workflow_version v ON v.id = p.workflow_version_id AND v.status = 'ACTIVE' "
            + "WHERE p.project_id = #{projectId} AND p.project_code = #{projectCode}")
    List<RuntimeWorkflowHttpApiPinEntity> selectActiveProjectPins(@Param("projectId") Long projectId,
                                                                  @Param("projectCode") String projectCode);
}
