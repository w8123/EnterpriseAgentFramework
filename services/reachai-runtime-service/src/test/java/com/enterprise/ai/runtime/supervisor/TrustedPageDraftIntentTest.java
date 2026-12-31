package com.enterprise.ai.runtime.supervisor;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TrustedPageDraftIntentTest {
    @Test
    void aPairedQuoteDelimitsAReviewedReadFilterBeforeTheVerbOnly() throws Exception {
        var schema = new com.fasterxml.jackson.databind.ObjectMapper().readTree(
                "{\"type\":\"object\",\"properties\":{\"field\":{\"type\":\"string\"}}}");
        var labels = Map.of("field", "名称");
        var args = Map.<String, Object>of("field", "东区");
        for (String message : List.of("按名称“东区”筛选。", "名称为‘东区’进行筛选", "名称\"东区\"筛选列表。")) {
            assertTrue(TrustedPageDraftIntent.readArgumentsMatch(message, args, labels, schema), message);
            assertFalse(TrustedPageDraftIntent.valuesAppearInMessage(message, args, labels), message);
        }
        for (String message : List.of("名称“东区一部”筛选", "名称东区筛选", "名称“东区'筛选",
                "名称“东区”筛选器", "名称“东区”筛选，名称“西区”筛选", "不按名称“东区”筛选",
                "不要按名称“东区”筛选", "位置“东区”筛选")) {
            assertFalse(TrustedPageDraftIntent.readArgumentsMatch(message, args, labels, schema), message);
        }
    }

    @Test
    void onlyExplicitAndUnambiguousReviewedReadOptionsCanSupplyCodes() throws Exception {
        var schema = new com.fasterxml.jackson.databind.ObjectMapper().readTree("""
                {"properties":{"status":{"type":"integer","enum":[0,1],"x-enumLabels":["待支付","已支付"]}}}
                """);
        var labels = Map.of("status","订单状态");
        String question = "帮我操作页面，查下待支付的订单";
        assertTrue(TrustedPageDraftIntent.explicitPageRequest(question, "运营订单", "订单", false));
        assertTrue(TrustedPageDraftIntent.readArgumentsMatch(question, Map.of("status",0), labels, schema));
        assertFalse(TrustedPageDraftIntent.valuesAppearInMessage(question, Map.of("status",0), labels));
        assertFalse(TrustedPageDraftIntent.readArgumentsMatch(question, Map.of("status",1), labels, schema));
        assertFalse(TrustedPageDraftIntent.readArgumentsMatch(question, Map.of(), labels, schema));
        for (String text: List.of("查订单","查非待支付的订单","查待支付或已支付订单","查订单，“待支付”")) {
            assertFalse(TrustedPageDraftIntent.readArgumentsMatch(text,Map.of("status",0),labels,schema));
        }
    }

    @Test
    void reportsOnlyLiteralUnmappedItemLabelsWithoutValues() {
        var pin = Map.<String, Object>of("declaration", Map.of("fieldLabels", Map.of("nickname", "昵称", "address", "地址")));
        var args = Map.<String, Object>of("nickname", "小蓝", "address", "示例路1号");
        assertEquals(List.of("电话"), TrustedPageDraftIntent.unhandledItemLabels(
                "帮我修改个人资料，昵称 小蓝 地址 示例路1号 电话13812345678", args, pin));
        assertEquals(List.of("电话"), TrustedPageDraftIntent.unhandledItemLabels(
                "昵称 小蓝，地址 示例路1号，电话 13812345678", args, pin));
        assertEquals(List.of("邮箱", "电话"), TrustedPageDraftIntent.unhandledItemLabels(
                "昵称：小蓝，地址：示例路1号\n邮箱: demo@example.invalid\n电话13812345678", args, pin));
        assertEquals(List.of(), TrustedPageDraftIntent.unhandledItemLabels(
                "昵称 小蓝，地址 示例路1号，其他的内容帮我也改一下", args, pin));
        assertEquals(List.of(), TrustedPageDraftIntent.unhandledItemLabels(
                "昵称 小蓝，地址 示例路1号，请修改电话13812345678", args, pin));
        assertEquals(List.of(), TrustedPageDraftIntent.unhandledItemLabels(
                "昵称 小蓝，地址 示例路1号，<img src=x>:abc", args, pin));
        assertEquals(List.of(), TrustedPageDraftIntent.unhandledItemLabels(
                "昵称 小蓝，地址 示例路1号，电话\n13812345678", args, pin));
    }

    @Test
    void recognizesOnlyAffirmativeChangesToAnApprovedBusinessTarget() {
        assertTrue(TrustedPageDraftIntent.matches("帮我改一下个人信息，昵称小黑", List.of("个人信息")));
        assertTrue(TrustedPageDraftIntent.matches("请更新客户资料的电话", List.of("客户资料")));
        assertFalse(TrustedPageDraftIntent.matches("帮我改一下个人信息", List.of("客户资料")));
        assertFalse(TrustedPageDraftIntent.matches("帮我改一下个人信息", List.of("个")));
        assertFalse(TrustedPageDraftIntent.matches("不要修改个人信息，查询订单", List.of("个人信息")));
        assertFalse(TrustedPageDraftIntent.matches("请解释怎么修改个人信息", List.of("个人信息")));
        assertFalse(TrustedPageDraftIntent.matches("如果修改个人信息会怎样", List.of("个人信息")));
        assertFalse(TrustedPageDraftIntent.matches("查看个人信息", List.of("个人信息")));
        Map<String, String> labels = Map.of("nickname", "昵称", "address", "地址");
        assertTrue(TrustedPageDraftIntent.valuesAppearInMessage("昵称小黑，地址 北京路1号", Map.of("nickname", "小黑", "address", "北京路1号"), labels));
        assertFalse(TrustedPageDraftIntent.valuesAppearInMessage("昵称小黑", Map.of("nickname", "小"), labels));
        assertFalse(TrustedPageDraftIntent.valuesAppearInMessage("昵称小黑", Map.of("nickname", "小白"), labels));
        assertFalse(TrustedPageDraftIntent.valuesAppearInMessage("昵称小黑，地址北京路1号", Map.of("nickname", "北京路1号"), labels));
        assertFalse(TrustedPageDraftIntent.valuesAppearInMessage("昵称小黑，昵称小白", Map.of("nickname", "小黑"), labels));
    }
}
