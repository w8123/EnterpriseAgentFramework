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
            + "s.started_at AS startedAt, r.latency_ms AS runLatencyMs "
            + "FROM runtime_trace_span s JOIN runtime_run r ON r.trace_id = s.trace_id "
            + "WHERE s.span_type = 'PROJECT_CAPABILITY' AND s.status = 'SUCCESS' AND s.agent_id = #{agentId} "
            + "AND s.tool_name <> 'find_business_capabilities' AND r.status = 'COMPLETED' "
            + "AND r.entry_type = 'EMBED' "
            + "AND (SELECT COUNT(*) FROM runtime_trace_span s2 WHERE s2.trace_id = s.trace_id "
            + "     AND s2.span_type = 'PROJECT_CAPABILITY' AND s2.tool_name <> 'find_business_capabilities') = 1 "
            + "AND s.started_at >= #{since} ORDER BY s.id DESC LIMIT #{limit}")
    java.util.List<java.util.Map<String, Object>> selectCapabilityCalls(@Param("agentId") String agentId,
                                                                     @Param("since") java.time.LocalDateTime since,
                                                                     @Param("limit") int limit);

    /** Live EMBED AGENT runs for flow evolution overview, daily trend, and failed run clustering (indexed, truncated text). */
    @Select("""
            <script>
            SELECT r.trace_id AS traceId, r.status AS status, r.project_code AS projectCode,
                   r.agent_id AS agentId, r.agent_name AS agentName,
                   LEFT(r.input_summary, 240) AS inputSummary,
                   r.error_code AS errorCode, LEFT(r.error_message, 240) AS errorMessage,
                   r.latency_ms AS latencyMs, r.token_cost AS tokenCost,
                   r.workflow_call_count AS workflowCallCount, r.tool_call_count AS toolCallCount,
                   r.started_at AS startedAt, COALESCE(r.external_user_id, r.user_id) AS actorId
            FROM runtime_run r
            WHERE r.run_type = 'AGENT'
              AND r.entry_type = 'EMBED'
              AND r.started_at &gt;= #{since}
              <if test="projectCode != null">AND r.project_code = #{projectCode}</if>
            ORDER BY r.started_at DESC
            LIMIT #{limit}
            </script>
            """)
    java.util.List<java.util.Map<String, Object>> selectEvolutionEmbedRuns(
            @Param("projectCode") String projectCode,
            @Param("since") java.time.LocalDateTime since,
            @Param("limit") int limit);

    /**
     * Indexed batch span fetch by trace_id (uses idx_trace, zero JOIN, zero filesort, no metadata_json MEDIUMTEXT).
     * Covers both PROJECT_CAPABILITY and WORKFLOW_TOOL spans in one lightweight pass.
     */
    @Select("""
            <script>
            SELECT s.id AS spanRowId, s.trace_id AS traceId, s.span_type AS spanType,
                   s.agent_id AS agentId, s.agent_name AS agentName, s.project_code AS projectCode,
                   s.node_id AS nodeId, s.tool_name AS toolName, s.status AS spanStatus,
                   CASE WHEN s.span_type = 'PROJECT_CAPABILITY' THEN LEFT(s.output_summary, 1024) ELSE NULL END AS outputSummary,
                   s.error_code AS spanErrorCode, LEFT(s.error_message, 240) AS spanErrorMessage,
                   s.latency_ms AS spanLatencyMs, s.started_at AS startedAt
            FROM runtime_trace_span s
            WHERE s.trace_id IN
              <foreach collection="traceIds" item="tid" open="(" separator="," close=")">#{tid}</foreach>
              AND s.span_type IN ('PROJECT_CAPABILITY', 'WORKFLOW_TOOL')
              AND (s.tool_name IS NULL OR s.tool_name &lt;&gt; 'find_business_capabilities')
            </script>
            """)
    java.util.List<java.util.Map<String, Object>> selectEvolutionSpansByTraceIds(
            @Param("traceIds") java.util.Collection<String> traceIds);
}
