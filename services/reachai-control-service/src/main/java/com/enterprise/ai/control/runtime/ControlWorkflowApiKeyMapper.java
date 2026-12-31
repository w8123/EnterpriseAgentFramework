package com.enterprise.ai.control.runtime;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface ControlWorkflowApiKeyMapper extends BaseMapper<ControlWorkflowApiKeyEntity> {

    @Select("SELECT COUNT(*) FROM control_workflow_api_key WHERE workflow_id = #{workflowId} "
            + "AND revoked_at IS NULL AND (expires_at IS NULL OR expires_at > #{now})")
    int countActive(@Param("workflowId") String workflowId, @Param("now") LocalDateTime now);

    @Select("SELECT * FROM control_workflow_api_key WHERE workflow_id = #{workflowId} ORDER BY created_at DESC, id DESC")
    List<ControlWorkflowApiKeyEntity> listByWorkflow(@Param("workflowId") String workflowId);

    @Select("SELECT * FROM control_workflow_api_key WHERE workflow_id = #{workflowId} AND secret_hash = #{secretHash} LIMIT 1")
    ControlWorkflowApiKeyEntity findByWorkflowAndHash(@Param("workflowId") String workflowId,
                                                      @Param("secretHash") String secretHash);

    @Select("SELECT * FROM control_workflow_api_key WHERE workflow_id = #{workflowId} AND key_id = #{keyId} LIMIT 1")
    ControlWorkflowApiKeyEntity findByWorkflowAndKeyId(@Param("workflowId") String workflowId,
                                                       @Param("keyId") String keyId);

    @Update("UPDATE control_workflow_api_key SET last_used_at = #{now} "
            + "WHERE key_id = #{keyId} AND secret_hash = #{secretHash} AND revoked_at IS NULL "
            + "AND (expires_at IS NULL OR expires_at > #{now}) "
            + "AND EXISTS (SELECT 1 FROM control_workflow_api_access a "
            + "WHERE a.workflow_id = control_workflow_api_key.workflow_id AND a.enabled = 1)")
    int touchLastUsed(@Param("keyId") String keyId,
                      @Param("secretHash") String secretHash,
                      @Param("now") LocalDateTime now);

    @Update("UPDATE control_workflow_api_key SET revoked_at = #{now}, revoked_by_user_id = #{actorUserId}, updated_at = #{now} "
            + "WHERE workflow_id = #{workflowId} AND key_id = #{keyId} AND revoked_at IS NULL")
    int revoke(@Param("workflowId") String workflowId,
               @Param("keyId") String keyId,
               @Param("actorUserId") Long actorUserId,
               @Param("now") LocalDateTime now);

    @Delete("DELETE FROM control_workflow_api_key WHERE workflow_id = #{workflowId}")
    int deleteByWorkflow(@Param("workflowId") String workflowId);
}
