package com.enterprise.ai.bizindex.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.ai.bizindex.domain.dto.BizIndexRequest;
import com.enterprise.ai.bizindex.domain.dto.BizIndexStatsVO;
import com.enterprise.ai.bizindex.domain.dto.BizIndexVO;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndex;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndexRecord;
import com.enterprise.ai.bizindex.repository.BusinessIndexRecordRepository;
import com.enterprise.ai.bizindex.repository.BusinessIndexRepository;
import com.enterprise.ai.bizindex.service.BizIndexService;
import com.enterprise.ai.bizindex.service.BusinessIndexResolutionPolicy;
import com.enterprise.ai.bizindex.template.TemplateEngine;
import com.enterprise.ai.bizindex.vector.BizVectorService;
import com.enterprise.ai.embedding.EmbeddingDimensions;
import com.enterprise.ai.embedding.EmbeddingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Slf4j
@Service
@RequiredArgsConstructor
public class BizIndexServiceImpl implements BizIndexService {

    private final BusinessIndexRepository indexRepository;
    private final BusinessIndexRecordRepository recordRepository;
    private final BizVectorService bizVectorService;
    private final EmbeddingService embeddingService;
    private final TemplateEngine templateEngine;

    @Override
    public void create(BizIndexRequest request) {
        BusinessIndex existing = indexRepository.selectOne(
                new LambdaQueryWrapper<BusinessIndex>().eq(BusinessIndex::getIndexCode, request.getIndexCode()));
        if (existing != null) {
            throw new IllegalArgumentException("索引编码已存在: " + request.getIndexCode());
        }

        if (!templateEngine.validate(request.getTextTemplate())) {
            throw new IllegalArgumentException("模板格式无效，至少需要包含一个 {fieldName} 占位符");
        }

        BusinessIndex index = new BusinessIndex();
        BeanUtils.copyProperties(request, index);
        index.setProjectCode(normalizeNullable(request.getProjectCode()));
        index.setTenantId(normalizeNullable(request.getTenantId()));
        index.setResolverCapabilityKey(normalizeNullable(request.getResolverCapabilityKey()));

        String embeddingModelInstanceId = requireEmbeddingModelInstanceId(
                request.getEmbeddingModelInstanceId(), request.getIndexCode());
        index.setEmbeddingModelInstanceId(embeddingModelInstanceId);
        // Resolve dimension outside any database transaction.
        index.setDimension(EmbeddingDimensions.resolve(request.getDimension(), embeddingModelInstanceId, embeddingService));
        if (index.getAgentReferenceEnabled() == null) {
            index.setAgentReferenceEnabled(false);
        }
        BusinessIndexResolutionPolicy.validateIndex(index);

        indexRepository.insert(index);
        try {
            bizVectorService.ensureCollection(index.getIndexCode(), index.getDimension());
        } catch (RuntimeException failure) {
            if (index.getId() != null) {
                try {
                    indexRepository.deleteById(index.getId());
                } catch (RuntimeException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            throw failure;
        }

        log.info("业务索引 [{}] 创建成功", index.getIndexCode());
    }

    @Override
    public void update(String indexCode, BizIndexRequest request) {
        BusinessIndex index = getByCodeOrThrow(indexCode);

        if (request.getTextTemplate() != null && !request.getTextTemplate().isBlank()) {
            if (!templateEngine.validate(request.getTextTemplate())) {
                throw new IllegalArgumentException("模板格式无效");
            }
            index.setTextTemplate(request.getTextTemplate());
        }

        if (request.getIndexName() != null) index.setIndexName(request.getIndexName());
        if (request.getSourceSystem() != null) index.setSourceSystem(request.getSourceSystem());
        if (request.getFieldSchema() != null) index.setFieldSchema(request.getFieldSchema());
        if (request.getRemark() != null) index.setRemark(request.getRemark());
        if (request.getProjectCode() != null) index.setProjectCode(normalizeNullable(request.getProjectCode()));
        if (request.getTenantId() != null) index.setTenantId(normalizeNullable(request.getTenantId()));
        if (request.getAgentReferenceEnabled() != null) {
            index.setAgentReferenceEnabled(request.getAgentReferenceEnabled());
        }
        if (request.getResolverCapabilityKey() != null) {
            index.setResolverCapabilityKey(normalizeNullable(request.getResolverCapabilityKey()));
        }

        boolean recreateEmptyCollection = false;
        if (request.getEmbeddingModelInstanceId() != null) {
            String requestedModel = requireEmbeddingModelInstanceId(request.getEmbeddingModelInstanceId(), indexCode);
            boolean modelChanged = !Objects.equals(requestedModel, index.getEmbeddingModelInstanceId());
            boolean dimensionChanged = request.getDimension() != null
                    && !Objects.equals(request.getDimension(), index.getDimension());
            if (modelChanged || dimensionChanged) {
                long recordCount = countRecords(indexCode);
                if (recordCount > 0) {
                    throw new IllegalArgumentException(
                            "业务索引已有 " + recordCount + " 条记录，不允许切换向量模型或维度；请新建索引迁移");
                }
                int resolvedDimension = EmbeddingDimensions.resolve(
                        request.getDimension(), requestedModel, embeddingService);
                index.setEmbeddingModelInstanceId(requestedModel);
                index.setDimension(resolvedDimension);
                recreateEmptyCollection = true;
            }
        }

        BusinessIndexResolutionPolicy.validateIndex(index);

        if (recreateEmptyCollection) {
            bizVectorService.dropCollection(indexCode);
            bizVectorService.ensureCollection(indexCode, index.getDimension());
        }

        indexRepository.updateById(index);
        log.info("业务索引 [{}] 更新成功", indexCode);
    }

    @Override
    public void delete(String indexCode) {
        BusinessIndex index = getByCodeOrThrow(indexCode);

        try {
            bizVectorService.dropCollection(indexCode);
        } catch (Exception e) {
            log.warn("删除 Milvus Collection [{}] 时出现异常: {}", indexCode, e.getMessage());
        }

        recordRepository.delete(
                new LambdaQueryWrapper<BusinessIndexRecord>().eq(BusinessIndexRecord::getIndexCode, indexCode));
        indexRepository.deleteById(index.getId());

        log.info("业务索引 [{}] 已完全删除", indexCode);
    }

    @Override
    public List<BizIndexVO> list() {
        List<BusinessIndex> indexes = indexRepository.selectList(
                new LambdaQueryWrapper<BusinessIndex>().orderByDesc(BusinessIndex::getCreateTime));
        if (indexes.isEmpty()) {
            return List.of();
        }

        List<String> codes = indexes.stream().map(BusinessIndex::getIndexCode).toList();
        Map<String, Long> countMap = new HashMap<>();
        List<BusinessIndexRecordRepository.IndexRecordCountRow> rows = recordRepository.countByIndexCodes(codes);
        if (rows != null) {
            for (BusinessIndexRecordRepository.IndexRecordCountRow row : rows) {
                if (row != null && row.getIndexCode() != null) {
                    countMap.put(row.getIndexCode(), row.getRecordCount() == null ? 0L : row.getRecordCount());
                }
            }
        }

        return indexes.stream().map(idx -> {
            BizIndexVO vo = new BizIndexVO();
            BeanUtils.copyProperties(idx, vo);
            vo.setRecordCount(countMap.getOrDefault(idx.getIndexCode(), 0L));
            return vo;
        }).toList();
    }

    @Override
    public BizIndexVO detail(String indexCode) {
        BusinessIndex index = getByCodeOrThrow(indexCode);
        BizIndexVO vo = new BizIndexVO();
        BeanUtils.copyProperties(index, vo);
        vo.setRecordCount(countRecords(indexCode));
        return vo;
    }

    @Override
    public BizIndexStatsVO stats(String indexCode) {
        BusinessIndex index = getByCodeOrThrow(indexCode);
        long recordCount = countRecords(indexCode);
        return BizIndexStatsVO.builder()
                .indexCode(indexCode)
                .indexName(index.getIndexName())
                .recordCount(recordCount)
                .totalVectorCount(recordCount)
                .build();
    }

    private long countRecords(String indexCode) {
        Long count = recordRepository.selectCount(
                new LambdaQueryWrapper<BusinessIndexRecord>().eq(BusinessIndexRecord::getIndexCode, indexCode));
        return count == null ? 0L : count;
    }

    private BusinessIndex getByCodeOrThrow(String indexCode) {
        BusinessIndex index = indexRepository.selectOne(
                new LambdaQueryWrapper<BusinessIndex>().eq(BusinessIndex::getIndexCode, indexCode));
        if (index == null) {
            throw new IllegalArgumentException("索引不存在: " + indexCode);
        }
        return index;
    }

    private static String normalizeNullable(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private static String requireEmbeddingModelInstanceId(String modelInstanceId, String owner) {
        if (modelInstanceId == null || modelInstanceId.isBlank()) {
            throw new IllegalArgumentException("embeddingModelInstanceId is required for " + owner);
        }
        return modelInstanceId.trim();
    }
}
