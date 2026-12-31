package com.enterprise.ai.bizindex.repository;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.util.*;
import java.util.regex.Pattern;

/**
 * BM25 over the published, filtered corpus. Window aggregates share a single pass over the
 * weighted term frequencies. Document length is in characters, so unsegmented Chinese text contributes
 * to length normalization. Field weights apply to term frequency before saturation.
 */
final class BizBm25 {
    private static final int MAX_TERMS = 8;
    private static final String WORD = "[\\p{L}\\p{N}&&[^\\p{IsHan}]]+";
    private static final Pattern TOKEN = Pattern.compile("\\p{IsHan}+|" + WORD + "(?:[-_.]" + WORD + ")*");

    private BizBm25() {}

    /** Retain whole phrases and identifiers, then add overlapping Han bigrams for unspaced queries. */
    static List<String> terms(String query) {
        var tokens = new LinkedHashSet<String>();
        var matcher = TOKEN.matcher(query.toLowerCase(Locale.ROOT));
        while (matcher.find() && tokens.size() < MAX_TERMS) tokens.add(matcher.group());
        for (String token : List.copyOf(tokens)) {
            if (tokens.size() == MAX_TERMS) break;
            if (Character.UnicodeScript.of(token.codePointAt(0)) != Character.UnicodeScript.HAN) continue;
            int[] codepoints = token.codePoints().toArray();
            for (int i = 1; i < codepoints.length && tokens.size() < MAX_TERMS; i++) {
                tokens.add(new String(codepoints, i - 1, 2));
            }
        }
        return tokens.isEmpty() ? List.of(query) : List.copyOf(tokens);
    }

    static List<BizSearchStore.Lexical> rank(NamedParameterJdbcTemplate sql, String from,
                                            BizSearchStore.Predicate live, String query, int limit) {
        var terms = terms(query);
        var args = new HashMap<>(live.args());
        var frequencies = new StringJoiner(", ");
        var documentCounts = new StringJoiner(", ");
        var relevance = new StringJoiner(" + ");
        for (int i = 0; i < terms.size(); i++) {
            args.put("term" + i, terms.get(i));
            // Removing literal occurrences counts repeats without treating %, _ or backslashes as patterns.
            frequencies.add("""
                    CAST(SUM(CASE WHEN INSTR(k.text_value,:term%1$d)=0 THEN 0 ELSE
                      k.keyword_weight * (CHAR_LENGTH(k.text_value)
                      - COALESCE(CHAR_LENGTH(REPLACE(k.text_value,:term%1$d,'')),0)) END)
                      / CHAR_LENGTH(:term%1$d) AS DECIMAL(16,4)) AS tf%1$d
                    """.formatted(i));
            documentCounts.add("COUNT(CASE WHEN tf" + i + ">0 THEN 1 END) OVER () AS df" + i);
            // k1=1.2, b=0.75. Bound decimal precision for drivers that widen aggregate expressions.
            relevance.add("""
                    LN((d.documents + 1.0000000000) / (d.df%1$d + 0.5)) * (d.tf%1$d * 2.2) /
                    (d.tf%1$d + 0.3 + 0.90000000 * d.doc_length / NULLIF(d.avg_length, 0))
                    """.formatted(i));
        }
        String documents = """
                SELECT p.vector_id, r.id AS record_id, SUM(CHAR_LENGTH(k.text_value)) AS doc_length, %s
                %s
                JOIN knowledge_business_index_field k ON k.record_id=r.id
                     AND k.collection_name=p.collection_name AND k.keyword_weight>0
                %s
                GROUP BY p.vector_id,r.id
                """.formatted(frequencies, from, live.clause());
        args.put("limit", limit);
        String statement = """
                SELECT ranked.vector_id,ranked.relevance FROM (
                    SELECT d.vector_id,d.record_id,%s AS relevance FROM (
                        SELECT f.*,COUNT(*) OVER () AS documents,
                               AVG(CAST(doc_length AS DECIMAL(20,6))) OVER () AS avg_length,%s
                        FROM (%s) f
                    ) d
                ) ranked WHERE ranked.relevance>0
                ORDER BY ranked.relevance DESC,ranked.record_id LIMIT :limit
                """.formatted(relevance, documentCounts, documents);
        return sql.query(statement, args, (rs, n) -> new BizSearchStore.Lexical(rs.getString(1), rs.getDouble(2), 0));
    }
}
