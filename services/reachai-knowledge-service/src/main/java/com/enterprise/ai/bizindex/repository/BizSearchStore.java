package com.enterprise.ai.bizindex.repository;

import com.enterprise.ai.bizindex.domain.dto.BizSearchRequest.Condition;
import com.enterprise.ai.bizindex.domain.entity.BusinessIndex;
import com.enterprise.ai.bizindex.template.BizSchema;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.*;

/** Build predicates only from fixed operators and bind all caller values, including field names. */
@Repository
public class BizSearchStore {
    private final NamedParameterJdbcTemplate sql;

    public BizSearchStore(JdbcTemplate jdbc) {
        sql = new NamedParameterJdbcTemplate(jdbc);
    }

    public record Candidate(String vectorId, String bizId, String bizType, String sourceVersion, String text) {}
    public record Lexical(String vectorId, double relevance, int exactTier) {}
    public record PageId(long recordId, String vectorId) {}
    public record Predicate(String clause, Map<String, Object> args, boolean filtered) {}

    private static final String LIVE_FROM = """
            FROM knowledge_business_index_record r
            JOIN knowledge_business_index_projection p ON p.record_id=r.id AND p.index_id=r.index_id
                AND p.revision=r.revision AND p.status='READY' AND p.collection_name=:generation
            JOIN knowledge_business_index i ON i.id=r.index_id AND i.collection_name=p.collection_name
            """;

    public static Predicate predicate(BusinessIndex index, List<Condition> conditions, String exclude) {
        var args = new HashMap<String, Object>();
        args.put("indexId", index.getId());
        args.put("generation", index.getCollectionName());
        var clause = new StringBuilder(" WHERE r.index_id=:indexId AND r.tombstone=0");
        if (exclude != null) {
            args.put("exclude", exclude);
            clause.append(" AND r.biz_id<>:exclude");
        }
        if (conditions == null || conditions.isEmpty()) return new Predicate(clause.toString(), args, false);
        if (conditions.size() > 16) throw new IllegalArgumentException("过滤条件超过 16 项");
        BizSchema schema = BizSchema.Generation.active(index).schema();
        for (int i = 0; i < conditions.size(); i++) {
            Condition c = conditions.get(i);
            var field = c == null ? null : schema.field(c.field());
            if (field == null || !field.filterable() || c.op() == null || c.value() == null) {
                throw new IllegalArgumentException("字段未允许过滤或条件不完整");
            }
            String op = switch (c.op()) {
                case "EQ" -> "=";
                case "IN" -> "IN";
                case "GT" -> ">";
                case "LT" -> "<";
                case "GTE" -> ">=";
                case "LTE" -> "<=";
                default -> throw new IllegalArgumentException("无效比较操作");
            };
            boolean number = "number".equals(field.type());
            boolean in = "IN".equals(op);
            if (!number && !"date".equals(field.type()) && !in && !"=".equals(op)) {
                throw new IllegalArgumentException("仅日期与数值支持范围比较");
            }
            String key = "key" + i;
            String value = "value" + i;
            args.put(key, c.field());
            if (in) {
                if (!(c.value() instanceof List<?> list) || list.isEmpty() || list.size() > 100) {
                    throw new IllegalArgumentException("IN 参数应含 1 至 100 个值");
                }
                args.put(value, list.stream().map(v -> normalize(field, v)).toList());
            } else {
                args.put(value, normalize(field, c.value()));
            }
            // Do not correlate the range scan with every record. The DB can materialize a single ID set per predicate.
            clause.append(" AND r.id IN (SELECT f.record_id FROM knowledge_business_index_field f")
                    .append(" WHERE f.collection_name=:generation AND f.field_name=:")
                    .append(key).append(number ? " AND f.number_value " : " AND f.text_value ").append(op)
                    .append(in ? " (:" : " :").append(value).append(in ? "))" : ")");
        }
        return new Predicate(clause.toString(), args, true);
    }

    private static Object normalize(BizSchema.Field field, Object raw) {
        Object value = field.normalize(raw);
        if (value instanceof Number) return value;
        return value.toString().toLowerCase(Locale.ROOT);
    }

    public String seed(BusinessIndex index, String bizId) {
        var live = predicate(index, null, null);
        live.args.put("seed", bizId);
        return sql.query("SELECT p.search_text " + LIVE_FROM + live.clause + " AND r.biz_id=:seed", live.args,
                (rs, n) -> rs.getString(1)).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("相似检索的源记录不存在或尚未发布"));
    }

    public List<PageId> vectorPage(Predicate live, long cursor, int limit) {
        var args = new HashMap<>(live.args);
        args.put("cursor", cursor);
        args.put("limit", limit);
        return sql.query("SELECT r.id,p.vector_id " + LIVE_FROM + live.clause + " AND r.id>:cursor ORDER BY r.id LIMIT :limit",
                args, (rs, n) -> new PageId(rs.getLong(1), rs.getString(2)));
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public List<Lexical> lexical(Predicate live, String query, boolean exactOnly, int limit) {
        var exact = exact(live, query, limit);
        if (exactOnly || exact.size() == limit) return exact;
        var matches = new LinkedHashMap<String, Lexical>();
        for (Lexical hit : exact) matches.put(hit.vectorId(), hit);
        for (Lexical hit : BizBm25.rank(sql, LIVE_FROM, live, query, limit)) {
            matches.putIfAbsent(hit.vectorId(), hit);
            if (matches.size() == limit) break;
        }
        return List.copyOf(matches.values());
    }

    private List<Lexical> exact(Predicate live, String query, int limit) {
        var args = new HashMap<>(live.args);
        args.put("query", query);
        args.put("normalized", query.toLowerCase(Locale.ROOT));
        args.put("limit", limit);
        String statement = """
                SELECT p.vector_id, COALESCE(m.relevance,0) AS relevance,
                       CASE WHEN r.biz_id=:query THEN 2 ELSE 1 END AS is_exact
                %s
                LEFT JOIN (
                    SELECT f.record_id, SUM(f.keyword_weight) AS relevance
                    FROM knowledge_business_index_field f
                    WHERE f.collection_name=:generation AND f.keyword_weight>0 AND f.text_value=:normalized
                    GROUP BY f.record_id
                ) m ON m.record_id=r.id
                %s AND (r.biz_id=:query OR m.relevance>0)
                ORDER BY is_exact DESC,relevance DESC,r.biz_id LIMIT :limit
                """.formatted(LIVE_FROM, live.clause);
        return sql.query(statement, args, (rs, n) -> new Lexical(rs.getString(1), rs.getDouble(2), rs.getInt(3)));
    }

    public List<Candidate> candidates(Predicate live, Collection<String> ids) {
        if (ids.isEmpty()) return List.of();
        var args = new HashMap<>(live.args);
        args.put("ids", ids);
        return sql.query("""
                SELECT p.vector_id,r.biz_id,r.biz_type,r.source_version,p.search_text
                """ + LIVE_FROM + live.clause + " AND p.vector_id IN (:ids)", args, (rs, n) ->
                new Candidate(rs.getString("vector_id"), rs.getString("biz_id"), rs.getString("biz_type"),
                        rs.getString("source_version"), rs.getString("search_text")));
    }
}
