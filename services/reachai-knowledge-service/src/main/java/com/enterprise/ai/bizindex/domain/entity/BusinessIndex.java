package com.enterprise.ai.bizindex.domain.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/** Stable owner and active generation. A staged generation never changes the live search configuration in place. */
@Data
@TableName("knowledge_business_index")
public class BusinessIndex {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String consoleTenantId;
    private String tenantId;
    private Long projectId;
    private String projectCode;
    private String indexCode;
    private String indexName;
    private String sourceSystem;
    private String textTemplate;
    private String fieldSchema;
    private String embeddingModelInstanceId;
    private Integer dimension;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String rerankModelInstanceId;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String remark;
    private Boolean sdkWriteEnabled;
    private Boolean sdkSearchEnabled;
    private String status;
    private String collectionName;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String buildingCollection;
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String buildingConfig;
    private Long rebuildCursor;
    private LocalDateTime lastSyncAt;
    private Long searchCount;
    private Long searchCostMs;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;
}
