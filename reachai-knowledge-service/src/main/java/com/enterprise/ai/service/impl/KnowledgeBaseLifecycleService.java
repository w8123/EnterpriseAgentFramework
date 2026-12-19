package com.enterprise.ai.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.enterprise.ai.domain.KnowledgeBaseSettings;
import com.enterprise.ai.domain.dto.KnowledgeBaseRequest;
import com.enterprise.ai.domain.entity.KnowledgeBase;
import com.enterprise.ai.embedding.EmbeddingDimensions;
import com.enterprise.ai.embedding.EmbeddingService;
import com.enterprise.ai.repository.KnowledgeBaseLookup;
import com.enterprise.ai.repository.KnowledgeBaseRepository;
import com.enterprise.ai.vector.VectorService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;
import java.util.UUID;

import static com.enterprise.ai.domain.KnowledgeBaseSettings.normalizeProjectCode;
import static com.enterprise.ai.domain.KnowledgeBaseSettings.normalizeScope;
import static com.enterprise.ai.domain.KnowledgeBaseSettings.normalizeSearchMode;
import static com.enterprise.ai.domain.KnowledgeBaseSettings.requireEmbeddingModelInstanceId;

@Service
public class KnowledgeBaseLifecycleService {
    private final KnowledgeBaseRepository knowledgeBaseRepository;
    private final KnowledgeBaseLookup lookup;
    private final KnowledgeFileDeletionService files;
    private final KnowledgeCollectionLifecycleStore collections;
    private final VectorService vectors;
    private final EmbeddingService embeddings;
    private final TransactionTemplate suspended;
    private final TransactionTemplate metadata;
    @Value("${rag.default-top-k:5}")
    private int defaultTopK = 5;
    @Value("${rag.score-threshold:0.5}")
    private float defaultScoreThreshold = 0.5f;
    private com.enterprise.ai.external.ExternalKnowledgeService external;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setExternalKnowledgeService(com.enterprise.ai.external.ExternalKnowledgeService external) {
        this.external = external;
    }

    public KnowledgeBaseLifecycleService(KnowledgeBaseRepository bases,
                                         KnowledgeFileDeletionService files,
                                         KnowledgeCollectionLifecycleStore collections,
                                         VectorService vectors,
                                         EmbeddingService embeddings,
                                         PlatformTransactionManager manager) {
        this.knowledgeBaseRepository = bases;
        this.lookup = new KnowledgeBaseLookup(bases);
        this.files = files;
        this.collections = collections;
        this.vectors = vectors;
        this.embeddings = embeddings;
        suspended = new TransactionTemplate(manager);
        suspended.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        metadata = new TransactionTemplate(manager);
    }

    public void create(KnowledgeBaseRequest request) {
        if (KnowledgeBaseSettings.SOURCE_EXTERNAL.equalsIgnoreCase(request.getSourceType())) {
            createExternal(request);
            return;
        }
        if (request.getEmbeddingModelInstanceId() == null || request.getEmbeddingModelInstanceId().isBlank()) {
            throw new IllegalArgumentException("请选择向量模型；还没有的话先到模型中心添加一个向量模型");
        }
        String scope = normalizeScope(request.getScope());
        String projectCode = normalizeProjectCode(scope, request.getProjectCode());
        String rerankModelInstanceId = trimToNull(request.getRerankModelInstanceId());
        if (Boolean.TRUE.equals(request.getRerankEnabled()) && rerankModelInstanceId == null) {
            throw new IllegalArgumentException("开启重排时必须选择重排模型");
        }
        boolean rerankEnabled = request.getRerankEnabled() != null
                ? Boolean.TRUE.equals(request.getRerankEnabled())
                : rerankModelInstanceId != null;

        suspended.executeWithoutResult(ignored -> {
            KnowledgeBase existing = knowledgeBaseRepository.selectOne(
                    new LambdaQueryWrapper<KnowledgeBase>().eq(KnowledgeBase::getCode, request.getCode()));
            if (existing != null) {
                throw new IllegalArgumentException("知识库编码已存在: " + request.getCode());
            }
            KnowledgeBase kb = new KnowledgeBase();
            kb.setName(request.getName());
            kb.setCode(request.getCode());
            kb.setVectorCollectionName("reachai_kb_" + UUID.randomUUID().toString().replace("-", ""));
            kb.setDescription(request.getDescription());
            String embeddingModelInstanceId = requireEmbeddingModelInstanceId(request.getEmbeddingModelInstanceId(), request.getCode());
            kb.setEmbeddingModelInstanceId(embeddingModelInstanceId);
            kb.setRerankModelInstanceId(rerankModelInstanceId);
            kb.setWorkspaceId(defaultString(request.getWorkspaceId(), "default"));
            kb.setScope(scope);
            kb.setProjectCode(projectCode);
            kb.setDimension(EmbeddingDimensions.resolve(request.getDimension(), embeddingModelInstanceId, embeddings));
            kb.setChunkSize(500);
            kb.setChunkOverlap(50);
            kb.setSplitType("FIXED");
            kb.setSearchMode(normalizeSearchMode(request.getSearchMode(), "hybrid"));
            kb.setTopK(request.getTopK() != null ? request.getTopK() : defaultTopK);
            kb.setSimilarityThreshold(request.getSimilarityThreshold() != null ? request.getSimilarityThreshold() : defaultScoreThreshold);
            kb.setRerankEnabled(rerankEnabled);
            kb.setVectorWeight(request.getVectorWeight() != null ? request.getVectorWeight() : 0.7f);
            kb.setKeywordWeight(request.getKeywordWeight() != null ? request.getKeywordWeight() : 0.3f);
            if (!Float.isFinite(kb.getVectorWeight() + kb.getKeywordWeight())
                    || kb.getVectorWeight() < 0 || kb.getKeywordWeight() < 0
                    || kb.getVectorWeight() > 1 || kb.getKeywordWeight() > 1
                    || ("hybrid".equals(kb.getSearchMode()) && kb.getVectorWeight() + kb.getKeywordWeight() <= 0)) {
                throw new IllegalArgumentException("请设置有效的检索权重");
            }
            kb.setStatus(1);
            kb.setSourceType(KnowledgeBaseSettings.SOURCE_LOCAL);

            collections.register(kb);
            try {
                vectors.ensureCollection(kb.getVectorCollectionName(), kb.getDimension());
                collections.acknowledge(kb.getVectorCollectionName());
                collections.publish(kb);
            } catch (RuntimeException failure) {
                try {
                    collections.abandon(kb.getVectorCollectionName());
                } catch (RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        });
    }

    /**
     * An external knowledge base has no vector collection and no files: retrieval calls the external system.
     * It still gets a unique, never-created collection identity because row identity checks and uniqueness rely on it.
     */
    private void createExternal(KnowledgeBaseRequest request) {
        if (external == null) {
            throw new IllegalStateException("外部知识库功能未启用");
        }
        String scope = normalizeScope(request.getScope());
        String projectCode = normalizeProjectCode(scope, request.getProjectCode());
        var connection = external.newConnection(request.getExternal());
        metadata.executeWithoutResult(ignored -> {
            KnowledgeBase existing = knowledgeBaseRepository.selectOne(
                    new LambdaQueryWrapper<KnowledgeBase>().eq(KnowledgeBase::getCode, request.getCode()));
            if (existing != null) {
                throw new IllegalArgumentException("知识库编码已存在: " + request.getCode());
            }
            KnowledgeBase kb = new KnowledgeBase();
            kb.setName(request.getName());
            kb.setCode(request.getCode());
            kb.setVectorCollectionName("reachai_ext_" + UUID.randomUUID().toString().replace("-", ""));
            kb.setDescription(request.getDescription());
            kb.setRerankModelInstanceId(trimToNull(request.getRerankModelInstanceId()));
            kb.setWorkspaceId(defaultString(request.getWorkspaceId(), "default"));
            kb.setScope(scope);
            kb.setProjectCode(projectCode);
            kb.setDimension(0);
            kb.setChunkSize(500);
            kb.setChunkOverlap(50);
            kb.setSplitType("FIXED");
            kb.setSearchMode("vector");
            kb.setTopK(request.getTopK() != null ? request.getTopK() : defaultTopK);
            kb.setSimilarityThreshold(request.getSimilarityThreshold() != null ? request.getSimilarityThreshold() : 0.2f);
            kb.setRerankEnabled(Boolean.FALSE);
            kb.setVectorWeight(1f);
            kb.setKeywordWeight(0f);
            kb.setStatus(1);
            external.apply(kb, connection);
            if (knowledgeBaseRepository.insert(kb) != 1) {
                throw new IllegalStateException("无法保存外部知识库");
            }
        });
    }

    public void deleteByCode(String code) {
        metadata.executeWithoutResult(ignored -> {
            var expected = lookup.requireByCode(code);
            var kb = knowledgeBaseRepository.lockById(expected.getId());
            if (kb == null || !Objects.equals(kb.getCode(), code)
                    || !Objects.equals(kb.getVectorCollectionName(), expected.getVectorCollectionName())) {
                throw new IllegalStateException("原知识库身份已失效");
            }
            files.deleteAllInKnowledgeBase(kb);
            if (!KnowledgeBaseSettings.isExternal(kb)) {
                collections.retire(kb);
            }
            if (knowledgeBaseRepository.deleteById(kb.getId()) != 1) {
                throw new IllegalStateException("无法删除知识库");
            }
        });
    }

    private String defaultString(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
