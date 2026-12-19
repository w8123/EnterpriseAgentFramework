package com.enterprise.ai.retrieval;

import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * Canonical production retrieval request for Runtime internal API and project ingress.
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
    /** User attached to the hit log for audit attribution. */
    private String userId;
    private List<KnowledgeMetadataFilter> metadataFilters;
    private String metadataFilterLogic;
    private List<String> queries;
    private Integer contextWindowChunks;

    @com.fasterxml.jackson.annotation.JsonIgnore
    private com.enterprise.ai.common.knowledge.WorkflowKnowledgeScope workflowScope;
}
