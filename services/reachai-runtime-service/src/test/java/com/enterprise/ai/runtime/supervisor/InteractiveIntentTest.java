package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.interaction.a2ui.AgentUiTurn;
import com.enterprise.ai.runtime.interaction.a2ui.AgentSurface;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InteractiveIntentTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test void comparisonGuidanceUsesMultiValueFiltersOnly() {
        assertFalse(SupervisorUiTools.hasMultipleValues(Map.of("label","a,b","regions", List.of("one"))));
        assertTrue(SupervisorUiTools.hasMultipleValues(Map.of("filter",Map.of("regions",List.of("a","b")))));
        assertTrue(SupervisorUiTools.hasMultipleValues(Map.of("regions", List.of(1,2))));
    }

    @Test void aCalendarDoesNotRequireAPreliminaryBusinessLookup() {
        for (String question : List.of("让我选择月份", "给我点选一个年份", "让我选个季度再查", "起止月份由我来选", "let me choose a month")) {
            var intent = InteractiveIntent.from(question, false);
            assertFalse(intent.choice(), question);
            assertTrue(intent.extraInput(), question);
        }
        var both = InteractiveIntent.from("让我点选一个团队，再选择月份", false);
        assertTrue(both.choice() && both.extraInput());
        assertFalse(both.applicable(List.of(Map.of("rows", 35)), false));
        assertTrue(both.applicable(List.of(Map.of("rows", 35)), true));
        assertFalse(both.applicable(List.of(Map.of("rows", 101)), true));
    }

    @Test void aSingleRootCanOfferMultipleCandidatesOnlyForTypedChoices() {
        var turn = new AgentUiTurn(null, null, null, null, null, true);
        turn.received(json, List.of(Map.of("name", "园区", "branches",
                List.of(Map.of("name", "东区"), Map.of("name", "西区")))));
        var paths = turn.projections();
        assertEquals(1, paths.get(0).get("rows"));
        assertEquals(List.of("/branches"), paths.get(0).get("childrenPaths"));
        var choice = InteractiveIntent.from("让我点选一个区域", false);
        assertTrue(choice.applicable(paths, true));
        assertFalse(choice.applicable(paths, false));
        assertFalse(InteractiveIntent.from("展示柱状图", false).applicable(paths, true));
        assertFalse(choice.applicable(List.of(Map.of("rows", 1)), true));
        for (var invalid : List.of(List.of(), List.of("branches"), List.of("/token"), List.of("/a/0")))
            assertFalse(choice.applicable(List.of(Map.of("rows", 1, "childrenPaths", invalid)), true));
    }

    @Test void groupedCountsCannotBePresentedByRelabellingRawStatusRows() {
        for (String q : List.of("我发起的所有审批按业务类型各几笔？把待审和已通过分两列，最后给总数。不要查待我审批。",
                "按区域统计数量", "Count by team")) {
            assertTrue(InteractiveIntent.from(q, false).groupedCountText(q, false));
            assertFalse(InteractiveIntent.from(q, true).groupedCountText(q, true));
        }
        for (String q : List.of("按区域统计数量，画柱状图", "按区域统计数量，展示卡片", "按状态列明细",
                "不用按部门汇总", "按客户统计数量，让我点选一个")) {
            assertFalse(InteractiveIntent.from(q, false).groupedCountText(q, false));
        }
    }

    @Test void aggregateQuestionsCanBeAnsweredInTextButExplicitInteractionsStillRequireCards() {
        for (var q : List.of("只看在途批次，金额合计多少，换算成万元？", "给出合计。")) {
            var intent = InteractiveIntent.from(q, false);
            assertTrue(intent.total());
            assertFalse(intent.requiresCard(q, false));
            assertTrue(intent.requiresCard(q, true));
        }
        for (var q : List.of("加一行表尾合计", "展示柱状图", "让我点选一个")) {
            assertTrue(InteractiveIntent.from(q, false).requiresCard(q, false));
        }
    }

    @Test void ordinaryItemizedTotalsUseTextWhileExplicitUiRequestsAndContinuationsStayStrict() {
        for (var q : List.of("请假先放一边。改看我发起的待审批报销，各笔单号、金额和审批人是什么？合计多少钱？",
                "列明细和合计，不用表格。", "Show each item and include the total.")) {
            assertTrue(InteractiveIntent.from(q, false).detailTotalText(q, false));
            assertFalse(InteractiveIntent.from(q, true).detailTotalText(q, true));
        }
        for (var q : List.of("用卡片显示逐笔金额和合计", "列明细和表尾合计", "展示明细柱状图并求和",
                "让我点选一个客户，再查明细和合计", "只列明细，无需合计", "查发车时间和余座合计")) {
            assertFalse(InteractiveIntent.from(q, false).detailTotalText(q, false));
        }
    }

    @Test void sourceOrderCardsDoNotMaskAnOrderedAnswerOrDisableForms() {
        for (var q : List.of("按库存从小到大列个表", "其余不变，按人数升序。", "sort by weight descending")) {
            assertTrue(InteractiveIntent.from(q, false).orderedText(q, false));
            assertFalse(InteractiveIntent.from(q, true).orderedText(q, true));
        }
        for (var q : List.of("不要排序", "降序排列让我点选一个", "升序显示柱状图", "看全部记录")) {
            assertFalse(InteractiveIntent.from(q, false).orderedText(q, false));
        }
        var input = InteractiveIntent.from("请让我先填写日期，再按时间升序列车次", false);
        assertTrue(input.extraInput());
    }

    @Test void distinguishSelectionFromFieldsAndRenderingAfterResume() throws Exception {
        String question = "请列出匹配的地点让我点选一个，选完后用折线图显示各月客流并给出总计。";
        var first = InteractiveIntent.from(question, false);
        assertTrue(first.choice());
        assertFalse(first.accepts(false, json.readTree("{}")));
        assertFalse(first.accepts(true, json.readTree("{\"fields\":[]}")));
        assertTrue(first.accepts(true, json.readTree("{\"valueKey\":\"location\"}")));
        var second = InteractiveIntent.from(question, true);
        assertFalse(second.choice());
        assertEquals("line", second.chart());
        assertTrue(second.total());
        assertFalse(second.accepts(false, json.readTree("{\"chart\":\"bar\"}")));
        assertFalse(second.rendered(json.readTree("{\"resultView\":{\"type\":\"line\"}}")));
        assertTrue(InteractiveIntent.from("let me choose a team, then show a bar chart", false).choice());
        assertFalse(InteractiveIntent.from("不用让我选择，不要柱状图，无需合计", false).required());
        assertFalse(InteractiveIntent.from("选择字段查询文件类型", false).required());
        assertFalse(InteractiveIntent.from("No line graph, skip the total", false).required());
        assertFalse(InteractiveIntent.from("请比较两个地点", false).required());
    }

    @Test void aClickCannotBeBlockedByAnOptionalFilter() throws Exception {
        var intent = InteractiveIntent.from("请让我点选一个场地", false);
        var schema = json.readTree("""
                {"properties":{"filters":{"properties":{"region":{"type":"string"},"day":{"type":"string"}},
                "required":["day"]}}}
                """);
        var optional = json.readTree("""
                {"valueKey":"site","fields":[{"key":"filters.region","label":"地区（可留空）"}]}
                """);
        assertFalse(intent.allowsFields(optional, schema, false));
        assertTrue(intent.allowsFields(json.readTree("""
                {"valueKey":"site","fields":[{"key":"filters.day","label":"日期"}]}
                """), schema, false));
        assertTrue(InteractiveIntent.from("点选场地后让我填写地区", false).allowsFields(optional, schema, false));
        assertTrue(InteractiveIntent.from("再按地区过滤", false).allowsFields(optional, schema, false));
    }

    @Test void explicitBooleanChoiceCanOverrideAnApiDefaultWithoutAddingUnrequestedFields() throws Exception {
        var intent = InteractiveIntent.from("是否包含已归档的项目，请先给我点选是或否", false);
        Map<String,Object> schema = Map.of("type", "object", "properties", Map.of(
                "archived", Map.of("type","boolean", "default",false), "area", Map.of("type","string")));
        var spec = json.readTree("""
                {"fields":[{"key":"archived","label":"包括已归档项目"}]}
                """);
        assertTrue(intent.choice());
        assertTrue(AgentSurface.hasDeclaredChoice(spec, schema));
        assertTrue(intent.allowsFields(spec, json.valueToTree(schema), true));
        assertFalse(intent.allowsFields(spec, json.valueToTree(schema), false));
        var extra = json.readTree("""
                {"fields":[{"key":"archived"},{"key":"area"}]}
                """);
        assertFalse(intent.allowsFields(extra, json.valueToTree(schema), true));
    }

    @Test void actualRenderedResultMustContainTheRequestedChartAndServerTotal() throws Exception {
        var intent = InteractiveIntent.from("用柱状图比较各车站客流，并显示合计", true);
        var turn = new AgentUiTurn(null, null, null, null, null, false);
        var rows = List.of(Map.of("station","A","count",14), Map.of("station","B","count",11));
        turn.received(json, Map.of("trips", rows));
        var spec = json.readTree("""
                {"title":"客流","itemsPath":"/trips","chart":"bar","labelPath":"/station",
                "valuePath":"/count","sumPath":"/count","columns":[
                {"label":"车站","path":"/station"},{"label":"客流","path":"/count"}]}
                """);
        assertTrue(intent.accepts(false, spec));
        // No units and no declared measure: a request must not override the platform policy.
        assertFalse(intent.rendered(json.valueToTree(turn.present(spec).get("extension"))));
        turn.received(json, Map.of("trips", rows, "_measures", Map.of("/trips/count",
                Map.of("comparable", true, "additive", true, "unit", "人次"))));
        assertTrue(intent.rendered(json.valueToTree(turn.present(spec).get("extension"))));
        ((com.fasterxml.jackson.databind.node.ObjectNode) spec).put("valuePath","/other");
        assertFalse(intent.rendered(json.valueToTree(turn.present(spec).get("extension"))));
    }
}
