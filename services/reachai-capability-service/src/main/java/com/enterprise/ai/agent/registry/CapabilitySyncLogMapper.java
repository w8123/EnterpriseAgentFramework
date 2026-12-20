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
                   JSON_OBJECT('targetUrl' VALUE #{targetUrl}, 'instanceId' VALUE #{instanceId}))
            """)
    @Insert("""
            INSERT INTO capability_sync_log(project_id, project_code, sync_id, source, status, summary_json)
            VALUES(#{projectId}, #{projectCode}, UUID(), 'PLATFORM_CALLBACK', 'VERIFIED',
                   JSON_OBJECT('targetUrl', #{targetUrl}, 'instanceId', #{instanceId}))
            """)
    void recordVerifiedCallback(@Param("projectId") Long projectId, @Param("projectCode") String projectCode,
                                @Param("targetUrl") String targetUrl, @Param("instanceId") String instanceId);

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
