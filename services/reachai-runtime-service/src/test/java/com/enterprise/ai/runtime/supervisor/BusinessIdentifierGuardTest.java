package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigSnapshot;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient;
import com.enterprise.ai.runtime.client.control.RuntimeAssistantCapabilityClient.CallResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class BusinessIdentifierGuardTest {
    private static final Map<String,Object> CONTRACT_ID = Map.of("type", "integer", "description", "合同id（必填）");
    private static final Map<String,Object> INPUT = schema(Map.of("contractId", CONTRACT_ID));
    private static final String SCOPE = "owner:example";
    private final BusinessIdentifierGuard guard = new BusinessIdentifierGuard();
    private final ObjectMapper json = new ObjectMapper();
    private final RuntimeAssistantCapabilityClient client = mock(RuntimeAssistantCapabilityClient.class);
    private final SupervisorProjectCapabilityToolbox.Host host = mock(SupervisorProjectCapabilityToolbox.Host.class);

    private static Map<String,Object> schema(Map<String,?> properties) {
        return Map.of("type", "object", "properties", properties);
    }

    @ParameterizedTest
    @ValueSource(strings = {"合同编号 7426，之前第 3 个月", "查合同 ID：7426", "合同编码为“7426”",
            "合同的编号是 ７４２６", "contractId=7426", "contract_id: 7426", "合同编号007426", "合同编号为：#7426"})
    void explicitLabelRejectsUnrelatedNumbersEvenWhenTheyAppearElsewhere(String question) {
        assertTrue(guard.conflicts(question, SCOPE, INPUT, Map.of("contractId", 3)));
        assertFalse(guard.conflicts(question, SCOPE, INPUT, Map.of("contractId", 7426)));
    }

    @Test void namesOrdinalsDatesAndDifferentIdentifiersDoNotConstrainTheTargetField() {
        var schema = schema(Map.of("routeCode", Map.of("type", "string", "description", "线路编码")));
        assertFalse(guard.conflicts("3号线 2025 年第 2 个月", SCOPE, schema, Map.of("routeCode", "03")));
        assertFalse(guard.conflicts("仓库编号 725，查下属合同", SCOPE, INPUT, Map.of("contractId", 34)));
        assertFalse(guard.conflicts("合同编号 7426", SCOPE, schema, Map.of("routeCode", "09")));
        assertFalse(guard.conflicts("", SCOPE, INPUT, Map.of("contractId", 98)));
        assertFalse(guard.conflicts("合同编号 7426", SCOPE, Map.of(), Map.of("contractId", 98)));
        assertFalse(guard.conflicts("Show contract notes and contract identity", SCOPE, INPUT, Map.of("contractId", 98)));
        assertFalse(guard.conflicts("合同编号" + " ".repeat(10_000) + "待确认", SCOPE, INPUT, Map.of("contractId", 98)));
    }

    @Test void identifiersAreMatchedBySubjectAndSupportListsNestedInputsAndCompositeValues() {
        var nested = schema(Map.of("pairs", Map.of("type", "array", "items", schema(Map.of(
                "contractId", CONTRACT_ID, "siteCode", Map.of("type", "string", "title", "站点编码"))))));
        String question = "合同编号 7426、7352 和 8196，站点编码 NW-01_A";
        assertFalse(guard.conflicts(question, SCOPE, nested, Map.of("pairs", List.of(
                Map.of("contractId", 7352, "siteCode", "NW-01_A"), Map.of("contractId", 8196)))));
        assertTrue(guard.conflicts(question, SCOPE, nested, Map.of("pairs", List.of(
                Map.of("contractId", 7426, "siteCode", "7426")))));
        var multiple = schema(Map.of("contractIds", Map.of("type", "array",
                "description", "合同编号列表", "items", Map.of("type", "integer"))));
        assertFalse(guard.conflicts(question, SCOPE, multiple, Map.of("contractIds", List.of(7426, 8196))));
        assertTrue(guard.conflicts(question, SCOPE, multiple, Map.of("contractIds", List.of(7426, 9))));
    }

    @Test void missingDescriptionCanOnlyInheritAnUnambiguousSameFieldLabelInTheSameTurnAndSystem() {
        String question = "合同编号 7426";
        var wrong = Map.<String,Object>of("contractId", "19");
        var missing = schema(Map.of("contractId", Map.of("type", "string")));
        guard.remember(SCOPE, INPUT);
        assertTrue(guard.conflicts(question, SCOPE, missing, wrong));
        assertFalse(guard.conflicts(question, "another", missing, wrong));
        assertFalse(new BusinessIdentifierGuard().conflicts(question, SCOPE, missing, wrong));
        guard.remember(SCOPE, schema(Map.of("contractId", Map.of("description", "协议编号"))));
        assertFalse(guard.conflicts(question, SCOPE, missing, wrong));
        assertTrue(guard.conflicts(question, SCOPE, INPUT, wrong));
        guard.remember(SCOPE, schema(Map.of("id", CONTRACT_ID)));
        assertFalse(guard.conflicts(question, SCOPE, schema(Map.of("id", Map.of("type","integer"))), Map.of("id", 19)));
    }

    private BusinessCapabilityCalls calls() {
        when(host.question()).thenReturn("合同编号 7426，查询第 3 个月");
        var settings = BusinessDiscovery.read(RuntimeAgentConfigSnapshot.builder().configJson("{}").build(), json);
        var calls = new BusinessCapabilityCalls(client, json, "tenant", "example", "employee", false, host,
                settings, null, new BusinessObjectBindings(), new BusinessReadFilters());
        for (String name : List.of("lookup", "details")) {
            var definition = name.equals("lookup")
                    ? Map.of("provides", List.of(Map.of("object", "contract", "identifier", "id", "path", "data.id")))
                    : Map.of("accepts", List.of(Map.of("object", "contract", "identifier", "id", "parameter", "contractId")));
            calls.remember(name, Map.of("riskLevel", "READ", "sourceKind", "CAPABILITY", "sourceRef", name,
                    "revision", "rev1", "inputSchema", name.equals("lookup") ? schema(Map.of()) : INPUT,
                    "semanticCard", definition));
        }
        return calls;
    }

    private static CallResult read(String ref, Map<String,Object> output) {
        return new CallResult(true, false, output, null, null, null, null, "READ", "CAPABILITY", ref, null, List.of());
    }

    private static String invoke(BusinessCapabilityCalls calls, String name, Map<String,?> arguments) {
        return SupervisorPromptSupport.toolOutputText(calls.call(Map.of("name", name, "arguments", arguments),
                BusinessCapabilityCalls.Invocation.TOOL, false));
    }

    @Test void eventDayAndPeriodCannotTradePlacesInNestedObjects() {
        var calls = calls();
        var contract = schema(Map.of("entry",schema(Map.of(
                "date", Map.of("type","string","description","日期"),
                "time", Map.of("type","string","description","巡检时间")))));
        calls.remember("review",Map.of("riskLevel","READ","revision","rev1","inputSchema",contract));
        String request = "报告归入 2028 年 5 月，巡检日是 5 月 9 日。";
        when(host.question()).thenReturn(request);
        var wrong = Map.<String,Object>of("entry",Map.of("date","2028-05-09","time","2028-05"));
        var correct = Map.<String,Object>of("entry",Map.of("date","2028-05","time","2028-05-09"));
        assertTrue(invoke(calls,"review",wrong).contains("PERIOD_DAY_CONFLICT"));
        assertFalse(calls.canPinArguments("review",wrong));
        assertTrue(calls.canPinArguments("review",correct));
        assertFalse(BusinessArgumentDependencies.misplacedDay("报告日期是 5 月 9 日，按巡检月份汇总",contract,wrong));
        assertFalse(BusinessArgumentDependencies.misplacedDay("巡检日期为 2027-05-09",contract,wrong));
        assertTrue(BusinessArgumentDependencies.misplacedDay("巡检时间为 2028-05-09",contract,wrong));
        verifyNoInteractions(client);
    }

    @Test void cannotGuessARequestedChoiceAfterAnInvalidCardButCanCorrectTheForm() {
        var calls = calls();
        calls.requireUserChoice("details");
        assertTrue(invoke(calls, "details", Map.of("contractId", 7426)).contains("CHOICE_REQUIRED"));
        assertTrue(calls.canPinArguments("details",Map.of()));
        verifyNoInteractions(client);
    }

    @Test void hiddenFiltersOnAFormCannotSubstituteAnotherIdentifierBeforeResume() {
        var offers = calls();
        assertFalse(offers.canPinArguments("unseen",Map.of()));
        assertTrue(offers.canPinArguments("details",Map.of("contractId",7426)));
        assertFalse(offers.canPinArguments("details",Map.of("contractId",3)));
        offers.remember("batch",Map.of("riskLevel","READ","revision","rev1","inputSchema",schema(Map.of(
                "contractIds",Map.of("type","array","items",Map.of("type","integer"),"description","合同编号")))));
        assertFalse(offers.canPinArguments("batch",Map.of("contractIds",List.of(7426,3))));
        assertTrue(offers.canPinArguments("batch",Map.of("contractIds",List.of(7426))));
        verifyNoInteractions(client);
    }

    @Test void rejectedGuessNeverDispatchesAndACorrectedValueCanStillRun() {
        var calls = calls();
        var error = invoke(calls, "details", Map.of("contractId", 3));
        assertTrue(error.contains(BusinessIdentifierGuard.CODE), error);
        assertFalse(error.contains("7426"));
        assertTrue(calls.requiresExplicitInput());
        assertTrue(calls.lastCallFailed());
        assertEquals(0, calls.callCount());
        verifyNoInteractions(client);
        when(client.call(any())).thenReturn(read("details", Map.of("amount", 5)));
        invoke(calls, "details", Map.of("contractId", 7426));
        verify(client).call(any());
        assertFalse(calls.lastCallFailed());
        assertFalse(calls.requiresExplicitInput());
    }

    @Test void evenSuccessfulReadsContainingTheSameFieldNeverOverrideAnExplicitNumber() {
        var output = Map.<String,Object>of("contractId", 19);
        for (var result : List.of(read("other", output), read("lookup", Map.of("contractId", 19, "body", "x".repeat(66000))),
                new CallResult(false, false, output, "DENIED", null, null, null, "READ", "CAPABILITY", "lookup", null, List.of()),
                new CallResult(true, true, output, null, null, null, null, "READ", "CAPABILITY", "lookup", null, List.of()),
                new CallResult(true, false, output, null, null, null, null, "READ", "CAPABILITY", "lookup",
                        null, List.of("default")))) {
            var calls = calls();
            when(client.call(any())).thenReturn(result);
            invoke(calls, "lookup", Map.of());
            assertTrue(invoke(calls, "details", Map.of("contractId", 19)).contains(BusinessIdentifierGuard.CODE));
            assertEquals(1, calls.callCount());
        }
        var calls = calls();
        calls.remember("aux", Map.of("riskLevel", "READ", "revision", "v1", "inputSchema",
                schema(Map.of("contractId", Map.of("type", "string")))));
        when(client.call(any())).thenReturn(read("lookup", Map.of("data", List.of(output))));
        invoke(calls, "lookup", Map.of());
        assertTrue(invoke(calls, "aux", Map.of("contractId", "19")).contains(BusinessIdentifierGuard.CODE));
        assertEquals(1, calls.callCount());
    }

    @Test void verifiedObjectBindingsCanMapAnExternalNumberToADifferentInternalIdentifier() {
        var calls = calls();
        when(client.call(any())).thenReturn(read("lookup", Map.of("data", Map.of("id", 19))), read("details", Map.of()));
        invoke(calls, "lookup", Map.of());
        calls.call(Map.of("name", "details", "bindings", Map.of("contractId",
                        Map.of("object", "contract", "identifier", "id", "from", "read-1"))),
                BusinessCapabilityCalls.Invocation.TOOL, false);
        verify(client).call(argThat(request -> request.toolName().equals("details") && request.arguments().get("contractId").equals(19)));
    }
}
