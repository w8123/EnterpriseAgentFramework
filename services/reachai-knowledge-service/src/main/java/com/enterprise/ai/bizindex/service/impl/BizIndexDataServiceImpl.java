package com.enterprise.ai.bizindex.service.impl;

import com.enterprise.ai.bizindex.domain.dto.BizReceipts;
import com.enterprise.ai.bizindex.domain.dto.BizReceipts.Item;
import com.enterprise.ai.bizindex.domain.dto.BizUpsertRequest;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndex;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndexRecord;
import com.enterprise.ai.bizindex.repository.*;
import com.enterprise.ai.bizindex.service.*;
import com.enterprise.ai.bizindex.template.BizSchema;
import com.enterprise.ai.bizindex.template.BizSchema.Generation;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class BizIndexDataServiceImpl implements BizIndexDataService {
    private static final int CHUNK = 32;
    private final BusinessIndexRepository indexes;
    private final BusinessIndexRecordRepository records;
    private final BizProjectionStore projections;
    private final BizIndexAccess access;
    private final TransactionTemplate transactions;

    @Override
    public BizReceipts.Status status(BizIndexAccess.Project project, String code, List<String> ids) {
        var index = access.project(project, code, false);
        if (ids == null || ids.isEmpty() || ids.size() > 100) throw new IllegalArgumentException("请提供 1 至 100 个主键");
        ids.forEach(BizIndexDataServiceImpl::validateId);
        return new BizReceipts.Status(projections.status(index, ids));
    }

    @Override
    public BizReceipts.Write write(BizIndexAccess.Project project, String code, List<JsonNode> items, boolean delete) {
        BusinessIndex authorized = access.project(project, code, false);
        if (items == null || items.isEmpty() || items.size() > 500) throw new IllegalArgumentException("每批限 1 至 500 条");
        var results = new Item[items.size()];
        var pending = new ArrayList<Pending>();
        for (int i = 0; i < items.size(); i++) {
            JsonNode node = items.get(i);
            String bizId = node == null ? null : node.path("bizId").textValue();
            Long revision = node != null && node.path("revision").isIntegralNumber()
                    && node.path("revision").canConvertToLong() ? node.path("revision").longValue() : null;
            try {
                validateId(bizId);
                if (revision == null || revision <= 0) throw new IllegalArgumentException("revision 必须为正整数");
                if (delete && node.size() != 2) throw new IllegalArgumentException("删除仅接受 bizId 和 revision");
                pending.add(new Pending(i, BizSchema.read(node)));
            } catch (IllegalArgumentException invalid) {
                results[i] = new Item(bizId, revision, "FAILED", invalid.getMessage());
            }
        }
        for (int start = 0; start < pending.size(); start += CHUNK) {
            writeChunk(project, authorized, pending.subList(start, Math.min(pending.size(), start + CHUNK)), delete, results);
        }
        return BizReceipts.Write.of(List.of(results));
    }

    private record Pending(int position, BizUpsertRequest request) {}

    private void writeChunk(BizIndexAccess.Project project, BusinessIndex authorized, List<Pending> batch,
                            boolean delete, Item[] results) {
        try {
            transactions.executeWithoutResult(tx -> {
                var index = access.lock(authorized);
                BizIndexAccess.checkProject(project, authorized.getIndexCode(), false, index);
                var active = Generation.active(index).schema();
                var building = index.getBuildingCollection() == null ? null : Generation.building(index).schema();
                var ids = batch.stream().map(p -> p.request().getBizId()).distinct().toList();
                var latest = new HashMap<String,BusinessIndexRecord>();
                records.revisions(index.getId(), ids).forEach(r -> latest.put(r.getBizId(), r));
                boolean changed = false;
                for (var p : batch) {
                    var receipt = persist(index, p.request(), delete, active, building, latest);
                    results[p.position()] = receipt;
                    changed |= "ACCEPTED".equals(receipt.status());
                }
                if (changed) indexes.synced(index.getId());
            });
        } catch (DataAccessException failure) {
            // Isolate a bad row after a constraint rollback. Never replay an uncertain commit or outage.
            if (failure instanceof DataIntegrityViolationException && batch.size() > 1) {
                int mid = batch.size() / 2;
                writeChunk(project, authorized, batch.subList(0, mid), delete, results);
                writeChunk(project, authorized, batch.subList(mid, batch.size()), delete, results);
                return;
            }
            log.warn("Business record transaction failed, indexId={}, records={}, type={}",
                    authorized.getId(), batch.size(), failure.getClass().getSimpleName());
            for (var p : batch) {
                results[p.position()] = new Item(p.request().getBizId(), p.request().getRevision(),
                        "FAILED", "记录写入失败，请按原修订号重试");
            }
        }
    }

    /** Every writer locks the same index first. No external I/O may run under that lock. */
    private Item persist(BusinessIndex index, BizUpsertRequest request, boolean delete, BizSchema active,
                         BizSchema building, Map<String,BusinessIndexRecord> latest) {
        String id = request.getBizId();
        long revision = request.getRevision();
        BusinessIndexRecord previous = latest.get(id);
        if (previous != null && previous.getRevision() > revision) {
            return new Item(id, revision, "STALE", "修订号低于当前记录");
        }
        var row = new BusinessIndexRecord();
        row.setIndexId(index.getId());
        row.setBizId(id);
        row.setRevision(revision);
        row.setTombstone(delete);
        Map<String, Object> values = Map.of();
        String text = "";
        try {
            if (!delete) {
                if (request.getSourceVersion() == null) request.setSourceVersion(Long.toString(revision));
                requireLength(request.getSourceVersion(), 128);
                requireLength(request.getBizType(), 64);
                requireLength(request.getOwnerOrgId(), 64);
                requireLength(request.getOwnerUserId(), 64);
                values = active.normalize(request.getFields());
                text = active.render(values);
                request.setFields(values);
                row.setFieldsJson(BizSchema.json(values));
                row.setSourceVersion(request.getSourceVersion());
                row.setBizType(request.getBizType());
                row.setOwnerUserId(request.getOwnerUserId());
                row.setOwnerOrgId(request.getOwnerOrgId());
            }
            row.setPayloadHash(hash((delete ? "D" : "U") + BizSchema.json(request)));
        } catch (IllegalArgumentException invalid) {
            return new Item(id, revision, "FAILED", invalid.getMessage());
        }
        if (previous != null && previous.getRevision() == revision) {
            return previous.getPayloadHash().equals(row.getPayloadHash()) ? new Item(id, revision, "UNCHANGED", null)
                    : new Item(id, revision, "FAILED", "同一修订号不能对应不同内容或操作");
        }
        if (previous == null) {
            records.insert(row);
            projections.insert(index.getCollectionName(), row, active, values, text, null);
        } else {
            row.setId(previous.getId());
            records.updateById(row);
            projections.replace(index.getCollectionName(), row, active, values, text, null);
        }
        if (building != null) {
            projections.stage(index.getBuildingCollection(), row, building, values);
            if ("FAILED".equals(index.getStatus())) {
                index.setStatus("REBUILDING");
                indexes.updateById(index);
            }
        }
        latest.put(id, row);
        return new Item(id, revision, "ACCEPTED", null);
    }

    private static void validateId(String id) {
        if (id == null || id.isBlank() || !id.strip().equals(id) || id.length() > 128
                || id.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("无效业务主键");
    }

    private static void requireLength(String value, int max) {
        if (value != null && (value.isBlank() || !value.equals(value.strip()) || value.length() > max
                || value.chars().anyMatch(Character::isISOControl))) throw new IllegalArgumentException("标识或版本格式错误");
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }
}
