package com.enterprise.ai.domain.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 知识库创建请求
 */
@Data
public class KnowledgeBaseRequest {

    @NotBlank(message = "知识库名称不能为空")
    private String name;

    @NotBlank(message = "知识库编码不能为空")
    private String code;

    private String description;

    /** 本地知识库必填；外部知识库不需要。 */
    private String embeddingModelInstanceId;

    private String rerankModelInstanceId;

    /** LOCAL（默认）/ EXTERNAL。 */
    private String sourceType;

    /** sourceType=EXTERNAL 时的外部连接。 */
    private ExternalKnowledgeConnectionRequest external;

    private String workspaceId;

    private String projectCode;

    /** SHARED / WORKSPACE / PROJECT / RESOURCE */
    private String scope;

    private Integer dimension;

    private String searchMode;

    private Integer topK;

    private Float similarityThreshold;

    private Boolean rerankEnabled;

    private Float vectorWeight;

    private Float keywordWeight;
}
