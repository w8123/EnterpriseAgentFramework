package com.enterprise.ai.runtime.execution;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface RuntimeInteractionSessionMapper extends BaseMapper<RuntimeInteractionSessionEntity> {
    @Select("SELECT * FROM runtime_interaction_session WHERE id = #{id} FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    RuntimeInteractionSessionEntity selectForUpdate(@Param("id") String id);

    /** SUBMITTED carries the resolved action and key names only. Project the action, never the event payload. */
    @Select("""
            <script>
            SELECT s.id, s.trace_id, s.app_id, s.tenant_id, s.agent_id, s.workflow_id, s.workflow_version_id, s.node_id,
                   CASE WHEN s.status = 'EXPIRED' AND s.resume_deadline_at IS NOT NULL THEN 'UNKNOWN'
                        ELSE s.status END AS session_status,
                   CASE WHEN LOCATE('"action":"confirm"', a.payload_json) &gt; 0
                          OR LOCATE('"action":"approved"', a.payload_json) &gt; 0
                          OR LOCATE('"action":"approve"', a.payload_json) &gt; 0 THEN 'APPROVED'
                        WHEN LOCATE('"action":"reject"', a.payload_json) &gt; 0
                          OR LOCATE('"action":"rejected"', a.payload_json) &gt; 0
                          OR LOCATE('"action":"deny"', a.payload_json) &gt; 0 THEN 'REJECTED'
                        WHEN LOCATE('"action":"timeout"', a.payload_json) &gt; 0 THEN 'TIMEOUT'
                        ELSE 'UNKNOWN' END AS decision,
                   CASE WHEN LOCATE('"nextInteractionId":', c.payload_json) &gt; 0 THEN 'NEXT'
                        WHEN LOCATE('"status":"COMPLETED"', c.payload_json) &gt; 0 THEN 'TERMINAL'
                        ELSE 'UNKNOWN' END AS completion
            FROM runtime_interaction_session s
            LEFT JOIN runtime_interaction_event a ON a.id = (
                SELECT MAX(e.id) FROM runtime_interaction_event e WHERE e.session_id = s.id AND e.event_type = 'SUBMITTED')
            LEFT JOIN runtime_interaction_event c ON c.id = (
                SELECT MAX(e.id) FROM runtime_interaction_event e WHERE e.session_id = s.id AND e.event_type = 'COMPLETED')
            WHERE s.source_type = 'WORKFLOW' AND s.interaction_type IN ('CONFIRM_ACTION','ASSIGNED_APPROVAL')
              AND s.workflow_version_id IS NOT NULL AND s.trace_id IN
              <foreach collection="traceIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    java.util.List<RuntimeFlowConfirmationQuery.Confirmation> selectFlowConfirmations(
            @Param("traceIds") java.util.List<String> traceIds);
}
