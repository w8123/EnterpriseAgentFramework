package com.enterprise.ai.domain.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.List;
import java.util.Set;

/**
 * 检索请求 DTO（供管理端检索测试与核心检索共享，严禁从外部请求接受内部过滤条件）
 */
@Data
public class RetrievalTestRequest {

    @NotBlank(message = "查询内容不能为空")
    private String query;

    /** 目标知识库编码列表，为空则搜索所有已启用知识库 */
    private List<String> knowledgeBaseCodes;

    /** 返回的 topK 数量，默认5 */
    private Integer topK;

    /** 相似度分数阈值 */
    private Float scoreThreshold;

    private String searchMode;

    private Boolean rerankEnabled;

    private Float vectorWeight;

    private Float keywordWeight;

    private Boolean recordHit;

    /** Hit log source set by the server (RUNTIME / CONSOLE); never accepted from an HTTP request. */
    @JsonIgnore
    private String hitSource;

    private String traceId;

    private String userId;

    /** Optional metadata filter predicates applied to candidates prior to topK truncation. */
    private List<com.enterprise.ai.retrieval.KnowledgeMetadataFilter> metadataFilters;

    /** AND (default) or OR combination logic for metadataFilters. */
    private String metadataFilterLogic;

    /** Optional additional rewritten/sub-queries fused via Reciprocal Rank Fusion (up to 4). */
    private List<String> queries;

    /** Optional Parent-Document / neighbor section window expansion (0..3 adjacent chunks). */
    private Integer contextWindowChunks;

    @com.fasterxml.jackson.annotation.JsonIgnore
    private com.enterprise.ai.common.knowledge.WorkflowKnowledgeScope workflowScope;

    /** Optional pinned knowledge base row IDs enforced by server-side project bindings. */
    @JsonIgnore
    private Set<Long> allowedKnowledgeBaseIds;
}
