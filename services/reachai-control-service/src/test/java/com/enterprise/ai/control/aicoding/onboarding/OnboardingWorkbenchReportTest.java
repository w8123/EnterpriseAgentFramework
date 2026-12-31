package com.enterprise.ai.control.aicoding.onboarding;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class OnboardingWorkbenchReportTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void countsMethodsOncePerModuleAndProjectAndIgnoresPagesRisksAndSkippedItems() throws Exception {
        var root = json.readTree("""
                {"modules":[
                  {"moduleName":"订单","selected":true,"description":"查订单、发起退款",
                   "capabilities":[{"name":"find","sideEffect":"READ"},{"name":"find","sideEffect":"NONE"},
                     {"name":"refund","sideEffect":"IDEMPOTENT_WRITE"},{"name":"ignored","status":"SKIPPED"},
                     {"name":"drop"},{"name":"sensitive"},{"name":"external"}],
                   "pages":[{"pageKey":"orders","actions":[{"actionKey":"submitForm"}]}]},
                  {"moduleName":"售后","status":"OPENED","capabilities":[
                     {"name":"find","sideEffect":"READ_ONLY"},{"name":"close","sideEffect":"IRREVERSIBLE"}]},
                  {"moduleName":"空模块","selected":true,"pages":[{"pageKey":"details"}]},
                  {"moduleName":"未选","selected":false},{"moduleName":"排除","selected":true,"status":"EXCLUDED"}],
                 "excludedItems":[{"target":"shop:drop"},{"target":"external"}],
                 "pendingRiskItems":[{"itemKey":"sensitive","resolution":"PENDING"},
                    {"itemKey":"refund","resolution":"KEEP_WITH_APPROVAL"}]}
                """);
        var summary = json.valueToTree(OnboardingWorkbenchReport.summarize(root, "shop"));
        assertEquals(3, summary.path("total").asInt());
        assertEquals(1, summary.path("query").asInt());
        assertEquals(2, summary.path("write").asInt());
        assertEquals(3, summary.path("modules").size());
        assertEquals(2, summary.at("/modules/0/total").asInt());
        assertEquals("查订单、发起退款", summary.at("/modules/0/summary").asText());
        assertEquals(2, summary.at("/modules/1/total").asInt());
        assertEquals(0, summary.at("/modules/2/total").asInt(-1));
    }

    @Test
    void boundsGeneratedDescriptionsAndDoesNotAssumeConflictingEffectsAreReads() {
        var root = json.createObjectNode();
        var methods = root.putArray("modules").addObject().put("selected", true).putArray("capabilities");
        methods.addObject().put("name", "list").put("title", "订单 · 查询").put("sideEffect", "READ");
        methods.addObject().put("name", "list").put("title", "订单 · 修改").put("sideEffect", "WRITE");
        methods.addObject().put("name", "legacy").put("title", "库存".repeat(100));
        var summary = json.valueToTree(OnboardingWorkbenchReport.summarize(root, "shop"));
        assertEquals(2, summary.path("total").asInt());
        assertEquals(0, summary.path("query").asInt(-1));
        assertEquals(0, summary.path("write").asInt(-1));
        var text = summary.at("/modules/0/summary").asText();
        assertTrue(text.startsWith("订单、库存") && text.endsWith("…") && text.length() == 80);
    }

    @Test
    void declarationsRequireAnExplicitMcpEffect() {
        var report = new OnboardingReport(json);
        for (String effect : List.of("", "NONE", "READ_ONLY", "IDEMPOTENT_WRITE", "UNKNOWN")) {
            var capability = new java.util.LinkedHashMap<String, Object>(Map.of("name", "save", "title", "保存订单"));
            if (!effect.isEmpty()) capability.put("sideEffect", effect);
            var failure = assertThrows(IllegalArgumentException.class, () -> report.merge(json.createObjectNode(),
                    Map.of("modules", List.of(Map.of("moduleKey", "orders", "moduleName", "订单",
                            "capabilities", List.of(capability))))));
            assertTrue(failure.getMessage().contains("sideEffect"), failure.getMessage());
        }
    }

    @Test
    void ownerIdempotentWritesAreShownForApproval() {
        var summary = OnboardingProgressView.buildWriteOperationsSummary(List.of(Map.of(
                "selected", true, "moduleKey", "orders", "capabilities", List.of(
                        Map.of("name", "save", "title", "保存订单", "sideEffect", "IDEMPOTENT_WRITE"),
                        Map.of("name", "get", "title", "查询订单", "sideEffect", "READ_ONLY")))), List.of());
        assertEquals(1, summary.size());
        assertEquals("cap:save", summary.get(0).get("targetKey"));
        assertEquals("WRITE_APPROVAL", summary.get(0).get("policy"));
    }
}
