package com.enterprise.ai.agent.registry;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import java.time.LocalDateTime;

@Mapper
public interface CapabilitySyncLogMapper extends BaseMapper<CapabilitySyncLogEntity> {
    /** The outbound exchange proves callback reachability even when intake reused a startup snapshot. */
    @Insert(databaseId = "dm", value = """
            INSERT INTO capability_sync_log(project_id, project_code, sync_id, source, status, summary_json)
            VALUES(#{projectId}, #{projectCode}, UUID(), 'PLATFORM_CALLBACK', 'VERIFIED',
                   JSON_OBJECT('targetUrl' VALUE #{targetUrl}, 'instanceId' VALUE #{instanceId},
                               'sdkLanguage' VALUE #{sdkLanguage,jdbcType=VARCHAR},
                               'snapshotSyncId' VALUE #{snapshotSyncId,jdbcType=VARCHAR}))
            """)
    @Insert("""
            INSERT INTO capability_sync_log(project_id, project_code, sync_id, source, status, summary_json)
            VALUES(#{projectId}, #{projectCode}, UUID(), 'PLATFORM_CALLBACK', 'VERIFIED',
                   JSON_OBJECT('targetUrl', #{targetUrl}, 'instanceId', #{instanceId},
                               'sdkLanguage', #{sdkLanguage,jdbcType=VARCHAR},
                               'snapshotSyncId', #{snapshotSyncId,jdbcType=VARCHAR}))
            """)
    void recordVerifiedCallback(@Param("projectId") Long projectId, @Param("projectCode") String projectCode,
                                @Param("targetUrl") String targetUrl, @Param("instanceId") String instanceId,
                                @Param("sdkLanguage") String sdkLanguage, @Param("snapshotSyncId") String snapshotSyncId);

    /** A repeated report reuses the original sync id, but advances last_seen_at. */
    @Select("""
            SELECT sync_id FROM capability_snapshot
            WHERE project_id = #{projectId} AND project_code = #{projectCode}
              AND sync_id = #{syncId} AND received = #{received} AND intake_mode = 'SOURCE'
              AND status IN ('PENDING', 'APPLIED', 'PARTIAL', 'IGNORED', 'RESOLVED')
              AND last_seen_at >= #{startedAt}
            """)
    String observedSnapshot(@Param("projectId") Long projectId, @Param("projectCode") String projectCode,
                            @Param("syncId") String syncId, @Param("received") int received,
                            @Param("startedAt") LocalDateTime startedAt);

    @Select(databaseId = "dm", value = """
            SELECT MAX(created_at) FROM capability_sync_log
            WHERE project_id = #{projectId} AND source = 'PLATFORM_CALLBACK' AND status = 'VERIFIED'
              AND HEX(JSON_VALUE(summary_json, '$.targetUrl')) = HEX(#{targetUrl})
            """)
    @Select("""
            SELECT MAX(created_at) FROM capability_sync_log
            WHERE project_id = #{projectId} AND source = 'PLATFORM_CALLBACK' AND status = 'VERIFIED'
              AND JSON_UNQUOTE(JSON_EXTRACT(summary_json, '$.targetUrl')) = BINARY #{targetUrl}
            """)
    LocalDateTime lastVerifiedCallback(@Param("projectId") Long projectId, @Param("targetUrl") String targetUrl);
}
