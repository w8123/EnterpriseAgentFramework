package com.enterprise.ai.control.aicoding.onboarding;

import com.enterprise.ai.control.aicoding.onboarding.OnboardingModuleEvidence.Hint;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class OnboardingModuleEvidenceTest {
    private final ProjectOnboardingCheckpointMapper checkpoints = mock(ProjectOnboardingCheckpointMapper.class);
    private final OnboardingModuleEvidence evidence = new OnboardingModuleEvidence(checkpoints, new ObjectMapper());

    private ProjectOnboardingCheckpointEntity checkpoint(String snapshot) {
        var row = new ProjectOnboardingCheckpointEntity();
        row.setProjectId(7L);
        row.setProjectCode("shop");
        row.setStage("RETROFITTING");
        row.setCheckpointJson(snapshot);
        when(checkpoints.selectOne(any())).thenReturn(row);
        return row;
    }

    @Test
    void confirmedSelectionOnlyUsesExplicitPagesAndExactProjectMethods() {
        String snapshot = """
                {"selectionConfirmed":true,"modules":[
                  {"moduleKey":"orders","moduleName":"订单","selected":true,
                   "pages":[{"pageKey":"orders.list","title":"订单列表","actions":[{"actionKey":"read"}]},
                            {"title":"仅有标题","routePattern":"/orders/detail"}],
                   "capabilities":[{"name":"order.list"},{"name":"shop:order.list"},{"name":"shop:order.read"},
                                   {"name":"other:order.delete"},{"name":"shop:other:order.write"},
                                   {"name":"http-api:shop:test:order"},{"name":"shop:"},{"name":42}],
                   "operations":[{"key":"op","capability":"notDeclared","pageKey":"notDeclared"}]},
                  {"moduleKey":"skip","moduleName":"未选中","selected":false,"pages":[{"pageKey":"skip"}]},
                  {"moduleKey":"no","moduleName":"跳过","selected":true,"status":"SKIPPED","pages":[{"pageKey":"no"}]}]}
                """;
        var row = checkpoint(snapshot);
        assertEquals(List.of(
                new Hint("orders", "订单", null, "PAGE", "orders.list"),
                new Hint("orders", "订单", null, "BUSINESS_METHOD", "shop:order.list"),
                new Hint("orders", "订单", null, "BUSINESS_METHOD", "shop:order.read")), evidence.read(7, "shop"));
        assertEquals(snapshot, row.getCheckpointJson());
        verify(checkpoints).selectOne(any());
        verifyNoMoreInteractions(checkpoints);
    }

    @Test
    void discoveryDefaultsAreNotConsentAndEarlierOpenModulesSurviveIncrementalSelection() {
        String key = "m_" + "b".repeat(32);
        checkpoint("""
                {"selectionConfirmed":false,"modules":[
                  {"moduleKey":"orders","moduleName":"订单","status":"OPENED","selected":true,
                   "formalModuleKey":"%s","pages":[{"pageKey":"orders.list"}]},
                  {"moduleKey":"old","moduleName":"原有模块","status":"OPENED","selected":true,
                   "capabilities":[{"name":"old.list"}]},
                  {"moduleKey":"guess","moduleName":"推荐","selected":true,"recommended":true,
                   "status":"DISCOVERED","capabilities":[{"name":"guess"}]},
                  {"moduleKey":"draft","moduleName":"待确认","status":"DONE","selected":true,
                   "pages":[{"pageKey":"draft"}]}]}
                """.formatted(key));
        assertEquals(List.of(new Hint("orders", "订单", key, "PAGE", "orders.list"),
                new Hint("old", "原有模块", null, "BUSINESS_METHOD", "shop:old.list")), evidence.read(7, "shop"));
    }

    @Test
    void explicitExclusionsAndUnresolvedRisksWinOverDeclarations() {
        checkpoint("""
                {"selectionConfirmed":true,
                 "excludedItems":[{"target":"admin"},{"target":"/private"},{"target":"delete"},{"target":"shop:refund"}],
                 "pendingRiskItems":[{"itemKey":"shop:close","resolution":"SKIP"},{"itemKey":"pending"},
                                     {"itemKey":"save","resolution":"KEEP_WITH_APPROVAL"}],
                 "modules":[{"moduleKey":"orders","moduleName":"订单","selected":true,
                   "pages":[{"pageKey":"admin"},{"pageKey":"private","routePattern":"/private"}],
                   "capabilities":[{"name":"shop:delete"},{"name":"refund"},{"name":"close"},
                                   {"name":"pending"},{"name":"skipped","status":"EXCLUDED"},{"name":"save"}]}]}
                """);
        assertEquals(List.of(new Hint("orders", "订单", null, "BUSINESS_METHOD", "shop:save")), evidence.read(7, "shop"));
    }

    @Test
    void keepsCompetingEvidenceWithoutResolvingItAndRejectsBrokenBindings() {
        checkpoint("""
                {"selectionConfirmed":true,"modules":[
                  {"moduleKey":"one","moduleName":"一","selected":true,"pages":[{"pageKey":"shared"}]},
                  {"moduleKey":"two","moduleName":"二","selected":true,"pages":[{"pageKey":"shared"}]},
                  {"moduleKey":"three","moduleName":"三","selected":true,"pages":[{"pageKey":"wrong"}]},
                  {"moduleKey":"three","moduleName":"四","selected":true,"pages":[{"pageKey":"duplicate"}]},
                  {"moduleKey":"four","moduleName":"五","selected":true,"formalModuleKey":"invalid",
                   "pages":[{"pageKey":"invalid"}]}]}
                """);
        assertEquals(List.of(new Hint("one", "一", null, "PAGE", "shared"),
                new Hint("two", "二", null, "PAGE", "shared")), evidence.read(7, "shop"));
    }

    @Test
    void noEvidenceForAbsentMalformedOrMisScopedCheckpoint() {
        assertTrue(evidence.read(7, "shop").isEmpty());
        var row = checkpoint("""
                {"selectionConfirmed":true,"modules":[{"moduleKey":"one","moduleName":"一","selected":true,
                 "pages":[{"pageKey":"private"}]}]}
                """);
        assertTrue(evidence.read(8, "shop").isEmpty());
        assertTrue(evidence.read(7, "other").isEmpty());
        for (String snapshot : List.of("broken", "{}", "{\"modules\":{}}", "null", "")) {
            row.setCheckpointJson(snapshot);
            assertTrue(evidence.read(7, "shop").isEmpty());
        }
    }
}
