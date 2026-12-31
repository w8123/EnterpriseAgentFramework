package com.enterprise.ai.bizindex.service.impl;

import com.enterprise.ai.bizindex.repository.*;
import com.enterprise.ai.bizindex.repository.BizTaskStore.Task;
import com.enterprise.ai.bizindex.template.BizSchema;
import com.enterprise.ai.bizindex.template.BizSchema.Generation;
import com.enterprise.ai.bizindex.vector.BizVectorService;
import com.enterprise.ai.embedding.EmbeddingService;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

@Component
@RequiredArgsConstructor
@Slf4j
public class BizIndexProjector {
    private final BusinessIndexRepository indexes;
    private final BusinessIndexRecordRepository records;
    private final BizProjectionStore projections;
    private final BizTaskStore tasks;
    private final TransactionTemplate transactions;
    private final EmbeddingService embeddings;
    private final BizVectorService vectors;
    private final MeterRegistry metrics;

    @Scheduled(fixedDelayString = "${reachai.biz-index.projection.interval-ms:1000}",
            initialDelayString = "${reachai.biz-index.projection.initial-delay-ms:5000}")
    public void tick() {
        for (Long id : indexes.rebuilding()) {
            try {
                transactions.executeWithoutResult(tx -> rebuildPage(id));
            } catch (RuntimeException failure) {
                log.warn("Business index rebuild page failed, indexId={}, type={}", id, failure.getClass().getSimpleName());
            }
        }
        var groups = new LinkedHashMap<String, List<Task>>();
        for (Task task : tasks.due()) groups.computeIfAbsent(task.generation(), key -> new ArrayList<>()).add(task);
        for (var group : groups.values()) {
            try {
                project(group);
            } catch (RuntimeException failure) {
                log.warn("Business index lease interrupted, indexId={}, type={}",
                        group.get(0).indexId(), failure.getClass().getSimpleName());
            }
        }
    }

    /** Writers also hold this lock and stage every incremental change into both generations. */
    private void rebuildPage(long id) {
        var index = indexes.lock(id);
        if (index == null || !"REBUILDING".equals(index.getStatus())) return;
        var target = Generation.building(index);
        var schema = target.schema();
        var page = records.page(id, index.getRebuildCursor());
        String generation = index.getBuildingCollection();
        for (var row : page) {
            if (!projections.projected(generation, row)) {
                projections.stage(generation, row, schema, BizSchema.values(row.getFieldsJson()));
            }
            index.setRebuildCursor(row.getId());
        }
        if (page.size() < 64) {
            var progress = projections.stats(index);
            if (progress.getRebuildFailedCount() > 0) {
                index.setStatus("FAILED");
            } else if (progress.getRebuildReadyCount() == progress.getRecordCount()) {
                projections.retire(index.getCollectionName());
                target.apply(index);
                index.setCollectionName(generation);
                index.setStatus("ACTIVE");
                index.setBuildingConfig(null);
                index.setBuildingCollection(null);
                index.setRebuildCursor(0L);
            }
        }
        indexes.updateById(index);
    }

    private void project(List<Task> candidates) {
        var first = candidates.get(0);
        var index = indexes.selectById(first.indexId());
        if (index == null) return;
        Generation generation;
        if (first.generation().equals(index.getCollectionName())) generation = Generation.active(index);
        else if (first.generation().equals(index.getBuildingCollection())) generation = Generation.building(index);
        else return;

        String token = UUID.randomUUID().toString();
        var claimed = candidates.stream().filter(task -> tasks.claim(task, token)).toList();
        if (claimed.isEmpty()) return;
        List<List<Float>> response;
        try {
            response = embeddings.embedBatch(generation.embeddingModelInstanceId(), claimed.stream().map(Task::text).toList());
            if (response == null || response.size() != claimed.size()) throw new IllegalStateException();
        } catch (RuntimeException unavailable) {
            claimed.forEach(task -> finish(task, token, "向量模型调用失败或返回条数不匹配"));
            return;
        }
        List<List<Float>> values = new ArrayList<>();
        List<Task> valid = new ArrayList<>();
        for (int i = 0; i < claimed.size(); i++) {
            if (validVector(response.get(i), generation.dimension())) {
                values.add(response.get(i));
                valid.add(claimed.get(i));
            } else {
                finish(claimed.get(i), token, "模型向量无效或维度不匹配");
            }
        }
        if (valid.isEmpty()) return;
        try {
            vectors.ensureCollection(first.generation(), generation.dimension());
            vectors.upsert(first.generation(), valid.stream().map(Task::vectorId).toList(), values);
        } catch (RuntimeException unavailable) {
            valid.forEach(task -> finish(task, token, "向量集合写入失败"));
            return;
        }
        valid.forEach(task -> finish(task, token, null));
    }

    private void finish(Task task, String token, String error) {
        boolean published = tasks.finish(task, token, error);
        metrics.counter("reachai.biz_index.projection", "outcome",
                !published ? "stale" : error == null ? "ready" : "error").increment();
    }

    static boolean validVector(List<Float> values, int dimension) {
        return values != null && values.size() == dimension
                && values.stream().allMatch(value -> value != null && Float.isFinite(value))
                && values.stream().anyMatch(value -> value != 0F);
    }

    @Scheduled(fixedDelayString = "${reachai.biz-index.cleanup.interval-ms:5000}",
            initialDelayString = "${reachai.biz-index.cleanup.initial-delay-ms:10000}")
    public void reclaim() {
        for (var item : tasks.garbage()) {
            if (!tasks.claim(item)) continue;
            try {
                if (item.vectorId() != null) {
                    vectors.delete(item.generation(), item.vectorId());
                } else {
                    if (!tasks.retired(item.generation())) throw new IllegalStateException();
                    vectors.dropCollection(item.generation());
                }
                transactions.executeWithoutResult(tx -> tasks.collected(item));
            } catch (RuntimeException failed) {
                tasks.defer(item);
                metrics.counter("reachai.biz_index.cleanup", "outcome", "error").increment();
            }
        }
    }
}
