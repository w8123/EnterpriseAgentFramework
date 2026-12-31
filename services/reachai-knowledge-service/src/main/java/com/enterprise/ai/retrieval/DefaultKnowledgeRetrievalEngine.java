package com.enterprise.ai.retrieval;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.ai.client.ModelServiceClient;
import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.domain.dto.RetrievalTestRequest;
import com.enterprise.ai.domain.dto.RetrievalTestResponse;
import com.enterprise.ai.domain.entity.Chunk;
import com.enterprise.ai.domain.entity.FileInfo;
import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.domain.entity.KnowledgeHitLog;
import com.enterprise.ai.embedding.EmbeddingService;
import com.enterprise.ai.repository.ChunkRepository;
import com.enterprise.ai.repository.FileInfoRepository;
import com.enterprise.ai.repository.KnowledgeBaseLookup;
import com.enterprise.ai.repository.KnowledgeHitLogRepository;
import com.enterprise.ai.vector.VectorSearchRequest;
import com.enterprise.ai.vector.VectorSearchResult;
import com.enterprise.ai.vector.VectorService;
import com.fasterxml.jackson.core.io.JsonStringEncoder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.*;
import java.util.stream.Collectors;

import static com.enterprise.ai.domain.KnowledgeBaseSettings.normalizeSearchMode;
import static com.enterprise.ai.domain.KnowledgeBaseSettings.requireEmbeddingModelInstanceId;
import static com.enterprise.ai.domain.KnowledgeBaseSettings.requireVectorCollectionName;

/** Retrieval execution owns recall, merge, rerank and hit evidence; catalog and file mutations stay outside. */
@Slf4j
@Service
@RequiredArgsConstructor
public class DefaultKnowledgeRetrievalEngine implements KnowledgeRetrievalEngine {
    private final KnowledgeBaseLookup knowledgeBaseLookup;
    private final FileInfoRepository fileInfoRepository;
    private final ChunkRepository chunkRepository;
    private final KnowledgeHitLogRepository knowledgeHitLogRepository;
    private final EmbeddingService embeddingService;
    private final ModelServiceClient modelServiceClient;
    private final VectorService vectorService;

    private com.enterprise.ai.external.ExternalKnowledgeService external;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setExternalKnowledgeService(com.enterprise.ai.external.ExternalKnowledgeService external) {
        this.external = external;
    }

    @Value("${rag.default-top-k:5}")
    private int defaultTopK;
    @Value("${rag.score-threshold:0.5}")
    private float defaultScoreThreshold;
    @Value("${rag.vector-retry-delay-ms:300}")
    private long vectorRetryDelayMs = 300;

    private static final int VECTOR_RECALL_ATTEMPTS = 2;
    private static final int MAX_MILVUS_IN_LITERALS = 200;
    private static final float RERANK_COARSE_WEIGHT = 0.35f;
    private static final float RERANK_MODEL_WEIGHT = 0.65f;

    /**
     * Production retrieval engine shared by console retrievalTest and {@link KnowledgeRetrievalCore}.
     */
    @Override
    public RetrievalTestResponse execute(RetrievalTestRequest request) {
        long start = System.currentTimeMillis();
        Set<Long> allowedKbIds = request.getAllowedKnowledgeBaseIds();

        List<KnowledgeBase> knowledgeBases = knowledgeBaseLookup.resolveActive(request.getKnowledgeBaseCodes());
        if (allowedKbIds != null) {
            knowledgeBases = knowledgeBases.stream()
                    .filter(kb -> kb != null && kb.getId() != null && allowedKbIds.contains(kb.getId()))
                    .toList();
        }
        var authorized = checkedWorkflowBases(request, knowledgeBases);
        int topK = request.getTopK() != null ? request.getTopK()
                : knowledgeBases.stream().map(KnowledgeBase::getTopK).filter(Objects::nonNull)
                        .max(Integer::compare).orElse(defaultTopK);
        topK = Math.max(1, Math.min(topK, 100));
        String searchMode = normalizeSearchMode(request.getSearchMode(),
                knowledgeBases.size() == 1 ? normalizeSearchMode(knowledgeBases.get(0).getSearchMode(), "hybrid") : "hybrid");
        List<String> effectiveQueries = resolveEffectiveQueries(request.getQuery(), request.getQueries());
        int contextWindowChunks = sanitizeContextWindowChunks(request.getContextWindowChunks());

        List<RetrievalTestResponse.RetrievalItem> allItems = new ArrayList<>();
        List<RetrievalTestResponse.RetrievalItem> externalItems = new ArrayList<>();
        Map<String, ChannelWeights> channelsByCode = new HashMap<>();
        Map<String, Double> rrfByKey = new LinkedHashMap<>();
        Map<String, Set<Integer>> queryHitsByKey = new LinkedHashMap<>();
        int externalCandidateCount = 0;
        int vectorRawCandidateCount = 0;
        int vectorAcceptedCandidateCount = 0;
        int keywordRawCandidateCount = 0;
        int keywordAcceptedCandidateCount = 0;
        int failedKnowledgeBaseCount = 0;
        long retrievalStageStartedAt = System.currentTimeMillis();

        List<KnowledgeMetadataFilter> metadataFilters = request.getMetadataFilters();
        String metadataFilterLogic = request.getMetadataFilterLogic();
        boolean hasMetadataFilters = metadataFilters != null && !metadataFilters.isEmpty();

        for (KnowledgeBase kb : knowledgeBases) {
            if (hasMetadataFilters && !kbAllowsMetadataFilters(kb.getCode(), metadataFilters, metadataFilterLogic)) {
                continue;
            }
            float threshold = request.getScoreThreshold() != null ? request.getScoreThreshold()
                    : valueOrDefault(kb.getSimilarityThreshold(), defaultScoreThreshold);
            int kbTopK = request.getTopK() == null && kb.getTopK() != null
                    ? Math.max(1, Math.min(topK, kb.getTopK())) : topK;
            // Vector entries can be stale, disabled or outside the requested file. Bound overfetch per channel.
            int poolSize = Math.min(100, Math.max(24, kbTopK * 4));

            if (com.enterprise.ai.domain.KnowledgeBaseSettings.isExternal(kb)) {
                try {
                    if (external == null) {
                        throw new IllegalStateException("外部知识库功能未启用");
                    }
                    var hits = external.search(kb, request.getQuery(), kbTopK, threshold);
                    externalCandidateCount += hits.size();
                    int rank = 0;
                    for (var hit : hits) {
                        externalItems.add(externalItem(kb, hit, rank++));
                    }
                } catch (Exception e) {
                    failedKnowledgeBaseCount++;
                    log.warn("检索外部知识库 {} 失败: {}", kb.getCode(), e.getMessage());
                }
                continue;
            }
            ChannelWeights weights = ChannelWeights.resolve(searchMode, request, kb);
            channelsByCode.put(kb.getCode(), weights);
            try {
                KbFilterPlan filterPlan = hasMetadataFilters
                        ? resolveKbFilterPlan(kb, metadataFilters, metadataFilterLogic)
                        : KbFilterPlan.UNFILTERED;
                if (filterPlan.emptyMatch()) {
                    continue;
                }
                for (int qIdx = 0; qIdx < effectiveQueries.size(); qIdx++) {
                    String currentQuery = effectiveQueries.get(qIdx);
                    double qWeight = qIdx == 0 ? 1.2 : 1.0;
                    if (weights.vector() > 0) {
                        List<VectorSearchResult> results = vectorRecall(currentQuery, kb, poolSize, filterPlan.milvusExpr());
                        if (results == null) {
                            results = List.of();
                        }
                        vectorRawCandidateCount += results.size();

                        List<VectorSearchResult> thresholdPassed = results.stream()
                                .filter(sr -> sr != null && sr.getScore() >= threshold && StringUtils.hasText(sr.getId()))
                                .toList();
                        if (!thresholdPassed.isEmpty()) {
                            Map<String, Chunk> chunkByVectorId = findChunksByVectorIds(
                                    kb.getId(),
                                    thresholdPassed.stream().map(VectorSearchResult::getId).distinct().toList());
                            int vecRank = 1;
                            for (VectorSearchResult sr : thresholdPassed) {
                                Chunk chunk = chunkByVectorId.get(sr.getId());
                                if (chunk == null || (chunk.getEnabled() != null && chunk.getEnabled() == 0)) {
                                    continue;
                                }
                                if (filterPlan.allowedChunkIds() != null && !filterPlan.allowedChunkIds().contains(chunk.getId())) {
                                    continue;
                                }
                                if (filterPlan.allowedFileIds() != null && !filterPlan.allowedFileIds().contains(chunk.getFileId())) {
                                    continue;
                                }
                                RetrievalTestResponse.RetrievalItem item = buildRetrievalItem(kb, chunk);
                                item.setVectorScore(sr.getScore());
                                item.setScore(sr.getScore());
                                item.setReason("vector");
                                allItems.add(item);
                                vectorAcceptedCandidateCount++;
                                String itemKey = mergeKeyFor(item);
                                rrfByKey.merge(itemKey, qWeight / (60.0 + vecRank), Double::sum);
                                queryHitsByKey.computeIfAbsent(itemKey, k -> new LinkedHashSet<>()).add(qIdx);
                                vecRank++;
                            }
                        }
                    }
                    if (weights.keyword() > 0) {
                        List<Chunk> keywordCandidates = keywordSearch(kb.getId(), currentQuery, poolSize, filterPlan);
                        if (keywordCandidates == null) {
                            keywordCandidates = List.of();
                        }
                        keywordRawCandidateCount += keywordCandidates.size();
                        List<RetrievalTestResponse.RetrievalItem> kwMatched = new ArrayList<>();
                        for (Chunk chunk : keywordCandidates) {
                            float keywordScore = keywordScore(currentQuery, searchableText(chunk));
                            if (keywordScore >= threshold) {
                                RetrievalTestResponse.RetrievalItem item = buildRetrievalItem(kb, chunk);
                                item.setKeywordScore(keywordScore);
                                item.setScore(keywordScore);
                                item.setReason("keyword");
                                allItems.add(item);
                                kwMatched.add(item);
                                keywordAcceptedCandidateCount++;
                            }
                        }
                        kwMatched.sort(Comparator.comparingDouble(RetrievalTestResponse.RetrievalItem::getKeywordScore).reversed());
                        for (int kwRank = 0; kwRank < kwMatched.size(); kwRank++) {
                            String itemKey = mergeKeyFor(kwMatched.get(kwRank));
                            rrfByKey.merge(itemKey, qWeight / (60.0 + kwRank + 1), Double::sum);
                            queryHitsByKey.computeIfAbsent(itemKey, k -> new LinkedHashSet<>()).add(qIdx);
                        }
                    }
                }
            } catch (Exception e) {
                failedKnowledgeBaseCount++;
                log.warn("检索知识库 {} 失败: {}", kb.getCode(), e.getMessage());
            }
        }
        long retrievalStageMs = Math.max(0L, System.currentTimeMillis() - retrievalStageStartedAt);
        int preMergeCandidateCount = allItems.size();

        Map<String, KnowledgeBase> kbMap = knowledgeBases.stream()
                .collect(Collectors.toMap(KnowledgeBase::getCode, kb -> kb, (a, b) -> a));
        Map<String, RetrievalTestResponse.RetrievalItem> merged = new LinkedHashMap<>();
        for (RetrievalTestResponse.RetrievalItem item : allItems) {
            String key = mergeKeyFor(item);
            RetrievalTestResponse.RetrievalItem existing = merged.get(key);
            if (existing == null) {
                merged.put(key, item);
            } else {
                if (item.getVectorScore() != null
                        && (existing.getVectorScore() == null || item.getVectorScore() > existing.getVectorScore())) {
                    existing.setVectorScore(item.getVectorScore());
                }
                if (item.getKeywordScore() != null
                        && (existing.getKeywordScore() == null || item.getKeywordScore() > existing.getKeywordScore())) {
                    existing.setKeywordScore(item.getKeywordScore());
                }
            }
        }
        allItems = new ArrayList<>(merged.values());
        int mergedCandidateCount = allItems.size();

        long rerankStageStartedAt = System.currentTimeMillis();
        applyModelRerank(request.getQuery(), kbMap, allItems, request.getRerankEnabled());
        if (!externalItems.isEmpty()) {
            applyModelRerank(request.getQuery(), kbMap, externalItems, request.getRerankEnabled());
        }
        long rerankStageMs = Math.max(0L, System.currentTimeMillis() - rerankStageStartedAt);

        boolean multiQueryRrfActive = effectiveQueries.size() > 1;
        for (RetrievalTestResponse.RetrievalItem item : allItems) {
            KnowledgeBase kb = kbMap.get(item.getKnowledgeBaseCode());
            boolean useRerank = request.getRerankEnabled() != null ? request.getRerankEnabled()
                    : kb != null && Boolean.TRUE.equals(kb.getRerankEnabled());
            scoreItem(searchMode, channelsByCode.get(item.getKnowledgeBaseCode()), useRerank, item);
            if (multiQueryRrfActive && item.getScore() != null) {
                String key = mergeKeyFor(item);
                double rrf = rrfByKey.getOrDefault(key, 0.0);
                int hitQueries = queryHitsByKey.getOrDefault(key, Set.of()).size();
                float rrfBonus = Math.min(0.15f, (float) (rrf * 2.5) + (hitQueries > 1 ? 0.03f * (hitQueries - 1) : 0f));
                item.setScore(Math.min(1.0f, item.getScore() + rrfBonus));
                item.setReason(item.getReason() + " + rrf(queries=" + hitQueries + ")");
            }
        }
        for (RetrievalTestResponse.RetrievalItem extItem : externalItems) {
            KnowledgeBase kb = kbMap.get(extItem.getKnowledgeBaseCode());
            boolean useRerank = request.getRerankEnabled() != null ? request.getRerankEnabled()
                    : kb != null && Boolean.TRUE.equals(kb.getRerankEnabled());
            if (useRerank && extItem.getRerankScore() != null && extItem.getScore() != null) {
                extItem.setScore(extItem.getScore() * RERANK_COARSE_WEIGHT + extItem.getRerankScore() * RERANK_MODEL_WEIGHT);
                extItem.setReason(extItem.getReason() + " + rerank");
            } else {
                extItem.setRerankScore(null);
                if (!allItems.isEmpty() && "IMA".equalsIgnoreCase(extItem.getExternalProvider()) && extItem.getScore() != null) {
                    // IMA produces positional scores (0.95, 0.90...) rather than true cosine similarities;
                    // calibrate with lexical overlap when blending alongside real similarity-scored local KBs.
                    float lexical = keywordScore(request.getQuery(), extItem.getContent());
                    extItem.setScore(extItem.getScore() * 0.45f + Math.max(0.30f, lexical) * 0.55f);
                    extItem.setReason(extItem.getReason() + " + calibrated");
                }
            }
        }
        int rerankedCandidateCount = (int) allItems.stream()
                .filter(item -> item.getRerankScore() != null)
                .count()
                + (int) externalItems.stream().filter(item -> item.getRerankScore() != null).count();
        allItems = allItems.stream()
                .filter(item -> item.getScore() != null)
                .collect(Collectors.toList());
        int scoreAcceptedCandidateCount = allItems.size();
        allItems.addAll(externalItems);

        allItems.sort(Comparator.comparingDouble(RetrievalTestResponse.RetrievalItem::getScore).reversed());
        List<RetrievalTestResponse.RetrievalItem> topItems;
        if (hasMetadataFilters) {
            enrichRetrievalItems(allItems);
            allItems = allItems.stream()
                    .filter(item -> KnowledgeMetadataFilter.matchesAll(
                            metadataFilters, metadataFilterLogic, metadataAttributes(item)))
                    .collect(Collectors.toList());
            topItems = allItems.stream().limit(topK).collect(Collectors.toList());
        } else {
            topItems = allItems.stream().limit(topK).collect(Collectors.toList());
            enrichRetrievalItems(topItems);
        }
        if (contextWindowChunks > 0) {
            expandParentContext(topItems, kbMap, contextWindowChunks);
        }

        if (request.getWorkflowScope() != null && !authorized.equals(
                checkedWorkflowBases(request, knowledgeBaseLookup.resolveActive(request.getKnowledgeBaseCodes())))) {
            throw new IllegalArgumentException("知识库引用已变更，请检查工作流");
        }
        boolean logFailed = false;
        if (Boolean.TRUE.equals(request.getRecordHit()) && failedKnowledgeBaseCount == 0) {
            try {
                if (topItems.isEmpty()) {
                    recordMisses(request, knowledgeBases, searchMode);
                } else {
                    recordHits(request, kbMap, topItems, searchMode);
                }
            } catch (org.springframework.dao.DataAccessException e) {
                logFailed = true;
                log.warn("知识库命中统计未完整记录，原因 {}", e.getClass().getSimpleName());
            }
        }
        long costMs = System.currentTimeMillis() - start;
        Map<String, Object> diagnostics = new LinkedHashMap<>();
        diagnostics.put("hitLoggingFailed", logFailed);
        diagnostics.put("knowledgeBaseCount", knowledgeBases.size());
        diagnostics.put("failedKnowledgeBaseCount", failedKnowledgeBaseCount);
        diagnostics.put("externalCandidateCount", externalCandidateCount);
        diagnostics.put("vectorRawCandidateCount", vectorRawCandidateCount);
        diagnostics.put("vectorAcceptedCandidateCount", vectorAcceptedCandidateCount);
        diagnostics.put("keywordRawCandidateCount", keywordRawCandidateCount);
        diagnostics.put("keywordAcceptedCandidateCount", keywordAcceptedCandidateCount);
        diagnostics.put("preMergeCandidateCount", preMergeCandidateCount);
        diagnostics.put("mergedCandidateCount", mergedCandidateCount);
        diagnostics.put("rerankedCandidateCount", rerankedCandidateCount);
        diagnostics.put("scoreAcceptedCandidateCount", scoreAcceptedCandidateCount);
        diagnostics.put("scoreFilteredCandidateCount",
                Math.max(0, mergedCandidateCount - scoreAcceptedCandidateCount));
        diagnostics.put("topKTruncatedCandidateCount",
                Math.max(0, scoreAcceptedCandidateCount - topItems.size()));
        diagnostics.put("returnedCandidateCount", topItems.size());
        diagnostics.put("queryVariantCount", effectiveQueries.size());
        diagnostics.put("contextWindowChunks", contextWindowChunks);
        diagnostics.put("retrievalStageMs", retrievalStageMs);
        diagnostics.put("rerankStageMs", rerankStageMs);
        diagnostics.put("totalCostMs", costMs);
        return RetrievalTestResponse.builder()
                .query(request.getQuery())
                .searchMode(searchMode)
                .totalResults(topItems.size())
                .costMs(costMs)
                .items(topItems)
                .diagnostics(diagnostics)
                .build();
    }

    static Map<String, Long> checkedWorkflowBases(RetrievalTestRequest request, List<KnowledgeBase> bases) {
        var scope = request.getWorkflowScope();
        if (scope == null) return Map.of();
        var ids = new LinkedHashMap<String, Long>();
        for (var base : bases) {
            if (!scope.allows(base.getId(), base.getScope(), base.getWorkspaceId(), base.getProjectCode())) {
                throw new IllegalArgumentException("工作流无权使用指定知识库或引用已变更");
            }
            if (scope.resourceAuthorized() && com.enterprise.ai.domain.KnowledgeBaseSettings.isExternal(base)
                    && !scope.externalQuery()) {
                throw new IllegalArgumentException("该工作流尚未获准向外部知识源发送检索问题");
            }
            ids.put(base.getCode(), base.getId());
        }
        if (ids.isEmpty() || !ids.keySet().equals(new LinkedHashSet<>(request.getKnowledgeBaseCodes()))) {
            throw new IllegalArgumentException("知识库未启用或引用已变更");
        }
        return ids;
    }

    private void enrichRetrievalItems(List<RetrievalTestResponse.RetrievalItem> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        List<RetrievalTestResponse.RetrievalItem> localItems = items.stream()
                .filter(item -> item.getExternalProvider() == null)
                .toList();
        if (localItems.isEmpty()) {
            return;
        }
        Set<String> fileIds = localItems.stream()
                .map(RetrievalTestResponse.RetrievalItem::getFileId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        List<FileInfo> files = fileIds.isEmpty() ? List.of() : fileInfoRepository.selectList(
                new LambdaQueryWrapper<FileInfo>().in(FileInfo::getFileId, fileIds));
        Map<String, FileInfo> fileMap = files == null ? Map.of() : files.stream()
                .collect(Collectors.toMap(FileInfo::getFileId, f -> f, (a, b) -> a));

        localItems.forEach(item -> {
            FileInfo info = fileMap.get(item.getFileId());
            item.setFileName(info != null && StringUtils.hasText(info.getFileName()) ? info.getFileName() : "未知文件");
            if (info != null && StringUtils.hasText(info.getFileType())) {
                item.setFileType(info.getFileType());
            }
        });
    }

    static RetrievalTestResponse.RetrievalItem externalItem(KnowledgeBase kb, com.enterprise.ai.external.ExternalKnowledgeHit hit, int rank) {
        String provider = kb.getExternalProvider() == null ? "EXTERNAL" : kb.getExternalProvider();
        String documentId = hit.documentId() == null || hit.documentId().isBlank() ? "doc" : hit.documentId();
        String hitId = hit.id() == null || hit.id().isBlank() ? documentId + "#" + rank : hit.id();
        String documentName = hit.documentName() == null || hit.documentName().isBlank() ? "外部文档" : hit.documentName();
        return RetrievalTestResponse.RetrievalItem.builder()
                .chunkId("ext:" + kb.getCode() + ":" + hitId)
                .fileId("ext:" + provider.toLowerCase(Locale.ROOT) + ":" + documentId)
                .fileName(documentName)
                .content(hit.content())
                .score(hit.score())
                .vectorScore(hit.score())
                .hitCount(0)
                .knowledgeBaseCode(kb.getCode())
                .reason("external " + provider + " (score=" + String.format(Locale.ROOT, "%.3f", hit.score()) + ")")
                .externalProvider(provider)
                .externalKnowledgeBaseId(kb.getId())
                .build();
    }

    private static Map<String, String> metadataAttributes(RetrievalTestResponse.RetrievalItem item) {
        Map<String, String> attrs = new LinkedHashMap<>();
        if (item == null) {
            return attrs;
        }
        if (item.getFileName() != null) attrs.put("fileName", item.getFileName());
        if (item.getFileType() != null) attrs.put("fileType", item.getFileType());
        if (item.getFileId() != null) attrs.put("fileId", item.getFileId());
        if (item.getTitle() != null) attrs.put("title", item.getTitle());
        if (item.getElementType() != null) attrs.put("elementType", item.getElementType());
        if (item.getSectionPath() != null) attrs.put("sectionPath", item.getSectionPath());
        if (item.getKnowledgeBaseCode() != null) attrs.put("knowledgeBaseCode", item.getKnowledgeBaseCode());
        return attrs;
    }

    private RetrievalTestResponse.RetrievalItem buildRetrievalItem(KnowledgeBase kb, Chunk chunk) {
        return RetrievalTestResponse.RetrievalItem.builder()
                .chunkDbId(chunk.getId())
                .chunkId(chunk.getVectorId())
                .fileId(chunk.getFileId())
                .title(chunk.getTitle())
                .elementType(chunk.getElementType())
                .sectionPath(chunk.getSectionPath())
                .sourceLocatorJson(chunk.getSourceLocatorJson())
                .content(chunk.getContent())
                .score(0f)
                .hitCount(chunk.getHitCount() != null ? chunk.getHitCount() : 0)
                .knowledgeBaseCode(kb.getCode())
                .chunkIndex(chunk.getChunkIndex())
                .build();
    }

    private Map<String, Chunk> findChunksByVectorIds(Long knowledgeBaseId, List<String> vectorIds) {
        if (vectorIds == null || vectorIds.isEmpty()) {
            return Map.of();
        }
        List<Chunk> chunks = chunkRepository.selectByKnowledgeBaseAndVectorIds(knowledgeBaseId, vectorIds);
        if (chunks == null || chunks.isEmpty()) {
            return Map.of();
        }
        Map<String, Chunk> byVectorId = new LinkedHashMap<>();
        for (Chunk chunk : chunks) {
            if (chunk != null && StringUtils.hasText(chunk.getVectorId())
                    && Objects.equals(knowledgeBaseId, chunk.getKnowledgeBaseId())) {
                byVectorId.putIfAbsent(chunk.getVectorId(), chunk);
            }
        }
        return byVectorId;
    }

    private List<Chunk> keywordSearch(Long knowledgeBaseId, String queryText, int limit, KbFilterPlan filterPlan) {
        List<String> terms = tokenize(queryText);
        if (terms.isEmpty()) {
            return List.of();
        }
        String phrase = queryText.trim().toLowerCase(Locale.ROOT);
        if ((filterPlan.allowedFileIds() != null && filterPlan.allowedFileIds().isEmpty())
                || (filterPlan.allowedChunkIds() != null && filterPlan.allowedChunkIds().isEmpty())) {
            return List.of();
        }
        return chunkRepository.keywordCandidates(
                knowledgeBaseId, terms, phrase, filterPlan.allowedFileIds(), filterPlan.allowedChunkIds(), limit);
    }

    private static String searchableText(Chunk chunk) {
        if (chunk == null) {
            return "";
        }
        String content = chunk.getContent() == null ? "" : chunk.getContent();
        boolean hasSection = StringUtils.hasText(chunk.getSectionPath());
        boolean hasTitle = StringUtils.hasText(chunk.getTitle());
        if (!hasSection && !hasTitle) {
            return content;
        }
        StringBuilder sb = new StringBuilder();
        if (hasSection) {
            sb.append(chunk.getSectionPath().trim()).append('\n');
        }
        if (hasTitle) {
            sb.append(chunk.getTitle().trim()).append('\n');
        }
        sb.append(content);
        return sb.toString();
    }

    private float keywordScore(String queryText, String content) {
        List<String> terms = tokenize(queryText);
        if (terms.isEmpty() || content == null || content.isBlank()) {
            return 0f;
        }
        String lower = content.toLowerCase(Locale.ROOT);
        long matches = terms.stream().filter(lower::contains).count();
        return Math.min(1f, (float) matches / (float) terms.size());
    }

    private record ChannelWeights(float vector, float keyword) {
        static ChannelWeights resolve(String mode, RetrievalTestRequest request, KnowledgeBase kb) {
            if ("vector".equals(mode)) return new ChannelWeights(1, 0);
            if ("keyword".equals(mode)) return new ChannelWeights(0, 1);
            Float vectorOverride = request.getVectorWeight();
            Float keywordOverride = request.getKeywordWeight();
            float vector = Objects.requireNonNullElse(vectorOverride != null ? vectorOverride : kb.getVectorWeight(), .7f);
            float keyword = Objects.requireNonNullElse(keywordOverride != null ? keywordOverride : kb.getKeywordWeight(), .3f);
            float sum = vector + keyword;
            if (!Float.isFinite(sum) || sum <= 0 || vector < 0 || keyword < 0) {
                throw new IllegalArgumentException("混合检索权重无效，请至少启用一路召回");
            }
            return new ChannelWeights(vector / sum, keyword / sum);
        }
    }

    private void scoreItem(String searchMode, ChannelWeights weights,
                           boolean useRerank, RetrievalTestResponse.RetrievalItem item) {
        float vectorScore = item.getVectorScore() != null ? item.getVectorScore() : 0f;
        float keywordScore = item.getKeywordScore() != null ? item.getKeywordScore() : 0f;
        float score = vectorScore * weights.vector() + keywordScore * weights.keyword();
        boolean rerankApplied = useRerank && item.getRerankScore() != null;
        if (rerankApplied) {
            score = score * RERANK_COARSE_WEIGHT + item.getRerankScore() * RERANK_MODEL_WEIGHT;
        } else {
            item.setRerankScore(null);
        }
        item.setScore(score);
        item.setReason(reasonFor(item, searchMode, rerankApplied));
    }

    private String reasonFor(RetrievalTestResponse.RetrievalItem item, String searchMode, boolean rerankApplied) {
        return searchMode + (rerankApplied ? " + rerank" : "")
                + " (vector=" + formatScore(item.getVectorScore())
                + ", keyword=" + formatScore(item.getKeywordScore()) + ")";
    }

    private List<VectorSearchResult> vectorRecall(String queryText, KnowledgeBase kb, int kbTopK, String filterExpression) {
        RuntimeException first = null;
        for (int attempt = 1; attempt <= VECTOR_RECALL_ATTEMPTS; attempt++) {
            try {
                List<Float> queryVector = embeddingService.embed(requireEmbeddingModelInstanceId(kb), queryText);
                VectorSearchRequest searchRequest = VectorSearchRequest.builder()
                        .collectionName(requireVectorCollectionName(kb))
                        .queryVector(queryVector)
                        .topK(kbTopK)
                        .filterExpression(filterExpression)
                        .outputFields(List.of("id", "file_id", "content"))
                        .build();
                return vectorService.search(searchRequest);
            } catch (IllegalArgumentException misconfigured) {
                throw misconfigured;
            } catch (RuntimeException e) {
                if (first == null) {
                    first = e;
                }
                if (attempt < VECTOR_RECALL_ATTEMPTS) {
                    log.warn("知识库 {} 向量检索第 {} 次失败，稍后重试: {}", kb.getCode(), attempt, e.getMessage());
                    sleepBeforeRetry();
                }
            }
        }
        throw first;
    }

    private void sleepBeforeRetry() {
        if (vectorRetryDelayMs <= 0) {
            return;
        }
        try {
            Thread.sleep(vectorRetryDelayMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private String formatScore(Float score) {
        return score == null ? "0.000" : String.format(Locale.ROOT, "%.3f", score);
    }

    static String loggedQuery(String query) {
        if (query == null || query.codePointCount(0, query.length()) <= 1024) return query;
        return query.substring(0, query.offsetByCodePoints(0, 1023)) + "…";
    }

    private void recordHits(RetrievalTestRequest request,
                            Map<String, KnowledgeBase> kbMap,
                            List<RetrievalTestResponse.RetrievalItem> items,
                            String searchMode) {
        for (RetrievalTestResponse.RetrievalItem item : items) {
            if (item.getExternalProvider() != null && item.getExternalKnowledgeBaseId() != null) {
                KnowledgeHitLog hitLog = new KnowledgeHitLog();
                hitLog.setKnowledgeBaseId(item.getExternalKnowledgeBaseId());
                hitLog.setQueryText(loggedQuery(request.getQuery()));
                hitLog.setSearchMode("external");
                hitLog.setScore(item.getScore());
                hitLog.setSource(hitSource(request));
                hitLog.setTraceId(request.getTraceId());
                hitLog.setUserId(request.getUserId());
                knowledgeHitLogRepository.insert(hitLog);
                continue;
            }
            if (item.getChunkDbId() == null) {
                continue;
            }
            KnowledgeBase kb = kbMap.get(item.getKnowledgeBaseCode());
            if (kb == null) {
                kb = knowledgeBaseLookup.requireByCode(item.getKnowledgeBaseCode());
            }
            if (chunkRepository.incrementHitCount(item.getChunkDbId()) == 1) {
                item.setHitCount((item.getHitCount() != null ? item.getHitCount() : 0) + 1);
            }
            KnowledgeHitLog hitLog = new KnowledgeHitLog();
            hitLog.setKnowledgeBaseId(kb.getId());
            hitLog.setChunkId(item.getChunkDbId());
            hitLog.setQueryText(loggedQuery(request.getQuery()));
            hitLog.setSearchMode(searchMode);
            hitLog.setScore(item.getScore());
            hitLog.setSource(hitSource(request));
            hitLog.setTraceId(request.getTraceId());
            hitLog.setUserId(request.getUserId());
            knowledgeHitLogRepository.insert(hitLog);
        }
    }

    private void applyModelRerank(String query,
                                  Map<String, KnowledgeBase> kbMap,
                                  List<RetrievalTestResponse.RetrievalItem> items,
                                  Boolean requestRerankEnabled) {
        if (items == null || items.isEmpty() || Boolean.FALSE.equals(requestRerankEnabled)) {
            return;
        }
        Map<String, List<RetrievalTestResponse.RetrievalItem>> byKb = items.stream()
                .filter(item -> item.getContent() != null && !item.getContent().isBlank())
                .collect(Collectors.groupingBy(RetrievalTestResponse.RetrievalItem::getKnowledgeBaseCode));
        byKb.forEach((kbCode, group) -> {
            KnowledgeBase kb = kbMap.get(kbCode);
            boolean enabled = requestRerankEnabled != null
                    ? Boolean.TRUE.equals(requestRerankEnabled)
                    : kb != null && Boolean.TRUE.equals(kb.getRerankEnabled());
            if (kb == null || !enabled || kb.getRerankModelInstanceId() == null || kb.getRerankModelInstanceId().isBlank()) {
                return;
            }
            try {
                List<String> documents = group.stream().map(RetrievalTestResponse.RetrievalItem::getContent).toList();
                ApiResult<ModelServiceClient.RerankResult> result = modelServiceClient.rerank(
                        new ModelServiceClient.RerankParam(kb.getRerankModelInstanceId(), query, documents, documents.size(), Map.of()));
                if (result.getCode() != 200 || result.getData() == null || result.getData().results() == null) {
                    log.warn("Rerank failed for kb={}, message={}", kbCode, result.getMessage());
                    return;
                }
                for (ModelServiceClient.RerankItem rerankItem : result.getData().results()) {
                    int index = rerankItem.index();
                    if (index >= 0 && index < group.size()) {
                        group.get(index).setRerankScore(rerankItem.score());
                    }
                }
            } catch (Exception e) {
                log.warn("Rerank model failed for kb={}, error={}", kbCode, e.getMessage());
            }
        });
    }

    private static String hitSource(RetrievalTestRequest request) {
        return StringUtils.hasText(request.getHitSource()) ? request.getHitSource() : "CONSOLE";
    }

    private void recordMisses(RetrievalTestRequest request, List<KnowledgeBase> knowledgeBases, String searchMode) {
        for (KnowledgeBase kb : knowledgeBases) {
            KnowledgeHitLog hitLog = new KnowledgeHitLog();
            hitLog.setKnowledgeBaseId(kb.getId());
            hitLog.setQueryText(loggedQuery(request.getQuery()));
            hitLog.setSearchMode(searchMode);
            hitLog.setScore(0f);
            hitLog.setSource(hitSource(request));
            hitLog.setTraceId(request.getTraceId());
            hitLog.setUserId(request.getUserId());
            knowledgeHitLogRepository.insert(hitLog);
        }
    }

    static List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> terms = new ArrayList<>();
        for (String part : text.toLowerCase(Locale.ROOT).split("[\\s,.;:!?，。；：！？、()（）\\[\\]{}\"'“”‘’《》<>]+")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            StringBuilder latin = new StringBuilder();
            StringBuilder cjk = new StringBuilder();
            for (int i = 0; i < trimmed.length(); i++) {
                char c = trimmed.charAt(i);
                if (Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN) {
                    flushLatin(latin, terms);
                    cjk.append(c);
                } else {
                    flushCjk(cjk, terms);
                    latin.append(c);
                }
            }
            flushLatin(latin, terms);
            flushCjk(cjk, terms);
        }
        return terms.stream().distinct().limit(24).collect(Collectors.toList());
    }

    private static void flushLatin(StringBuilder buffer, List<String> terms) {
        if (!buffer.isEmpty()) {
            terms.add(buffer.toString());
            buffer.setLength(0);
        }
    }

    private static void flushCjk(StringBuilder buffer, List<String> terms) {
        if (buffer.isEmpty()) {
            return;
        }
        if (buffer.length() == 1) {
            terms.add(buffer.toString());
        } else {
            for (int i = 0; i + 1 < buffer.length(); i++) {
                terms.add(buffer.substring(i, i + 2));
            }
        }
        buffer.setLength(0);
    }

    private record KbFilterPlan(boolean emptyMatch,
                                Set<String> allowedFileIds,
                                Set<Long> allowedChunkIds,
                                String milvusExpr) {
        static final KbFilterPlan UNFILTERED = new KbFilterPlan(false, null, null, null);
        static final KbFilterPlan EMPTY = new KbFilterPlan(true, Set.of(), Set.of(), null);
    }

    static boolean kbAllowsMetadataFilters(String kbCode,
                                           List<KnowledgeMetadataFilter> filters,
                                           String logic) {
        if (filters == null || filters.isEmpty()) {
            return true;
        }
        boolean orLogic = "OR".equalsIgnoreCase(logic == null ? "" : logic.trim());
        List<KnowledgeMetadataFilter> valid = filters.stream()
                .filter(f -> f != null && StringUtils.hasText(f.field()))
                .toList();
        if (valid.isEmpty()) {
            return true;
        }
        Map<String, String> kbAttr = Map.of("knowledgeBaseCode", kbCode == null ? "" : kbCode);
        if (!orLogic) {
            List<KnowledgeMetadataFilter> kbOnly = valid.stream()
                    .filter(f -> "knowledgeBaseCode".equals(f.field().trim()))
                    .toList();
            return kbOnly.isEmpty() || KnowledgeMetadataFilter.matchesAll(kbOnly, "AND", kbAttr);
        }
        boolean allKbScoped = valid.stream().allMatch(f -> "knowledgeBaseCode".equals(f.field().trim()));
        return !allKbScoped || KnowledgeMetadataFilter.matchesAll(valid, "OR", kbAttr);
    }

    private KbFilterPlan resolveKbFilterPlan(KnowledgeBase kb,
                                             List<KnowledgeMetadataFilter> filters,
                                             String logic) {
        List<KnowledgeMetadataFilter> valid = filters == null ? List.of() : filters.stream()
                .filter(f -> f != null && StringUtils.hasText(f.field()))
                .toList();
        if (valid.isEmpty()) {
            return KbFilterPlan.UNFILTERED;
        }
        boolean orLogic = "OR".equalsIgnoreCase(logic == null ? "" : logic.trim());
        if (!orLogic) {
            List<KnowledgeMetadataFilter> nonKb = valid.stream()
                    .filter(f -> !"knowledgeBaseCode".equals(f.field().trim()))
                    .toList();
            if (nonKb.isEmpty()) {
                return KbFilterPlan.UNFILTERED;
            }
            boolean onlyDirectFileId = nonKb.stream().allMatch(DefaultKnowledgeRetrievalEngine::isPositiveFileIdFilter);
            if (onlyDirectFileId) {
                Set<String> candidateFileIds = intersectDirectFileIdFilters(nonKb);
                if (candidateFileIds.isEmpty()) {
                    return KbFilterPlan.EMPTY;
                }
                return new KbFilterPlan(false, candidateFileIds, null, milvusInExpr("file_id", candidateFileIds));
            }
        }

        List<FileInfo> kbFiles = fileInfoRepository.selectList(
                new LambdaQueryWrapper<FileInfo>().eq(FileInfo::getKnowledgeBaseId, kb.getId()));
        List<Chunk> kbChunkHeaders = chunkRepository.selectList(
                new LambdaQueryWrapper<Chunk>()
                        .select(Chunk::getId, Chunk::getFileId, Chunk::getVectorId,
                                Chunk::getTitle, Chunk::getElementType, Chunk::getSectionPath, Chunk::getEnabled)
                        .eq(Chunk::getKnowledgeBaseId, kb.getId())
                        .ne(Chunk::getEnabled, 0));
        Map<String, FileInfo> fileById = kbFiles == null ? Map.of() : kbFiles.stream()
                .filter(f -> f != null && StringUtils.hasText(f.getFileId()))
                .collect(Collectors.toMap(FileInfo::getFileId, f -> f, (a, b) -> a));

        boolean hasChunkLevelFilter = valid.stream().anyMatch(f -> {
            String field = f.field().trim();
            return "title".equals(field) || "elementType".equals(field) || "sectionPath".equals(field);
        });
        if (!hasChunkLevelFilter && kbFiles != null && !kbFiles.isEmpty()) {
            Set<String> matchedFileIds = new LinkedHashSet<>();
            for (FileInfo fi : kbFiles) {
                if (fi == null || !StringUtils.hasText(fi.getFileId())) continue;
                Map<String, String> attrs = new LinkedHashMap<>();
                attrs.put("knowledgeBaseCode", kb.getCode());
                attrs.put("fileId", fi.getFileId());
                if (fi.getFileName() != null) attrs.put("fileName", fi.getFileName());
                if (fi.getFileType() != null) attrs.put("fileType", fi.getFileType());
                if (KnowledgeMetadataFilter.matchesAll(valid, logic, attrs)) {
                    matchedFileIds.add(fi.getFileId());
                }
            }
            if (matchedFileIds.isEmpty()) {
                return KbFilterPlan.EMPTY;
            }
            return new KbFilterPlan(false, matchedFileIds, null, milvusInExpr("file_id", matchedFileIds));
        }

        if (kbChunkHeaders == null || kbChunkHeaders.isEmpty()) {
            return KbFilterPlan.EMPTY;
        }
        Set<Long> matchedChunkIds = new LinkedHashSet<>();
        Set<String> matchedFileIds = new LinkedHashSet<>();
        Set<String> matchedVectorIds = new LinkedHashSet<>();
        for (Chunk header : kbChunkHeaders) {
            if (header == null || (header.getEnabled() != null && header.getEnabled() == 0)) {
                continue;
            }
            FileInfo fi = header.getFileId() == null ? null : fileById.get(header.getFileId());
            Map<String, String> attrs = new LinkedHashMap<>();
            attrs.put("knowledgeBaseCode", kb.getCode());
            if (header.getFileId() != null) attrs.put("fileId", header.getFileId());
            if (fi != null && fi.getFileName() != null) attrs.put("fileName", fi.getFileName());
            if (fi != null && fi.getFileType() != null) attrs.put("fileType", fi.getFileType());
            if (header.getTitle() != null) attrs.put("title", header.getTitle());
            if (header.getElementType() != null) attrs.put("elementType", header.getElementType());
            if (header.getSectionPath() != null) attrs.put("sectionPath", header.getSectionPath());
            if (KnowledgeMetadataFilter.matchesAll(valid, logic, attrs)) {
                if (header.getId() != null) matchedChunkIds.add(header.getId());
                if (StringUtils.hasText(header.getFileId())) matchedFileIds.add(header.getFileId());
                if (StringUtils.hasText(header.getVectorId())) matchedVectorIds.add(header.getVectorId());
            }
        }
        if (matchedChunkIds.isEmpty()) {
            return KbFilterPlan.EMPTY;
        }
        String milvusExpr = matchedVectorIds.size() <= MAX_MILVUS_IN_LITERALS
                ? milvusInExpr("id", matchedVectorIds)
                : milvusInExpr("file_id", matchedFileIds);
        return new KbFilterPlan(false, matchedFileIds, matchedChunkIds, milvusExpr);
    }

    private static boolean isPositiveFileIdFilter(KnowledgeMetadataFilter filter) {
        if (filter == null || !"fileId".equals(filter.field().trim())) {
            return false;
        }
        String op = StringUtils.hasText(filter.operator()) ? filter.operator().trim().toLowerCase(Locale.ROOT) : "equals";
        return "equals".equals(op) || "eq".equals(op) || "=".equals(op) || "in".equals(op);
    }

    private static Set<String> intersectDirectFileIdFilters(List<KnowledgeMetadataFilter> filters) {
        Set<String> acc = null;
        for (KnowledgeMetadataFilter f : filters) {
            String op = StringUtils.hasText(f.operator()) ? f.operator().trim().toLowerCase(Locale.ROOT) : "equals";
            String raw = f.value() == null ? "" : f.value().trim();
            Set<String> current = new LinkedHashSet<>();
            if ("in".equals(op)) {
                for (String token : raw.split("[,，\\n]+")) {
                    if (!token.trim().isEmpty()) current.add(token.trim());
                }
            } else if (!raw.isEmpty()) {
                current.add(raw);
            }
            if (acc == null) {
                acc = current;
            } else {
                acc.retainAll(current);
            }
            if (acc.isEmpty()) {
                return Set.of();
            }
        }
        return acc == null ? Set.of() : Set.copyOf(acc);
    }

    static String milvusInExpr(String fieldName, Collection<String> values) {
        if (values == null || values.isEmpty() || values.size() > MAX_MILVUS_IN_LITERALS) {
            return null;
        }
        JsonStringEncoder encoder = JsonStringEncoder.getInstance();
        if (values.size() == 1) {
            String single = values.iterator().next();
            return fieldName + " == \"" + new String(encoder.quoteAsString(single)) + "\"";
        }
        String joined = values.stream()
                .map(v -> "\"" + new String(encoder.quoteAsString(v)) + "\"")
                .collect(Collectors.joining(", "));
        return fieldName + " in [" + joined + "]";
    }

    private float valueOrDefault(Float value, float fallback) {
        return value != null ? value : fallback;
    }

    private static String mergeKeyFor(RetrievalTestResponse.RetrievalItem item) {
        return item.getChunkDbId() != null ? "db:" + item.getChunkDbId() : "vec:" + item.getChunkId();
    }

    static List<String> resolveEffectiveQueries(String primaryQuery, List<String> extraQueries) {
        List<String> out = new ArrayList<>();
        Set<String> seenLower = new LinkedHashSet<>();
        if (StringUtils.hasText(primaryQuery)) {
            String trimmed = primaryQuery.trim();
            out.add(trimmed);
            seenLower.add(trimmed.toLowerCase(Locale.ROOT));
        }
        if (extraQueries != null) {
            for (String q : extraQueries) {
                if (out.size() >= 5) {
                    break;
                }
                if (!StringUtils.hasText(q)) {
                    continue;
                }
                String trimmed = q.trim();
                if (trimmed.length() > 2_000) {
                    trimmed = trimmed.substring(0, 2_000);
                }
                if (seenLower.add(trimmed.toLowerCase(Locale.ROOT))) {
                    out.add(trimmed);
                }
            }
        }
        return out.isEmpty() ? List.of("") : List.copyOf(out);
    }

    static int sanitizeContextWindowChunks(Integer rawWindow) {
        if (rawWindow == null || rawWindow <= 0) {
            return 0;
        }
        return Math.min(3, rawWindow);
    }

    private void expandParentContext(List<RetrievalTestResponse.RetrievalItem> items,
                                     Map<String, KnowledgeBase> kbMap,
                                     int window) {
        if (items == null || items.isEmpty() || window <= 0) {
            return;
        }
        for (RetrievalTestResponse.RetrievalItem item : items) {
            if (item == null || item.getExternalProvider() != null
                    || !StringUtils.hasText(item.getFileId()) || item.getChunkIndex() == null) {
                continue;
            }
            KnowledgeBase kb = kbMap.get(item.getKnowledgeBaseCode());
            if (kb == null || kb.getId() == null) {
                continue;
            }
            int center = item.getChunkIndex();
            int low = Math.max(0, center - window);
            int high = center + window;
            try {
                List<Chunk> neighbors = chunkRepository.selectList(
                        new LambdaQueryWrapper<Chunk>()
                                .eq(Chunk::getKnowledgeBaseId, kb.getId())
                                .eq(Chunk::getFileId, item.getFileId())
                                .ne(Chunk::getEnabled, 0)
                                .between(Chunk::getChunkIndex, low, high)
                                .orderByAsc(Chunk::getChunkIndex));
                if (neighbors == null || neighbors.isEmpty()) {
                    continue;
                }
                String merged = mergeNeighborChunks(neighbors, 4_000);
                if (StringUtils.hasText(merged)) {
                    item.setParentContext(merged);
                }
            } catch (Exception ex) {
                log.debug("Parent context expansion skipped for chunk {}: {}", item.getChunkId(), ex.getMessage());
            }
        }
    }

    static String mergeNeighborChunks(List<Chunk> orderedChunks, int maxChars) {
        StringBuilder sb = new StringBuilder();
        for (Chunk chunk : orderedChunks) {
            if (chunk == null || !StringUtils.hasText(chunk.getContent())) {
                continue;
            }
            String next = chunk.getContent().trim();
            if (sb.isEmpty()) {
                sb.append(next);
            } else {
                int overlap = findBoundaryOverlap(sb, next, 160);
                if (overlap >= 8) {
                    sb.append(next.substring(overlap));
                } else {
                    sb.append('\n').append(next);
                }
            }
            if (sb.length() >= maxChars) {
                return sb.substring(0, maxChars);
            }
        }
        return sb.toString();
    }

    private static int findBoundaryOverlap(StringBuilder left, String right, int maxCheck) {
        int limit = Math.min(maxCheck, Math.min(left.length(), right.length()));
        String tail = left.substring(left.length() - limit);
        for (int len = limit; len >= 8; len--) {
            if (right.regionMatches(0, tail, tail.length() - len, len)) {
                return len;
            }
        }
        return 0;
    }
}
