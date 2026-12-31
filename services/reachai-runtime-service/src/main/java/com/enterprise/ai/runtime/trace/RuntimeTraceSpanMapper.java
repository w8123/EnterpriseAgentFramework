package com.enterprise.ai.runtime.trace;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface RuntimeTraceSpanMapper extends BaseMapper<RuntimeTraceSpanEntity> {
    @Select("SELECT * FROM runtime_trace_span WHERE id = #{id} FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    RuntimeTraceSpanEntity selectByIdForUpdate(@Param("id") Long id);

    @Select("SELECT * FROM runtime_trace_span WHERE trace_id = #{traceId} AND span_id = #{spanId} FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    RuntimeTraceSpanEntity selectByIdentityForUpdate(@Param("traceId") String traceId, @Param("spanId") String spanId);

    /** Successful single-capability calls from live EMBED chats, newest first; excludes EVAL/console traffic. */
    @Select("SELECT s.trace_id AS traceId, s.tool_name AS toolName, s.output_summary AS outputSummary, "
            + "s.started_at AS startedAt, r.latency_ms AS runLatencyMs, "
            + "r.agent_config_version_id AS agentConfigVersionId, r.project_code AS projectCode "
            + "FROM runtime_trace_span s JOIN runtime_run r ON r.trace_id = s.trace_id "
            + "WHERE s.span_type = 'PROJECT_CAPABILITY' AND s.status = 'SUCCESS' AND s.agent_id = #{agentId} "
            + "AND s.tool_name <> 'find_business_capabilities' AND r.status = 'COMPLETED' "
            + "AND r.entry_type = 'EMBED' AND r.run_type = 'AGENT' AND r.workflow_call_count = 0 "
            + "AND r.agent_id = s.agent_id AND r.project_code = s.project_code "
            + "AND NOT EXISTS (SELECT 1 FROM runtime_trace_span auxiliary WHERE auxiliary.trace_id = s.trace_id "
            + "     AND auxiliary.span_type IN ('WORKFLOW_TOOL', 'A2A_DELEGATION', 'MANAGED_EXECUTOR')) "
            + "AND (SELECT COUNT(*) FROM runtime_trace_span s2 WHERE s2.trace_id = s.trace_id "
            + "     AND s2.span_type = 'PROJECT_CAPABILITY' AND s2.tool_name <> 'find_business_capabilities') = 1 "
            + "AND s.started_at >= #{since} ORDER BY s.id DESC LIMIT #{limit}")
    java.util.List<java.util.Map<String, Object>> selectCapabilityCalls(@Param("agentId") String agentId,
                                                                     @Param("since") java.time.LocalDateTime since,
                                                                     @Param("limit") int limit);

    /** Live EMBED AGENT runs. Keep error codes and identifiers, never employee text. */
    @Select("""
            <script>
            SELECT r.trace_id AS traceId, r.status AS status, r.project_code AS projectCode,
                   r.agent_id AS agentId, r.agent_name AS agentName, r.tenant_id AS tenantId,
                   r.error_code AS errorCode, r.agent_config_version_id AS agentConfigVersionId,
                   r.latency_ms AS latencyMs, r.token_cost AS tokenCost,
                   (SELECT COUNT(*) FROM runtime_model_usage u WHERE u.trace_id = r.trace_id) AS modelCalls,
                   r.workflow_call_count AS workflowCallCount, r.tool_call_count AS toolCallCount,
                   CASE WHEN r.status = 'COMPLETED' AND r.workflow_call_count &gt; 0
                         AND CHAR_LENGTH(r.metadata_json) &lt;= 8192
                         AND LOCATE('"directFlowDelivered"', r.metadata_json) &gt; 0
                        THEN LEFT(r.metadata_json, 8192) END AS routeEvidence,
                   r.started_at AS startedAt, COALESCE(r.external_user_id, r.user_id) AS actorId
            FROM runtime_run r
            WHERE r.run_type = 'AGENT'
              AND r.entry_type = 'EMBED'
              AND r.started_at &gt;= #{since}
              <if test="projectCodes != null">
                AND r.project_code IN
                <foreach collection="projectCodes" item="code" open="(" separator="," close=")">#{code}</foreach>
              </if>
            ORDER BY r.started_at DESC, r.id DESC
            LIMIT #{limit}
            </script>
            """)
    java.util.List<java.util.Map<String, Object>> selectEvolutionEmbedRuns(
            @Param("projectCodes") java.util.List<String> projectCodes,
            @Param("since") java.time.LocalDateTime since,
            @Param("limit") int limit);

    /**
     * Only identifiers and bounded summaries. The pinned version belongs to the Agent configuration.
     */
    @Select("""
            <script>
            SELECT s.id AS spanRowId, s.trace_id AS traceId, s.span_type AS spanType,
                   s.agent_id AS agentId, s.agent_name AS agentName, s.project_code AS projectCode,
                   s.node_id AS nodeId, s.tool_name AS toolName, s.status AS spanStatus,
                   CASE WHEN s.span_type = 'PROJECT_CAPABILITY' THEN LEFT(s.output_summary, 4000)
                        WHEN s.span_type = 'SOP_REVIEW' THEN LEFT(s.output_summary, 12288) ELSE NULL END AS outputSummary,
                   s.error_code AS spanErrorCode,
                   s.latency_ms AS spanLatencyMs, s.started_at AS startedAt
            FROM runtime_trace_span s
            WHERE s.trace_id IN
              <foreach collection="traceIds" item="tid" open="(" separator="," close=")">#{tid}</foreach>
              AND s.span_type IN ('PROJECT_CAPABILITY', 'WORKFLOW_TOOL', 'SOP_REVIEW', 'A2A_DELEGATION', 'MANAGED_EXECUTOR')
              AND (s.tool_name IS NULL OR s.tool_name &lt;&gt; 'find_business_capabilities')
            </script>
            """)
    java.util.List<java.util.Map<String, Object>> selectEvolutionSpansByTraceIds(
            @Param("traceIds") java.util.Collection<String> traceIds);

    /** Only return IDs verified against both levels of Trace. No span JSON crosses this projection. */
    @Select("""
            <script>
            SELECT a.interaction_id
            FROM (
                <foreach collection="nodes" item="v" separator=" UNION ALL ">
                    SELECT CONCAT('', #{v.interactionId}) AS interaction_id, CONCAT('', #{v.traceId}) AS trace_id,
                           CONCAT('', #{v.projectCode}) AS project_code, CONCAT('', #{v.tenantId}) AS tenant_id,
                           CONCAT('', #{v.agentId}) AS agent_id, CONCAT('', #{v.workflowId}) AS workflow_id,
                           CONCAT('', #{v.workflowVersionId}) AS version_id, CONCAT('', #{v.nodeId}) AS node_id FROM dual
                </foreach>
            ) a
            JOIN runtime_trace_span n ON n.trace_id = a.trace_id AND n.node_id = a.node_id
                 AND n.span_type = 'WORKFLOW_NODE' AND n.project_code = a.project_code
                 AND n.tenant_id = a.tenant_id AND n.agent_id = a.agent_id
            JOIN runtime_trace_span p ON p.trace_id = n.trace_id AND p.span_id = n.parent_span_id
                 AND p.span_type = 'WORKFLOW_TOOL' AND p.node_id = a.workflow_id
                 AND p.project_code = n.project_code AND p.tenant_id = n.tenant_id AND p.agent_id = n.agent_id
            WHERE LOCATE('"nodeType":"HUMAN_APPROVAL"', n.metadata_json) &gt; 0
              AND LOCATE(CONCAT(CONCAT('"interactionId":"', a.interaction_id), '"'), n.metadata_json) &gt; 0
              AND LOCATE(CONCAT(CONCAT('"workflowId":"', a.workflow_id), '"'), n.metadata_json) &gt; 0
              AND (LOCATE(CONCAT(CONCAT('"workflowVersionId":', a.version_id), ','), n.metadata_json) &gt; 0
                   OR LOCATE(CONCAT(CONCAT('"workflowVersionId":', a.version_id), '}'), n.metadata_json) &gt; 0)
              AND LOCATE(CONCAT(CONCAT('"workflowId":"', a.workflow_id), '"'), p.metadata_json) &gt; 0
              AND (LOCATE(CONCAT(CONCAT('"workflowVersionId":', a.version_id), ','), p.metadata_json) &gt; 0
                   OR LOCATE(CONCAT(CONCAT('"workflowVersionId":', a.version_id), '}'), p.metadata_json) &gt; 0)
            GROUP BY a.interaction_id HAVING COUNT(DISTINCT p.span_id) = 1
            </script>
            """)
    java.util.List<String> selectVerifiedApprovalIds(
            @Param("nodes") java.util.List<RuntimeFlowEvolutionQuery.ApprovalNode> nodes);
}
