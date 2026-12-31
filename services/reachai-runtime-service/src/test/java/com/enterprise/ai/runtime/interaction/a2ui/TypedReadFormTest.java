package com.enterprise.ai.runtime.interaction.a2ui;

import com.enterprise.ai.runtime.execution.interaction.ReadArguments;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class TypedReadFormTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private AgentSurface.Input form(String text, Object source, String contract) throws Exception {
        var spec = mapper.readTree(text);
        var schema = mapper.readValue(contract,Map.class);
        var input = AgentSurface.ask("card",spec,mapper.valueToTree(source),schema,true);
        ReadArguments.bind(input.binding(),spec,schema,"CAPABILITY");
        return input;
    }

    private Map<String,Object> submit(AgentSurface.Input input, Map<String,Object> values) {
        return ReadArguments.resolve(input.binding(),values,"CAPABILITY");
    }

    private JsonNode hints(AgentSurface.Input input) {
        return mapper.valueToTree(input.request()).at("/extension/typedInput/fields");
    }

    @Test void contractDeterminesWidgetAndStrictRangeEvenWhenModelSuppliesAMisleadingLabel() throws Exception {
        var input = form("""
             {"title":"核对日期","fields":[{"key":"q.startDate","label":"季度"},
             {"key":"q.endDate","label":"结束"},{"key":"days","label":"年月"},{"key":"asOf","label":"日期"}]}
             """,null,"""
             {"properties":{"q":{"type":"object","properties":{
                "startDate":{"type":"string","description":"查询开始 yyyy-MM","formatMinimum":"2022-02"},
                "endDate":{"type":"string","format":"year-month"}}},
                "days":{"type":"integer"},"asOf":{"type":"string","format":"date"}}}
             """);
        assertEquals("month",hints(input).at("/0/kind").asText());
        assertEquals("slot1",hints(input).at("/0/rangeEndKey").asText());
        assertEquals("date",hints(input).at("/2/kind").asText());
        var answer = Map.<String,Object>of("slot0","2022-02","slot1","2025-03","days","2","asOf","2024-02-29");
        assertEquals(Map.of("q",Map.of("startDate","2022-02","endDate","2025-03"),"days",2L,"asOf","2024-02-29"),
                submit(input,answer));
        for (String invalid : List.of("2022-01","2022-13","2022-03-01","2025-04","0000-01","2022-2")) {
            var copy = new java.util.LinkedHashMap<>(answer);
            copy.put("slot0",invalid);
            assertThrows(IllegalArgumentException.class, () -> submit(input,copy),invalid);
        }
        var copy = new java.util.LinkedHashMap<>(answer);
        copy.put("asOf","2025-02-29");
        assertThrows(IllegalArgumentException.class, () -> submit(input,copy));
    }

    @Test void calendarConversionsAreBoundByTheSchemaAndDoNotChangeLegacyFields() throws Exception {
        String spec = """
              {"title":"统计期间","fields":[{"key":"period","label":"日期"},{"key":"year","label":"年"},
               {"key":"at","label":"季度"},{"key":"trade","label":"月份"}]}
              """;
        String schema = """
              {"properties":{"period":{"type":"string","description":"年份 yyyy 或年月 yyyy-MM"},
                "year":{"type":"integer","minimum":2010},"at":{"type":"string","format":"quarter"},
                "trade":{"type":"string","description":"yyyyMM"}}}
              """;
        var input = form(spec,null,schema);
        assertEquals("yearOrMonth",hints(input).at("/0/kind").asText());
        assertEquals("year",hints(input).at("/1/kind").asText());
        assertEquals("quarter",hints(input).at("/2/kind").asText());
        for (String period : List.of("2026","2026-03")) {
            assertEquals(Map.of("period",period,"year",2024L,"at","2025-Q3","trade","202604"),
                    submit(input,Map.of("period",period,"year","2024","at","2025-Q3","trade","2026-04")));
        }
        assertThrows(IllegalArgumentException.class, () -> submit(input,
                Map.of("period","2026-01","year","2024","at","2026-Q5","trade","2026-04")));
        var legacy = AgentSurface.ask("old",mapper.readTree(spec),null,mapper.readValue(schema,Map.class),false);
        assertTrue(hints(legacy).isMissingNode());
    }

    @Test void enumRefsAndDependentSlotsAreServerOwned() throws Exception {
        var input = form("""
              {"title":"统计","fields":[{"key":"filter","label":"类型","options":["自创"]},
              {"key":"scope","label":"范围"},{"key":"extra","label":"附注"}]}
              """,null,"""
              {"properties":{"filter":{"type":"integer","enum":[10,20],"enumNames":["首项","次项"]},
              "scope":{"type":"string","x-reachai-visibleWhen":{"key":"filter","value":10}},
              "extra":{"type":"string","x-reachai-required":false}}}
              """);
        String a = hints(input).at("/0/options/0/value").textValue();
        String b = hints(input).at("/0/options/1/value").textValue();
        assertFalse(input.request().toString().contains("自创"));
        assertEquals("首项",hints(input).at("/0/options/0/label").textValue());
        assertEquals(a,hints(input).at("/1/visibleWhen/value").textValue());
        assertEquals(Map.of("filter",10,"scope","北"),submit(input,Map.of("filter",a,"scope","北","extra","")));
        assertEquals(Map.of("filter",20),submit(input,Map.of("filter",b,"scope","","extra","")));
        assertThrows(IllegalArgumentException.class,() -> submit(input,Map.of("filter",b,"scope","北","extra","")));
        assertThrows(IllegalArgumentException.class,() -> submit(input,Map.of("filter","20","scope","","extra","")));
        assertThrows(IllegalArgumentException.class,() -> submit(input,Map.of("filter",a,"scope","","extra","")));
    }

    @Test void literalChoicesComeFromTheContractAndNeverFromALabel() throws Exception {
        var spec = mapper.readTree("""
              {"title":"统计周期","fields":[{"key":"unit","label":"按年或按月"}]}
              """);
        for (var definition : List.of(Map.of("type","string","description","日期类型 月:MONTH;年:YEAR"),
                Map.of("type","string","enum",List.of("MONTH","YEAR")), Map.of("type","boolean"))) {
            assertTrue(AgentSurface.hasDeclaredChoice(spec,Map.of("properties",Map.of("unit",definition))));
        }
        assertFalse(AgentSurface.hasDeclaredChoice(spec,Map.of("properties",Map.of("unit",Map.of("type","string")))));
    }

    @Test void contiguousMonthSelectorAndCalendarBecomeAnOrderedBoundedPair() throws Exception {
        var spec = """
              {"title":"查询起止期间","itemsPath":"/days","labelPath":"","valuePath":"","valueKey":"startMonth",
               "fields":[{"key":"endMonth","label":"结束月份"}]}
              """;
        var contract = """
              {"required":["startMonth","endMonth"],"properties":{"startMonth":{"type":"string","format":"month"},
               "endMonth":{"type":"string","format":"month"}}}
              """;
        var source = Map.of("days",List.of("2026-11","2026-10","2026-09"));
        var input = form(spec,source,contract);
        assertEquals("2026-09",hints(input).at("/0/min").asText());
        assertEquals("2026-11",hints(input).at("/0/max").asText());
        assertEquals("endMonth",hints(input).at("/0/rangeEndKey").asText());
        var valid = Map.<String,Object>of("startMonth","2026-10","endMonth","2026-11");
        assertEquals(valid, submit(input,valid));
        assertThrows(IllegalArgumentException.class, () -> submit(input,Map.of("startMonth","2026-08","endMonth","2026-11")));
        assertThrows(IllegalArgumentException.class, () -> submit(input,Map.of("startMonth","2026-11","endMonth","2026-10")));
        var gaps = form(spec, Map.of("days",List.of("2026-11","2026-09")),contract);
        assertTrue(gaps.binding().containsKey("choices"));
        assertThrows(IllegalArgumentException.class, () -> submit(gaps, valid));
    }

    @Test void oneScalarCanFillBothBoundsWithAnImmutableListFilter() throws Exception {
        var months = java.util.stream.IntStream.range(0,59)
                .mapToObj(i -> java.time.YearMonth.of(2021,1).plusMonths(i).toString()).toList();
        var spec = """
              {"title":"选择期间","valueKey":"from","bindings":[{"key":"to","path":""}],
               "arguments":{"sites":["all"]}}
              """;
        var contract = """
              {"required":["from","to","sites"],"properties":{"from":{"type":"string","format":"month"},
               "to":{"type":"string","format":"month"},"sites":{"type":"array","items":{"type":"string"}}}}
              """;
        var source = Map.of("rows",months);
        var input = form(spec,source,contract);
        assertEquals(59,hints(input).at("/0/options").size());
        assertTrue(input.request().toString().contains("候选项（59 项，单选）"));
        var ref = hints(input).at("/0/options/58/value").textValue();
        assertEquals(Map.of("from","2025-11","to","2025-11","sites",List.of("all")),submit(input,Map.of("from",ref)));
        assertThrows(IllegalArgumentException.class, () -> form(spec,Map.of("rows",months,"other",months),contract));
        assertThrows(IllegalArgumentException.class, () -> form(spec.replace("\"title\":","\"itemsPath\":\"/other\",\"title\":"),source,contract));
    }

    @Test void latestAuthorizedRowMayFillMultipleScalarsButNeverExposeIdentifiers() throws Exception {
        String spec = """
              {"title":"选择设备","itemsPath":"/rows","valueKey":"query.id","valuePath":"/id",
               "labelPath":"/name","groupPath":"/dept","bindings":[{"key":"query.office","path":"/office"}]}
              """;
        String contract = """
              {"properties":{"query":{"type":"object","required":["id","office"],"properties":{
                 "id":{"type":"string"},"office":{"type":"integer"}}}}}
              """;
        var rows = Map.of("rows",List.of(Map.of("name","空间站","office",5,"id","secret-a","dept","甲"),
                Map.of("name","空间站","office",6,"id","secret-b","dept","乙")));
        var input = form(spec,rows,contract);
        assertFalse(input.request().toString().contains("secret-"));
        assertEquals("乙",hints(input).at("/0/options/1/group").textValue());
        String id = hints(input).at("/0/options/1/value").textValue();
        assertEquals(Map.of("query",Map.of("id","secret-b","office",6)),submit(input,Map.of("slot0",id)));
        assertThrows(IllegalArgumentException.class, () -> submit(input,Map.of("slot0",id,"office",5)));
        assertThrows(IllegalArgumentException.class, () -> submit(input,Map.of("slot0","secret-b")));
        for (String unsafe : List.of("/token","/other","/name","/parent/0/code","/office~1type"))
            assertThrows(IllegalArgumentException.class, () -> form(spec.replace("/office",unsafe),rows,contract));
        assertThrows(IllegalArgumentException.class, () -> form(spec.replace("query.office","query.somewhere"),rows,contract));
    }

    @Test void multiSelectTreeChecksItemTypesCountsAndDuplicateRefs() throws Exception {
        var input = form("""
             {"title":"选择场地","valueKey":"sites","childrenPath":"/children","labelPath":"/name","valuePath":"/id"}
             """,List.of(Map.of("name","甲","children",List.of(Map.of("name","东","id",1),Map.of("name","西","id",2))),
             Map.of("name","乙","children",List.of(Map.of("name","东","id",3)))),"""
             {"properties":{"sites":{"type":"array","minItems":2,"maxItems":2,"items":{"type":"integer"}}}}
             """);
        var ui = hints(input);
        assertEquals("multiSelect",ui.at("/0/kind").textValue());
        assertEquals("乙",ui.at("/0/options/2/group").textValue());
        String first = ui.at("/0/options/0/value").textValue();
        String second = ui.at("/0/options/1/value").textValue();
        String last = ui.at("/0/options/2/value").textValue();
        String ok = mapper.writeValueAsString(List.of(last,first));
        assertEquals(Map.of("sites",List.of(3,1)),submit(input,Map.of("sites",ok)));
        for (var wrong : List.of(List.of(first),List.of(last,last),List.of(first,second,last),List.of(3,1),List.of("bad",last)))
            assertThrows(IllegalArgumentException.class, () -> submit(input,Map.of("sites",mapper.writeValueAsString(wrong))));
        assertThrows(IllegalArgumentException.class, () -> submit(input,Map.of("sites",ok + " []")));
    }

    @Test void onlyNegotiatedClientsGetScalarOrExpandedListsAndNoPartialResults() throws Exception {
        var typed = new AgentUiTurn(null,null,null,null,null,true);
        var basic = new AgentUiTurn(null,null,null, null, null, false);
        var periods = IntStream.range(0,35).mapToObj(i -> java.time.YearMonth.of(2020,1).plusMonths(i).toString()).toList();
        var source = Map.of("months",periods);
        for (var turn : List.of(typed,basic)) turn.received(mapper,source);
        assertTrue(basic.projections().isEmpty());
        assertEquals(List.of(Map.of("itemsPath","/months","rows",35,"rowPaths",List.of(""))),typed.projections());
        var query = """
                {"title":"选择期间","itemsPath":"/months","labelPath":"","valuePath":"","valueKey":"month"}
                """;
        var schema = """
                {"properties":{"month":{"type":"string"}}}
                """;
        var input = form(query,source,schema);
        assertEquals(35,hints(input).at("/0/options").size());
        String ref = hints(input).at("/0/options/32/value").textValue();
        assertEquals(Map.of("month",periods.get(32)),submit(input,Map.of("month",ref)));
        var full = IntStream.range(0,100).mapToObj(i -> Map.of("name","时期"+i)).toList();
        typed.received(mapper,full);
        basic.received(mapper,full);
        assertTrue(basic.projections().isEmpty());
        assertEquals(100,typed.projections().get(0).get("rows"));
        var big = IntStream.range(0,101).mapToObj(i -> "选项"+i).toList();
        assertThrows(IllegalArgumentException.class, () -> form(query,Map.of("months",big),schema));
        typed.received(mapper,Map.of("data",List.of(Map.of("name","X","children",List.of(Map.of("name","Y"))))));
        assertEquals(List.of("/children"),typed.projections().get(0).get("childrenPaths"));
    }

    @Test void knownArraysAreImmutableAndValidatedWithoutOpeningArbitraryAdditionalSlots() throws Exception {
        String spec = """
            {"title":"期间","fields":[{"key":"q.period","label":"年月"}],"arguments":{"q":{"sites":["N","S"]}}}
            """;
        String schema = """
            {"properties":{"q":{"type":"object","required":["period","sites"],"properties":{
              "period":{"type":"string","description":"年-月/年"},
              "sites":{"type":"array","minItems":1,"maxItems":2,"uniqueItems":true,
                       "items":{"type":"string","enum":["N","S","E"]}}}}}}
            """;
        var input = form(spec,null,schema);
        assertEquals("yearOrMonth",hints(input).at("/0/kind").textValue());
        assertEquals(Map.of("q", Map.of("period","2026","sites",List.of("N","S"))),
                submit(input,Map.of("slot0","2026")));
        assertThrows(IllegalArgumentException.class,() -> submit(input,Map.of("slot0","2026","sites","E")));
        for (String bad : List.of("[]","[true]","[\"X\"]","[1]","[{}]","[\"N\",\"N\"]","[\"S\",\"E\",\"N\"]"))
            assertThrows(IllegalArgumentException.class, () -> form(spec.replace("[\"N\",\"S\"]",bad),null,schema));
        assertThrows(IllegalArgumentException.class, () -> form(spec.replace("q.period","q.sites"),null,schema));
        assertThrows(IllegalArgumentException.class, () -> form(spec,null,schema.replace("\"items\"","\"unknown\"")));
        assertThrows(IllegalArgumentException.class, () -> form(spec,null,schema.replace("\"minItems\":1","\"writeOnly\":true")));
        var parsed = mapper.readTree(spec);
        var legacy = AgentSurface.ask("old",parsed,null, java.util.Map.of(), false);
        assertThrows(IllegalArgumentException.class, () -> ReadArguments.bind(legacy.binding(),parsed,
                mapper.readValue(schema, Map.class),"CAPABILITY"));
    }

    @Test void descriptionOptionsRequireCompleteMappingsAndDoNotAcceptCodesFromClient() throws Exception {
        String spec = """
            {"title":"分组","fields":[{"key":"unit","label":"周期"}]}
            """;
        String schema = """
            {"properties":{"unit":{"type":"string","description":"%s"}}}
            """;
        for (String description : List.of("枚举常量可选值为 MONTH（月）、YEAR（年）","日期类型 月:MONTH;年:YEAR")) {
            var input = form(spec,null,schema.formatted(description));
            assertEquals("select",hints(input).at("/0/kind").textValue());
            assertEquals("月",hints(input).at("/0/options/0/label").textValue());
            var ref = hints(input).at("/0/options/0/value").textValue();
            assertEquals(Map.of("unit","MONTH"),submit(input,Map.of("unit",ref)));
            assertThrows(IllegalArgumentException.class,() -> submit(input,Map.of("unit","MONTH")));
        }
        for (String malformed : List.of("枚举常量可选值为 B（乙）、C（丙）、","可选 月:MONTH;年:YEAR 等等",
                "枚举常量可选值为 A（甲）、A（乙）","枚举常量可选值为 A（甲）、B（乙）、C（丙"))
            assertTrue(hints(form(spec,null,schema.formatted(malformed))).isMissingNode());
    }

    @Test void integerDescriptionChoicesUseVerifiedLabelsAndOpaqueHandlesAlongsideAMonth() throws Exception {
        String spec = """
              {"title":"查询","fields":[{"key":"month","label":"归属月"},{"key":"kind","label":"类别"}]}
              """;
        String schema = """
              {"required":["kind","month"],"properties":{"kind":{"type":"integer","description":"%s"},
                "month":{"type":"string","format":"year-month"}}}
              """;
        for (String text : List.of("类别(1 自营 2 代理 50联营 51 直营 52分销 53 其他)",
                "必填 业务类型（1 自营 2代理）", "业务类别:1自营/2代理",
                "1-自营，2-代理", "自营：1，代理：2", "1-自营 2-代理")) {
            var contract = schema.formatted(text);
            assertTrue(AgentSurface.hasDeclaredChoice(mapper.readTree(spec), mapper.readValue(contract,Map.class)));
            var input = form(spec,null,contract);
            assertEquals("month",hints(input).at("/0/kind").textValue());
            var choice = hints(input).get(1);
            assertEquals("select",choice.get("kind").asText());
            assertEquals(text.contains("50") ? 6 : 2,choice.path("options").size());
            assertEquals("自营",choice.at("/options/0/label").textValue());
            var ref = choice.at("/options/0/value").textValue();
            assertEquals(Map.of("kind",1,"month","2026-12"), submit(input, Map.of("kind",ref,"month","2026-12")));
            for (String fake : List.of("1","自营","2"))
                assertThrows(IllegalArgumentException.class, () -> submit(input,Map.of("kind",fake,"month","2026-12")));
        }
    }

    @Test void partialAndConflictingNumericDescriptionsStayIntegerInputs() throws Exception {
        String spec = """
              {"title":"查询","fields":[{"key":"n","label":"类型(1 自营 2代理)"}]}
              """;
        String schema = """
              {"properties":{"n":{"type":"integer","minimum":0,"maximum":20,"description":"%s"}}}
              """;
        for (String bad : List.of("季度(1-4)", "数量", "1年 2个月", "类型(01甲 2乙)", "类型(1甲 2乙）",
                "类型(1甲 1乙)", "类型(1甲 2甲)", "类型(1甲 2乙)，默认甲", "类型(1甲 2乙，)",
                "类型(1甲 2)", "类型(1甲 21乙)", "类型(1甲 2147483648乙)", "类型(1甲 2乙 3丙)未完")) {
            var input = form(spec,null,schema.formatted(bad));
            assertTrue(hints(input).isMissingNode(),bad);
            assertEquals(Map.of("n",1L),submit(input,Map.of("n","1")));
            assertThrows(IllegalArgumentException.class,() -> submit(input,Map.of("n","自营")));
        }
    }

    @Test void hiddenFieldsAndUnadvertisedPointersNeverBypassBindings() throws Exception {
        var spec = """
            {"title":"选一个","valueKey":"site","labelPath":"/name","valuePath":"/id"}
            """;
        var rows = List.of(Map.of("name","甲","id",1,"nested",Map.of("id",8)),
                Map.of("name","乙","id",2,"nested",Map.of("id",11)));
        var schema = """
            {"properties":{"site":{"type":"integer"}}}
            """;
        assertThrows(IllegalArgumentException.class,() -> form(spec.replace("/id","/nested/id"),rows,schema));
        assertThrows(IllegalArgumentException.class,() -> form(spec.replace("/id","/id~1hidden"),rows,schema));
        var basic = form(spec,rows,schema);
        assertTrue(hints(basic).isMissingNode());
        var ref = mapper.valueToTree(basic.request()).findValue("choiceRef").textValue();
        assertEquals(Map.of("site",1),submit(basic,Map.of("choiceRef",ref)));
        String linked = """
             {"title":"明细","fields":[{"key":"notes","label":"补充"},{"key":"enabled","label":"展示"}]}
             """;
        String conditional = """
             {"properties":{"notes":{"type":"string","x-reachai-visibleWhen":{"key":"enabled","value":true}},
                "enabled":{"type":"boolean"}}}
             """;
        var working = form(linked,null,conditional);
        assertEquals(Map.of("enabled",false),submit(working,Map.of("notes","","enabled","false")));
        assertThrows(IllegalArgumentException.class, () -> form(linked,null,
                conditional.replace("\"type\":\"boolean\"","\"type\":\"boolean\",\"x-reachai-visibleWhen\":{\"key\":\"notes\",\"value\":true}")));
        assertThrows(IllegalArgumentException.class,() -> form(linked,null,
                conditional.replace("\"properties\"","\"required\":[\"notes\"],\"properties\"")));
    }

    @Test void forgedExtraTargetsFilesAndSensitiveFieldsAreBlocked() {
        for (String field : List.of("fileUrl","attachmentId","upload","secret","client","bad","missing","a.__proto__")) {
            assertThrows(IllegalArgumentException.class,() -> form("""
             {"title":"查询","fields":[{"key":"%s","label":"表单"}]}
             """.formatted(field),null,"""
             {"properties":{"fileUrl":{"type":"string"},"attachmentId":{"type":"integer"},"upload":{"type":"string","format":"binary"},
             "secret":{"type":"string"},"client":{"type":"string","x-sensitive":true},"bad":{"type":"object"}}}
             """));
        }
    }
}
