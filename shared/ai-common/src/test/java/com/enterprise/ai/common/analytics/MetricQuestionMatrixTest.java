package com.enterprise.ai.common.analytics;

import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** Three independent vocabularies. This tests selection, never claims a model or employee read. */
class MetricQuestionMatrixTest {
    private record Question(String expected, String first, String second, String third) {}

    private static final List<Question> CASES = List.of(
            new Question("latest", "上月运输占比卡片", "看板上的运输份额", "页面显示的运输占比是多少"),
            new Question("mean", "运输占比月均值", "上个月运输份额平均是多少", "列表中的运输占比"),
            new Question("?", "运输占比", "帮忙看一下上月运输份额", "运输占比是多少"),
            new Question("station", "站点运输占比多少", "查上月站点运输占比", "显示站点运输占比"),
            new Question("flow", "月度客流规模", "客运人次有多少", "上月客流规模是多少"),
            new Question("-", "年累计客流规模", "客运人次累计", "累积客流规模"),
            new Question("fill", "商品满足率", "上月供货达成率", "请看当月商品满足率"),
            new Question("target", "目标满足率是多少", "查一下目标满足率", "目标满足率"),
            new Question("north", "北方仓的库存量", "库存量 北方仓", "查北方仓存量"),
            new Question("south", "南方仓的库存量", "查存量 南方仓", "南方仓库存量"),
            new Question("?", "现在库存量是多少", "查存量", "库存量"),
            new Question("-", "缺货明细", "哪些商品缺货", "查询缺货率"),
            new Question("sales", "本月销售额", "查月度销售金额", "当月销售额是多少"),
            new Question("buy", "采购额", "查一下本月采购金额", "本月的采购额是多少"),
            new Question("ytd", "累计销售额", "累积销售金额是多少", "今年销售额累计"),
            new Question("returns", "销售退货额", "本月退货金额", "销售退货额有多少"),
            new Question("-", "本月日销峰值", "日销峰值上个月", "查当月的日销峰值"),
            new Question("-", "本月利润额", "上月利润金额", "利润额")
    );

    private static void add(Map<String,Map<String,Object>> cards, String name, String metric,
                            String alias, String purpose, String aggregation, String scope) {
        var field = Map.of("termKey",metric,"metricName",metric,"metricAliases",List.of(alias),
                "path","data."+name,"timeGrain",name.equals("peak") ? "DAY":"MONTH",
                "timeScope",name.equals("ytd") ? "CUMULATIVE":"PERIOD");
        var display = Map.of("key","widget."+name,"termKey",metric,"path","data."+name,
                "purpose",purpose,"scope",scope,"aggregation",aggregation,"title",metric);
        cards.put(name, Map.of("semanticRevision",7,"fieldSemantics",List.of(field),"displayItems",List.of(display)));
    }

    private static Map<String,Map<String,Object>> catalog() {
        var cards = new LinkedHashMap<String,Map<String,Object>>();
        add(cards,"mean","运输占比","运输份额","LIST","AVG","线路");
        add(cards,"latest","运输占比","运输份额","VALUE","LATEST","线路");
        add(cards,"station","站点运输占比","站点份额","VALUE","LATEST","站点");
        add(cards,"flow","客流规模","客运人次","VALUE","SUM","线路");
        add(cards,"fill","商品满足率","供货达成率","VALUE","RATIO","商品");
        add(cards,"target","目标满足率","目标比例","TARGET","TARGET","商品");
        add(cards,"north","库存量","存量","VALUE","SNAPSHOT","北方仓");
        add(cards,"south","库存量","存量","VALUE","SNAPSHOT","南方仓");
        add(cards,"sales","销售额","销售金额","VALUE","SUM","门店");
        add(cards,"buy","采购额","采购金额","VALUE","SUM","门店");
        add(cards,"ytd","销售额","销售金额","VALUE","SUM","门店");
        add(cards,"returns","销售退货额","退货金额","VALUE","SUM","门店");
        add(cards,"peak","日销峰值","日销售峰值","VALUE","MAX","门店");
        return cards;
    }

    @TestFactory Stream<DynamicTest> selectFieldsAndAbstainOnConflictingOrMissingEvidence() {
        var cards = catalog();
        var tests = new ArrayList<DynamicTest>();
        for (var scenario : CASES) {
            for (var text : List.of(scenario.first,scenario.second,scenario.third)) {
                tests.add(DynamicTest.dynamicTest(text, () -> {
                    var matches = MetricSelection.select(List.of(text), cards);
                    var eligible = matches.stream().filter(MetricSelection.Match::eligible).toList();
                    if (scenario.expected.equals("?") || scenario.expected.equals("-")) {
                        assertTrue(eligible.isEmpty(), () -> text + " " + matches);
                        assertEquals(scenario.expected.equals("?"),
                                matches.stream().anyMatch(m -> m.reason().equals("AMBIGUOUS")), text);
                    } else {
                        assertEquals(List.of(scenario.expected), eligible.stream().map(MetricSelection.Match::name).toList(), text);
                        assertEquals("data." + scenario.expected, eligible.get(0).path());
                        assertEquals("widget." + scenario.expected, eligible.get(0).displayKey());
                    }
                }));
            }
        }
        assertEquals(54,tests.size());
        return tests.stream();
    }
}
