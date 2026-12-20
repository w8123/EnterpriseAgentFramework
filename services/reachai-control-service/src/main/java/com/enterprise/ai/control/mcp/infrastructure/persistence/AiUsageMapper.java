package com.enterprise.ai.control.mcp.infrastructure.persistence;

import com.enterprise.ai.control.mcp.application.usage.UsageEvidence;
import lombok.Data;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/** Grouped reads for 「AI 使用情况」; never selects request or response bodies. */
@Mapper
public interface AiUsageMapper {

    @Select("""
            <script>
            SELECT l.connection_id AS connectionId, l.project_code AS projectCode, l.tool_name AS toolName, l.method AS method,
                   COUNT(*) AS calls,
                   SUM(CASE WHEN l.success = 0 THEN 1 ELSE 0 END) AS failed,
                   MAX(l.created_at) AS lastAt
            FROM control_mcp_call_log l
            WHERE l.connection_id IS NOT NULL
              AND l.method IN ('tools/call', 'assistant/tools/call')
              AND l.tool_name IS NOT NULL
              AND l.tool_name &lt;&gt; 'reachai_approval_status'
              AND l.created_at &gt;= #{since} AND l.created_at &lt; #{until}
              <if test="projectCode != null">AND l.project_code = #{projectCode}</if>
            GROUP BY l.connection_id, l.project_code, l.tool_name, l.method, CAST(l.created_at AS DATE)
            </script>
            """)
    List<CallRow> selectEmployeeCalls(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until, @Param("projectCode") String projectCode);

    @Select("""
            <script>
            SELECT a.connection_id AS connectionId, a.business_user_id AS businessUserId, MAX(c.app_id) AS appId,
                   a.external_user_id AS externalUserId, MAX(a.user_name) AS userName, a.tool_kind AS toolKind,
                   a.project_code AS projectCode, MAX(a.system_name) AS systemName, a.tool_name AS toolName,
                   MAX(a.tool_description) AS toolDescription, CASE WHEN a.state='PENDING' AND a.expires_at &lt;= #{until} THEN 'EXPIRED' ELSE a.state END AS state,
                   COUNT(*) AS total,
                   MAX(a.created_at) AS lastAt
            FROM control_mcp_write_approval a
            LEFT JOIN control_ai_tool_connection c ON c.id = a.connection_id
            WHERE a.created_at &gt;= #{since} AND a.created_at &lt; #{until}
              <if test="projectCode != null">AND a.project_code = #{projectCode}</if>
            GROUP BY a.connection_id, a.business_user_id, a.external_user_id, a.tool_kind, a.project_code,
                     a.tool_name, CAST(a.created_at AS DATE),
                     CASE WHEN a.state='PENDING' AND a.expires_at &lt;= #{until} THEN 'EXPIRED' ELSE a.state END
            </script>
            """)
    List<ApprovalRow> selectApprovals(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until, @Param("projectCode") String projectCode);

    @Select("""
            <script>
            SELECT COUNT(DISTINCT c.id) FROM control_ai_tool_connection c
            <if test="projectCode != null">
              JOIN control_ai_tool_connection_system s ON s.connection_id = c.id AND s.project_code = #{projectCode}
            </if>
            WHERE c.state = 'ACTIVE'
              AND c.tool_kind &lt;&gt; 'ASSISTANT'
              AND (c.expires_at IS NULL OR c.expires_at &gt; #{now})
            </script>
            """)
    long countActiveConnections(@Param("projectCode") String projectCode, @Param("now") LocalDateTime now);

    @Select("""
            <script>
            SELECT COUNT(*) FROM control_agent_skill_version v
            JOIN control_agent_skill s ON s.id = v.skill_id
            WHERE v.source_type = 'RUN_CAPTURE' AND v.created_at &gt;= #{since} AND v.created_at &lt; #{until}
              <if test="projectCode != null">AND s.project_code = #{projectCode}</if>
            </script>
            """)
    long countCapturedSkills(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until,
                                  @Param("projectCode") String projectCode);

    @Select("""
            <script>
            SELECT s.id AS skillId, s.standard_name AS standardName, s.display_name AS displayName,
                   v.version AS version, v.status AS status, s.project_code AS projectCode,
                   v.created_by AS createdBy, v.created_at AS createdAt
            FROM control_agent_skill_version v
            JOIN control_agent_skill s ON s.id = v.skill_id
            WHERE v.source_type = 'RUN_CAPTURE' AND v.created_at &gt;= #{since} AND v.created_at &lt; #{until}
              <if test="projectCode != null">AND s.project_code = #{projectCode}</if>
            ORDER BY v.created_at DESC, v.id DESC
            LIMIT #{limit}
            </script>
            """)
    List<SkillRow> selectCapturedSkills(@Param("since") LocalDateTime since, @Param("until") LocalDateTime until,
                                  @Param("projectCode") String projectCode,
                                        @Param("limit") int limit);

    @Select("""
            <script>
            SELECT b.tenant_id AS tenantId, b.app_id AS appId, b.external_user_id AS externalUserId,
                   u.id AS businessUserId, b.external_user_name AS name, u.global_user_id AS globalUserId,
                   b.created_at AS boundAt
            FROM control_external_user_binding b
            LEFT JOIN control_business_user u ON u.id=b.business_user_id AND u.tenant_id=b.tenant_id
            WHERE (b.tenant_id, b.app_id, b.external_user_id) IN
              <foreach collection="keys" item="key" open="(" separator="," close=")">
                (#{key.tenantId}, #{key.appId}, #{key.externalUserId})
              </foreach>
            </script>
            """)
    List<AccountRow> selectAccounts(@Param("keys") Collection<com.enterprise.ai.control.mcp.application.usage.AiUsageReader.AccountKey> keys);

    @Select("""
            <script>
            SELECT u.id AS id, u.display_name AS name FROM control_business_user u
            WHERE u.id IN <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    List<NameRow> selectBusinessUserNames(@Param("ids") Collection<Long> ids);

    @Data
    class CallRow {
        private String method;
        private Long connectionId;
        private String projectCode;
        private String toolName;
        private Long calls;
        private Long failed;
        private LocalDateTime lastAt;
    }

    @Data
    class ApprovalRow {
        private Long connectionId;
        private Long businessUserId;
        private String appId;
        private String externalUserId;
        private String userName;
        private String toolKind;
        private String projectCode;
        private String systemName;
        private String toolName;
        private String toolDescription;
        private String state;
        private Long total;
        private LocalDateTime lastAt;
    }

    @Data
    class SkillRow {
        private Long skillId;
        private String standardName;
        private String displayName;
        private String version;
        private String status;
        private String projectCode;
        private String createdBy;
        private LocalDateTime createdAt;
    }

    @Data
    class AccountRow {
        private LocalDateTime boundAt;
        private String tenantId;
        private String globalUserId;
        private String appId;
        private String externalUserId;
        private Long businessUserId;
        private String name;
    }

    @Data
    class NameRow {
        private Long id;
        private String name;
    }

    /** Match both the statistical source and the selected dimension, including missing project codes. */
    @Select("""
            <script>
            <choose>
              <when test="approval">
                SELECT a.id, a.created_at AS happenedAt, a.project_code AS projectCode, a.external_user_id AS account,
                       a.tool_name AS label, CASE WHEN a.state='PENDING' AND a.expires_at &lt;= #{q.window.until}
                            THEN 'EXPIRED' ELSE a.state END AS status, a.error_code AS errorCode, a.trace_id AS traceId
                FROM control_mcp_write_approval a
                WHERE a.created_at &gt;= #{q.window.since} AND a.created_at &lt; #{q.window.until}
                  <if test="q.window.project != null">AND a.project_code = #{q.window.project}</if>
                  <if test="q.unassigned">AND a.project_code IS NULL</if>
                  <if test="q.tool != null">AND a.tool_name = #{q.tool}</if>
                  <if test="q.connectionId != null">AND a.connection_id = #{q.connectionId}</if>
                  <if test="q.businessUserId != null">AND a.business_user_id = #{q.businessUserId}</if>
                  <if test="q.failures">AND a.state = 'FAILED'</if>
              </when>
              <otherwise>
                SELECT l.id, l.created_at AS happenedAt, l.project_code AS projectCode, l.external_user_id AS account,
                       l.tool_name AS label, CASE WHEN l.success=1 THEN 'SUCCESS' ELSE 'FAILED' END AS status,
                       l.error_category AS errorCode, l.trace_id AS traceId
                FROM control_mcp_call_log l
                WHERE l.created_at &gt;= #{q.window.since} AND l.created_at &lt; #{q.window.until}
                  AND l.connection_id IS NOT NULL AND l.method=#{method}
                  AND l.tool_name IS NOT NULL AND l.tool_name &lt;&gt; 'reachai_approval_status'
                  <if test="q.window.project != null">AND l.project_code = #{q.window.project}</if>
                  <if test="q.unassigned">AND l.project_code IS NULL</if>
                  <if test="q.tool != null">AND l.tool_name = #{q.tool}</if>
                  <if test="q.connectionId != null">AND l.connection_id = #{q.connectionId}</if>
                  <if test="q.businessUserId != null">
                    AND EXISTS (SELECT 1 FROM control_ai_tool_connection c
                                WHERE c.id=l.connection_id AND c.business_user_id=#{q.businessUserId})
                  </if>
                  <if test="q.failures">AND l.success=0</if>
              </otherwise>
            </choose>
            ORDER BY happenedAt DESC, id DESC LIMIT #{limit} OFFSET #{q.offset}
            </script>
            """)
    List<EvidenceRow> evidence(@Param("q") UsageEvidence.Query query, @Param("approval") boolean approval,
                               @Param("method") String method, @Param("limit") int limit);

    @Data
    class EvidenceRow {
        private Long id;
        private LocalDateTime happenedAt;
        private String projectCode;
        private String account;
        private String label;
        private String status;
        private String errorCode;
        private String traceId;
    }

}
