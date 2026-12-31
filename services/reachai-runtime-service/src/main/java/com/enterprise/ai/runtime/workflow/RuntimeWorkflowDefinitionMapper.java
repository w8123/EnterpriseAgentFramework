package com.enterprise.ai.runtime.workflow;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface RuntimeWorkflowDefinitionMapper extends BaseMapper<RuntimeWorkflowDefinitionEntity> {
    @Select("SELECT * FROM runtime_workflow WHERE id = #{id} FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    RuntimeWorkflowDefinitionEntity selectForRelease(@Param("id") String id);

    @Insert("INSERT INTO runtime_workflow_deletion_outbox (workflow_id) VALUES (#{id})")
    int recordDeletion(@Param("id") String id);

    @Select("""
            SELECT d.workflow_id FROM runtime_workflow_deletion_outbox d
            WHERE NOT EXISTS (SELECT 1 FROM runtime_workflow w WHERE w.id = d.workflow_id)
            ORDER BY d.created_at, d.workflow_id LIMIT #{limit}
            """)
    @Options(useCache = false)
    List<String> pendingDeletionIds(@Param("limit") int limit);

    @Delete("""
            <script>
            DELETE FROM runtime_workflow_deletion_outbox WHERE workflow_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    void acknowledgeDeletions(@Param("ids") List<String> ids);
}
