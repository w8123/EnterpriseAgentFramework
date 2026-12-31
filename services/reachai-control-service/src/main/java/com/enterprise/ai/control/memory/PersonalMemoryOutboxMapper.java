package com.enterprise.ai.control.memory;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface PersonalMemoryOutboxMapper extends BaseMapper<PersonalMemoryOutboxEntity> {

    // Only materialize the most recent, scrubbed receipt. Older successes cannot mask
    // a pending edit, a superseded payload or a deletion.
    @org.apache.ibatis.annotations.Options(timeout = 1)
    @Select("""
            <script>
            SELECT o.id, o.aggregate_id, o.payload_json
              FROM control_personal_memory_outbox o
              JOIN (SELECT MAX(id) AS id FROM control_personal_memory_outbox
                      WHERE aggregate_type = 'PERSONAL_MEMORY' AND aggregate_id IN
                      <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
                      GROUP BY aggregate_id) last_event ON o.id = last_event.id
             WHERE o.status = 'PUBLISHED' AND o.event_type = 'PERSONAL_MEMORY_UPSERT'
            </script>
            """)
    java.util.List<PersonalMemoryOutboxEntity> latestReceipts(@Param("ids") java.util.List<String> ids);


    @Update("""
            UPDATE control_personal_memory_outbox
               SET payload_json = #{payloadJson},
                   status = CASE
                       WHEN status IN ('PENDING', 'PUBLISHING', 'DEAD') THEN 'SUPERSEDED'
                       ELSE status
                   END,
                   locked_at = NULL,
                   last_error = NULL,
                   updated_at = #{now}
             WHERE aggregate_type = 'PERSONAL_MEMORY'
               AND aggregate_id = #{aggregateId}
            """)
    int scrubAndSupersedePersonalMemory(@Param("aggregateId") String aggregateId,
                                        @Param("payloadJson") String payloadJson,
                                        @Param("now") LocalDateTime now);

    @Select("""
            SELECT COALESCE(SUM(CASE WHEN status IN ('PENDING', 'PUBLISHING') THEN 1 ELSE 0 END), 0)
                       AS backlog_count,
                   COALESCE(SUM(CASE WHEN status = 'DEAD' THEN 1 ELSE 0 END), 0)
                       AS dead_count,
                   COALESCE(MAX(CASE
                       WHEN status IN ('PENDING', 'PUBLISHING')
                       THEN GREATEST(TIMESTAMPDIFF(SECOND, created_at, #{now}), 0)
                       ELSE 0 END), 0) AS oldest_unpublished_seconds
              FROM control_personal_memory_outbox
             WHERE aggregate_type = 'PERSONAL_MEMORY'
               AND status IN ('PENDING', 'PUBLISHING', 'DEAD')
            """)
    PersonalMemoryOutboxStatusRow selectPersonalMemoryStatus(@Param("now") LocalDateTime now);

    @Select("""
            SELECT COUNT(*) AS total_count,
                   COALESCE(SUM(CASE WHEN status = 'PUBLISHED' THEN 1 ELSE 0 END), 0)
                       AS published_count,
                   COALESCE(SUM(CASE WHEN status = 'SUPERSEDED' THEN 1 ELSE 0 END), 0)
                       AS superseded_count,
                   COALESCE(SUM(CASE WHEN status IN ('PENDING', 'PUBLISHING') THEN 1 ELSE 0 END), 0)
                       AS pending_count,
                   COALESCE(SUM(CASE WHEN status = 'DEAD' THEN 1 ELSE 0 END), 0)
                       AS dead_count,
                   COALESCE(SUM(CASE WHEN status NOT IN
                       ('PENDING', 'PUBLISHING', 'PUBLISHED', 'DEAD', 'SUPERSEDED')
                       THEN 1 ELSE 0 END), 0) AS other_count,
                   MAX(id) AS max_source_version
              FROM control_personal_memory_outbox
             WHERE aggregate_type = 'PERSONAL_MEMORY'
               AND event_type = 'PERSONAL_MEMORY_DELETE'
               AND correlation_id = #{correlationId}
            """)
    PersonalMemoryErasureOutboxStatusRow selectErasureDeliveryStatus(
            @Param("correlationId") String correlationId);
}
