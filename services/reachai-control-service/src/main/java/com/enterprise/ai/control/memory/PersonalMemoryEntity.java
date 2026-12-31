package com.enterprise.ai.control.memory;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** One user-owned long-term memory. Deleting a memory removes the row. */
@Data
@TableName("control_personal_memory")
public class PersonalMemoryEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String memoryKey;
    private String revisionKey;
    private String tenantId;
    private String ownerId;
    private String ownerDomain;
    /** {@code personal} or {@code project:<code>}; see {@link PersonalMemoryScope}. */
    private String scopeKey;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String projectCode;
    private Long groupId;
    private String memoryType;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String title;
    private String content;
    private String contentSha256;
    /** Hashed semantic key; memories sharing a key replace each other. */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String semanticKey;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String tagsJson;
    private String sourceType;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String sourceAgentId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String sourceSessionId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private LocalDateTime expiresAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
