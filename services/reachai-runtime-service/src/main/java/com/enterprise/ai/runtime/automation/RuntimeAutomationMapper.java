package com.enterprise.ai.runtime.automation;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Lang;
import com.enterprise.ai.database.DatabaseClockLanguageDriver;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.Select;
import java.util.List;

import java.time.LocalDateTime;

@Mapper
public interface RuntimeAutomationMapper extends BaseMapper<RuntimeAutomationEntity> {

    @Select("SELECT * FROM runtime_automation WHERE id = #{id} FOR UPDATE")
    RuntimeAutomationEntity lockForMaterialization(@Param("id") Long id);

    String SCOPE = """
            FROM runtime_automation a
            LEFT JOIN runtime_automation_version v ON v.id=a.current_version_id
            LEFT JOIN runtime_automation_occurrence o ON o.id=(
                SELECT MAX(h.id) FROM runtime_automation_occurrence h WHERE h.automation_id=a.id)
            LEFT JOIN runtime_automation_engine_command c ON c.id=(
                SELECT MAX(e.id) FROM runtime_automation_engine_command e WHERE e.automation_id=a.id)
            WHERE a.tenant_id=#{q.tenant}
            <if test="q.project != null"> AND a.project_code=#{q.project} </if>
            <if test="q.status != null"> AND a.status=#{q.status} </if>
            <if test="q.key != null"> AND a.automation_key=#{q.key} </if>
            <if test="q.targetId != null"> AND v.target_id=#{q.targetId} AND v.target_type=#{q.targetType} </if>
            <if test="q.keyword != null">
              AND (a.name LIKE CONCAT('%',#{q.keyword},'%') OR a.automation_key LIKE CONCAT('%',#{q.keyword},'%'))
            </if>
            """;
    String ATTENTION = """
            (a.status != 'ARCHIVED' AND (
                o.status IN ('FAILED','DEAD','REVIEW','SKIPPED') OR c.status IN ('DEAD','RETRY')
                OR EXISTS (SELECT 1 FROM runtime_automation_occurrence h
                           WHERE h.automation_id=a.id AND h.status='REVIEW')
                OR (a.status='ACTIVE' AND v.trigger_type != 'WEBHOOK'
                    AND (a.next_fire_at IS NULL OR a.next_fire_at &lt; UTC_TIMESTAMP(6)))))
            """;
    String FILTER = SCOPE + "<if test='q.attention'> AND " + ATTENTION + "</if>";

    record Filter(String tenant, String project, String status, String keyword, String key,
                  String targetType, String targetId, boolean attention) {}

    @Lang(DatabaseClockLanguageDriver.class)
    @Select("<script>SELECT COUNT(*) " + FILTER + "</script>")
    long countPage(@Param("q") Filter filter);

    @Lang(DatabaseClockLanguageDriver.class)
    @Select("<script>SELECT a.*, o.status AS last_status, o.created_at AS last_run_at, c.status AS sync_status, "
            + "CASE WHEN " + ATTENTION + " THEN 1 ELSE 0 END AS needs_attention, " + """
              (SELECT COUNT(*) FROM runtime_automation_occurrence h WHERE h.automation_id=a.id AND h.status='REVIEW') AS review_count,
              (SELECT COUNT(*) FROM runtime_automation_occurrence h WHERE h.automation_id=a.id AND h.status IN ('PENDING','RETRY')) AS pending_count,
              (SELECT COUNT(*) FROM runtime_automation_occurrence h WHERE h.automation_id=a.id AND h.status IN ('LEASED','RUNNING')) AS running_count
            """ + FILTER + " ORDER BY a.updated_at DESC, a.id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<RuntimeAutomationEntity> page(@Param("q") Filter filter, @Param("limit") int limit, @Param("offset") long offset);

    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation SET draft_version_id = #{versionId}, draft_name = #{name},
                draft_description = #{description}, revision = revision + 1, updated_by = #{actor},
                updated_at = UTC_TIMESTAMP(6)
            WHERE id = #{id} AND revision = #{revision} AND status IN ('ACTIVE','PAUSED','COMPLETED')
            """)
    int saveDraft(@Param("id") Long id, @Param("revision") Long revision,
                  @Param("versionId") Long versionId, @Param("name") String name,
                  @Param("description") String description, @Param("actor") String actor);

    @Update("""
            UPDATE runtime_automation SET draft_version_id = NULL, draft_name = NULL, draft_description = NULL
            WHERE id = #{id} AND draft_version_id = #{draftVersionId}
            """)
    int clearDraft(@Param("id") Long id, @Param("draftVersionId") Long draftVersionId);

    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation
            SET name = #{name}, description = #{description}, project_id = #{projectId},
                project_code = #{projectCode}, current_version_id = #{versionId},
                status = #{status}, next_fire_at = #{nextFireAt}, revision = revision + 1,
                updated_by = #{actor}, updated_at = UTC_TIMESTAMP(6)
            WHERE id = #{id} AND revision = #{expectedRevision} AND status <> 'ARCHIVED'
            """)
    int updateVersion(@Param("id") Long id,
                      @Param("expectedRevision") Long expectedRevision,
                      @Param("name") String name,
                      @Param("description") String description,
                      @Param("projectId") Long projectId,
                      @Param("projectCode") String projectCode,
                      @Param("versionId") Long versionId,
                      @Param("status") String status,
                      @Param("nextFireAt") LocalDateTime nextFireAt,
                      @Param("actor") String actor);

    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation
            SET status = #{nextStatus}, next_fire_at = #{nextFireAt}, revision = revision + 1,
                updated_by = #{actor}, updated_at = UTC_TIMESTAMP(6)
            WHERE id = #{id} AND revision = #{expectedRevision} AND status <> 'ARCHIVED'
            """)
    int transition(@Param("id") Long id,
                   @Param("expectedRevision") Long expectedRevision,
                   @Param("nextStatus") String nextStatus,
                   @Param("nextFireAt") LocalDateTime nextFireAt,
                   @Param("actor") String actor);

    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation
            SET next_fire_at = #{nextFireAt}, last_fire_at = #{lastFireAt}, updated_at = UTC_TIMESTAMP(6)
            WHERE id = #{id}
            """)
    int updateFireTimes(@Param("id") Long id,
                        @Param("nextFireAt") LocalDateTime nextFireAt,
                        @Param("lastFireAt") LocalDateTime lastFireAt);

    @Lang(DatabaseClockLanguageDriver.class)
    @Update("""
            UPDATE runtime_automation
            SET status = 'COMPLETED', next_fire_at = NULL, last_fire_at = #{lastFireAt},
                revision = revision + 1, updated_by = 'AUTOMATION_ENGINE', updated_at = UTC_TIMESTAMP(6)
            WHERE id = #{id} AND current_version_id = #{versionId} AND status = 'ACTIVE'
            """)
    int completeOnce(@Param("id") Long id,
                     @Param("versionId") Long versionId,
                     @Param("lastFireAt") LocalDateTime lastFireAt);
}
