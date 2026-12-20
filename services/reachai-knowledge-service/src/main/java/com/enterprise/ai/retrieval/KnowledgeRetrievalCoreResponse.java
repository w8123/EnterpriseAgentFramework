package com.enterprise.ai.retrieval;

import com.enterprise.ai.domain.dto.RetrievalTestResponse;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * Canonical production retrieval response for Runtime internal API and project ingress.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class KnowledgeRetrievalCoreResponse {

    private String query;
    private String searchMode;
    private Integer totalResults;
    private Long costMs;
    private List<RetrievalTestResponse.RetrievalItem> items;
    /** Non-sensitive retrieval counters/timings for Runtime trace projection. */
    private Map<String, Object> diagnostics;
}
