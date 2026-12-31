package com.enterprise.ai.common.analytics;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import static com.enterprise.ai.common.analytics.MetricConditions.matchesQuestion;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetricConditionsTest {
    @Test void acceptsChineseCountsAndPercentChangesAlongsideArabicNumbers() {
        var options = Map.of("window", 3, "assumptionPercent", -10);
        for (String text : List.of("最近三个月均值低10%", "按近三期下降百分之十测算",
                "比最近 3 个月的均值下降了百分之十", "近三期−１０％", "按最近三个月均值减少百分之10")) {
            assertTrue(matchesQuestion(options, text), text);
        }
        assertTrue(matchesQuestion(Map.of("window", 2), "用最近两个月平均值"));
        assertTrue(matchesQuestion(Map.of("window", 12), "参考最近十二期"));
        assertTrue(matchesQuestion(Map.of("minPeriods", 23), "连续二十三天未达标"));
        assertTrue(matchesQuestion(Map.of("minPeriods", 4, "threshold", 10), "连续四个月不低于十件"));
        assertTrue(matchesQuestion(Map.of("minPeriods", 4, "threshold", 10), "连续四个月达到10"));
        assertTrue(matchesQuestion(Map.of("minPeriods", 4, "threshold", 50), "Above 50% for 4 consecutive months"));
        assertTrue(matchesQuestion(options, "drop by 10% from the mean of the last 3 months"));
    }

    @Test void readsDecimalDigitsAndExplicitSignsWithoutChangingScale() {
        var positive = Map.of("assumptionPercent", new BigDecimal("3.50"));
        for (String text : List.of("增长百分之三点五", "上调百分之3点五", "提高三点5％", "按＋3.50 percent")) {
            assertTrue(matchesQuestion(positive, text), text);
        }
        var negative = Map.of("assumptionPercent", new BigDecimal("-3.5"));
        for (String text : List.of("下调百分之三点五", "按负百分之三点五", "百分之负三点五", "按-三点五%")) {
            assertTrue(matchesQuestion(negative, text), text);
            assertFalse(matchesQuestion(positive, text), text);
        }
        assertTrue(matchesQuestion(Map.of("threshold", -2.05), "阈值为负二点零五"));
        assertTrue(matchesQuestion(Map.of("threshold", 0.7), "达到零点七"));
        assertTrue(matchesQuestion(Map.of("threshold", 12), "低于百分之十二"));
        assertTrue(matchesQuestion(Map.of("assumptionPercent", -100), "下降百分之百"));
        assertFalse(matchesQuestion(Map.of("threshold", 100), "高于百分之十"));
        assertTrue(matchesQuestion(Map.of("threshold", 123), "高于一百二十三"));
        assertTrue(matchesQuestion(Map.of("threshold", 1103.04), "不低于一千一百零三点零四"));
        assertTrue(matchesQuestion(Map.of("threshold", 20000), "超过两万件"));
        assertTrue(matchesQuestion(Map.of("minPeriods", 2, "threshold", 23.5), "连续两个月达到二十三点五元"));
    }

    @Test void neverExtractsAnIntegerFromALargerNumberOrDecimal() {
        for (String text : List.of("最近十三个月", "最近二十三个月", "最近三十个月", "近三点五期",
                "近13个月", "近13.3期", "近二3个月", "近三十十期", "近" + "三".repeat(2000) + "个月")) {
            assertFalse(matchesQuestion(Map.of("window", 3), text), text);
        }
        for (String text : List.of("增长百分之十三", "增长百分之三点五", "增长百分之三十",
                "增长百分之23", "增长2.3%", "增长1e3%", "增长3万%", "增长百分之三点五点三")) {
            assertFalse(matchesQuestion(Map.of("assumptionPercent", 3), text), text);
        }
        assertFalse(matchesQuestion(Map.of("threshold", 2), "超过两万件"));
        assertFalse(matchesQuestion(Map.of("threshold", 10), "大于十点五"));
        assertFalse(matchesQuestion(Map.of("threshold", 10), "大于一百一十"));
        assertFalse(matchesQuestion(Map.of("threshold", 1), "大于1,000件"));
        assertFalse(matchesQuestion(Map.of("threshold", 10000), "大于一点万"));
        assertFalse(matchesQuestion(Map.of("threshold", 102), "大于一百二"));
    }

    @Test void distinguishesIncidentalTextAndCalendarLabelsFromNumericConditions() {
        for (String key : List.of("window", "minPeriods", "threshold", "assumptionPercent")) {
            assertFalse(matchesQuestion(Map.of(key, 1), "一体化业务表现如何？"), key);
            assertFalse(matchesQuestion(Map.of(key, 2), "二季度的表现如何？"), key);
            assertFalse(matchesQuestion(Map.of(key, 3), "三月销量怎么样？"), key);
        }
        assertFalse(matchesQuestion(Map.of("window", 3), "增长百分之三"));
        assertFalse(matchesQuestion(Map.of("threshold", 4), "连续四个月都达标了吗"));
        assertFalse(matchesQuestion(Map.of("minPeriods", 2), "超过两万元"));
        assertFalse(matchesQuestion(Map.of("threshold", 1), "达到一体化目标了吗"));
        assertFalse(matchesQuestion(Map.of("assumptionPercent", 10), "增长十个百分点"));
        assertFalse(matchesQuestion(Map.of("assumptionPercent", 10), "近十个月增长了十"));
        assertFalse(matchesQuestion(Map.of("assumptionPercent", 10), "增长10 percentage points"));
        assertFalse(matchesQuestion(Map.of("assumptionPercent", -10), "最近三个月增长百分之十"));
        assertFalse(matchesQuestion(Map.of("assumptionPercent", 0.1), "增长百分之十"));
        assertFalse(matchesQuestion(Map.of("assumptionPercent", 10), "按负百分之正十推算"));
        assertFalse(matchesQuestion(Map.of("assumptionPercent", -10), "按下降+10%推算"));
        assertFalse(matchesQuestion(Map.of("assumptionPercent", 3), "按百分之三个月推算"));
    }
}
