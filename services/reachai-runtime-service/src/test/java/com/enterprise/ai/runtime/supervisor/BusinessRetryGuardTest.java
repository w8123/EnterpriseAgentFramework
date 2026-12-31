package com.enterprise.ai.runtime.supervisor;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class BusinessRetryGuardTest {
    private final BusinessRetryGuard guard = new BusinessRetryGuard();

    @Test void sameMonthReformattedIsNotFreshEvidenceAfterSuccess() {
        var schema = Map.<String,Object>of("properties",Map.of("month", Map.of("type","string")));
        var first = guard.read("sales","v2",Map.of("month","2025-01"),null);
        var compact = Map.<String,Object>of("month","202501");
        var attempt = guard.read("sales","v2",compact,null);
        guard.failed(first);
        assertFalse(guard.repeatedMonth(attempt,schema,compact));
        guard.completed(first,true,true,result(0,"one"));
        assertTrue(guard.repeatedMonth(attempt,schema,compact));
        assertFalse(guard.repeatedMonth(attempt,schema,Map.of("month","202502")));
        assertFalse(guard.repeatedMonth(attempt,schema,Map.of("month","202501","region","east")));
        assertFalse(guard.repeatedMonth(attempt,Map.of("properties",Map.of("month",
                Map.of("type","string","description","yyyyMM"))),compact));
    }

    @Test void scopeIsTheResolvedRequestNotMutableBusinessValuesOrResultHandles() {
        var item = new LinkedHashMap<String,Object>();
        item.put("region", "private-label");
        item.put("codes", List.of(1,2));
        var read = guard.read("count", "v1", Map.of("filter",item), "all");
        item.clear();
        item.put("codes", List.of(1,2));
        item.put("region", "private-label");
        assertEquals(read, guard.read("count", "v1", Map.of("filter",item), "all"));
        assertFalse(read.toString().contains("private-label"));
        guard.completed(read, true, true, result(1, "one"));
        guard.completed(read, true, true, result(2, "two"));
        assertFalse(guard.blocked(read));
        guard.completed(read, true, true, result(2, "three"));
        assertTrue(guard.blocked(read));
        assertFalse(guard.blocked(guard.read("count", "v1", Map.of("filter",item), "mine")));
        assertFalse(guard.blocked(guard.read("count", "v2", Map.of("filter",item), "all")));
        item.put("codes", List.of(2,1));
        assertFalse(guard.blocked(guard.read("count", "v1", Map.of("filter",item), "all")));
        item.put("codes", List.of("1","2"));
        assertFalse(guard.blocked(guard.read("count", "v1", Map.of("filter",item), "all")));
        assertFalse(new BusinessRetryGuard().blocked(read));
    }

    @Test void unconfirmedAndFailedReadsAllowOneRetryButPendingActionsDoNotParticipate() {
        var read = guard.read("count", "v1", Map.of(), null);
        guard.completed(read, true, false, result(1,"one"));
        guard.completed(read, true, false, result(1,"two"));
        assertFalse(guard.blocked(read));
        guard.failed(read);
        assertFalse(guard.blocked(read));
        guard.completed(read, false, true, new LinkedHashMap<>());
        assertTrue(guard.blocked(read));
        assertFalse(guard.blocked(null));
    }

    @Test void widerLookupSemanticProgressAndSuccessfulReadCanContinue() {
        var topics = Set.of("orders");
        assertEquals(1, guard.discovered(topics,1,false,List.of(),Map.of()));
        assertEquals(2, guard.discovered(topics,1,false,List.of(),Map.of()));
        assertTrue(guard.reviewCandidates());
        assertTrue(guard.blocked(topics,1,false));
        assertFalse(guard.blocked(topics,2,false));
        assertEquals(0, guard.discovered(topics,2,false,List.of(),Map.of("unit","box")));
        assertFalse(guard.blocked(topics,1,false));
        guard.discovered(topics,2,false,List.of(),Map.of("unit","box"));
        guard.discovered(topics,2,false,List.of(),Map.of());
        assertTrue(guard.blocked(topics,2,false));
        guard.completed(guard.read("count", "v1", Map.of(), null), true, true, result(1,"one"));
        assertFalse(guard.reviewCandidates());
        assertFalse(guard.blocked(topics,2,false));
    }

    @Test void aTopicSearchedAloneCanExposeMatchesOutsideTheCombinedLimit() {
        var pair = Set.of("sales", "stock");
        guard.discovered(pair, 4, false, List.of(), Map.of());
        guard.discovered(pair, 4, false, List.of(), Map.of());
        assertTrue(guard.blocked(Set.of("Stock", " sales "), 4, false));
        assertFalse(guard.blocked(Set.of("sales"), 2, false));
        assertFalse(guard.blocked(Set.of("sales", "returns"), 4, false));
    }

    @Test void mixedMetricsAndEmptyArraysGuideWithoutBlockingAComparison() {
        var read = guard.read("overview", "v1", Map.of("month", 8), null);
        var result = new LinkedHashMap<String,Object>();
        result.put("output",Map.of("total", 0, "other",42));
        guard.completed(read, true, true, result);
        assertTrue(result.get("_valueNotice").toString().contains("有效结果"));
        assertFalse(guard.blocked(read));
        result.clear();
        result.put("output",Map.of("data", List.of()));
        guard.completed(read, true, true, result);
        assertTrue(result.get("_valueNotice").toString().contains("空集合"));
        assertFalse(guard.blocked(read));
        result.clear();
        result.put("output",Map.of("code",0,"data",Map.of("total",42)));
        guard.completed(read, true, true, result);
        assertFalse(result.containsKey("_valueNotice"));
        result.put("output",Map.of("total",0));
        guard.completed(read, false, true, result);
        assertFalse(result.containsKey("_valueNotice"));
    }

    private static Map<String,Object> result(int count, String handle) {
        return new LinkedHashMap<>(Map.of("output",Map.of("count",count),"_resultRef",handle));
    }
}
