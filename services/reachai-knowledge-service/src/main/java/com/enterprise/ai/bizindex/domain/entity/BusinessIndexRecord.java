package com.enterprise.ai.bizindex.domain.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/** The (indexId, bizId) row survives deletion to reject delayed replays. */
@Data
@TableName("knowledge_business_index_record")
public class BusinessIndexRecord {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long indexId;
    private String bizId;
    private Long revision;
    private String payloadHash;
    private Boolean tombstone;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String bizType;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String fieldsJson;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String sourceVersion;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String ownerUserId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String ownerOrgId;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
