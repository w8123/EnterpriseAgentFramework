package com.enterprise.ai.common.analytics;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MetricSelectionTest {
    private static Map<String,Object> source(String id, String purpose, String aggregation) {
        var field = Map.of("termKey","share","metricName","商品满足率","metricAliases",List.of("满足比例"),
                "unit","%","path","data.rate","timeGrain","MONTH","timeScope","PERIOD");
        var display = Map.of("key",id,"termKey","share","path","data.rate","purpose",purpose,
                "title","商品满足率","aggregation",aggregation,"scope","仓库");
        return Map.of("semanticRevision",5,"fieldSemantics",List.of(field),"displayItems",List.of(display));
    }
    private static final Map<String,Map<String,Object>> BOTH = Map.of("cards",source("card","VALUE","LAST_BY_ID"),
            "table",source("list","LIST","AVG"));

    @Test void sameTitleAndDifferentAggregationRequiresClarification() {
        var ambiguous = MetricSelection.select(List.of("上个月商品满足率是多少？"),BOTH);
        assertEquals(2,ambiguous.size());
        assertTrue(ambiguous.stream().allMatch(m -> "AMBIGUOUS".equals(m.reason())));
        for (var question : List.of("商品满足率卡片","页面上的满足比例","看板上月的商品满足率"))
            assertEquals(List.of("cards"),MetricSelection.select(List.of(question), BOTH).stream()
                    .filter(MetricSelection.Match::eligible).map(MetricSelection.Match::name).toList());
        var answer = MetricSelection.select(List.of("商品满足率月均值"), BOTH);
        assertEquals(List.of("table"),answer.stream().filter(MetricSelection.Match::eligible)
                .map(MetricSelection.Match::name).toList());
    }

    @Test void noFallbackAcrossPageAndListOrNestedNames() {
        assertEquals("SCOPE_MISMATCH",MetricSelection.select(List.of("商品满足率卡片"),
                Map.of("table",BOTH.get("table"))).get(0).reason());
        var partial = Map.of("semanticRevision",1,"fieldSemantics",List.of(
                Map.of("path","rate","termKey","short","metricName","满足率")));
        var selected = MetricSelection.select(List.of("商品满足率"),Map.of("short",partial,"cards",BOTH.get("cards")));
        assertEquals(List.of("cards"), selected.stream().filter(MetricSelection.Match::eligible)
                .map(MetricSelection.Match::name).toList());
        assertTrue(MetricSelection.select(List.of("查订单"),BOTH).isEmpty());
    }

    @Test void longCatalogAndFieldListAreNotLimitedByEmbeddingText() {
        var cards = new LinkedHashMap<String,Map<String,Object>>();
        for (int i=0; i<1333; i++) cards.put("candidate"+i,Map.of("semanticRevision",5,
                "fieldSemantics",List.of(Map.of("termKey","metric"+i,"metricName","门店"+i+"运营指标","path","data.rate"))));
        var selected = MetricSelection.select(List.of("请查门店1332运营指标"),cards);
        assertEquals(1,selected.size());
        assertEquals("candidate1332",selected.get(0).name());
        assertEquals("FIELD_MATCH",selected.get(0).reason());
    }

    @Test void aSingleCandidateStillNeedsTheRequestedPurposeAndScope() {
        var currentOnly = Map.of("semanticRevision",1,"fieldSemantics",List.of(
                Map.of("path","rate","termKey","rate","metricName","到货率","timeGrain","DAY")));
        for (var question : List.of("这个月的到货率","上一个自然月到货率","上一自然月到货率","previous month 到货率"))
            assertEquals("SCOPE_MISMATCH",MetricSelection.select(List.of(question),
                    Map.of("one",currentOnly)).get(0).reason(),question);
        for (String question : List.of("商品满足率平均值","商品满足率走势","商品满足率同比",
                "商品满足率环比","商品满足率目标值","商品满足率，范围为门店","累计商品满足率"))
            assertEquals("SCOPE_MISMATCH",MetricSelection.select(List.of(question),Map.of("one",BOTH.get("cards")))
                    .get(0).reason(),question);
        assertEquals("AMBIGUOUS",MetricSelection.select(List.of("上月商品满足率"),Map.of("one",BOTH.get("table"))).get(0).reason());
        var fieldOnly = Map.of("semanticRevision",1,"fieldSemantics",List.of(
                Map.of("path","rate","termKey","rate","metricName","商品满足率")));
        assertEquals("SCOPE_MISMATCH",MetricSelection.select(List.of("商品满足率平均值"),
                Map.of("one",fieldOnly)).get(0).reason());
    }
}
