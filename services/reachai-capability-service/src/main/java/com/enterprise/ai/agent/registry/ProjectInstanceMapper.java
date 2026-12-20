package com.enterprise.ai.agent.registry;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface ProjectInstanceMapper extends BaseMapper<ProjectInstanceEntity> {
    @Insert(databaseId = "dm", value = """
            MERGE INTO capability_project_instance dst
            USING (SELECT #{instance.projectId} AS project_id,
                          #{instance.projectCode} AS project_code,
                          #{instance.instanceId} AS instance_id,
                          #{instance.baseUrl} AS base_url,
                          #{instance.host} AS host,
                          #{instance.port} AS port,
                          #{instance.appVersion} AS app_version,
                          #{instance.sdkVersion} AS sdk_version,
                          'ONLINE' AS status,
                          #{instance.metadataJson} AS metadata_json,
                          #{instance.lastHeartbeatAt} AS last_heartbeat_at,
                          #{instance.createdAt} AS created_at,
                          #{instance.updatedAt} AS updated_at FROM dual) src
            ON (dst.project_code = src.project_code AND dst.instance_id = src.instance_id)
            WHEN MATCHED THEN UPDATE SET
                base_url = src.base_url, host = src.host, port = src.port,
                app_version = src.app_version, sdk_version = src.sdk_version,
                metadata_json = src.metadata_json,
                status = CASE WHEN UPPER(dst.status) = 'DISABLED' THEN 'DISABLED' ELSE 'ONLINE' END,
                last_heartbeat_at = GREATEST(COALESCE(dst.last_heartbeat_at, src.last_heartbeat_at), src.last_heartbeat_at),
                updated_at = GREATEST(COALESCE(dst.updated_at, src.updated_at), src.updated_at)
            WHEN NOT MATCHED THEN INSERT (project_id, project_code, instance_id, base_url, host, port, app_version, sdk_version, status, metadata_json, last_heartbeat_at, created_at, updated_at)
                VALUES (src.project_id, src.project_code, src.instance_id, src.base_url, src.host, src.port, src.app_version, src.sdk_version, src.status, src.metadata_json, src.last_heartbeat_at, src.created_at, src.updated_at)
            """)
    @Insert("""
            INSERT INTO capability_project_instance
                (project_id, project_code, instance_id, base_url, host, port, app_version, sdk_version,
                 status, metadata_json, last_heartbeat_at, created_at, updated_at)
            VALUES (#{instance.projectId}, #{instance.projectCode}, #{instance.instanceId}, #{instance.baseUrl},
                    #{instance.host}, #{instance.port}, #{instance.appVersion}, #{instance.sdkVersion},
                    'ONLINE', #{instance.metadataJson}, #{instance.lastHeartbeatAt}, #{instance.createdAt}, #{instance.updatedAt})
            ON DUPLICATE KEY UPDATE
                base_url = VALUES(base_url), host = VALUES(host), port = VALUES(port),
                app_version = VALUES(app_version), sdk_version = VALUES(sdk_version),
                metadata_json = VALUES(metadata_json),
                status = CASE WHEN UPPER(status) = 'DISABLED' THEN 'DISABLED' ELSE 'ONLINE' END,
                last_heartbeat_at = GREATEST(COALESCE(last_heartbeat_at, VALUES(last_heartbeat_at)), VALUES(last_heartbeat_at)),
                updated_at = GREATEST(COALESCE(updated_at, VALUES(updated_at)), VALUES(updated_at))
            """)
    int upsertHeartbeat(@Param("instance") ProjectInstanceEntity instance);

    @Update("""
            UPDATE capability_project_instance
            SET status = 'OFFLINE',
                last_heartbeat_at = GREATEST(COALESCE(last_heartbeat_at, #{observedAt}), #{observedAt}),
                updated_at = GREATEST(COALESCE(updated_at, #{observedAt}), #{observedAt})
            WHERE project_code = #{projectCode} AND instance_id = #{instanceId} AND UPPER(status) <> 'DISABLED'
            """)
    int markOffline(@Param("projectCode") String projectCode, @Param("instanceId") String instanceId,
                    @Param("observedAt") LocalDateTime observedAt);

    @Update("""
            UPDATE capability_project_instance SET status = #{status},
                updated_at = GREATEST(COALESCE(updated_at, #{updatedAt}), #{updatedAt})
            WHERE project_code = #{projectCode} AND instance_id = #{instanceId}
            """)
    int updateStatus(@Param("projectCode") String projectCode, @Param("instanceId") String instanceId,
                     @Param("status") String status, @Param("updatedAt") LocalDateTime updatedAt);
}
