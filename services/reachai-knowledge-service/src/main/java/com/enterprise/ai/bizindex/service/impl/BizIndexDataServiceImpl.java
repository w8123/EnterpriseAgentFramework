package com.enterprise.ai.bizindex.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.ai.bizindex.domain.dto.BizUpsertRequest;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndex;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndexRecord;
import com.enterprise.ai.bizindex.repository.BusinessIndexRecordRepository;
import com.enterprise.ai.bizindex.repository.BusinessIndexRepository;
import com.enterprise.ai.bizindex.service.BizIndexDataService;
import com.enterprise.ai.bizindex.service.BusinessIndexResolutionPolicy;
import com.enterprise.ai.bizindex.template.TemplateEngine;
import com.enterprise.ai.bizindex.vector.BizVectorService;
import com.enterprise.ai.embedding.EmbeddingService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 业务索引结构化数据同步实现。
 * 远程 Embedding 调用与 Milvus RPC 均在无数据库事务状态下批量执行，仅最终 MySQL 记录更新使用短事务。
 */
@Slf4j
@Service
public class BizIndexDataServiceImpl implements BizIndexDataService {

    private static final int BATCH_CHUNK_SIZE = 64;

    private final BusinessIndexRepository indexRepository;
    private final BusinessIndexRecordRepository recordRepository;
    private final BizVectorService bizVectorService;
    private final EmbeddingService embeddingService;
    private final TemplateEngine templateEngine;
    private final ObjectMapper objectMapper;
    @Nullable
    private final TransactionTemplate transactionTemplate;

    @Autowired
    public BizIndexDataServiceImpl(BusinessIndexRepository indexRepository,
                                   BusinessIndexRecordRepository recordRepository,
                                   BizVectorService bizVectorService,
                                   EmbeddingService embeddingService,
                                   TemplateEngine templateEngine,
                                   ObjectMapper objectMapper,
                                   @Nullable PlatformTransactionManager transactionManager) {
        this.indexRepository = indexRepository;
        this.recordRepository = recordRepository;
        this.bizVectorService = bizVectorService;
        this.embeddingService = embeddingService;
        this.templateEngine = templateEngine;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionManager == null ? null : new TransactionTemplate(transactionManager);
    }

    public BizIndexDataServiceImpl(BusinessIndexRepository indexRepository,
                                   BusinessIndexRecordRepository recordRepository,
                                   BizVectorService bizVectorService,
                                   EmbeddingService embeddingService,
                                   TemplateEngine templateEngine,
                                   ObjectMapper objectMapper) {
        this(indexRepository, recordRepository, bizVectorService, embeddingService, templateEngine, objectMapper, null);
    }

    @Override
    public void upsert(String indexCode, BizUpsertRequest request) {
        BusinessIndex index = getIndexOrThrow(indexCode);
        upsertBatchInternal(index, request == null ? List.of() : List.of(request));
    }

    @Override
    public void upsertForProject(String projectCode, String indexCode, BizUpsertRequest request) {
        BusinessIndex index = getProjectIndexOrThrow(projectCode, indexCode);
        upsertBatchInternal(index, request == null ? List.of() : List.of(request));
    }

    @Override
    public void batchUpsert(String indexCode, List<BizUpsertRequest> items) {
        BusinessIndex index = getIndexOrThrow(indexCode);
        upsertBatchInternal(index, items);
        log.info("业务数据批量推送完成 [{}], 共 {} 条", indexCode, items == null ? 0 : items.size());
    }

    @Override
    public void batchUpsertForProject(String projectCode, String indexCode, List<BizUpsertRequest> items) {
        BusinessIndex index = getProjectIndexOrThrow(projectCode, indexCode);
        upsertBatchInternal(index, items);
        log.info("项目业务数据批量推送完成 [{}/{}], 共 {} 条", projectCode, indexCode, items == null ? 0 : items.size());
    }

    @Override
    public void deleteRecord(String indexCode, String bizId) {
        deleteRecordInternal(getIndexOrThrow(indexCode), bizId);
    }

    @Override
    public void deleteRecordForProject(String projectCode, String indexCode, String bizId) {
        deleteRecordInternal(getProjectIndexOrThrow(projectCode, indexCode), bizId);
    }

    @Override
    public void rebuild(String indexCode) {
        BusinessIndex index = getIndexOrThrow(indexCode);
        List<BusinessIndexRecord> records = recordRepository.selectList(
                new LambdaQueryWrapper<BusinessIndexRecord>()
                        .eq(BusinessIndexRecord::getIndexCode, indexCode)
                        .orderByAsc(BusinessIndexRecord::getId));

        if (records.isEmpty()) {
            log.info("索引 [{}] 无记录需要重建", indexCode);
            return;
        }

        String modelInstanceId = requireEmbeddingModelInstanceId(index);
        if (index.getDimension() != null && index.getDimension() > 0) {
            bizVectorService.ensureCollection(indexCode, index.getDimension());
        }

        log.info("开始重建索引 [{}], 共 {} 条记录", indexCode, records.size());
        for (int start = 0; start < records.size(); start += BATCH_CHUNK_SIZE) {
            List<BusinessIndexRecord> slice = records.subList(start, Math.min(start + BATCH_CHUNK_SIZE, records.size()));
            List<String> renderedTexts = new ArrayList<>(slice.size());
            List<String> vectorIds = new ArrayList<>(slice.size());
            List<String> bizIds = new ArrayList<>(slice.size());
            List<String> ownerUserIds = new ArrayList<>(slice.size());
            List<String> ownerOrgIds = new ArrayList<>(slice.size());
            List<String> bizTypes = new ArrayList<>(slice.size());

            for (BusinessIndexRecord record : slice) {
                Map<String, String> fields = parseFieldsJson(record.getFieldsJson());
                String newSearchText = templateEngine.render(index.getTextTemplate(), fields);
                renderedTexts.add(newSearchText);
                vectorIds.add(UUID.randomUUID().toString());
                bizIds.add(record.getBizId());
                ownerUserIds.add(nullToEmpty(record.getOwnerUserId()));
                ownerOrgIds.add(nullToEmpty(record.getOwnerOrgId()));
                bizTypes.add(nullToEmpty(record.getBizType()));
            }

            List<List<Float>> vectors = embeddingService.embedBatch(modelInstanceId, renderedTexts);
            bizVectorService.deleteByBizIds(indexCode, bizIds);
            bizVectorService.upsert(indexCode, vectorIds, bizIds, renderedTexts,
                    ownerUserIds, ownerOrgIds, bizTypes, vectors);

            final List<BusinessIndexRecord> sliceRef = slice;
            runInShortTransaction(() -> {
                for (int i = 0; i < sliceRef.size(); i++) {
                    BusinessIndexRecord record = sliceRef.get(i);
                    record.setSearchText(renderedTexts.get(i));
                    record.setVectorId(vectorIds.get(i));
                    recordRepository.updateById(record);
                }
            });
        }
        log.info("索引 [{}] 重建完成", indexCode);
    }

    private void upsertBatchInternal(BusinessIndex index, List<BizUpsertRequest> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        String indexCode = index.getIndexCode();
        String modelInstanceId = requireEmbeddingModelInstanceId(index);

        // 同一批次内对相同 bizId 取最后一条，避免唯一键冲突与重复向量写入
        Map<String, BizUpsertRequest> deduplicated = new LinkedHashMap<>();
        for (BizUpsertRequest item : items) {
            BusinessIndexResolutionPolicy.validateUpsert(index, item);
            if (item == null || item.getBizId() == null || item.getBizId().isBlank()) {
                throw new IllegalArgumentException("业务主键不能为空");
            }
            deduplicated.put(item.getBizId().trim(), item);
        }

        List<BizUpsertRequest> ordered = new ArrayList<>(deduplicated.values());
        if (index.getDimension() != null && index.getDimension() > 0) {
            bizVectorService.ensureCollection(indexCode, index.getDimension());
        }

        for (int start = 0; start < ordered.size(); start += BATCH_CHUNK_SIZE) {
            List<BizUpsertRequest> slice = ordered.subList(start, Math.min(start + BATCH_CHUNK_SIZE, ordered.size()));
            List<String> searchTexts = new ArrayList<>(slice.size());
            List<String> vectorIds = new ArrayList<>(slice.size());
            List<String> bizIds = new ArrayList<>(slice.size());
            List<String> ownerUserIds = new ArrayList<>(slice.size());
            List<String> ownerOrgIds = new ArrayList<>(slice.size());
            List<String> bizTypes = new ArrayList<>(slice.size());

            for (BizUpsertRequest req : slice) {
                String bizId = req.getBizId().trim();
                String searchText = templateEngine.render(index.getTextTemplate(), req.getFields());
                searchTexts.add(searchText);
                vectorIds.add(UUID.randomUUID().toString());
                bizIds.add(bizId);
                ownerUserIds.add(nullToEmpty(req.getOwnerUserId()));
                ownerOrgIds.add(nullToEmpty(req.getOwnerOrgId()));
                bizTypes.add(nullToEmpty(req.getBizType()));
            }

            List<List<Float>> vectors = slice.size() == 1
                    ? List.of(embeddingService.embed(modelInstanceId, searchTexts.get(0)))
                    : embeddingService.embedBatch(modelInstanceId, searchTexts);

            bizVectorService.deleteByBizIds(indexCode, bizIds);
            bizVectorService.upsert(indexCode, vectorIds, bizIds, searchTexts,
                    ownerUserIds, ownerOrgIds, bizTypes, vectors);

            final List<BizUpsertRequest> sliceRef = slice;
            runInShortTransaction(() -> {
                List<BusinessIndexRecord> existingRows = recordRepository.selectList(
                        new LambdaQueryWrapper<BusinessIndexRecord>()
                                .eq(BusinessIndexRecord::getIndexCode, indexCode)
                                .in(BusinessIndexRecord::getBizId, bizIds));
                Map<String, BusinessIndexRecord> existingByBizId = new HashMap<>();
                if (existingRows != null) {
                    for (BusinessIndexRecord row : existingRows) {
                        existingByBizId.put(row.getBizId(), row);
                    }
                }
                for (int i = 0; i < sliceRef.size(); i++) {
                    BizUpsertRequest req = sliceRef.get(i);
                    String bizId = bizIds.get(i);
                    BusinessIndexRecord record = buildRecord(indexCode, bizId, req, searchTexts.get(i), vectorIds.get(i));
                    BusinessIndexRecord existing = existingByBizId.get(bizId);
                    if (existing != null) {
                        record.setId(existing.getId());
                        recordRepository.updateById(record);
                    } else {
                        recordRepository.insert(record);
                    }
                }
            });
        }
    }

    private void deleteRecordInternal(BusinessIndex index, String bizId) {
        String indexCode = index.getIndexCode();
        BusinessIndexRecord record = recordRepository.selectOne(
                new LambdaQueryWrapper<BusinessIndexRecord>()
                        .eq(BusinessIndexRecord::getIndexCode, indexCode)
                        .eq(BusinessIndexRecord::getBizId, bizId));
        if (record == null) {
            throw new IllegalArgumentException("记录不存在: " + indexCode + "/" + bizId);
        }

        bizVectorService.deleteByBizId(indexCode, bizId);
        runInShortTransaction(() -> recordRepository.deleteById(record.getId()));
        log.info("业务数据 [{}/{}] 已删除", indexCode, bizId);
    }

    private void runInShortTransaction(Runnable action) {
        if (transactionTemplate != null) {
            transactionTemplate.executeWithoutResult(status -> action.run());
        } else {
            action.run();
        }
    }

    private BusinessIndexRecord buildRecord(String indexCode,
                                            String bizId,
                                            BizUpsertRequest request,
                                            String searchText,
                                            String vectorId) {
        BusinessIndexRecord record = new BusinessIndexRecord();
        record.setIndexCode(indexCode);
        record.setBizId(bizId);
        record.setBizType(request.getBizType());
        record.setSearchText(searchText);
        record.setFieldsJson(toJson(request.getFields()));
        record.setMetadataJson(toJson(request.getMetadata()));
        record.setSourceVersion(request.getSourceVersion());
        record.setSourceUpdatedAt(request.getSourceUpdatedAt());
        record.setVectorId(vectorId);
        record.setOwnerUserId(request.getOwnerUserId());
        record.setOwnerOrgId(request.getOwnerOrgId());
        return record;
    }

    private BusinessIndex getIndexOrThrow(String indexCode) {
        BusinessIndex index = indexRepository.selectOne(
                new LambdaQueryWrapper<BusinessIndex>().eq(BusinessIndex::getIndexCode, indexCode));
        if (index == null) {
            throw new IllegalArgumentException("索引不存在: " + indexCode);
        }
        return index;
    }

    private BusinessIndex getProjectIndexOrThrow(String projectCode, String indexCode) {
        if (projectCode == null || projectCode.isBlank()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "verified project identity is required");
        }
        BusinessIndex index = getIndexOrThrow(indexCode);
        if (index.getProjectCode() == null
                || !projectCode.trim().equals(index.getProjectCode().trim())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "business index does not belong to the verified project");
        }
        return index;
    }

    private static String requireEmbeddingModelInstanceId(BusinessIndex index) {
        if (index == null || index.getEmbeddingModelInstanceId() == null || index.getEmbeddingModelInstanceId().isBlank()) {
            throw new IllegalArgumentException("embeddingModelInstanceId is required for business index");
        }
        return index.getEmbeddingModelInstanceId().trim();
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> parseFieldsJson(String json) {
        if (json == null || json.isBlank()) return Map.of();
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (JsonProcessingException e) {
            log.warn("解析 fieldsJson 失败: {}", e.getMessage());
            return Map.of();
        }
    }

    private String toJson(Object obj) {
        if (obj == null) return null;
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            log.warn("JSON 序列化失败: {}", e.getMessage());
            return null;
        }
    }

    private static String nullToEmpty(String s) {
        return s != null ? s : "";
    }
}
