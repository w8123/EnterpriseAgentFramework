package com.enterprise.ai.bizindex.repository;

import com.enterprise.ai.bizindex.domain.dto.BizIndexStatsVO;
import com.enterprise.ai.bizindex.domain.dto.BizReceipts.Item;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndex;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndexRecord;
import com.enterprise.ai.bizindex.template.BizSchema;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

@Repository
@RequiredArgsConstructor
public class BizProjectionStore {
    private final JdbcTemplate jdbc;

    /** An incompatible draft may block promotion, never ingestion into the still-authoritative active schema. */
    public void stage(String generation, BusinessIndexRecord row, BizSchema schema, Map<String, Object> values) {
        if (Boolean.TRUE.equals(row.getTombstone())) {
            replace(generation, row, schema, Map.of(), "", null);
            return;
        }
        Map<String, Object> staged;
        String text;
        try {
            staged = schema.normalize(values);
            text = schema.render(staged);
        } catch (IllegalArgumentException invalid) {
            replace(generation, row, schema, Map.of(), "", "新字段契约与记录不匹配，请修改定义或重新同步");
            return;
        }
        replace(generation, row, schema, staged, text, null);
    }

    /** Called while the parent index is locked. A new revision invalidates its old vector immediately. */
    public void replace(String generation, BusinessIndexRecord record, BizSchema schema,
                        Map<String, Object> fields, String rendered, String error) {
        Long id = record.getId();
        jdbc.update("""
                INSERT INTO knowledge_business_index_cleanup (collection_name,vector_id,next_attempt_at)
                SELECT collection_name,vector_id,CASE WHEN status='PROCESSING' THEN next_attempt_at ELSE CURRENT_TIMESTAMP END
                FROM knowledge_business_index_projection WHERE collection_name=? AND record_id=?
                """, generation, id);
        jdbc.update("DELETE FROM knowledge_business_index_field WHERE collection_name=? AND record_id=?", generation, id);
        jdbc.update("DELETE FROM knowledge_business_index_projection WHERE collection_name=? AND record_id=?", generation, id);
        insert(generation, record, schema, fields, rendered, error);
    }

    /** New record IDs have no superseded projection to retire. */
    public void insert(String generation, BusinessIndexRecord record, BizSchema schema,
                       Map<String, Object> fields, String rendered, String error) {
        if (Boolean.TRUE.equals(record.getTombstone())) return;
        Long id = record.getId();
        jdbc.update("""
                INSERT INTO knowledge_business_index_projection
                (index_id,collection_name,record_id,revision,vector_id,search_text,status,last_error)
                VALUES (?,?,?,?,?,?,?,?)
                """, record.getIndexId(), generation, id, record.getRevision(), UUID.randomUUID().toString(),
                rendered, error == null ? "PENDING" : "FAILED", error);
        if (error != null) return;
        var rows = new ArrayList<Object[]>();
        fields.forEach((key, value) -> {
            var field = schema.field(key);
            if (field.keyword() || field.filterable()) {
                rows.add(new Object[]{generation, id, key, value.toString().toLowerCase(Locale.ROOT),
                        value instanceof BigDecimal n ? n : null, field.keyword() ? field.weight() : BigDecimal.ZERO});
            }
        });
        if (!rows.isEmpty()) jdbc.batchUpdate("""
                INSERT INTO knowledge_business_index_field
                (collection_name,record_id,field_name,text_value,number_value,keyword_weight)
                VALUES (?,?,?,?,?,?)
                """, rows);
    }

    public boolean projected(String generation, BusinessIndexRecord row) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM knowledge_business_index_projection
                WHERE collection_name=? AND record_id=? AND revision=?
                """, Long.class, generation, row.getId(), row.getRevision()) == 1;
    }

    public void retire(String generation) {
        if (generation == null) return;
        jdbc.update("""
                INSERT INTO knowledge_business_index_cleanup (collection_name,next_attempt_at)
                VALUES (?,?)
                """, generation, LocalDateTime.now().plusMinutes(3));
    }

    public Map<Long, Long> counts(Collection<Long> ids) {
        Map<Long, Long> counts = new HashMap<>();
        if (!ids.isEmpty()) new NamedParameterJdbcTemplate(jdbc).query("""
                SELECT index_id,COUNT(*) FROM knowledge_business_index_record
                WHERE tombstone=0 AND index_id IN (:ids) GROUP BY index_id
                """, Map.of("ids", ids), rs -> { counts.put(rs.getLong(1), rs.getLong(2)); });
        return counts;
    }

    public BizIndexStatsVO stats(BusinessIndex index) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) AS total,
                       COALESCE(SUM(CASE WHEN r.tombstone=1 THEN 1 ELSE 0 END),0) AS deleted_count,
                       COALESCE(SUM(CASE WHEN a.status='READY' THEN 1 ELSE 0 END),0) AS ready_count,
                       COALESCE(SUM(CASE WHEN a.status='FAILED' THEN 1 ELSE 0 END),0) AS failed_count,
                       COALESCE(SUM(CASE WHEN b.status='READY' THEN 1 ELSE 0 END),0) AS built_count,
                       COALESCE(SUM(CASE WHEN b.status='FAILED' THEN 1 ELSE 0 END),0) AS build_failed
                FROM knowledge_business_index_record r
                LEFT JOIN knowledge_business_index_projection a ON a.record_id=r.id AND a.collection_name=?
                     AND a.revision=r.revision AND r.tombstone=0
                LEFT JOIN knowledge_business_index_projection b ON b.record_id=r.id AND b.collection_name=?
                     AND b.revision=r.revision AND r.tombstone=0
                WHERE r.index_id=?
                """, (rs, n) -> {
            long deleted = rs.getLong("deleted_count"), live = rs.getLong("total") - deleted;
            long ready = rs.getLong("ready_count"), failed = rs.getLong("failed_count");
            long searches = index.getSearchCount() == null ? 0 : index.getSearchCount();
            return BizIndexStatsVO.builder().indexCode(index.getIndexCode()).indexName(index.getIndexName())
                    .recordCount(live).deletedCount(deleted).readyCount(ready).totalVectorCount(ready)
                    .pendingCount(live - ready - failed).failedCount(failed)
                    .rebuildReadyCount(rs.getLong("built_count")).rebuildFailedCount(rs.getLong("build_failed"))
                    .status(index.getStatus()).lastSyncAt(index.getLastSyncAt()).searchCount(searches)
                    .avgCostMs(searches == 0 ? 0 : index.getSearchCostMs() / (double) searches).build();
        }, index.getCollectionName(), index.getBuildingCollection(), index.getId());
    }

    public List<Item> failures(BusinessIndex index) {
        return jdbc.query("""
                SELECT r.biz_id,r.revision,MAX(p.last_error)
                FROM knowledge_business_index_projection p JOIN knowledge_business_index_record r
                  ON r.id=p.record_id AND r.revision=p.revision AND r.index_id=p.index_id
                WHERE p.index_id=? AND p.collection_name IN (?,?) AND r.tombstone=0 AND p.status='FAILED'
                GROUP BY r.id,r.biz_id,r.revision ORDER BY r.id LIMIT 100
                """, (rs, n) -> new Item(rs.getString(1), rs.getLong(2), "FAILED", rs.getString(3)),
                index.getId(), index.getCollectionName(), index.getBuildingCollection());
    }

    public int retry(BusinessIndex index, long recordId) {
        return jdbc.update("""
                UPDATE knowledge_business_index_projection
                SET status='PENDING', attempts=0, next_attempt_at=CURRENT_TIMESTAMP, last_error=NULL, lease_token=NULL
                WHERE index_id=? AND collection_name IN (?,?) AND record_id=? AND status='FAILED' AND search_text<>''
                """, index.getId(), index.getCollectionName(), index.getBuildingCollection(), recordId);
    }

    public List<Item> status(BusinessIndex index, List<String> ids) {
        Map<String, Item> found = new HashMap<>();
        new NamedParameterJdbcTemplate(jdbc).query("""
                SELECT r.biz_id,r.revision,r.tombstone,p.status,p.last_error
                FROM knowledge_business_index_record r LEFT JOIN knowledge_business_index_projection p
                  ON r.id=p.record_id AND p.collection_name=:generation AND r.revision=p.revision
                WHERE r.index_id=:indexId AND r.biz_id IN (:ids)
                """, Map.of("generation", index.getCollectionName(), "indexId", index.getId(), "ids", ids), rs -> {
            String status = rs.getString(4);
            String state = rs.getBoolean(3) ? "DELETED" :
                    "READY".equals(status) || "FAILED".equals(status) ? status : "PENDING";
            found.put(rs.getString(1), new Item(rs.getString(1), rs.getLong(2), state, rs.getString(5)));
        });
        return ids.stream().map(id -> found.getOrDefault(id, new Item(id, null, "MISSING", null))).toList();
    }
}
