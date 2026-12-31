package com.enterprise.ai.bizindex.service.impl;

import com.enterprise.ai.bizindex.domain.dto.*;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndex;
import com.enterprise.ai.bizindex.repository.*;
import com.enterprise.ai.bizindex.service.*;
import com.enterprise.ai.bizindex.template.BizSchema;
import com.enterprise.ai.bizindex.template.BizSchema.Generation;
import com.enterprise.ai.embedding.EmbeddingDimensions;
import com.enterprise.ai.embedding.EmbeddingService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

@Service
@RequiredArgsConstructor
public class BizIndexServiceImpl implements BizIndexService {
    private final BusinessIndexRepository indexes;
    private final BusinessIndexRecordRepository records;
    private final BizProjectionStore projections;
    private final BizIndexAccess access;
    private final EmbeddingService embeddings;
    private final TransactionTemplate transactions;

    @Override
    public void create(String tenant, BizIndexRequest request) {
        BusinessIndex index = definition(tenant, request, null);
        if (indexes.byCode(index.getIndexCode()) != null) throw new IllegalArgumentException("索引编码不可用");
        index.setCollectionName(generation());
        index.setStatus("ACTIVE");
        // Empty generations allocate Milvus lazily. A restart can retry any unfinished provisioning.
        indexes.insert(index);
    }

    @Override
    public BizReceipts.Declaration declare(String tenant, BizIndexAccess.Project project, String code,
                                           String name, String source, String fields, String template) {
        validateNames(tenant, code, name, source);
        var schema = BizSchema.parse(fields, template);
        var index = indexes.byCode(code);
        if (index == null) {
            index = new BusinessIndex();
            index.setConsoleTenantId(tenant);
            index.setIndexCode(code);
            index.setIndexName(name.strip());
            index.setTenantId("default");
            index.setProjectId(project.id());
            index.setProjectCode(project.code());
            index.setSourceSystem(source.strip());
            index.setTextTemplate(schema.template());
            index.setFieldSchema(schema.canonical());
            index.setStatus("PENDING");
            index.setSdkSearchEnabled(false);
            index.setSdkWriteEnabled(false);
            try {
                indexes.insert(index);
            } catch (DuplicateKeyException concurrent) {
                index = indexes.byCode(code);
                if (index == null) throw concurrent;
            }
        }
        boolean same = code.equals(index.getIndexCode()) && tenant.equals(index.getConsoleTenantId())
                && Objects.equals(project.id(), index.getProjectId()) && project.code().equals(index.getProjectCode())
                && source.strip().equals(index.getSourceSystem()) && schema.template().equals(index.getTextTemplate())
                && schema.canonical().equals(index.getFieldSchema()) && !"DELETED".equals(index.getStatus());
        return new BizReceipts.Declaration(code, !same ? "CONFLICT" :
                index.getCollectionName() == null ? "PENDING" : "ACTIVE");
    }

    @Override
    public void update(String tenant, String code, BizIndexRequest request) {
        BusinessIndex authorized = access.console(tenant, code);
        requireOwner(authorized, request);
        if (request.getExpectedSdkWriteEnabled() == null || request.getExpectedSdkSearchEnabled() == null) {
            throw new IllegalArgumentException("请提供编辑前的 SDK 写入和搜索授权状态");
        }
        BusinessIndex wanted = definition(tenant, request, authorized);
        transactions.executeWithoutResult(tx -> {
            BusinessIndex index = access.lock(authorized);
            requireOwner(index, request);
            if (!Objects.equals(request.getExpectedSdkWriteEnabled(), index.getSdkWriteEnabled())
                    || !Objects.equals(request.getExpectedSdkSearchEnabled(), index.getSdkSearchEnabled())) {
                throw new IllegalArgumentException("SDK 授权已变更，请刷新后再修改");
            }
            var target = Generation.active(wanted);
            boolean rebuilding = "REBUILDING".equals(index.getStatus());
            if (rebuilding && !Generation.active(index).equals(target)) {
                throw new IllegalArgumentException("重建进行中，请完成后再修改字段、模板或向量模型");
            }
            cancelFailedBuild(index);
            if (!rebuilding && (index.getCollectionName() == null || records.countLive(index.getId()) == 0)) {
                if (index.getCollectionName() == null || !Generation.active(index).equals(target)) {
                    projections.retire(index.getCollectionName());
                    index.setCollectionName(generation());
                }
                target.apply(index);
                index.setTenantId(wanted.getTenantId());
                index.setStatus("ACTIVE");
            } else if (!rebuilding && !Generation.active(index).equals(target)) {
                stage(index, target);
            }
            index.setIndexName(wanted.getIndexName());
            index.setRemark(wanted.getRemark());
            index.setRerankModelInstanceId(wanted.getRerankModelInstanceId());
            index.setSdkWriteEnabled(wanted.getSdkWriteEnabled());
            index.setSdkSearchEnabled(wanted.getSdkSearchEnabled());
            indexes.updateById(index);
        });
    }

    private static void requireOwner(BusinessIndex current, BizIndexRequest request) {
        if (!current.getIndexCode().equals(request.getIndexCode())
                || !current.getProjectId().equals(request.getProjectId())
                || !current.getProjectCode().equals(request.getProjectCode())
                || !current.getSourceSystem().equals(request.getSourceSystem())
                || current.getCollectionName() != null && !current.getTenantId().equals(tenant(request.getTenantId()))) {
            throw new IllegalArgumentException("索引编码、所属项目、来源及已激活的租户不可更改");
        }
    }

    private BusinessIndex definition(String tenant, BizIndexRequest request, BusinessIndex previous) {
        validateNames(tenant, request.getIndexCode(), request.getIndexName(), request.getSourceSystem());
        if (request.getProjectId() == null) throw BizIndexAccess.denied();
        new BizIndexAccess.Project(request.getProjectId(), request.getProjectCode());
        BizSchema fields = BizSchema.parse(request.getFieldSchema(), request.getTextTemplate());
        String model = optional(request.getEmbeddingModelInstanceId());
        if (model == null) throw new IllegalArgumentException("请选择向量模型");
        BusinessIndex index = new BusinessIndex();
        BeanUtils.copyProperties(request, index);
        index.setIndexName(request.getIndexName().strip());
        index.setSourceSystem(request.getSourceSystem().strip());
        index.setConsoleTenantId(tenant);
        index.setTenantId(tenant(request.getTenantId()));
        index.setFieldSchema(fields.canonical());
        index.setTextTemplate(fields.template());
        index.setEmbeddingModelInstanceId(model);
        index.setRerankModelInstanceId(optional(request.getRerankModelInstanceId()));
        index.setSdkSearchEnabled(Boolean.TRUE.equals(request.getSdkSearchEnabled()));
        index.setSdkWriteEnabled(Boolean.TRUE.equals(request.getSdkWriteEnabled()));
        Integer requested = request.getDimension();
        if (requested == null && previous != null && model.equals(previous.getEmbeddingModelInstanceId())) {
            requested = previous.getDimension();
        }
        int dimension = EmbeddingDimensions.resolve(requested, model, embeddings);
        if (dimension > 32768) throw new IllegalArgumentException("模型向量维度超出范围");
        index.setDimension(dimension);
        return index;
    }

    private static void validateNames(String tenant, String code, String name, String source) {
        if (tenant == null || tenant.isBlank() || tenant.length() > 96 || code == null
                || !code.matches("[a-zA-Z][a-zA-Z0-9_]{1,62}") || name == null || name.isBlank() || name.length() > 128
                || source == null || source.isBlank() || source.length() > 96) {
            throw new IllegalArgumentException("租户、索引编码、名称或来源无效");
        }
    }

    @Override
    public void delete(String tenant, String code) {
        var authorized = access.console(tenant, code);
        transactions.executeWithoutResult(tx -> {
            var index = access.lock(authorized);
            projections.retire(index.getCollectionName());
            projections.retire(index.getBuildingCollection());
            records.removeIndex(index.getId());
            // Keep only a disabled reservation so an old credential or queued request can never hit a replacement.
            indexes.retire(index.getId());
        });
    }

    @Override
    public void rebuild(String tenant, String code) {
        var authorized = access.console(tenant, code);
        transactions.executeWithoutResult(tx -> {
            var index = access.lock(authorized);
            if (index.getCollectionName() == null) throw new IllegalArgumentException("索引尚未激活");
            if ("REBUILDING".equals(index.getStatus())) return;
            var next = index.getBuildingConfig() == null ? Generation.active(index) : Generation.building(index);
            cancelFailedBuild(index);
            stage(index, next);
            indexes.updateById(index);
        });
    }

    private void cancelFailedBuild(BusinessIndex index) {
        if ("FAILED".equals(index.getStatus())) {
            projections.retire(index.getBuildingCollection());
            index.setBuildingCollection(null);
            index.setBuildingConfig(null);
            index.setRebuildCursor(0L);
            index.setStatus("ACTIVE");
        }
    }

    private static void stage(BusinessIndex index, Generation target) {
        index.setBuildingCollection(generation());
        index.setBuildingConfig(BizSchema.json(target));
        index.setRebuildCursor(0L);
        index.setStatus("REBUILDING");
    }

    @Override
    public List<BizIndexVO> list(String tenant) {
        var indexesInTenant = indexes.visible(tenant).stream().filter(i -> tenant.equals(i.getConsoleTenantId())).toList();
        var counts = projections.counts(indexesInTenant.stream().map(BusinessIndex::getId).toList());
        return indexesInTenant.stream().map(i -> vo(i, counts.getOrDefault(i.getId(), 0L))).toList();
    }

    @Override
    public BizIndexVO detail(String tenant, String code) {
        var index = access.console(tenant, code);
        return vo(index, records.countLive(index.getId()));
    }

    private static BizIndexVO vo(BusinessIndex index, long count) {
        var vo = new BizIndexVO();
        BeanUtils.copyProperties(index, vo);
        vo.setRecordCount(count);
        return vo;
    }

    @Override
    public BizIndexStatsVO stats(String tenant, String code) {
        return projections.stats(access.console(tenant, code));
    }

    @Override
    public List<BizReceipts.Item> failures(String tenant, String code) {
        return projections.failures(access.console(tenant, code));
    }

    @Override
    public BizReceipts.Retry retry(String tenant, String code, List<String> ids) {
        var authorized = access.console(tenant, code);
        if (ids == null || ids.isEmpty() || ids.size() > 100) throw new IllegalArgumentException("请选择 1 至 100 条记录");
        return transactions.execute(tx -> {
            var index = access.lock(authorized);
            int accepted = 0;
            for (String id : new LinkedHashSet<>(ids)) {
                var row = records.find(index.getId(), id);
                if (row != null && projections.retry(index, row.getId()) > 0) accepted++;
            }
            if (accepted > 0 && "FAILED".equals(index.getStatus())) {
                index.setStatus("REBUILDING");
                indexes.updateById(index);
            }
            return new BizReceipts.Retry(accepted);
        });
    }

    private static String tenant(String s) { return Objects.requireNonNullElse(optional(s), "default"); }
    private static String optional(String s) { return s == null || s.isBlank() ? null : s.strip(); }
    private static String generation() { return "biz_" + UUID.randomUUID().toString().replace("-", ""); }
}
