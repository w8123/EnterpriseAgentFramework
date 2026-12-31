package com.enterprise.ai.runtime.supervisor;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BusinessMetricChecksTest {
    private final com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
    private final java.time.YearMonth now = java.time.YearMonth.of(2027,1);

    @Test void separatesExplicitReportingMonthFromEventDaysAndRanges() {
        for (var question : List.of("查2026-11-25当天库存","2026年11月15日出库几件？","上月15日库存",
                "2026/11/01 至 2026/11/30 订单量","从2026年11月1日到2026年11月22日达成率",
                "2026.11.2 和 2026.11.3 总量","2026年11月至12月库存")) {
            assertNull(BusinessMetricChecks.singleMonth(question,now),question);
        }
        assertEquals(java.time.YearMonth.of(2026,11),BusinessMetricChecks.singleMonth(
                "统计年月2026年11月，实际发生日期为2026-12-15",now));
        assertEquals(java.time.YearMonth.of(2026,11),BusinessMetricChecks.singleMonth(
                "2026年12月15日发货，归属月2026-11",now));
    }

    @Test void aMonthlyQuestionCannotUseAnAnnualValueForADualUseFilter() {
        var checks = new BusinessMetricChecks();
        String description = "按月用 yyyy-MM，按年用 yyyy。";
        Map<String,Object> schema = Map.of("properties",Map.of("date",Map.of("type","string","description",description)));
        assertEquals("SCOPE_MISMATCH",checks.checkPeriod("a",schema,Map.of("date","2026"),"上月库存",now,json).error());
        assertNull(checks.checkPeriod("a",schema,Map.of("date","2026-12"),"上月库存",now,json).error());
        assertNull(checks.checkPeriod("a",schema,Map.of("date","2026"),"2026年库存",now,json));
    }

    @Test void serializedPeriodReceiptsMustCarryACompleteSuccessfulNonemptyResult() {
        assertTrue(BusinessMetricChecks.hasValues(Map.of("data","{\"success\":true,\"code\":\"200\",\"count\":null,\"data\":{\"balance\":0}}")));
        for (String body : List.of("{\"success\":false,\"data\":{\"balance\":42}}","{\"success\":true,\"data\":null}",
                "{\"success\":true,\"data\":[]}","{\"success\":true,\"data\":{}}","{\"success\":true,\"data\":{\"balance\":null}}",
                "{\"success\":true,\"data\":{\"balance\":0},\"hasMore\":true}",
                "{\"success\":true,\"data\":{\"balance\":0},\"data\":null}","{\"summary\":\"preview\"}",
                "{\"success\":true,\"data\":", "null","[]","")) {
            assertFalse(BusinessMetricChecks.hasValues(Map.of("data",body)),body);
        }
    }

    @Test void verifiedCalendarInputDoesNotRequireAnOutputBinding() {
        for (String key : List.of("date","checkDate","month","dateMonth","yearMonth")) {
            var checks = new BusinessMetricChecks();
            var card = Map.of("argHints",List.of(Map.of("name",key,"description","查询年月 yyyy-MM，不填时取最新数据月。")));
            checks.remember("balances","system",Map.of("revision","r1","riskLevel","READ","semanticCard",card));
            assertTrue(checks.select("上个月库存多少","balances").isEmpty());
            Map<String,Object> schema = Map.of("properties",Map.of(key,Map.of("type","string")));
            assertEquals("SCOPE_MISMATCH",checks.checkPeriod("balances",schema,Map.of(key,"2026-11"),
                    "上个月库存多少",now,json).error());
            var correct = checks.checkPeriod("balances",schema,Map.of(key,"2026-12"),"上个月库存多少",now,json);
            assertNull(correct.error());
            assertEquals(now.minusMonths(1),correct.expected());
            assertEquals("MISSING_ARGUMENT",checks.checkPeriod("balances",schema,Map.of(),"上个月库存多少",now,json).error());
            assertNull(checks.checkPeriod("balances",schema,Map.of(key,"2025-12"),"上个月库存同比多少",now,json));
        }
    }

    @Test void recognizesYearAndMonthOrCompactValuesWithoutTouchingOtherFilters() {
        var checks = new BusinessMetricChecks();
        Map<String,Object> split = Map.of("properties",Map.of("year",Map.of("type","integer"),"month",Map.of("type","integer")));
        assertNull(checks.checkPeriod("x",split,Map.of("year",2026,"month",12),"上一个月库存",now,json).error());
        assertEquals("SCOPE_MISMATCH",checks.checkPeriod("x",split,Map.of("year",2027,"month",12),"上月库存",now,json).error());
        Map<String,Object> compact = Map.of("properties",Map.of("period",Map.of("type","integer","format","yyyyMM")));
        assertNull(checks.checkPeriod("x",compact,Map.of("period",202612),"上月库存",now,json).error());
        assertEquals("SCOPE_MISMATCH",checks.checkPeriod("x",compact,Map.of("period",202611),"上月库存",now,json).error());
        Map<String,Object> annual = Map.of("properties",Map.of("year",Map.of("type","string")));
        assertNull(checks.checkPeriod("x",annual,Map.of("year","2025"),"上月库存",now,json));
        Map<String,Object> other = Map.of("properties",Map.of("productId",Map.of("type","string","description","yyyyMM 后接序号")));
        assertNull(checks.checkPeriod("x",other,Map.of("productId","202611"),"上月库存",now,json));
        var monthly = Map.of("type","string","format","yyyy-MM");
        Map<String,Object> range = Map.of("properties",Map.of("start",monthly,"end",monthly));
        assertNull(checks.checkPeriod("x",range,Map.of("start","2026-11","end","2026-12"),"上月库存",now,json));
        assertNull(BusinessMetricChecks.singleMonth("查询编号202611对应商品",now));
        assertEquals(now.minusMonths(1),BusinessMetricChecks.singleMonth("查询编号202611商品上月库存",now));
        assertNull(BusinessMetricChecks.singleMonth("2026年11月和12月库存",now));
        assertNull(BusinessMetricChecks.singleMonth("上上个月库存",now));
    }

    @Test void resolvesRelativeMonthInContextAndAvoidsGuessingAtABoundary() {
        var boundary = java.time.Instant.parse("2026-12-31T17:00:00Z");
        var local = BusinessMetricChecks.currentMonth(Map.of("timezone","Asia/Shanghai"),boundary);
        assertEquals(java.time.YearMonth.of(2027,1),local);
        assertEquals(java.time.YearMonth.of(2026,12),BusinessMetricChecks.singleMonth("上个月的销售额",local));
        assertEquals(java.time.YearMonth.of(2026,12),BusinessMetricChecks.singleMonth("上个月到货率是多少",local));
        assertNull(BusinessMetricChecks.singleMonth("上个月至本月到货率",local));
        assertNull(BusinessMetricChecks.singleMonth("2026年11月到12月到货率",local));
        assertNull(BusinessMetricChecks.currentMonth(Map.of(),boundary));
        assertNull(BusinessMetricChecks.currentMonth(Map.of("timezone","Invalid/NotAZone"),boundary));
        assertEquals(java.time.YearMonth.of(2026,11),BusinessMetricChecks.singleMonth("2026年11月销售额",null));
        assertNull(BusinessMetricChecks.singleMonth("2026年9月和2026年10月销售额",local));
        assertNull(BusinessMetricChecks.singleMonth("今年9月和10月份的销售额趋势",local));
    }

    @Test void onlyExplicitDenialsCountAsDenied() {
        assertEquals("DENIED",BusinessMetricChecks.outcome(false,false,"MCP_TOOL_ACL_DENIED",Map.of()));
        assertEquals("SOURCE_CHANGED",BusinessMetricChecks.outcome(false,false,"MCP_TOOL_NOT_VISIBLE",Map.of()));
        assertEquals("FAILED",BusinessMetricChecks.outcome(false,false,"UNKNOWN",Map.of()));
        assertEquals("INCOMPLETE",BusinessMetricChecks.outcome(true,false,null,null));
        assertEquals("EMPTY",BusinessMetricChecks.outcome(true,false,null,Map.of("data",List.of())));
        assertEquals("EMPTY",BusinessMetricChecks.outcome(true,false,null,Map.of("items",List.of(),"total",0)));
        assertEquals("SUCCESS",BusinessMetricChecks.outcome(true,false,null,Map.of("data",0)));
        assertEquals("INCOMPLETE",BusinessMetricChecks.outcome(true,false,null,Map.of("items",List.of(),"hasNext",true)));
        assertEquals("PENDING",BusinessMetricChecks.outcome(true,true,null,Map.of()));
        assertNotEquals("EMPTY",BusinessMetricChecks.outcome(true,false,null,Map.of("data",List.of(),"other",123)));
    }
}
