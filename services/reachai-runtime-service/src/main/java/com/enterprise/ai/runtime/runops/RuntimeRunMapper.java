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

    @Select("""
            <script>
            SELECT COUNT(*) AS totalRuns,
                   COALESCE(SUM(CASE WHEN r.run_type = 'AGENT' THEN 1 ELSE 0 END), 0) AS agentRuns,
                   COALESCE(SUM(CASE WHEN r.run_type = 'WORKFLOW' THEN 1 ELSE 0 END), 0) AS workflowRuns,
                   COALESCE(SUM(CASE WHEN r.status = 'COMPLETED' THEN 1 ELSE 0 END), 0) AS completedRuns,
                   COALESCE(SUM(CASE WHEN r.status = 'FAILED' THEN 1 ELSE 0 END), 0) AS failedRuns,
                   COALESCE(SUM(CASE WHEN r.status = 'TIMED_OUT' THEN 1 ELSE 0 END), 0) AS timedOutRuns,
                   COALESCE(SUM(CASE WHEN r.status = 'CANCELLED' THEN 1 ELSE 0 END), 0) AS cancelledRuns,
                   COALESCE(SUM(CASE WHEN r.status = 'RUNNING' THEN 1 ELSE 0 END), 0) AS runningRuns,
                   COALESCE(SUM(CASE WHEN r.status = 'SUSPENDED' THEN 1 ELSE 0 END), 0) AS windowSuspendedRuns,
                   COALESCE(SUM(CASE WHEN r.guard_deny_count &gt; 0 THEN r.guard_deny_count ELSE 0 END), 0) AS guardDeniedCount,
                   COUNT(DISTINCT CASE WHEN r.user_id IS NOT NULL AND TRIM(r.user_id) &lt;&gt; '' THEN TRIM(r.user_id) END) AS distinctUsers,
                   COALESCE(SUM(CASE WHEN r.user_id IS NOT NULL AND TRIM(r.user_id) &lt;&gt; '' THEN 1 ELSE 0 END), 0) AS identifiedRuns,
                   COALESCE(SUM(CASE WHEN r.token_cost &gt; 0 THEN r.token_cost ELSE 0 END), 0) AS recordedTokens,
                   COALESCE(SUM(CASE WHEN r.token_cost &gt; 0 THEN 1 ELSE 0 END), 0) AS recordedTokenRuns
            FROM runtime_run r
            WHERE r.trace_id IS NOT NULL
              AND r.started_at &gt;= #{since}
              AND r.started_at &lt;= #{until}
              <if test="projectCodes != null and !projectCodes.isEmpty()">
                AND r.project_code IN
                <foreach collection="projectCodes" item="code" open="(" separator="," close=")">#{code}</foreach>
              </if>
            </script>
            """)
    OverviewTotalsRow selectOverviewTotals(@Param("since") LocalDateTime since,
                                           @Param("until") LocalDateTime until,
                                           @Param("projectCodes") List<String> projectCodes);

    @Select("""
            <script>
            SELECT COUNT(*)
            FROM runtime_run r
            WHERE r.trace_id IS NOT NULL
              AND r.status = 'SUSPENDED'
              <if test="projectCodes != null and !projectCodes.isEmpty()">
                AND r.project_code IN
                <foreach collection="projectCodes" item="code" open="(" separator="," close=")">#{code}</foreach>
              </if>
            </script>
            """)
    Long selectActiveSuspendedCount(@Param("projectCodes") List<String> projectCodes);

    @Select("""
            <script>
            SELECT EXTRACT(YEAR FROM r.started_at) AS bucketYear,
                   EXTRACT(MONTH FROM r.started_at) AS bucketMonth,
                   EXTRACT(DAY FROM r.started_at) AS bucketDay,
                   <choose>
                     <when test="hourly">EXTRACT(HOUR FROM r.started_at)</when>
                     <otherwise>0</otherwise>
                   </choose> AS bucketHour,
                   COUNT(*) AS runs,
                   COALESCE(SUM(CASE WHEN r.token_cost &gt; 0 THEN r.token_cost ELSE 0 END), 0) AS tokens,
                   COUNT(DISTINCT CASE WHEN r.user_id IS NOT NULL AND TRIM(r.user_id) &lt;&gt; '' THEN TRIM(r.user_id) END) AS users,
                   COALESCE(SUM(CASE WHEN r.status = 'COMPLETED' THEN 1 ELSE 0 END), 0) AS completed,
                   COALESCE(SUM(CASE WHEN r.status IN ('COMPLETED', 'FAILED', 'TIMED_OUT', 'CANCELLED') THEN 1 ELSE 0 END), 0) AS terminal
            FROM runtime_run r
            WHERE r.trace_id IS NOT NULL
              AND r.started_at &gt;= #{since}
              AND r.started_at &lt;= #{until}
              <if test="projectCodes != null and !projectCodes.isEmpty()">
                AND r.project_code IN
                <foreach collection="projectCodes" item="code" open="(" separator="," close=")">#{code}</foreach>
              </if>
            GROUP BY EXTRACT(YEAR FROM r.started_at),
                     EXTRACT(MONTH FROM r.started_at),
                     EXTRACT(DAY FROM r.started_at)
                     <if test="hourly">, EXTRACT(HOUR FROM r.started_at)</if>
            </script>
            """)
    List<OverviewBucketRow> selectOverviewTrendBuckets(@Param("since") LocalDateTime since,
                                                       @Param("until") LocalDateTime until,
                                                       @Param("projectCodes") List<String> projectCodes,
                                                       @Param("hourly") boolean hourly);

    @Select("""
            <script>
            SELECT t.agent_id AS agentKey,
                   t.agent_id AS agentId,
                   MAX(t.agent_key_slug) AS agentKeySlug,
                   MAX(t.agent_name) AS agentName,
                   t.project_code AS projectCode,
                   COUNT(*) AS runs,
                   COALESCE(SUM(CASE WHEN t.status = 'COMPLETED' THEN 1 ELSE 0 END), 0) AS completed,
                   COALESCE(SUM(CASE WHEN t.status IN ('COMPLETED', 'FAILED', 'TIMED_OUT', 'CANCELLED') THEN 1 ELSE 0 END), 0) AS terminal
            FROM (
                SELECT NULLIF(TRIM(r.agent_id), '') AS agent_id,
                     NULLIF(TRIM(r.agent_key_slug), '') AS agent_key_slug,
                     NULLIF(TRIM(r.agent_name), '') AS agent_name,
                     NULLIF(TRIM(r.project_code), '') AS project_code,
                     r.status AS status
              FROM runtime_run r
              WHERE r.trace_id IS NOT NULL
                AND r.started_at &gt;= #{since}
                AND r.started_at &lt;= #{until}
                <if test="projectCodes != null and !projectCodes.isEmpty()">
                  AND r.project_code IN
                  <foreach collection="projectCodes" item="code" open="(" separator="," close=")">#{code}</foreach>
                </if>
            ) t
            WHERE t.agent_id IS NOT NULL
            GROUP BY t.project_code, t.agent_id
            ORDER BY runs DESC, completed DESC, agentKey ASC, projectCode ASC
            LIMIT #{limit}
            </script>
            """)
    List<OverviewAgentRow> selectOverviewTopAgents(@Param("since") LocalDateTime since,
                                                   @Param("until") LocalDateTime until,
                                                   @Param("projectCodes") List<String> projectCodes,
                                                   @Param("limit") int limit);

    @Select("""
            <script>
            SELECT TRIM(r.project_code) AS projectCode,
                   COUNT(*) AS runs,
                   COUNT(DISTINCT CASE WHEN r.user_id IS NOT NULL AND TRIM(r.user_id) &lt;&gt; '' THEN TRIM(r.user_id) END) AS users,
                   COALESCE(SUM(CASE WHEN r.token_cost &gt; 0 THEN r.token_cost ELSE 0 END), 0) AS tokens,
                   COALESCE(SUM(CASE WHEN r.token_cost &gt; 0 THEN 1 ELSE 0 END), 0) AS recordedTokenRuns,
                   COALESCE(SUM(CASE WHEN r.status = 'COMPLETED' THEN 1 ELSE 0 END), 0) AS completed,
                   COALESCE(SUM(CASE WHEN r.status IN ('COMPLETED', 'FAILED', 'TIMED_OUT', 'CANCELLED') THEN 1 ELSE 0 END), 0) AS terminal
            FROM runtime_run r
            WHERE r.trace_id IS NOT NULL
              AND r.started_at &gt;= #{since}
              AND r.started_at &lt;= #{until}
              AND r.project_code IS NOT NULL
              AND TRIM(r.project_code) &lt;&gt; ''
              <if test="projectCodes != null and !projectCodes.isEmpty()">
                AND r.project_code IN
                <foreach collection="projectCodes" item="code" open="(" separator="," close=")">#{code}</foreach>
              </if>
            GROUP BY TRIM(r.project_code)
            ORDER BY runs DESC, projectCode ASC
            </script>
            """)
    List<OverviewProjectRow> selectOverviewProjects(@Param("since") LocalDateTime since,
                                                    @Param("until") LocalDateTime until,
                                                    @Param("projectCodes") List<String> projectCodes);

    @Select("""
            <script>
            SELECT TRIM(r.project_code) AS projectCode,
                   EXTRACT(YEAR FROM r.started_at) AS bucketYear,
                   EXTRACT(MONTH FROM r.started_at) AS bucketMonth,
                   EXTRACT(DAY FROM r.started_at) AS bucketDay,
                   <choose>
                     <when test="hourly">EXTRACT(HOUR FROM r.started_at)</when>
                     <otherwise>0</otherwise>
                   </choose> AS bucketHour,
                   COUNT(*) AS runs
            FROM runtime_run r
            WHERE r.trace_id IS NOT NULL
              AND r.started_at &gt;= #{since}
              AND r.started_at &lt;= #{until}
              AND r.project_code IS NOT NULL
              AND TRIM(r.project_code) &lt;&gt; ''
              <if test="projectCodes != null and !projectCodes.isEmpty()">
                AND r.project_code IN
                <foreach collection="projectCodes" item="code" open="(" separator="," close=")">#{code}</foreach>
              </if>
            GROUP BY TRIM(r.project_code),
                     EXTRACT(YEAR FROM r.started_at),
                     EXTRACT(MONTH FROM r.started_at),
                     EXTRACT(DAY FROM r.started_at)
                     <if test="hourly">, EXTRACT(HOUR FROM r.started_at)</if>
            </script>
            """)
    List<OverviewProjectBucketRow> selectOverviewProjectBuckets(@Param("since") LocalDateTime since,
                                                                @Param("until") LocalDateTime until,
                                                                @Param("projectCodes") List<String> projectCodes,
                                                                @Param("hourly") boolean hourly);

    record OverviewTotalsRow(long totalRuns, long agentRuns, long workflowRuns,
                             long completedRuns, long failedRuns, long timedOutRuns,
                             long cancelledRuns, long runningRuns, long windowSuspendedRuns,
                             long guardDeniedCount, long distinctUsers, long identifiedRuns,
                             long recordedTokens, long recordedTokenRuns) {}

    record OverviewBucketRow(int bucketYear, int bucketMonth, int bucketDay, int bucketHour,
                             long runs, long tokens, long users, long completed, long terminal) {}

    record OverviewAgentRow(String agentKey, String agentId, String agentKeySlug,
                            String agentName, String projectCode,
                            long runs, long completed, long terminal) {}

    record OverviewProjectRow(String projectCode, long runs, long users, long tokens,
                              long recordedTokenRuns, long completed, long terminal) {}

    record OverviewProjectBucketRow(String projectCode, int bucketYear, int bucketMonth,
                                    int bucketDay, int bucketHour, long runs) {}

}
