package com.enterprise.ai.retrieval;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * Canonical production retrieval request shared by admin retrieval test and Runtime internal API.
 */
@Data
@Builder
public class KnowledgeRetrievalCoreRequest {

    private String query;
    private List<String> knowledgeBaseCodes;
    private Integer topK;
    private Float scoreThreshold;
    private String searchMode;
    private Boolean rerankEnabled;
    private Float vectorWeight;
    private Float keywordWeight;
    private Boolean recordHit;
    /** RUNTIME / CONSOLE; written to knowledge_hit_log.source. */
    private String hitSource;
    private String traceId;
    /** User attached to the hit log only; it must never be used to authorize file grants. */
    private String auditUserId;
    private String userId;
    private List<String> accessibleFileIds;
    private String fileIdFilterExpression;
    private List<KnowledgeMetadataFilter> metadataFilters;
    private String metadataFilterLogic;
}
