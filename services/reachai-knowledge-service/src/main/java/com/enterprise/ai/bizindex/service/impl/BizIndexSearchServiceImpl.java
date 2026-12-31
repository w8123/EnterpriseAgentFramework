package com.enterprise.ai.bizindex.service.impl;

import com.enterprise.ai.bizindex.domain.dto.*;
import com.enterprise.ai.bizindex.domain.dto.BizSearchResponse.BizSearchItem;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndex;
import com.enterprise.ai.bizindex.repository.BizSearchStore;
import com.enterprise.ai.bizindex.repository.BizSearchStore.Candidate;
import com.enterprise.ai.bizindex.repository.BizSearchStore.Predicate;
import com.enterprise.ai.bizindex.repository.BusinessIndexRepository;
import com.enterprise.ai.bizindex.service.*;
import com.enterprise.ai.bizindex.vector.BizVectorService;
import com.enterprise.ai.client.ModelServiceClient;
import com.enterprise.ai.embedding.EmbeddingService;
import com.enterprise.ai.vector.VectorSearchResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class BizIndexSearchServiceImpl implements BizIndexSearchService {
    private static final int IDS_PER_SEARCH = 512;
    private static final int MAX_FILTERED_IDS = 32 * IDS_PER_SEARCH;
    private final BusinessIndexRepository indexes;
    private final BizIndexAccess access;
    private final BizSearchStore store;
    private final BizVectorService vectors;
    private final EmbeddingService embeddings;
    private final ModelServiceClient models;

    @Override
    public BizSearchResponse search(String tenant, String code, BizSearchRequest request) {
        return find(access.console(tenant, code), request, null);
    }

    @Override
    public BizReceipts.Candidates candidates(BizIndexAccess.Project project, String code, BizSearchRequest request) {
        return BizReceipts.Candidates.from(find(access.project(project, code, true), request, project));
    }

    private record Score(float value, String source) {}
    private enum Mode { EXACT, KEYWORD, VECTOR, HYBRID }

    private BizSearchResponse find(BusinessIndex index, BizSearchRequest request, BizIndexAccess.Project project) {
        long start = System.nanoTime();
        if (index.getCollectionName() == null) throw new IllegalArgumentException("业务索引尚未激活");
        int top = Objects.requireNonNullElse(request.getTopK(), 10);
        float threshold = Objects.requireNonNullElse(request.getScoreThreshold(), 0f);
        if (top < 1 || top > 50 || !Float.isFinite(threshold) || threshold < 0 || threshold > 1) {
            throw new IllegalArgumentException("topK 应为 1 至 50，scoreThreshold 应为 0 至 1");
        }
        String seed = request.getSimilarBizId();
        String query = request.getQuery();
        if (seed == null && (query == null || query.isBlank() || query.length() > 2048)
                || seed != null && (query != null || seed.isBlank() || seed.length() > 128)) {
            throw new IllegalArgumentException("请提供 query 或 similarBizId，二者只能选一");
        }
        Mode mode;
        try {
            mode = Mode.valueOf(Objects.requireNonNullElse(request.getMode(), seed == null ? "HYBRID" : "VECTOR"));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("无效的检索模式");
        }
        Predicate live = BizSearchStore.predicate(index, request.getConditions(), seed);
        String text = seed == null ? query.strip() : store.seed(index, seed);
        int pool = Math.max(top * 4, 40);
        Map<String, Score> scores = new HashMap<>();
        if (mode != Mode.VECTOR) {
            for (var hit : store.lexical(live, text, mode == Mode.EXACT, pool)) {
                float weight = (float) (hit.relevance() / (1.0 + hit.relevance()));
                scores.put(hit.vectorId(), switch (hit.exactTier()) {
                    case 2 -> new Score(1f, "EXACT");
                    case 1 -> new Score(.96f + .03f * weight, "EXACT");
                    default -> new Score(.35f + .5f * weight, "KEYWORD");
                });
            }
        }
        if (mode == Mode.VECTOR || mode == Mode.HYBRID) {
            try {
                for (var hit : semantic(index, live, text, pool)) {
                    if (!Float.isFinite(hit.getScore()) || hit.getScore() <= 0) continue;
                    float score = Math.min(1, hit.getScore());
                    scores.merge(hit.getId(), new Score(score, "VECTOR"), (a, b) -> "EXACT".equals(a.source)
                            ? a : new Score(Math.min(1, .55f * a.value + .45f * b.value + .1f), "HYBRID"));
                }
            } catch (FilterTooBroad tooBroad) {
                if (mode == Mode.VECTOR || scores.isEmpty()) throw tooBroad;
                log.warn("Business hybrid filter exceeded vector budget, using keyword matches, indexId={}", index.getId());
            } catch (RuntimeException unavailable) {
                if (mode == Mode.VECTOR || scores.isEmpty()) throw new IllegalStateException("向量检索服务不可用");
                log.warn("Business hybrid query used lexical fallback, indexId={}", index.getId());
            }
        }
        if (index.getRerankModelInstanceId() != null && mode != Mode.EXACT && !scores.isEmpty()) {
            rerank(index, text, scores, store.candidates(live, scores.keySet()));
        }

        // Re-authorize and re-read after every remote call. No Milvus payload is used as a business record.
        var current = access.console(index.getConsoleTenantId(), index.getIndexCode());
        if (project != null) BizIndexAccess.checkProject(project, index.getIndexCode(), true, current);
        if (!current.getId().equals(index.getId()) || !index.getCollectionName().equals(current.getCollectionName())) {
            throw new IllegalArgumentException("索引已切换，请重新检索");
        }
        var published = store.candidates(live, scores.keySet());
        // Preserve exact identifiers above semantic and rerank scores, even if the model gives a near match 1.0.
        if (published.stream().anyMatch(row -> "EXACT".equals(scores.get(row.vectorId()).source))) {
            scores.replaceAll((id, score) -> "EXACT".equals(score.source) || score.value < .95f
                    ? score : new Score(.95f, score.source));
        }
        List<BizSearchItem> results = published.stream()
                .filter(row -> scores.get(row.vectorId()).value >= threshold)
                .map(row -> item(row, scores.get(row.vectorId())))
                .sorted(Comparator.comparingDouble(BizSearchItem::getScore).reversed().thenComparing(BizSearchItem::getBizId))
                .limit(top).toList();
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        indexes.searched(index.getId(), ms);
        return BizSearchResponse.builder().results(results).total(results.size()).costMs(ms).build();
    }

    private static final class FilterTooBroad extends IllegalArgumentException {
        FilterTooBroad() { super("向量检索匹配的记录过多，请缩小筛选范围"); }
    }

    private List<VectorSearchResult> semantic(BusinessIndex index, Predicate live, String text, int limit) {
        // Fetch one extra ID before any model or Milvus call. Never rank an arbitrary prefix.
        var page = store.vectorPage(live, 0, live.filtered() ? MAX_FILTERED_IDS + 1 : 1);
        if (page.isEmpty()) return List.of();
        if (page.size() > MAX_FILTERED_IDS) throw new FilterTooBroad();
        var vector = embeddings.embed(index.getEmbeddingModelInstanceId(), text);
        if (!BizIndexProjector.validVector(vector, index.getDimension())) throw new IllegalStateException();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        if (!live.filtered()) return vectors.search(index.getCollectionName(), vector, limit, null, deadline);

        // Push exact SQL-filtered IDs down to Milvus before ANN ranking. Bound both memory and each expression.
        var best = new PriorityQueue<VectorSearchResult>(Comparator.comparingDouble(VectorSearchResult::getScore));
        for (int from = 0; from < page.size(); from += IDS_PER_SEARCH) {
            var ids = page.subList(from, Math.min(page.size(), from + IDS_PER_SEARCH))
                    .stream().map(BizSearchStore.PageId::vectorId).toList();
            for (var hit : vectors.search(index.getCollectionName(), vector, limit, ids, deadline)) {
                if (Float.isFinite(hit.getScore())) {
                    best.add(hit);
                    if (best.size() > limit) best.remove();
                }
            }
        }
        return List.copyOf(best);
    }

    private void rerank(BusinessIndex index, String query, Map<String, Score> scores, List<Candidate> candidates) {
        var rows = candidates.stream().filter(row -> !"EXACT".equals(scores.get(row.vectorId()).source))
                .sorted(Comparator.comparingDouble(
                (Candidate c) -> scores.get(c.vectorId()).value).reversed()).limit(100).toList();
        if (rows.isEmpty()) return;
        try {
            var response = models.rerank(new ModelServiceClient.RerankParam(index.getRerankModelInstanceId(),
                    query, rows.stream().map(Candidate::text).toList(), rows.size(), Map.of()));
            if (response == null || response.getCode() != 200 || response.getData() == null) return;
            var applied = new HashSet<Integer>();
            for (var result : response.getData().results()) {
                int i = result.index();
                if (i < 0 || i >= rows.size() || !Float.isFinite(result.score()) || !applied.add(i)) continue;
                scores.computeIfPresent(rows.get(i).vectorId(), (key, base) ->
                        new Score(.35f * base.value + .65f * Math.max(0f, Math.min(1f, result.score())), base.source));
            }
        } catch (RuntimeException unavailable) {
            log.warn("Business rerank unavailable, indexId={}", index.getId());
        }
    }

    private static BizSearchItem item(Candidate row, Score score) {
        return BizSearchItem.builder().bizId(row.bizId()).bizType(row.bizType())
                .sourceVersion(row.sourceVersion()).score(score.value).matchSource(score.source)
                .matchContent(row.text()).build();
    }
}
