package com.enterprise.ai.bizindex.domain.dto;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * 业务索引列表展示 VO
 */
@Data
public class BizIndexVO {

    private Long id;
    private String projectCode;
    private String tenantId;
    private String indexCode;
    private String indexName;
    private String sourceSystem;
    private String textTemplate;
    private String fieldSchema;
    private String embeddingModelInstanceId;
    private Integer dimension;
    private String remark;
    private Boolean agentReferenceEnabled;
    private String resolverCapabilityKey;

    /** 已索引的记录数（由聚合查询动态填充） */
    private Long recordCount;

    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
