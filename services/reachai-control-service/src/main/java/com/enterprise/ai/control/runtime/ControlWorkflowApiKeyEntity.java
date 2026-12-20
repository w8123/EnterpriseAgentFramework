package com.enterprise.ai.control.runtime;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("control_workflow_api_key")
public class ControlWorkflowApiKeyEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String keyId;

    private String workflowId;

    private String name;

    private String secretHash;

    private String secretHint;

    private Integer rateLimitPerMinute;

    private LocalDateTime expiresAt;

    private LocalDateTime revokedAt;

    private LocalDateTime lastUsedAt;

    private Long createdByUserId;

    private Long revokedByUserId;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
