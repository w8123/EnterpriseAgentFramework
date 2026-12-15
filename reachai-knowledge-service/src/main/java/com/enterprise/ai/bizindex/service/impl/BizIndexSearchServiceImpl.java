package com.enterprise.ai.bizindex.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.ai.bizindex.domain.dto.BizSearchRequest;
import com.enterprise.ai.bizindex.domain.dto.BizSearchResponse;
import com.enterprise.ai.bizindex.domain.dto.BizSearchResponse.BizSearchItem;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndex;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndexRecord;
import com.enterprise.ai.bizindex.repository.BusinessIndexRecordRepository;
import com.enterprise.ai.bizindex.repository.BusinessIndexRepository;
import com.enterprise.ai.bizindex.service.BizIndexSearchService;
import com.enterprise.ai.bizindex.service.BusinessIndexResolutionPolicy;
import com.enterprise.ai.bizindex.vector.BizVectorService;
import com.enterprise.ai.embedding.EmbeddingService;
import com.enterprise.ai.vector.VectorSearchRequest;
import com.enterprise.ai.vector.VectorSearchResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;

@Slf4j
@Service
@RequiredArgsConstructor
public class BizIndexSearchServiceImpl implements BizIndexSearchService {

    private static final int DEFAULT_TOP_K = 10;
    private static final int MAX_TOP_K = 50;
    private static final float DEFAULT_SCORE_THRESHOLD = 0.5f;
    private static final Set<String> ALLOWED_FILTER_FIELDS = Set.of(
            "owner_user_id", "owner_org_id", "biz_type");

    private final BusinessIndexRepository indexRepository;
    private final BusinessIndexRecordRepository recordRepository;
    private final BizVectorService bizVectorService;
    private final EmbeddingService embeddingService;
    private final ObjectMapper objectMapper;

    @Override
    public BizSearchResponse search(String indexCode, BizSearchRequest request) {
        long startTime = System.currentTimeMillis();

        BusinessIndex index = indexRepository.selectOne(
                new LambdaQueryWrapper<BusinessIndex>().eq(BusinessIndex::getIndexCode, indexCode));
        if (index == null) {
            throw new IllegalArgumentException("索引不存在: " + indexCode);
        }

        int requestedTopK = request.getTopK() != null ? request.getTopK() : DEFAULT_TOP_K;
        int topK = Math.max(1, Math.min(requestedTopK, MAX_TOP_K));
        float scoreThreshold = request.getScoreThreshold() != null ? request.getScoreThreshold() : DEFAULT_SCORE_THRESHOLD;

        List<Float> queryVector = embeddingService.embed(requireEmbeddingModelInstanceId(index), request.getQuery());
        String filterExpr = buildFilterExpression(request.getFilters());

        int searchTopK = Math.min(topK * 3, MAX_TOP_K * 3);
        VectorSearchRequest searchRequest = VectorSearchRequest.builder()
                .collectionName(indexCode)
                .queryVector(queryVector)
                .topK(searchTopK)
                .filterExpression(filterExpr)
                .build();

        List<VectorSearchResult> rawResults = bizVectorService.search(searchRequest);

        Map<String, BizSearchItem> deduped = new LinkedHashMap<>();
        for (VectorSearchResult result : rawResults) {
            if (result.getScore() < scoreThreshold) continue;

            String bizId = toStringOrNull(result.getFields().get("biz_id"));
            if (bizId == null) continue;
            String content = String.valueOf(result.getFields().getOrDefault("content", ""));

            BizSearchItem existing = deduped.get(bizId);
            if (existing == null || result.getScore() > existing.getScore()) {
                BizSearchItem item = BizSearchItem.builder()
                        .bizId(bizId)
                        .bizType(toStringOrNull(result.getFields().get("biz_type")))
                        .score(result.getScore())
                        .matchContent(content)
                        .build();
                deduped.put(bizId, item);
            }
        }

        List<BizSearchItem> items = new ArrayList<>(deduped.values());
        if (items.size() > topK) {
            items = new ArrayList<>(items.subList(0, topK));
        }
        enrichMetadata(index, items);

        long costMs = System.currentTimeMillis() - startTime;
        return BizSearchResponse.builder()
                .results(items)
                .total(items.size())
                .costMs(costMs)
                .build();
    }

    static String buildFilterExpression(Map<String, List<String>> filters) {
        if (filters == null || filters.isEmpty()) {
            return null;
        }
        List<String> conditions = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : filters.entrySet()) {
            String field = entry.getKey();
            List<String> values = entry.getValue();
            if (!ALLOWED_FILTER_FIELDS.contains(field) || values == null || values.isEmpty()) {
                continue;
            }
            List<String> nonNull = values.stream().filter(v -> v != null && !v.isBlank()).toList();
            if (nonNull.isEmpty()) {
                continue;
            }
            if (nonNull.size() == 1) {
                conditions.add(field + " == \"" + BizVectorService.escapeFilterLiteral(nonNull.get(0)) + "\"");
            } else {
                StringJoiner sj = new StringJoiner("\", \"", "[\"", "\"]");
                nonNull.forEach(v -> sj.add(BizVectorService.escapeFilterLiteral(v)));
                conditions.add(field + " in " + sj);
            }
        }
        return conditions.isEmpty() ? null : String.join(" && ", conditions);
    }

    private void enrichMetadata(BusinessIndex index, List<BizSearchItem> items) {
        if (items.isEmpty()) return;

        List<String> bizIds = items.stream().map(BizSearchItem::getBizId).toList();
        List<BusinessIndexRecord> records = recordRepository.selectList(
                new LambdaQueryWrapper<BusinessIndexRecord>()
                        .eq(BusinessIndexRecord::getIndexCode, index.getIndexCode())
                        .in(BusinessIndexRecord::getBizId, bizIds));

        Map<String, BusinessIndexRecord> recordMap = new HashMap<>();
        for (BusinessIndexRecord r : records) {
            recordMap.put(r.getBizId(), r);
        }

        for (BizSearchItem item : items) {
            item.setAuthoritative(false);
            BusinessIndexRecord record = recordMap.get(item.getBizId());
            if (record != null) {
                if (record.getMetadataJson() != null) {
                    item.setMetadata(parseMetadata(record.getMetadataJson()));
                }
                if (item.getBizType() == null || item.getBizType().isBlank()) {
                    item.setBizType(record.getBizType());
                }
                BusinessIndexResolutionPolicy.reference(index, record).ifPresent(reference -> {
                    item.setBusinessIndexReference(reference);
                    item.setAgentReferenceEligible(true);
                    item.setHydrationRequired(true);
                });
            }
        }
    }

    private Map<String, Object> parseMetadata(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (JsonProcessingException e) {
            log.warn("解析 metadata 失败: {}", e.getMessage());
            return null;
        }
    }

    private static String toStringOrNull(Object obj) {
        if (obj == null) return null;
        String s = String.valueOf(obj);
        return s.isBlank() || "null".equals(s) ? null : s;
    }

    private static String requireEmbeddingModelInstanceId(BusinessIndex index) {
        if (index == null || index.getEmbeddingModelInstanceId() == null || index.getEmbeddingModelInstanceId().isBlank()) {
            throw new IllegalArgumentException("embeddingModelInstanceId is required for business index");
        }
        return index.getEmbeddingModelInstanceId().trim();
    }
}
