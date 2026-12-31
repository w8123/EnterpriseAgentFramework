package com.enterprise.ai.runtime.supervisor;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolResultBlock;
import org.junit.jupiter.api.Test;
import java.util.List;

import static com.enterprise.ai.runtime.supervisor.BusinessAnswerCoverage.Requirements.parse;
import static org.junit.jupiter.api.Assertions.*;

class BusinessAnswerCoverageTest {
    @Test void aVerifiedSingleMonthDoesNotAllowAnotherReportingMonth() {
        for (String answer : List.of("上个月（2025 年 1 月）共 7 笔", "2023-12 共 7 笔",
                "11 月共 7 笔", "**2024/11** 有 7 笔", "2024年12月有 7 笔，2024年11月有 8 笔"))
            assertTrue(BusinessAnswerCoverage.conflictingMonth("2024-12", answer), answer);
        for (String answer : List.of("上月共 7 笔", "2024年12月共 7 笔", "2024/12 共 7 笔",
                "到期时间为2025-01-15", "截止日2025年1月5日", "保存 10 个月"))
            assertFalse(BusinessAnswerCoverage.conflictingMonth("2024-12", answer), answer);
        assertFalse(BusinessAnswerCoverage.conflictingMonth(null, "2024年1月及2月"));
        assertEquals("", BusinessAnswerCoverage.periodGuidance(null));
        assertTrue(BusinessAnswerCoverage.periodGuidance("2024-12").contains("2024-12"));
    }

    @Test void percentagesCannotReplaceARequestedCount() {
        var q = parse("这批有几件？合格率和返工率各是多少？");
        assertFalse(q.missing("2025年4月合格率90%，返工率10%。").isEmpty());
        assertFalse(q.missing("2025年4月，编号123，合格率90%，返工率10%，数量未取得。").isEmpty());
        assertTrue(q.missing("20件，合格率90%，返工率10%。").isEmpty());
        assertTrue(parse("两组相差几个百分点").missing("相差1个百分点").isEmpty());
    }

    @Test void findingAnOperationDoesNotEstablishPermissionToExecuteIt() {
        assertTrue(BusinessAnswerCoverage.promisesExecution("您确认后，我会正式提交。"));
        assertTrue(BusinessAnswerCoverage.promisesExecution("上传材料后，再自动办理。"));
        assertFalse(BusinessAnswerCoverage.promisesExecution("确认后我会提交预演，未实际办理。"));
        assertFalse(BusinessAnswerCoverage.promisesExecution("请补充材料。当前不能直接提交。"));
        assertFalse(BusinessAnswerCoverage.promisesExecution("请确认后不要直接提交。"));
        assertFalse(BusinessAnswerCoverage.promisesExecution("材料收到后我会核对格式。"));
        var safe = BusinessAnswerCoverage.clarifyOnly("请上传收据。您确认后，我会正式提交。");
        assertTrue(safe.contains("请上传收据"));
        assertFalse(safe.contains("正式提交"));
    }

    @Test void unknownIsScopedToTheRequestedMeasureAndComparisonsAreIndependent() {
        var comparisons = parse("请给出同比和环比");
        assertTrue(comparisons.missing("同比 10%").contains("环比百分比"));
        assertTrue(comparisons.missing("同比未提供，环比 0。").contains("环比百分比"));
        assertTrue(comparisons.missing("同比未提供，环比 0%。").isEmpty());
        assertTrue(comparisons.missing("同比、环比分别为 3% 和 1%。").isEmpty());
        assertTrue(comparisons.missing("环比和同比均为 0%。").isEmpty());
        assertTrue(parse("请给出总数和同比").missing("总数未提供，同比增加 4 件").contains("百分比"));
        assertTrue(parse("请给出总数和同比").missing("总数 15 件，同比 4，单位未标明。").isEmpty());
    }

    @Test void checksRateUnitAndCountIndependently() {
        var request = parse("报一下总量和环比");
        assertTrue(request.missing("共 15 件，环比减少 3 件").contains("百分比"));
        assertTrue(request.missing("总数 0，环比 0").contains("百分比"));
        assertTrue(request.missing("销售总量 0 件，环比 0.0％。").isEmpty());
        assertTrue(request.missing("环比 20%").contains("各项数值"));
        assertTrue(request.missing("共 10 件，基期未提供，无法计算环比").isEmpty());
        assertTrue(parse("用了多少，增幅是多少个百分点").missing("3 吨，上升 2%").contains("百分点"));
        assertFalse(parse("不要环比，只报总量").needed());
        assertFalse(parse("日历查询").needed());
    }

    @Test void datesAreNotQuantitiesAndUnitsAreExplicit() {
        var q = parse("上月有多少，累计有多少，金额以万元为单位");
        assertTrue(q.missing("2025 年 12 月是 5 万元").contains("各项数值"));
        assertTrue(q.missing("2025-12，5 万元，累计 10 万元").isEmpty());
        assertTrue(q.missing("5 元和 10 元").contains("指定单位"));
        assertTrue(q.missing("请提供月份。").isEmpty());
        assertFalse(parse("请按部门汇总").needed());
    }

    @Test void neverReplaysHistoryCatalogFailuresPartialReadsOrPendingWrites() {
        var mapper = new ObjectMapper();
        var older = receipt("call_business_capability", "{\"success\":true,\"approvalPending\":false,\"output\":{\"older\":4}}");
        var current = Msg.builder().name("user").role(MsgRole.USER).textContent("有多少？").build();
        var read = receipt("call_business_capability", "{\"success\":true,\"approvalPending\":false,\"output\":{\"total\":32}}");
        var catalog = receipt("find_business_capabilities", "{\"success\":true,\"approvalPending\":false,\"output\":{\"sensitive\":1}}");
        var review = BusinessAnswerCoverage.correction(List.of(current, older, current, catalog, read),
                mapper, "有多少？", "草稿", List.of("百分比"));
        String content = review.get(review.size()-1).getTextContent();
        assertTrue(content.contains("total"));
        assertFalse(content.contains("older") || content.contains("sensitive"));
        for (String json : List.of("{\"success\":false}", "{\"success\":true,\"approvalPending\":true,\"output\":{}}",
                "{\"success\":true,\"approvalPending\":false,\"truncated\":true,\"output\":{}}",
                "{\"success\":true,\"approvalPending\":false,\"_collection\":{\"complete\":false},\"output\":{}}",
                "{\"success\":true,\"approvalPending\":false,\"output\":\"" + "x".repeat(16000) + "\"}")) {
            var skipped = BusinessAnswerCoverage.correction(List.of(older, current, receipt("call_business_capability", json)),
                    mapper, "有多少？", "草稿", List.of("百分比"));
            assertTrue(skipped.isEmpty());
        }
    }

    private Msg receipt(String name, String json) {
        return Msg.builder().name("tool").role(MsgRole.TOOL)
                .content(ToolResultBlock.text(json).withIdAndName("id", name)).build();
    }
}
