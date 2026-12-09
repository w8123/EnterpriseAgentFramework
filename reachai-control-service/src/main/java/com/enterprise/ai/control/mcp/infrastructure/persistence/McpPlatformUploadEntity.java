package com.enterprise.ai.control.mcp.infrastructure.persistence;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Control-owned multi-instance temporary upload storage for {@code /mcp/platform/uploads}
 * (max 20 MB, 1-hour TTL, connection-scoped, atomic single-use consume).
 */
@Data
@TableName("control_mcp_platform_upload")
public class McpPlatformUploadEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String uploadId;

    private Long connectionId;

    private Long userId;

    private String fileName;

    private Long sizeBytes;

    private String sha256;

    private byte[] contentBytes;

    private LocalDateTime expiresAt;

    private LocalDateTime createdAt;
}
