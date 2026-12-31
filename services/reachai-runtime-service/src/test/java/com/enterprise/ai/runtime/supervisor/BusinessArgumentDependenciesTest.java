package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.CallResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BusinessArgumentDependenciesTest {
    private static final String QUESTION = "合同编号 7426，生效前第 3 个月的支出？不知道对应的月份。";
    private static final String SCOPE = "scope";
    private static final Map<String,Object> SCHEMA = Map.of("type","object", "properties", Map.of(
            "contractId", Map.of("type","integer","description","合同编号"),
            "month", Map.of("type","string"), "year", Map.of("type","integer"),
            "quarter", Map.of("type","integer"), "siteCode", Map.of("type","string","description","站点编码")));
    private final BusinessIdentifierGuard identifiers = new BusinessIdentifierGuard();
    private final BusinessArgumentDependencies source = new BusinessArgumentDependencies(identifiers);
    private final RuntimeAssistantCapabilityClient client = mock(RuntimeAssistantCapabilityClient.class);
    private final SupervisorProjectCapabilityToolbox.Host host = mock(SupervisorProjectCapabilityToolbox.Host.class);

    @Test void serializedScalarResultsRequireAnUnambiguousCompleteSuccessEnvelope() {
        String q = "最新两个月各有多少台？";
        for (String raw : List.of("{\"success\":false,\"data\":[\"2024-11\"]}",
                "{\"success\":true,\"data\":[\"2024-11\"],\"hasMore\":true}",
                "{\"success\":true,\"data\":[\"2024-11\"],\"code\":409}",
                "{\"success\":true,\"data\":[\"2024-11\"]} {}",
                "{\"success\":true,\"data\":{},\"data\":[\"2024-11\"]}",
                "{\"success\":true,\"data\":{\"items\":[\"2024-11\"],\"total\":3}}")) {
            source.observe(q,SCOPE,SCHEMA,Map.of(),Map.of("data",raw));
            assertTrue(source.missing(q,SCOPE,SCHEMA,Map.of("month","2024-11")));
        }
        source.observe(q,SCOPE,SCHEMA,Map.of(),Map.of("data",
                "{\"success\":true,\"code\":200,\"data\":[\"2024-11\",\"2024-10\"]}"));
        assertFalse(source.missing(q,SCOPE,SCHEMA,Map.of("month","2024-11")));
        assertFalse(source.missing(q,SCOPE,SCHEMA,Map.of("month","2024-10")));
    }

    @Test void omittedDefaultIsNotAValidRelativePeriodButVerifiedResolutionIsAllowed() {
        var contract = Map.<String,Object>of("properties",Map.of("dateStr",Map.of("description","统计年月，留空时默认取最近的数据")));
        assertTrue(BusinessArgumentDependencies.implicitPeriod(QUESTION,contract,Map.of()));
        assertTrue(BusinessArgumentDependencies.implicitPeriod(QUESTION,contract,Map.of("dateStr"," ")));
        assertFalse(BusinessArgumentDependencies.implicitPeriod(QUESTION,contract,Map.of("dateStr","2025-06")));
        assertFalse(BusinessArgumentDependencies.implicitPeriod(QUESTION,SCHEMA,Map.of()));
        assertFalse(BusinessArgumentDependencies.implicitPeriod("最新有记录的月份",contract,Map.of()));
    }

    @Test void optionalCalendarFilterCannotBeSkippedForRelativeMonth() {
        var calls = calls();
        var schema = Map.<String,Object>of("properties",Map.of("contractId",Map.of("type","integer","description","合同编号"),
                "billingMonthStr",Map.of("type","string","description","结算月份，年月格式")));
        calls.remember("invoice",Map.of("riskLevel","READ","sourceKind","CAPABILITY","sourceRef","invoice",
                "revision","r1","inputSchema",schema));
        assertTrue(invoke(calls,"invoice",Map.of("contractId",7426)).contains(BusinessArgumentDependencies.CODE));
        verifyNoInteractions(client);
        assertFalse(BusinessArgumentDependencies.implicitPeriod("合同编号7426的全部账单",schema,Map.of()));
        assertFalse(BusinessArgumentDependencies.implicitPeriod(QUESTION,Map.of("properties",
                Map.of("dueDate",Map.of("description","到期年月日 yyyy-MM-dd"))), Map.of()));
        when(client.call(any())).thenReturn(read("lookup",Map.of("effectiveDate","2026-02-18")),
                read("invoice",Map.of()));
        invoke(calls,"lookup",Map.of("contractId",7426));
        assertFalse(invoke(calls,"invoice",Map.of("contractId",7426,"billingMonthStr","2025-11"))
                .contains(BusinessArgumentDependencies.CODE));
        verify(client,times(2)).call(any());
    }

    @Test void explicitPrecedingMonthCanCrossAYearButCannotSkipAMonth() {
        String q = "最新月份和前一个月各有几次";
        source.observe(q,SCOPE,SCHEMA,Map.of(),Map.of("data","2026-01"));
        assertFalse(source.missing(q,SCOPE,SCHEMA,Map.of("month","2025-12")));
        assertTrue(source.missing(q,SCOPE,SCHEMA,Map.of("month","2025-11")));
    }

    @Test void unrelatedRowsAndOtherSystemsCannotEstablishAPeriod() {
        identifiers.remember(SCOPE, SCHEMA);
        source.observe(QUESTION, SCOPE, SCHEMA, Map.of(), Map.of("items", List.of(
                Map.of("contractId", 17, "effectiveDate","2025-07-15"),
                Map.of("contractId", 7426, "effectiveDate","2026-02-10"),
                Map.of("contractId", 7426, "description","2023-08"),
                Map.of("month","2022-04"))));
        for (String month : List.of("2025-04", "2025-07","2023-08","2022-04","2025-12")) {
            assertTrue(source.missing(QUESTION,SCOPE,SCHEMA,Map.of("month",month)), month);
        }
        assertFalse(source.missing(QUESTION,SCOPE,SCHEMA,Map.of("year",2025,"month",11)));
        assertFalse(source.missing(QUESTION,SCOPE,SCHEMA,Map.of("month","202511")));
        assertTrue(source.missing(QUESTION,"other",SCHEMA,Map.of("month","202511")));
        assertTrue(new BusinessArgumentDependencies(identifiers).missing(QUESTION,SCOPE,SCHEMA,Map.of("month","202511")));
    }

    @Test void noMonthRequiredForPrerequisiteOrOrdinalAndExplicitPeriodsRemainUsable() {
        assertFalse(source.missing(QUESTION,SCOPE,SCHEMA,Map.of("contractId",7426)));
        assertFalse(source.missing(QUESTION,SCOPE,SCHEMA,Map.of("month",3)));
        assertFalse(source.missing(QUESTION+"基准是2026年1月",SCOPE,SCHEMA,Map.of("month","2025-10")));
        assertFalse(source.missing("查上个月的支出",SCOPE,SCHEMA,Map.of("month","2025-10")));
        assertFalse(source.missing("查看近三个月",SCOPE,SCHEMA,Map.of("month","2025-10")));
        assertFalse(source.missing("",SCOPE,SCHEMA,Map.of("month","2025-10")));
    }

    @Test void handlesLatestMonthAndQuarterWithoutAnObjectIdentifier() {
        String latest = "最新到哪个月？";
        assertTrue(source.missing(latest,SCOPE,SCHEMA,Map.of("month","2025-09")));
        source.observe(latest,SCOPE,SCHEMA,Map.of(),Map.of("data","2025-09"));
        assertFalse(source.missing(latest,SCOPE,SCHEMA,Map.of("year",2025,"month",9)));
        assertTrue(source.missing(latest,SCOPE,SCHEMA,Map.of("month","2025-08")));
        var quarter = Map.<String,Object>of("year",2025,"quarter",4);
        String question = "最近一次发布是哪个季度？";
        assertTrue(source.missing(question,SCOPE,SCHEMA,quarter));
        source.observe(question,SCOPE,SCHEMA,Map.of(),Map.of("data",quarter));
        assertFalse(source.missing(question,SCOPE,SCHEMA,quarter));
        assertTrue(source.missing(question,SCOPE,SCHEMA,Map.of("month","2025-10")));
    }

    @Test void recognizesScalarListAndCalendarArithmeticButNotIncidentalNumbersOrFreeText() {
        String question = "最近一个有记录的月份是哪月？计算环比和同比。";
        source.observe(question,SCOPE,SCHEMA,Map.of(),Map.of("data",List.of("2026-3","202605","备注：2024-01")));
        assertFalse(source.missing(question,SCOPE,SCHEMA,Map.of("month","2026-03")));
        assertFalse(source.missing(question,SCOPE,SCHEMA,Map.of("month","2026-05")));
        assertFalse(source.missing(question,SCOPE,SCHEMA,Map.of("month","2026-02")));
        assertFalse(source.missing(question,SCOPE,SCHEMA,Map.of("month","2025-03")));
        assertTrue(source.missing(question,SCOPE,SCHEMA,Map.of("month","2024-01")));
        assertTrue(source.missing("合同编号202602，月份未知",SCOPE,SCHEMA,Map.of("month","2026-02")));
    }

    @Test void mismatchedReturnedObjectNeverInheritsAnExplicitFilter() {
        identifiers.remember(SCOPE,SCHEMA);
        source.observe(QUESTION,SCOPE,SCHEMA,Map.of("contractId",7426),Map.of("items",List.of(
                Map.of("id",9292,"month","2025-11"),Map.of("contractId",7654,"month","2025-10"))));
        assertTrue(source.missing(QUESTION,SCOPE,SCHEMA,Map.of("month","2025-11")));
        assertTrue(source.missing(QUESTION,SCOPE,SCHEMA,Map.of("month","2025-10")));
    }

    @Test void unknownIdentifierNeedsSameFieldAndCannotBeCopiedFromAnUnrelatedObject() {
        String question = "合同编号 7426 的站点编码不知道，请查到后看明细";
        identifiers.remember(SCOPE, SCHEMA);
        source.observe(question,SCOPE,SCHEMA,Map.of(),Map.of("rows", List.of(
                Map.of("contractId",7426,"siteCode","A1","otherCode","B1"),
                Map.of("contractId",67,"siteCode","C1"))));
        assertFalse(source.missing(question,SCOPE,SCHEMA,Map.of("siteCode","A1")));
        assertTrue(source.missing(question,SCOPE,SCHEMA,Map.of("siteCode","B1")));
        assertTrue(source.missing(question,SCOPE,SCHEMA,Map.of("siteCode","C1")));
        assertFalse(source.missing(question,SCOPE,SCHEMA,Map.of("contractId",7426)));
    }

    private BusinessCapabilityCalls calls() {
        when(host.question()).thenReturn(QUESTION);
        var json = new ObjectMapper();
        var settings = BusinessDiscovery.read(RuntimeAgentConfigSnapshot.builder().configJson("{}").build(),json);
        var calls = new BusinessCapabilityCalls(client,json,"tenant","project","employee",false,host,
                settings,null,new BusinessObjectBindings(),new BusinessReadFilters());
        for (var name : List.of("lookup","details")) {
            calls.remember(name,Map.of("riskLevel","READ","sourceKind","CAPABILITY","sourceRef",name,
                    "revision","r1","inputSchema",SCHEMA));
        }
        return calls;
    }

    private String invoke(BusinessCapabilityCalls calls, String name, Map<String,?> args) {
        return SupervisorPromptSupport.toolOutputText(calls.call(Map.of("name",name,"arguments",args),
                BusinessCapabilityCalls.Invocation.TOOL,false));
    }

    private static CallResult read(String ref, Map<String,Object> output) {
        return new CallResult(true,false,output,null,null,null,null,"READ","CAPABILITY",ref, null, List.of());
    }

    @Test void guessNeverDispatchesAndLaterVerifiedReadUnlocksDerivedPeriod() {
        var calls = calls();
        String error = invoke(calls,"details", Map.of("month","2025-11"));
        assertTrue(error.contains(BusinessArgumentDependencies.CODE),error);
        assertFalse(error.contains("7426") || error.contains("2025-11"));
        verifyNoInteractions(client);
        assertEquals(0,calls.callCount());
        assertTrue(calls.requiresExplicitInput());
        when(client.call(any())).thenReturn(read("lookup",Map.of("effectiveDate","2026-02-18")),read("details",Map.of()));
        invoke(calls,"lookup",Map.of("contractId",7426));
        assertFalse(invoke(calls,"details",Map.of("month","2025-11")).contains(BusinessArgumentDependencies.CODE));
        assertFalse(calls.requiresExplicitInput());
        assertEquals(2,calls.callCount());
        verify(client,times(2)).call(any());
    }

    @Test void failedMismatchedPendingPartialTruncatedAndDefaultedResultsDoNotEstablishSource() {
        var date = Map.<String,Object>of("effectiveDate","2026-02-18");
        for (CallResult result : List.of(
                read("wrong",date), read("lookup",Map.of("effectiveDate","2026-02-18","text","x".repeat(65000))),
                read("lookup",Map.of("effectiveDate","2026-02-18","truncated",true)),
                new CallResult(false,false,date,"FAILED",null,null,null,"READ","CAPABILITY","lookup", null, List.of()),
                new CallResult(true,true,date,null,null,null,null,"READ","CAPABILITY","lookup", null, List.of()),
                new CallResult(true,false,date,null,null,null,null,"READ","CAPABILITY","lookup",null,List.of("filter")))) {
            var calls = calls();
            when(client.call(any())).thenReturn(result);
            invoke(calls,"lookup",Map.of("contractId",7426));
            assertTrue(invoke(calls,"details",Map.of("month","2025-11")).contains(BusinessArgumentDependencies.CODE));
            assertEquals(1,calls.callCount());
        }
    }
}
