package com.enterprise.ai.retrieval;

import com.enterprise.ai.domain.dto.RetrievalTestRequest;
import com.enterprise.ai.domain.dto.RetrievalTestResponse;
import com.enterprise.ai.security.FileAccessSnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * User-authorized Knowledge retrieval entry for Runtime, RAG and duplicate search.
 * Administrative inspection shares the engine through its separately authorized catalog entry.
 * Runtime Internal API must call this Core — not {@code retrievalTest} / RetrievalTestRequest.
 */
@Service
@RequiredArgsConstructor
public class KnowledgeRetrievalCore {

    private final KnowledgeRetrievalEngine engine;
    private final KnowledgeRetrievalAuthorization authorization;

    public KnowledgeRetrievalCoreResponse retrieve(KnowledgeRetrievalCoreRequest request) {
        if (request == null) throw new IllegalArgumentException("检索请求不能为空");
        // Without an end-user identity (evaluation, Studio trial runs) only ALL_CALLERS bases are readable.
        var snapshot = request.getUserId() == null || request.getUserId().isBlank()
                ? authorization.captureOpenOnly() : authorization.capture(request.getUserId());
        return retrieve(request, snapshot);
    }

    /** Project grants name an immutable base row. Reusing its business code must never transfer access. */
    public KnowledgeRetrievalCoreResponse retrieveOpenBase(KnowledgeRetrievalCoreRequest request, long baseId) {
        return retrieveOpenBases(request, Set.of(baseId));
    }

    public KnowledgeRetrievalCoreResponse retrieveOpenBases(KnowledgeRetrievalCoreRequest request, Set<Long> baseIds) {
        var open = authorization.captureOpenOnly();
        var scoped = new FileAccessSnapshot(null, Map.of(), baseIds.stream().filter(open::isOpen).collect(java.util.stream.Collectors.toSet()));
        return retrieve(request, scoped);
    }

    private KnowledgeRetrievalCoreResponse retrieve(KnowledgeRetrievalCoreRequest request, FileAccessSnapshot snapshot) {
        if (!snapshot.hasAccess()) {
            return KnowledgeRetrievalCoreResponse.builder().query(request.getQuery()).searchMode(request.getSearchMode())
                    .totalResults(0).costMs(0L).items(List.of()).diagnostics(Map.of())
                    .accessSnapshot(snapshot).build();
        }
        var internal = toInternal(request);
        internal.setAccessSnapshot(snapshot);
        internal.setAccessibleFileIds(request.getAccessibleFileIds() == null ? snapshot.fileIds()
                : snapshot.fileIds().stream().filter(request.getAccessibleFileIds()::contains).toList());
        internal.setFileIdFilterExpression(authorization.filter(snapshot));
        RetrievalTestResponse response = engine.execute(internal);
        // A failed source must never be indistinguishable from a successful empty
        // result, including for legacy RAG and duplicate checks using this core.
        if (response == null || response.getDiagnostics() != null
                && response.getDiagnostics().get("failedKnowledgeBaseCount") instanceof Number failed
                && failed.longValue() > 0) {
            throw new com.enterprise.ai.common.exception.BizException("知识检索暂时不可用，请稍后重试");
        }
        var result = toCore(response);
        result.setAccessSnapshot(snapshot);
        return result;
    }

    /** RAG uses the same content-release check immediately before and after its model call. */
    public boolean isCurrent(KnowledgeRetrievalCoreResponse response) {
        return response != null && authorization.isCurrent(response.getAccessSnapshot(), response.getItems());
    }

    private static RetrievalTestRequest toInternal(KnowledgeRetrievalCoreRequest request) {
        RetrievalTestRequest internal = new RetrievalTestRequest();
        if (request == null) {
            return internal;
        }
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
        internal.setUserId(request.getAuditUserId() == null ? request.getUserId() : request.getAuditUserId());
        internal.setAccessibleFileIds(request.getAccessibleFileIds());
        internal.setFileIdFilterExpression(request.getFileIdFilterExpression());
        internal.setMetadataFilters(request.getMetadataFilters());
        internal.setMetadataFilterLogic(request.getMetadataFilterLogic());
        return internal;
    }

    private static KnowledgeRetrievalCoreResponse toCore(RetrievalTestResponse response) {
        List<KnowledgeRetrievalCoreResponse.RetrievalItem> items = new ArrayList<>();
        if (response.getItems() != null) {
            for (RetrievalTestResponse.RetrievalItem item : response.getItems()) {
                if (item == null) {
                    continue;
                }
                items.add(KnowledgeRetrievalCoreResponse.RetrievalItem.builder()
                        .chunkId(item.getChunkId())
                        .chunkDbId(item.getChunkDbId())
                        .content(item.getContent())
                        .score(item.getScore())
                        .vectorScore(item.getVectorScore())
                        .keywordScore(item.getKeywordScore())
                        .rerankScore(item.getRerankScore())
                        .fileName(item.getFileName())
                        .fileType(item.getFileType())
                        .fileId(item.getFileId())
                        .title(item.getTitle())
                        .elementType(item.getElementType())
                        .sectionPath(item.getSectionPath())
                        .knowledgeBaseCode(item.getKnowledgeBaseCode())
                        .chunkIndex(item.getChunkIndex())
                        .hitCount(item.getHitCount())
                        .reason(item.getReason())
                        .externalProvider(item.getExternalProvider())
                        .externalKnowledgeBaseId(item.getExternalKnowledgeBaseId())
                        .build());
            }
        }
        return KnowledgeRetrievalCoreResponse.builder()
                .query(response.getQuery())
                .searchMode(response.getSearchMode())
                .totalResults(response.getTotalResults())
                .costMs(response.getCostMs())
                .items(items)
                .diagnostics(response.getDiagnostics() == null
                        ? Map.of()
                        : new LinkedHashMap<>(response.getDiagnostics()))
                .build();
    }
}
