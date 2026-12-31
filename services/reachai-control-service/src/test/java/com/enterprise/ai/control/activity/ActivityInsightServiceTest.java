package com.enterprise.ai.control.activity;

import com.enterprise.ai.common.dto.ApiResult;
import com.enterprise.ai.control.client.model.ControlModelChatClient;
import com.enterprise.ai.control.client.model.ControlModelCatalogClient;
import com.enterprise.ai.control.identity.PlatformAuthenticatedSession;
import com.enterprise.ai.control.identity.ResourceAccessService;
import com.enterprise.ai.control.platform.PlatformEmbedTokenClaims;
import com.enterprise.ai.control.platform.PlatformEmbedTokenService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ActivityInsightServiceTest {

    private final ObjectMapper json = new ObjectMapper();
    private final ActivityEventMapper events = mock(ActivityEventMapper.class);
    private final ActivityInsightMapper insights = mock(ActivityInsightMapper.class);
    private final ControlModelChatClient model = mock(ControlModelChatClient.class);
    private final TransactionTemplate tx = mock(TransactionTemplate.class);
    private final ActivityInsightService service = new ActivityInsightService(events, insights, model, json, tx);

    @SuppressWarnings("unchecked")
    private void runTransactionsInline() {
        doAnswer(invocation -> {
            ((Consumer<org.springframework.transaction.TransactionStatus>) invocation.getArgument(0))
                    .accept(new SimpleTransactionStatus());
            return null;
        }).when(tx).executeWithoutResult(any());
    }

    private List<ActivityEventEntity> sample() {
        List<ActivityEventEntity> rows = new ArrayList<>();
        for (int day = 0; day < 2; day++) {
            for (String user : List.of("u1", "u2")) {
                int t = day * 1440;
                rows.add(ActivityInsightMinerTest.event(user, t, "GET /customer/page", "客户列表", false, null));
                rows.add(ActivityInsightMinerTest.event(user, t + 1, "POST /customer/create", "新增客户", true, "客户名称不能为空"));
                rows.add(ActivityInsightMinerTest.event(user, t + 2, "POST /customer/create", "新增客户", false, null));
            }
        }
        rows.forEach(row -> row.setTenantId("tenant-a"));
        return rows;
    }

    @Test
    void generatesRuleTextsWithoutModelAndSavesSuggestions() {
        runTransactionsInline();
        when(events.forMining(eq("p1"), any(), anyInt())).thenReturn(sample());
        ActivityInsightService.Generation generation = service.generate("p1", 30, null, "manager01");
        assertThat(generation.ai()).isFalse();
        assertThat(generation.notice()).contains("没有选择模型");
        ArgumentCaptor<ActivityInsightEntity> saved = ArgumentCaptor.forClass(ActivityInsightEntity.class);
        verify(insights, times(generation.flows() + generation.pitfalls())).insert(saved.capture());
        ActivityInsightEntity pitfall = saved.getAllValues().stream()
                .filter(row -> ActivityInsightEntity.PITFALL.equals(row.getKind())).findFirst().orElseThrow();
        assertThat(pitfall.getTitle()).isEqualTo("「新增客户」容易失败");
        assertThat(pitfall.getAdvice()).contains("客户名称不能为空");
        assertThat(pitfall.getStatus()).isEqualTo(ActivityInsightEntity.SUGGESTED);
        assertThat(pitfall.getGeneratedBy()).isEqualTo("RULE");
    }

    @Test
    void usesModelWordingWhenItAnswersJson() {
        runTransactionsInline();
        when(events.forMining(eq("p1"), any(), anyInt())).thenReturn(sample());
        ControlModelChatClient.ChatResponse answer = new ControlModelChatClient.ChatResponse(
                "好的```json\n{\"items\":[{\"id\":\"P1\",\"title\":\"新增客户常漏填名称\",\"summary\":\"s\",\"advice\":\"先填客户名称\",\"shortcutPrompt\":\"帮我新增客户（填写客户名称）\"}]}\n```",
                "deepseek", "deepseek");
        when(model.chat(any())).thenReturn(ApiResult.ok(answer));
        ActivityInsightService.Generation generation = service.generate("p1", 30, "m-flash", "manager01");
        assertThat(generation.ai()).isTrue();
        ArgumentCaptor<ActivityInsightEntity> saved = ArgumentCaptor.forClass(ActivityInsightEntity.class);
        verify(insights, org.mockito.Mockito.atLeastOnce()).insert(saved.capture());
        ActivityInsightEntity pitfall = saved.getAllValues().stream()
                .filter(row -> ActivityInsightEntity.PITFALL.equals(row.getKind())).findFirst().orElseThrow();
        assertThat(pitfall.getTitle()).isEqualTo("新增客户常漏填名称");
        assertThat(pitfall.getGeneratedBy()).isEqualTo("AI");
        assertThat(pitfall.getModelInstanceId()).isEqualTo("m-flash");
    }

    @Test
    void separatesTenantsEvenWhenBothModelRepliesUseP1() {
        runTransactionsInline();
        var rows = sample();
        var other = sample();
        other.forEach(row -> row.setTenantId("tenant-b"));
        rows.addAll(other);
        when(events.forMining(eq("p1"), any(), anyInt())).thenReturn(rows);
        when(model.chat(any()))
                .thenReturn(ApiResult.ok(new ControlModelChatClient.ChatResponse(
                        "{\"items\":[{\"id\":\"P1\",\"title\":\"甲建议\"}]}", "m", "m")))
                .thenReturn(ApiResult.ok(new ControlModelChatClient.ChatResponse(
                        "{\"items\":[{\"id\":\"P1\",\"title\":\"乙建议\"}]}", "m", "m")));
        service.generate("p1", 30, "m", "manager");
        verify(model, times(2)).chat(any());
        var saved = ArgumentCaptor.forClass(ActivityInsightEntity.class);
        verify(insights, org.mockito.Mockito.atLeastOnce()).insert(saved.capture());
        assertThat(saved.getAllValues()).filteredOn(row -> ActivityInsightEntity.PITFALL.equals(row.getKind()))
                .extracting(row -> row.getTenantId() + ":" + row.getTitle())
                .containsExactlyInAnyOrder("tenant-a:甲建议", "tenant-b:乙建议");
    }

    @Test
    void independentModelRequiresExplicitOwnerFieldAndUsageGrant() {
        var catalog = mock(ControlModelCatalogClient.class);
        var resources = mock(ResourceAccessService.class);
        var controller = new ActivityConsoleController(null, service, null, null);
        controller.setModelAccess(catalog, resources);
        var actor = new PlatformAuthenticatedSession(null, "s", null, List.of(), List.of("*"), List.of());
        Map<String, Object> data = new HashMap<>(Map.of("id", "m", "modelType", "LLM", "status", "ACTIVE"));
        when(catalog.get("m")).thenReturn(ResponseEntity.ok(Map.of("code", 200, "data", data)));
        assertThatThrownBy(() -> controller.authorizeModelForProject(actor, "p1", "m"))
                .isInstanceOf(ResponseStatusException.class);
        data.put("projectCode", null);
        assertThatThrownBy(() -> controller.authorizeModelForProject(actor, "p1", "m"))
                .isInstanceOf(ResponseStatusException.class);
        when(resources.allows(actor, "MODEL", "m", "USE")).thenReturn(true);
        controller.authorizeModelForProject(actor, "p1", "m");
        data.put("projectCode", "p2");
        assertThatThrownBy(() -> controller.authorizeModelForProject(actor, "p1", "m"))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void embedRequiresBoundProjectTenantAndUserAndDeduplicatesPerTenant() {
        var tokens = mock(PlatformEmbedTokenService.class);
        var api = new EmbedActivityController(tokens, service);
        var claims = new PlatformEmbedTokenClaims();
        claims.setAppId("p1");
        claims.setExternalUserId("u");
        claims.setTenantId("tenant-a");
        when(tokens.verify("t")).thenReturn(claims);
        assertThat(api.used("Bearer t", 1L).getStatusCode().value()).isEqualTo(401);
        claims.setProjectCode("p1");
        claims.setTenantId(null);
        assertThat(api.used("Bearer t", 1L).getStatusCode().value()).isEqualTo(401);
        claims.setTenantId("tenant-a");
        var row = insight(1L, ActivityInsightEntity.FLOW, "[]", "open");
        when(insights.selectList(any())).thenReturn(List.of(row));
        when(insights.incrementUsed(1L, "p1", "tenant-a")).thenReturn(1);
        when(insights.incrementUsed(1L, "p1", "tenant-b")).thenReturn(1);
        assertThat(api.used("Bearer t", 1L).getBody().getData()).containsEntry("counted", true);
        assertThat(api.used("Bearer t", 1L).getBody().getData()).containsEntry("counted", false);
        row.setTenantId("tenant-b");
        claims.setTenantId("tenant-b");
        assertThat(api.used("Bearer t", 1L).getBody().getData()).containsEntry("counted", true);
    }

    @Test
    void shortcutsAndCountsNeverUseUnscopedForeignOrAdminRows() {
        var row = insight(1L, ActivityInsightEntity.FLOW, "[\"/admin/settings\"]", "open");
        var other = insight(2L, ActivityInsightEntity.FLOW, "[]", "foreign");
        other.setTenantId("tenant-b");
        var blank = insight(3L, ActivityInsightEntity.FLOW, "[]", "unbound");
        blank.setTenantId("");
        when(insights.selectList(any())).thenReturn(List.of(row, other, blank));
        assertThat(service.shortcuts("p1", null, "/", List.of("admin")).shortcuts()).isEmpty();
        for (long id : List.of(1L, 2L, 3L)) {
            assertThat(service.markUsed("p1", "tenant-a", "/admin/settings", List.of("not-admin"), id)).isFalse();
        }
        verify(insights, org.mockito.Mockito.never()).incrementUsed(any(), any(), any());
    }

    @Test
    void modelFailureFallsBackToRuleTexts() {
        runTransactionsInline();
        when(events.forMining(eq("p1"), any(), anyInt())).thenReturn(sample());
        when(model.chat(any())).thenThrow(new IllegalStateException("模型不可用"));
        ActivityInsightService.Generation generation = service.generate("p1", 30, "m-flash", "manager01");
        assertThat(generation.ai()).isFalse();
        assertThat(generation.notice()).contains("调用模型失败");
    }

    @Test
    void shortcutsPreferThisPageAndTipsOnlyShowHere() {
        ActivityInsightEntity flowHere = insight(1L, ActivityInsightEntity.FLOW, "[\"/erp/customer\"]", "帮我新增客户");
        ActivityInsightEntity flowElsewhere = insight(2L, ActivityInsightEntity.FLOW, "[\"/erp/stock\"]", "帮我查库存");
        ActivityInsightEntity tipHere = insight(3L, ActivityInsightEntity.PITFALL, "[\"/erp/customer\"]", null);
        tipHere.setAdvice("先填客户名称");
        ActivityInsightEntity tipElsewhere = insight(4L, ActivityInsightEntity.PITFALL, "[\"/erp/stock\"]", null);
        tipElsewhere.setAdvice("x");
        when(insights.selectList(any())).thenReturn(List.of(flowElsewhere, flowHere, tipHere, tipElsewhere));
        ActivityInsightService.Shortcuts result = service.shortcuts("p1", "tenant-a", "https://erp/erp/customer/edit/5?x=1", List.of());
        assertThat(result.page()).isEqualTo("/erp/customer/edit/{id}");
        assertThat(result.shortcuts()).extracting(ActivityInsightService.Shortcut::id).containsExactly(1L, 2L);
        assertThat(result.shortcuts().get(0).forThisPage()).isTrue();
        assertThat(result.tips()).extracting(ActivityInsightService.Tip::id).containsExactly(3L);
    }

    @Test
    void recommendingAFlowNeedsAPromptAndOtherSystemsCannotBeTouched() {
        ActivityInsightEntity row = insight(9L, ActivityInsightEntity.FLOW, "[]", null);
        row.setStatus(ActivityInsightEntity.SUGGESTED);
        when(insights.selectById(9L)).thenReturn(row);
        assertThatThrownBy(() -> service.update("p1", 9L,
                new ActivityInsightService.InsightCommand("RECOMMENDED", null, null, null), "m"))
                .hasMessageContaining("发给助手的话");
        assertThatThrownBy(() -> service.update("other", 9L,
                new ActivityInsightService.InsightCommand("DISMISSED", null, null, null), "m"))
                .hasMessageContaining("不存在");
    }

    @Test
    void deletesOwnProjectInsightAndRejectsCrossProjectDelete() {
        when(insights.delete(any())).thenReturn(1, 0);
        service.delete("p1", 11L);
        verify(insights).delete(any());
        assertThatThrownBy(() -> service.delete("other", 11L)).hasMessageContaining("不存在");
    }

    @Test
    void shortcutsDoNotReversePrefixMatchSubpagesOrLeakAdminPagesToRegularEmployees() {
        ActivityInsightEntity adminTip = insight(21L, ActivityInsightEntity.PITFALL, "[\"/admin/settings\"]", null);
        adminTip.setAdvice("管理员专属提示");
        ActivityInsightEntity subpageFlow = insight(22L, ActivityInsightEntity.FLOW, "[\"/erp/customer/delete\"]", "批量删除");
        when(insights.selectList(any())).thenReturn(List.of(adminTip, subpageFlow));

        ActivityInsightService.Shortcuts employeeView = service.shortcuts("p1", "tenant-a", "/erp", List.of("sales"));
        assertThat(employeeView.tips()).isEmpty();
        assertThat(employeeView.shortcuts()).hasSize(1);
        assertThat(employeeView.shortcuts().get(0).forThisPage()).isFalse();

        ActivityInsightService.Shortcuts nonAdminOnAdminPath = service.shortcuts("p1", "tenant-a", "/admin/settings", List.of("sales"));
        assertThat(nonAdminOnAdminPath.tips()).isEmpty();

        ActivityInsightService.Shortcuts adminView = service.shortcuts("p1", "tenant-a", "/admin/settings", List.of("admin"));
        assertThat(adminView.tips()).extracting(ActivityInsightService.Tip::id).containsExactly(21L);
    }

    private static ActivityInsightEntity insight(Long id, String kind, String pages, String prompt) {
        ActivityInsightEntity row = new ActivityInsightEntity();
        row.setId(id);
        row.setProjectCode("p1");
        row.setTenantId("tenant-a");
        row.setKind(kind);
        row.setTitle("t" + id);
        row.setPagePathsJson(pages);
        row.setShortcutPrompt(prompt);
        row.setStatus(ActivityInsightEntity.RECOMMENDED);
        return row;
    }
}
