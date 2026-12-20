package com.enterprise.ai.control.mcp.infrastructure.persistence;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;

@Mapper
public interface McpPlatformUploadMapper extends BaseMapper<McpPlatformUploadEntity> {

    @Select("SELECT COUNT(*) FROM control_mcp_platform_upload " +
            "WHERE connection_id = #{connectionId} AND expires_at > #{now}")
    long countActiveByConnection(@Param("connectionId") long connectionId,
                                 @Param("now") LocalDateTime now);

    @Select("SELECT id, upload_id, connection_id, user_id, file_name, size_bytes, sha256, expires_at, created_at " +
            "FROM control_mcp_platform_upload " +
            "WHERE upload_id = #{uploadId} AND connection_id = #{connectionId} AND expires_at > #{now} LIMIT 1")
    McpPlatformUploadEntity selectActiveMetadata(@Param("uploadId") String uploadId,
                                                 @Param("connectionId") long connectionId,
                                                 @Param("now") LocalDateTime now);

    @Select("SELECT id, upload_id, connection_id, user_id, file_name, size_bytes, sha256, content_bytes, expires_at, created_at " +
            "FROM control_mcp_platform_upload " +
            "WHERE upload_id = #{uploadId} AND connection_id = #{connectionId} AND expires_at > #{now} LIMIT 1")
    McpPlatformUploadEntity selectActiveWithContent(@Param("uploadId") String uploadId,
                                                    @Param("connectionId") long connectionId,
                                                    @Param("now") LocalDateTime now);

    @Delete("DELETE FROM control_mcp_platform_upload " +
            "WHERE upload_id = #{uploadId} AND connection_id = #{connectionId} AND expires_at > #{now}")
    int consumeActive(@Param("uploadId") String uploadId,
                      @Param("connectionId") long connectionId,
                      @Param("now") LocalDateTime now);

    @Delete("DELETE FROM control_mcp_platform_upload WHERE expires_at <= #{before} LIMIT #{limit}")
    int deleteExpiredBefore(@Param("before") LocalDateTime before, @Param("limit") int limit);
}
