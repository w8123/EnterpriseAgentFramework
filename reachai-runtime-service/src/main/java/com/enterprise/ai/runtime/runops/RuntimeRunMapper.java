package com.enterprise.ai.runtime.runops;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface RuntimeRunMapper extends BaseMapper<RuntimeRunEntity> {

    @Select("""
            SELECT
              GREATEST(COALESCE(r.tool_call_count, 0),
                (SELECT COUNT(*) FROM runtime_tool_call_log WHERE trace_id = #{traceId})) AS toolCallCount,
              GREATEST(COALESCE(r.guard_deny_count, 0), (SELECT COUNT(*) FROM runtime_guard_decision_log
                WHERE trace_id = #{traceId} AND decision = 'DENY')) AS guardDenyCount,
              GREATEST(COALESCE(r.approval_count, 0), (SELECT COUNT(*) FROM runtime_guard_decision_log
                WHERE trace_id = #{traceId} AND decision = 'REQUIRE_CONFIRMATION')) AS approvalCount,
              r.metadata_json AS metadataJson
            FROM runtime_run r WHERE r.trace_id = #{traceId}
            """)
    RuntimeRunFinishCounts selectFinishCounts(@Param("traceId") String traceId);

    @Select("SELECT * FROM runtime_run WHERE trace_id = #{traceId} FOR UPDATE")
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    RuntimeRunEntity selectManagedProjectionForUpdate(@Param("traceId") String traceId);

    @Select("""
            <script>
            SELECT r.session_id AS sessionId,
                   COUNT(*) AS runCount,
                   SUM(CASE WHEN r.status IN ('FAILED', 'TIMED_OUT') THEN 1 ELSE 0 END) AS failedCount,
                   SUM(CASE WHEN r.status IN ('RUNNING', 'SUSPENDED') THEN 1 ELSE 0 END) AS openCount,
                   MAX(r.started_at) AS lastStartedAt
            FROM runtime_run r
            WHERE r.run_type = 'AGENT'
              AND r.started_at &gt;= #{since}
              AND r.session_id IN
              <foreach collection="sessionIds" item="sessionId" open="(" separator="," close=")">#{sessionId}</foreach>
            GROUP BY r.session_id
            </script>
            """)
    List<RuntimeSessionRunStatsView> selectSessionRunStats(@Param("sessionIds") List<String> sessionIds,
                                                           @Param("since") LocalDateTime since);

    /** A session contributes once in the whole reporting window, even when it spans midnight. */
    @Select("""
            <script>
            SELECT r.tenant_id AS tenantId, r.app_id AS appId, r.project_code AS projectCode,
                   r.external_user_id AS externalUserId, r.global_user_id AS globalUserId,
                   COUNT(*) AS runCount,
                   SUM(CASE WHEN r.session_id IS NOT NULL AND r.session_rank=1 THEN 1 ELSE 0 END) AS sessionCount,
                   SUM(CASE WHEN r.status IN ('FAILED', 'TIMED_OUT') THEN 1 ELSE 0 END) AS failedCount,
                   SUM(CASE WHEN r.status='TIMED_OUT' THEN 1 ELSE 0 END) AS timedOutCount,
                   SUM(CASE WHEN r.status='COMPLETED' THEN 1 ELSE 0 END) AS completedCount,
                   SUM(CASE WHEN r.status='CANCELLED' THEN 1 ELSE 0 END) AS cancelledCount,
                   SUM(CASE WHEN r.status='SUSPENDED' THEN 1 ELSE 0 END) AS suspendedCount,
                   COALESCE(SUM(r.token_cost), 0) AS tokenCost, MAX(r.started_at) AS lastStartedAt
            FROM (
              SELECT tenant_id, app_id, project_code, external_user_id, global_user_id, session_id,
                     status, token_cost, started_at,
                     ROW_NUMBER() OVER (PARTITION BY tenant_id, app_id, project_code, external_user_id,
                                         global_user_id, session_id ORDER BY started_at, id) AS session_rank
              FROM runtime_run WHERE entry_type='EMBED' AND run_type='AGENT'
                AND started_at &gt;= #{since} AND started_at &lt; #{until}
                AND external_user_id IS NOT NULL AND TRIM(external_user_id) &lt;&gt; ''
                <if test="projectCode != null">AND project_code = #{projectCode}</if>
            ) r
            GROUP BY r.tenant_id, r.app_id, r.project_code, r.external_user_id, r.global_user_id
              <if test="daily">, CAST(r.started_at AS DATE)</if>
            ORDER BY runCount DESC, r.external_user_id
            </script>
            """)
    List<RuntimeEmbedUserUsageView> selectEmbedGroups(@Param("since") LocalDateTime since,
            @Param("until") LocalDateTime until, @Param("projectCode") String projectCode, @Param("daily") boolean daily);

    default List<RuntimeEmbedUserUsageView> selectEmbedUserUsage(LocalDateTime since, String projectCode) {
        return selectEmbedGroups(since, LocalDateTime.now(), projectCode, false);
    }

    @Select("""
            <script>
            SELECT trace_id AS traceId, session_id AS sessionId, project_code AS projectCode, agent_name AS agentName,
                   status, error_code AS errorCode, started_at AS startedAt
            FROM runtime_run
            WHERE run_type='AGENT' AND entry_type='EMBED' AND started_at &gt;= #{since} AND started_at &lt; #{until}
              AND external_user_id IS NOT NULL AND TRIM(external_user_id) &lt;&gt; ''
              <if test="projectCode != null">AND project_code = #{projectCode}</if>
              <if test="failures">AND status IN ('FAILED','TIMED_OUT')</if>
              <if test="userId != null">
                AND COALESCE(NULLIF(tenant_id,''),'default') = #{tenantId}
                AND COALESCE(NULLIF(app_id,''),project_code,'') = #{appId} AND external_user_id = #{userId}
                AND COALESCE(global_user_id,'') = #{globalId}
              </if>
            ORDER BY started_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<UsageRun> usageRuns(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until,
            @Param("projectCode") String projectCode, @Param("failures") boolean failures,
            @Param("tenantId") String tenantId, @Param("appId") String appId, @Param("userId") String userId,
            @Param("globalId") String globalId, @Param("limit") int limit, @Param("offset") int offset);

    record UsageRun(String traceId, String sessionId, String projectCode, String agentName,
                    String status, String errorCode, LocalDateTime startedAt) {}

}
