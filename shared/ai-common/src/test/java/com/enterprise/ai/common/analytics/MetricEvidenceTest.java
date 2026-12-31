package com.enterprise.ai.common.analytics;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class MetricEvidenceTest {
    private final MetricEvidence session = new MetricEvidence();

    private static Map<String,Object> term(String key) {
        return Map.of("key",key,"unit","件","measureKind","FLOW","changeMode","RELATIVE_PERCENT",
                "polarity","HIGHER_BETTER","targetTermKey","annual");
    }

    private static Map<String,Object> context(Map<String,?> field) {
        return Map.of("semanticRevision",9,"metricTerms",List.of(term(field.get("termKey").toString())),
                "fieldSemantics",List.of(field));
    }

    private Map<String,Object> capture(String system, Map<String,Object> hints, Map<String,Object> args,
                                       Map<String,Object> data,String path) {
        var receipt = new LinkedHashMap<String,Object>();
        session.capture(system,"orders",hints,args,data,null,true,receipt);
        return Map.of("resultRef",receipt.getOrDefault("_resultRef","absent"),"path",path);
    }

    private Map<String,Object> month(String system, String site, String date, int v) {
        return capture(system,context(Map.of("termKey","sales","path","data.count","timeGrain","MONTH",
                "timeScope","PERIOD","timeArg","body.month")),Map.of("body",Map.of("month",date,"site",site)),
                Map.of("data",Map.of("count",v)),"data.count");
    }

    private void rejects(String code, String op, Object current,Object baseline) {
        var request = new LinkedHashMap<String,Object>();
        request.put("operation",op);
        request.put("current",current);
        if (baseline!=null) request.put("baseline",baseline);
        var ex = assertThrows(IllegalArgumentException.class,() -> session.analyze(request));
        assertTrue(ex.getMessage().startsWith(code),ex.getMessage());
    }

    @Test void monthlyComparisonRequiresTheSameBoundFiltersAndCurrentRead() {
        var now = month("erp","east","2026-03",110);
        var prior = month("erp","east","2026-02",100);
        var result = session.analyze(Map.of("operation","MOM","current",now,"baseline",prior));
        assertEquals("COMPUTED",result.get("factType"));
        assertEquals(0, new BigDecimal("10").compareTo((BigDecimal)((Map<?,?>)result.get("result")).get("relativePercent")));
        assertFalse(result.toString().contains("east"));
        rejects("METRIC_SCOPE_MISMATCH","MOM",now,month("erp","west","2026-02",100));
        rejects("METRIC_SCOPE","MOM",now,month("other","east","2026-02",100));
        rejects("METRIC_SOURCE_REQUIRED","MOM",now,Map.of("resultRef",prior.get("resultRef"),"path","data.other"));
        rejects("METRIC_SOURCE_REQUIRED","MOM",110,100);
        session.discard(prior.get("resultRef"));
        rejects("METRIC_SOURCE_REQUIRED","MOM",now,prior);
    }

    @Test void projectedAnnualProgressUsesOnlyTheDeclaredTargetAndMarksAssumptions() {
        var rows = List.of(Map.of("period","2026-01","v",100),Map.of("period","2026-02","v",120));
        var source = capture("erp",context(Map.of("termKey","sales","path","trend[].v","timeGrain","MONTH",
                "timeScope","PERIOD","timePath","period")),Map.of(), Map.of("trend",rows),"trend[].v");
        var target = capture("erp",context(Map.of("termKey","annual","path","goal","timeGrain","YEAR",
                "timeScope","PERIOD","timePath","year")),Map.of(),Map.of("year",2026,"goal",1300),"goal");
        var other = capture("erp",context(Map.of("termKey","planToDate","path","goal","timeGrain","YEAR",
                "timeScope","PERIOD","timePath","year")),Map.of(),Map.of("year",2026,"goal",200),"goal");
        rejects("METRIC_TARGET_REQUIRED","PROGRESS",source,other);
        var result = session.analyze(Map.of("operation","PROJECT","current",source,"baseline",target,
                "options",Map.of("window",2,"periodsRemaining",10,"assumptionPercent",-10)));
        assertEquals("PROJECTION_WITH_ASSUMPTION",result.get("factType"));
        assertEquals(0,new BigDecimal("1210").compareTo((BigDecimal)((Map<?,?>)result.get("result")).get("projectedTotal")));
        assertThrows(IllegalArgumentException.class,()->session.analyze(Map.of("operation","PROGRESS","current",source,
                "baseline",target,"options",Map.of("target",500))));
    }

    @Test void rebasedPagesKeepDuplicateMeasuresAndSeparatelyIdentifyRecordedReasons() {
        String path = "data.records[].qty";
        var hints = context(Map.of("termKey","sales","path",path,"timeGrain","MONTH","timeScope","PERIOD",
                "timePath","period","reasonPath","comment"));
        var receipt = new LinkedHashMap<String,Object>();
        var rows = List.of(Map.of("period","2026-01","qty",5), Map.of("period","2026-02","qty",5,"comment","供应商延期"));
        session.capture("erp","orders",hints,Map.of(),Map.of("total",2,"items",rows),"data.records[]",true,receipt);
        assertTrue(receipt.get("_metricReasons").toString().contains("rowIndexes=[1]"));
        assertFalse(receipt.toString().contains("供应商延期"));
        var ref = Map.of("resultRef",receipt.get("_resultRef"),"path",path);
        var result = session.analyze(Map.of("operation","STREAK","current",ref,"options",Map.of("threshold",5,"condition","GE")));
        assertEquals("EXPLICIT_COMPARISON_ONLY",result.get("thresholdSource"));
        assertEquals(true,((Map<?,?>)result.get("result")).get("atLeast"));
        assertEquals(2,((Map<?,?>)result.get("result")).get("streak"));
    }

    @Test void discardedReferencesAreNeverReissued() {
        var old = month("erp","east","2026-01",22);
        session.discard(old.get("resultRef"));
        var current = month("erp","east","2026-02",33);
        assertNotEquals(old,current);
        rejects("METRIC_SOURCE_REQUIRED","SUM",old,null);
    }

    @Test void rejectsPartialCustomSeriesAndAmbiguousRowUnits() {
        var path = "report.stats[].v";
        var hints = context(Map.of("termKey","sales","path",path,"timeGrain","MONTH",
                "timeScope","PERIOD","timePath","period"));
        var rows = List.of(Map.of("period","2026-01","v",3,"scale","件"),Map.of("period","2026-02","v",1,"scale","箱"));
        var report = Map.of("stats",rows);
        var rules = Map.of("/report/stats/v",Map.of("comparable",true,"unit","件","unitPath","/scale","additive",true));
        for (var bad : List.<Map<String,Object>>of(Map.of("report",Map.of("stats",rows,"total",3)),
                Map.of("report",Map.of("stats",rows,"hasMore",true)),
                Map.of("report",report,"_measures",rules),
                Map.of("report",Map.of("stats",List.of(rows.get(0),Map.of("period","2026-02","v",2,"sale_unit","件")))))) {
            rejects("METRIC_SOURCE_REQUIRED","SUM",capture("erp",hints,Map.of(),bad,path),null);
        }
        var source = capture("erp",hints,Map.of(),Map.of("report",Map.of("stats",List.of(rows.get(0))),"_measures",rules),path);
        assertEquals("COMPUTED",session.analyze(Map.of("operation","SUM","current",source)).get("factType"));
    }

    @Test void rejectsPartialUnstableOrNonAdditiveMeasures() {
        var hints = context(Map.of("termKey","sales","path","items[].v","timeGrain","MONTH",
                "timeScope","PERIOD","timePath","period"));
        var rows = List.of(Map.of("period","2026-01","v",3),Map.of("period","2026-03","v",1));
        for (var bad : List.<Map<String,Object>>of(Map.of("items",rows,"total",3),Map.of("items",rows,"total",2,"partial",true),
                Map.of("items",rows,"total",2,"hasMore",true), Map.of("items",rows,"total",2,"_measures",Map.of()),
                Map.of("items",rows,"total",2,"nextCursor","next"))) {
            rejects("METRIC_SOURCE_REQUIRED","SUM",capture("erp",hints,Map.of(),bad,"items[].v"),null);
        }
        var protectedData = Map.<String,Object>of("items",rows,"total",2,"_measures",Map.of("/items/v",
                Map.of("comparable",true,"unit","件","additive",false)));
        rejects("METRIC_NOT_ADDITIVE","SUM",capture("erp",hints,Map.of(),protectedData,"items[].v"),null);
        var missing = capture("erp",hints,Map.of(),Map.of("items",rows,"total",2),"items[].v");
        rejects("METRIC_","TREND",missing,null);
    }
}
