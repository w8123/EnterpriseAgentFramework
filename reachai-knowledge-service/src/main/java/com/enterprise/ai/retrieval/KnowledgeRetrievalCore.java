package com.enterprise.ai.retrieval;

import com.enterprise.ai.common.exception.BizException;
import com.enterprise.ai.domain.dto.RetrievalTestRequest;
import com.enterprise.ai.domain.dto.RetrievalTestResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Production Knowledge retrieval entry for Runtime and project ingress.
 * Isolation is enforced at the Knowledge Base scope and pinned baseId boundary.
 */
@Service
@RequiredArgsConstructor
public class KnowledgeRetrievalCore {

    private final KnowledgeRetrievalEngine engine;

    public KnowledgeRetrievalCoreResponse retrieve(KnowledgeRetrievalCoreRequest request) {
        return retrieveInternal(request, null);
    }

    /** Project grants name an immutable base row. Reusing its business code must never transfer access. */
    public KnowledgeRetrievalCoreResponse retrievePinnedBase(KnowledgeRetrievalCoreRequest request, long baseId) {
        return retrievePinnedBases(request, Set.of(baseId));
    }

    public KnowledgeRetrievalCoreResponse retrievePinnedBases(KnowledgeRetrievalCoreRequest request, Set<Long> baseIds) {
        if (baseIds == null || baseIds.isEmpty()) {
            return KnowledgeRetrievalCoreResponse.builder()
                    .query(request == null ? null : request.getQuery())
                    .searchMode(request == null ? null : request.getSearchMode())
                    .totalResults(0)
                    .costMs(0L)
                    .items(List.of())
                    .diagnostics(Map.of())
                    .build();
        }
        return retrieveInternal(request, Set.copyOf(baseIds));
    }

    private KnowledgeRetrievalCoreResponse retrieveInternal(KnowledgeRetrievalCoreRequest request, Set<Long> allowedBaseIds) {
        if (request == null) {
            throw new IllegalArgumentException("检索请求不能为空");
        }
        RetrievalTestRequest internal = toInternal(request);
        internal.setAllowedKnowledgeBaseIds(allowedBaseIds);
        internal.setWorkflowScope(request.getWorkflowScope());
        RetrievalTestResponse response = engine.execute(internal);
        if (response == null || response.getDiagnostics() != null
                && response.getDiagnostics().get("failedKnowledgeBaseCount") instanceof Number failed
                && failed.longValue() > 0) {
            throw new BizException("知识检索暂时不可用，请稍后重试");
        }
        return KnowledgeRetrievalCoreResponse.builder()
                .query(response.getQuery())
                .searchMode(response.getSearchMode())
                .totalResults(response.getTotalResults())
                .costMs(response.getCostMs())
                .items(response.getItems() == null ? List.of() : response.getItems())
                .diagnostics(response.getDiagnostics() == null
                        ? Map.of()
                        : new LinkedHashMap<>(response.getDiagnostics()))
                .build();
    }

    private static RetrievalTestRequest toInternal(KnowledgeRetrievalCoreRequest request) {
        RetrievalTestRequest internal = new RetrievalTestRequest();
        internal.setQuery(request.getQuery());
        internal.setKnowledgeBaseCodes(request.getKnowledgeBaseCodes());
        internal.setTopK(request.getTopK());
        internal.setScoreThreshold(request.getScoreThreshold());
        internal.setSearchMode(request.getSearchMode());
        internal.setRerankEnabled(request.getRerankEnabled());
        internal.setVectorWeight(request.getVectorWeight());
        internal.setKeywordWeight(request.getKeywordWeight());
        internal.setRecordHit(request.getRecordHit());
        internal.setHitSource(request.getHitSource());
        internal.setTraceId(request.getTraceId());
        internal.setUserId(request.getUserId());
        internal.setMetadataFilters(request.getMetadataFilters());
        internal.setMetadataFilterLogic(request.getMetadataFilterLogic());
        internal.setQueries(request.getQueries());
        internal.setContextWindowChunks(request.getContextWindowChunks());
        return internal;
    }
}
