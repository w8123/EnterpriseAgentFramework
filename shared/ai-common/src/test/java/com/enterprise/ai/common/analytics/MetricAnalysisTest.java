package com.enterprise.ai.common.analytics;

import com.enterprise.ai.common.analytics.MetricAnalysis.Point;
import com.enterprise.ai.common.analytics.MetricAnalysis.Series;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.enterprise.ai.common.analytics.MetricAnalysis.analyze;
import static org.junit.jupiter.api.Assertions.*;

class MetricAnalysisTest {
    private static Point point(String time, String value) {
        return new Point(new BigDecimal(value), time, null, "organization-A");
    }

    private static Series flow(String grain, Point... points) {
        return new Series("volume", "件", "FLOW", "RELATIVE_PERCENT", "HIGHER_BETTER", grain, "PERIOD", List.of(points));
    }

    private static Series month(Point... points) { return flow("MONTH", points); }

    private static Series rate(Point... points) {
        return new Series("quality", "%", "RATIO", "PERCENTAGE_POINT", "HIGHER_BETTER", "MONTH", "PERIOD", List.of(points));
    }

    private static Series target(String year, String value) {
        return new Series("annualTarget", "件", "FLOW", null, null, "YEAR", "PERIOD", List.of(point(year, value)));
    }

    private static void number(Map<String,Object> result, String field, String expected) {
        assertInstanceOf(BigDecimal.class, result.get(field));
        assertEquals(0, new BigDecimal(expected).compareTo((BigDecimal)result.get(field)), field);
    }

    private static void rejects(String code, String op, Series source, Series base, Map<String,Object> args) {
        var ex = assertThrows(IllegalArgumentException.class, () -> analyze(op,source,base,args));
        assertTrue(ex.getMessage().startsWith("METRIC_" + code + " "), ex.getMessage());
        assertFalse(ex.getMessage().contains("private-record"));
        assertNull(ex.getCause());
    }

    @Test void comparesAcrossYearBoundariesAndDistinguishesPercentagePointsFromRelativeChange() {
        var rate = analyze("MOM",rate(point("2025-01","93.1")),rate(point("2024-12","90.0")),null);
        number(rate,"change","3.1");
        assertEquals("百分点",rate.get("changeUnit"));
        assertFalse(rate.containsKey("relativePercent"));
        var volume = analyze("YOY", month(point("2025-01","125")), month(point("2024-01","100")), Map.of());
        number(volume,"difference","25");
        number(volume,"relativePercent","25");
        assertEquals("%",volume.get("changeUnit"));
        var quarters = analyze("MOM", flow("QUARTER",point("2026-Q1","70")),flow("QUARTER",point("2025-Q4","80")),Map.of());
        number(quarters,"change","-12.5");
        var daily = analyze("MOM",flow("DAY",point("2024-03-01","9")),flow("DAY",point("2024-02-29","6")),Map.of());
        number(daily,"change","50");
        var stock = new Series("balance","件","STOCK","ABSOLUTE","LOWER_BETTER","MONTH","END",List.of(point("2026-02","6")));
        var prior = new Series("balance","件","STOCK","ABSOLUTE","LOWER_BETTER","MONTH","END",List.of(point("2026-01","10")));
        var drop = analyze("CHANGE",stock,prior,Map.of());
        number(drop,"change","-4");
        assertEquals("IMPROVED",drop.get("assessment"));
    }

    @Test void comparisonsMayUseOnlyTheCorrectPeriodOfOneVerifiedSeries() {
        var source = flow("QUARTER",point("2026-Q2","22"),point("2025-Q1","8"),point("2025-Q2","20"),
                point("2025-Q3","17"),point("2025-Q4","11"),point("2026-Q1","10"));
        var year = analyze("YOY",source,null,Map.of());
        assertEquals("2025-Q2",year.get("baselineTime"));
        assertEquals("2026-Q2",year.get("to"));
        assertEquals(6,year.get("sourceCount"));
        number(year,"change","10");
        var previous = analyze("MOM",source,null,Map.of());
        assertEquals("2026-Q1",previous.get("baselineTime"));
        number(previous,"change","120");
        var annualCumulative = new Series("volume","件","FLOW","RELATIVE_PERCENT",null,"QUARTER","CUMULATIVE",source.points());
        number(analyze("YOY",annualCumulative,null,Map.of()),"change","10");
        rejects("CUMULATIVE_RESET","MOM",annualCumulative,null,Map.of());
        rejects("BASELINE_REQUIRED","CHANGE",source,null,Map.of());
        rejects("BASELINE_PERIOD","YOY",month(point("2025-01","5"),point("2025-02","6")),null,Map.of());
        rejects("MISSING_PERIOD","YOY",month(point("2025-01","5"),point("2026-01","6")),null,Map.of());
        rejects("MISSING_PERIOD","MOM",month(point("2025-01","5"),point("2025-03","6")),null,Map.of());
        rejects("BASELINE_PERIOD","MOM",flow("YEAR",point("2025","4"),point("2026","6")),null,Map.of());
        rejects("INVALID_DENOMINATOR","MOM",month(point("2025-01","0"),point("2025-02","6")),null,Map.of());
    }

    @Test void refusesMisalignedDatesAndWrongOrUnknownScopes() {
        var current = month(point("2025-01","15"));
        rejects("BASELINE_PERIOD","YOY",current,month(point("2024-02","10")),Map.of());
        rejects("BASELINE_PERIOD","MOM",current,month(point("2024-11","10")),Map.of());
        rejects("BASELINE_PERIOD","YOY",flow("DAY",point("2024-02-29","15")),flow("DAY",point("2023-02-28","10")),Map.of());
        rejects("BASELINE_PERIOD","CHANGE",current,current,Map.of());
        rejects("BASELINE_REQUIRED","MOM",current,null,Map.of());
        rejects("INVALID_DENOMINATOR","CHANGE",current,month(point("2024-01","0")),Map.of());
        rejects("SCOPE_MISMATCH","YOY",current,month(new Point(BigDecimal.ONE,"2024-01",null,"other")),Map.of());
        rejects("SCOPE_MISMATCH","SUM",month(new Point(BigDecimal.ONE,"2024-01",null,null)),null,Map.of());
        rejects("UNIT_MISMATCH","MOM",current,rate(point("2024-12","10")),Map.of());
        rejects("METRIC_MISMATCH","YOY",current,new Series("other","件","FLOW","RELATIVE_PERCENT","HIGHER_BETTER",
                "MONTH","PERIOD",List.of(point("2024-01","10"))),Map.of());
        rejects("TIME_REQUIRED","SUM",month(point("private-record","10")),null,Map.of());
        rejects("TIME_REQUIRED","SUM",flow("DAY",point("2025-02-29","10")),null,Map.of());
    }

    @Test void trendDoesNotAverageRatiosOrOverlappingPeriods() {
        var series = rate(point("2026-01","62"),point("2026-02","70"));
        var result = analyze("TREND",series,null,Map.of());
        number(result,"percentagePoints","8");
        assertFalse(result.containsKey("mean"));
        for (String scope : List.of("CUMULATIVE","ROLLING")) {
            var overlapping = new Series("volume","件","FLOW","ABSOLUTE",null,"MONTH",scope,series.points());
            assertFalse(analyze("TREND",overlapping,null,Map.of()).containsKey("mean"));
        }
    }

    @Test void trendOrdersDatesPreservesRepeatedValuesAndReportsNetChangeSeparatelyFromShape() {
        var source = month(point("2026-03","8"),point("2026-02","11"),point("2026-01","10"),point("2026-04","11.00"));
        var result = analyze("TREND",source,null,Map.of());
        assertEquals("MIXED",result.get("direction"));
        assertEquals("2026-01",result.get("from"));
        assertEquals("2026-04",result.get("to"));
        number(result,"mean","10");
        number(result,"peak","11");
        number(result,"trough","8");
        number(result,"difference","1");
        number(result,"relativePercent","10");
        assertEquals(List.of("2026-02","2026-04"),result.get("peakTimes"));
        assertEquals(List.of("2026-03"),result.get("troughTimes"));
        assertEquals("2026-03",source.points().get(0).time());
        rejects("MISSING_PERIOD","TREND",month(point("2026-01","1"),point("2026-03","2")),null,Map.of());
        rejects("DUPLICATE_PERIOD","TREND",month(point("2026-01","1"),point("2026-01","2")),null,Map.of());
        rejects("SERIES_TOO_SHORT","TREND",month(point("2026-01","1")),null,Map.of());
    }

    @Test void rankingUsesOnePeriodAllowsDistinctScopesAndPreservesTies() {
        var a = new Point(BigDecimal.ONE,"2026-01","A","line-A");
        var b = new Point(new BigDecimal("1.0"),"2026-01","B","line-B");
        var c = new Point(BigDecimal.TEN,"2026-01","C","line-C");
        var source = new Series("defects","件","FLOW","ABSOLUTE","LOWER_BETTER","MONTH","PERIOD",List.of(c,b,a));
        var result = analyze("RANK",source,null,Map.of());
        assertEquals("ASC",result.get("order"));
        assertEquals(List.of(Map.of("rank",1,"label","A","value",a.value()),Map.of("rank",1,"label","B","value",b.value()),
                Map.of("rank",3,"label","C","value",c.value())), result.get("ranking"));
        assertEquals("DESC",analyze("RANK",source,null,Map.of("order","DESC")).get("order"));
        rejects("RANK_LABEL","RANK",month(a,a),null,Map.of());
        rejects("PERIOD_MISMATCH","RANK",month(a,new Point(BigDecimal.TEN,"2026-02","B","line-B")),null,Map.of());
    }

    @Test void streakOnlyCountsTheLatestContiguousRunAndOpenBoundariesAreNotFalseFailures() {
        var args = Map.<String,Object>of("threshold",BigDecimal.TEN,"condition","GE","minPeriods",3);
        var open = analyze("STREAK",month(point("2026-01","10"),point("2026-02","12")),null,args);
        assertEquals(true,open.get("atLeast"));
        assertEquals(2,open.get("streak"));
        assertEquals("UNKNOWN",open.get("status"));
        var closed = analyze("STREAK",month(point("2025-12","9"),point("2026-01","10"),point("2026-02","12")),null,args);
        assertEquals(false,closed.get("atLeast"));
        assertEquals(2,closed.get("streak"));
        assertEquals("NOT_MET",closed.get("status"));
        var met = analyze("STREAK",month(point("2026-01","10"),point("2026-02","10")),null,
                Map.of("threshold",BigDecimal.TEN,"condition","LE","minPeriods",2));
        assertEquals("MET",met.get("status"));
        var zero = analyze("STREAK",month(point("2026-01","11"),point("2026-02","10")),null,
                Map.of("threshold",BigDecimal.TEN,"condition","GT"));
        assertEquals(0,zero.get("streak"));
        assertEquals(false,zero.get("atLeast"));
    }

    @Test void sumsOnlyIndependentFlowsAndDoesNotAccumulateStocksRatesOrRollingTotals() {
        var values = List.of(point("2026-01","0.1"),point("2026-02","0.2"));
        number(analyze("SUM",month(values.get(0),values.get(1)),null,null),"sum","0.3");
        for (var invalid : List.of(
                new Series("stock","件","STOCK",null,null,"MONTH","END",values),
                new Series("yearToDate","件","FLOW",null,null,"MONTH","CUMULATIVE",values),
                new Series("last30days","件","FLOW",null,null,"MONTH","ROLLING",values),
                rate(values.get(0),values.get(1)))) {
            rejects("NON_ADDITIVE","SUM",invalid,null,Map.of());
            rejects("NON_ADDITIVE","PROJECT",invalid,null,Map.of("periodsRemaining",10));
        }
    }

    @Test void progressSupportsOneYearToDateObservationOrACompleteSetOfPeriodFlows() {
        var cumulative = new Series("volume","件","FLOW",null,"HIGHER_BETTER","MONTH","CUMULATIVE",
                List.of(point("2026-07","800")));
        var result = analyze("PROGRESS",cumulative,target("2026","1000"),Map.of());
        number(result,"progressPercent","80");
        number(result,"gap","200");
        assertEquals(false,result.get("met"));
        var actual = month(point("2026-01","500"),point("2026-02","600"));
        var exceeded = analyze("PROGRESS",actual,target("2026","1000"),Map.of());
        number(exceeded,"actual","1100");
        number(exceeded,"gap","-100");
        assertEquals(true,exceeded.get("met"));
        rejects("TARGET_PERIOD","PROGRESS",actual,target("2025","1000"),Map.of());
        rejects("INVALID_DENOMINATOR","PROGRESS",actual,target("2026","0"),Map.of());
        rejects("INCOMPLETE_YEAR","PROGRESS",month(point("2026-02","10")),target("2026","1000"),Map.of());
    }

    @Test void projectionUsesAllObservedMonthsButOnlyRecentWindowForTheExplicitFlatScenario() {
        var data = month(point("2026-03","50"),point("2026-02","30"),point("2026-01","10"));
        var args = Map.<String,Object>of("window",2,"periodsRemaining",9,"assumptionPercent",BigDecimal.TEN);
        var result = analyze("PROJECT",data,target("2026","450"),args);
        number(result,"actual","90");
        number(result,"mean","40");
        number(result,"projectedPerPeriod","44");
        number(result,"projectedTotal","486");
        number(result,"gap","-36");
        number(result,"requiredPerPeriod","40");
        assertEquals(true,result.get("met"));
        assertEquals("GE",result.get("requiredCondition"));
        var noGoal = analyze("PROJECT",data,null,Map.of("periodsRemaining",9));
        assertFalse(noGoal.containsKey("target"));
        number(noGoal,"projectedTotal","360");
        rejects("INCOMPLETE_YEAR","PROJECT",month(point("2026-02","2"),point("2026-03","3")),null,args);
        rejects("MISSING_PERIOD","PROJECT",month(point("2026-01","2"),point("2026-03","3")),null,args);
        rejects("REMAINING_PERIODS","PROJECT",data,null,Map.of("periodsRemaining",8));
        var inferred = analyze("PROJECT",data,null,Map.of());
        assertEquals(noGoal,inferred);
        assertEquals(9,inferred.get("periodsRemaining"));
        assertFalse(inferred.containsKey("progressGapPoints"));
        number(inferred,"timeProgressPercent","25");
        number(result,"progressPercent","20");
        number(result,"progressGapPoints","-5");
        rejects("PERIOD_COUNT","PROJECT",data,null,Map.of("periodsRemaining",0));
        rejects("TARGET_PERIOD","PROJECT",data,target("2025","450"),args);
        rejects("WINDOW","PROJECT",data,null,Map.of("periodsRemaining",9,"window",4));
        rejects("ASSUMPTION_RANGE","PROJECT",data,null,Map.of("periodsRemaining",9,"assumptionPercent",new BigDecimal("-101")));
    }

    @Test void comparesActualsToWholeCalendarPeriodsOnlyForAnnualTargets() {
        var volume = flow("QUARTER",point("2026-Q1","35"),point("2026-Q2","30"));
        var progress = analyze("PROGRESS",volume,target("2026","100"),null);
        number(progress,"timeProgressPercent","50");
        number(progress,"progressGapPoints","15");
        assertEquals(2,progress.get("periodsRemaining"));
        assertEquals(4,progress.get("periodsInYear"));
        assertTrue(progress.get("timeProgressBasis").toString().contains("假设截止期完整"));
        var scenario = analyze("PROJECT",volume,target("2026","100"),Map.of("assumptionPercent",new BigDecimal("-100")));
        number(scenario,"progressGapPoints","15");
        number(scenario,"projectedTotal","65");
        assertEquals(2,scenario.get("periodsRemaining"));
        var july = new Series("volume","件","FLOW",null,null,"MONTH","CUMULATIVE",List.of(point("2026-07","70")));
        var snapshot = analyze("PROGRESS",july,target("2026","120"),Map.of());
        assertEquals(7,snapshot.get("periodsElapsed"));
        assertEquals(5,snapshot.get("periodsRemaining"));
        number(snapshot,"progressGapPoints","0");
        var fullYear = flow("QUARTER",point("2026-Q1","20"),point("2026-Q2","20"),point("2026-Q3","20"),point("2026-Q4","20"));
        number(analyze("PROGRESS",fullYear,target("2026","100"),null),"timeProgressPercent","100");
        rejects("REMAINING_PERIODS","PROJECT",fullYear,null,Map.of());
        var month = analyze("PROGRESS",month(point("2026-02","1")),month(point("2026-02","10")),Map.of());
        assertFalse(month.containsKey("timeProgressPercent"));
        assertFalse(month.containsKey("progressGapPoints"));
    }

    @Test void validatesLeapYearsAndDoesNotUseRoundedAveragesToDecideGoalAchievement() {
        var points = new ArrayList<Point>();
        for (int day = 1; day <= 60; day++) points.add(point(java.time.LocalDate.ofYearDay(2024,day).toString(),"1"));
        var leap = analyze("PROJECT",flow("DAY",points.toArray(Point[]::new)),target("2024","366"),Map.of("periodsRemaining",306));
        number(leap,"projectedTotal","366");
        assertEquals(366,leap.get("periodsInYear"));
        assertEquals(60,leap.get("periodsElapsed"));
        number(leap,"progressGapPoints","0");
        assertEquals(leap, analyze("PROJECT",flow("DAY",points.toArray(Point[]::new)),target("2024","366"),Map.of()));
        assertEquals(true,leap.get("met"));
        var thirds = month(point("2025-01","1"),point("2025-02","0"),point("2025-03","0"));
        var exact = analyze("PROJECT",thirds,target("2025","4"),Map.of("periodsRemaining",9));
        assertEquals(true,exact.get("met"));
        number(exact,"projectedTotal","4");
    }

    @Test void userConditionsCannotSupplyInventedOrSignReversedNumbers() {
        assertTrue(MetricConditions.matchesQuestion(Map.of("periodsRemaining",8),null));
        var comparison = Map.of("threshold",new BigDecimal("4.75"),"condition","GE","minPeriods",2);
        assertTrue(MetricConditions.matchesQuestion(comparison, "连续2个月至少4.750"));
        assertFalse(MetricConditions.matchesQuestion(comparison, "连续2个月至少14.75"));
        assertFalse(MetricConditions.matchesQuestion(comparison, "连续3个月至少4.75"));
        var scenario = Map.of("window",3,"assumptionPercent",-10);
        assertTrue(MetricConditions.matchesQuestion(scenario,"按近3期下降10%测算"));
        assertTrue(MetricConditions.matchesQuestion(scenario,"如果接下来每月比最近 3 个月的平均水平低 10%，年底能达标吗"));
        assertTrue(MetricConditions.matchesQuestion(scenario,"假设比近3个月减少百分之10"));
        assertTrue(MetricConditions.matchesQuestion(scenario,"按近3期−10％测算"));
        assertFalse(MetricConditions.matchesQuestion(scenario,"按近3期增加10%测算"));
        assertFalse(MetricConditions.matchesQuestion(Map.of("assumptionPercent",10),"按近3期下降10%测算"));
        assertFalse(MetricConditions.matchesQuestion(Map.of("assumptionPercent",10),"按近10期测算"));
        assertFalse(MetricConditions.matchesQuestion(Map.of("threshold","10"),"达到10"));
    }

    @Test void rejectsUntrustedOptionsMissingValuesAndExtremeDecimalScalesWithoutEchoingValues() {
        var data = month(point("2026-01","1"),point("2026-02","2"));
        rejects("OPTIONS","PROJECT",data,null,Map.of("periodsRemaining",10,"target",1));
        rejects("OPTIONS","SUM",data,null,Map.of("formula","private-record"));
        rejects("MISSING_VALUE","SUM",month(new Point(null,"2026-01",null,"private-record")),null,Map.of());
        rejects("NUMBER_RANGE","SUM",month(new Point(BigDecimal.valueOf(1,100000),"2026-01",null,"private-record")),null,Map.of());
        rejects("SEMANTICS_REQUIRED","SUM",new Series("volume",null,"FLOW",null,null,"MONTH","PERIOD",data.points()),null,Map.of());
        rejects("PERCENTAGE_UNIT","TREND",new Series("quality","ratio","RATIO","PERCENTAGE_POINT",null,"MONTH","PERIOD",data.points()),null,Map.of());
    }
}
