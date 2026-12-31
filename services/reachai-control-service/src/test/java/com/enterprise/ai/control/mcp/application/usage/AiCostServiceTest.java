package com.enterprise.ai.control.mcp.application.usage;

import com.enterprise.ai.control.mcp.application.usage.AiUsageReader.AccountRow;
import com.enterprise.ai.control.mcp.application.usage.ModelCostSource.PriceRow;
import com.enterprise.ai.control.mcp.application.usage.ModelCostSource.TokenRow;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AiCostServiceTest {

    private final ModelCostSource source = mock(ModelCostSource.class);
    private final AiUsageReader reader = mock(AiUsageReader.class);
    private final AiCostService service = new AiCostService(source, reader);
    private static final LocalDate DAY = LocalDate.of(2026, 11, 8);

    @Test
    void pricesTokensPerPersonSystemChannelAndModel() {
        when(source.tokens(eq(null), eq(30), anyLong())).thenReturn(List.of(
                new TokenRow(DAY, "yudao-erp", "7", "7", "yudao-erp", "EMBED", "flash", 2, 1_000_000, 500_000, 1, "default", null, 1, 1),
                new TokenRow(DAY, null, null, null, "yudao-erp", "AUTOMATION", "flash", 1, 2_000_000, 0, 1, "default", null, 1, 1),
                new TokenRow(DAY, null, null, null, null, "WORKFLOW_AUTHORING", "pro", 1, 1000, 1000, 0, "default", null, 0, 0)));
        when(source.prices()).thenReturn(List.of(
                new PriceRow("flash", "DeepSeek Flash", "deepseek-v4-flash", "ACTIVE",
                        new BigDecimal("1"), new BigDecimal("2"), "CNY"),
                new PriceRow("pro", "DeepSeek Pro", "deepseek-v4-pro", "ACTIVE", null, null, "CNY")));
        when(reader.accounts(any())).thenReturn(List.of(new AccountRow("yudao-erp", "7", 42L, "张三", "default", null, DAY.atStartOfDay())));

        AiCostService.CostReport report = service.report(UsageWindow.of(null, null, null), true, true);

        assertTrue(report.available());
        assertEquals("CNY", report.currency());
        // flash: 1M*1 + 0.5M*2 = 2 (embed) ; 2M*1 = 2 (automation); pro unpriced.
        assertEquals(0, new BigDecimal("4").compareTo(report.total().cost()));
        assertTrue(report.total().partialCost());
        assertEquals("张三", report.people().stream().filter(line -> line.key().equals("u:42")).findFirst()
                .orElseThrow().name());
        assertEquals("自动化任务", report.people().stream().filter(line -> line.key().equals("x:AUTOMATION"))
                .findFirst().orElseThrow().name());
        assertEquals(List.of("pro"), report.unpricedModels().stream().map(AiCostService.UnpricedModel::modelInstanceId).toList());
        assertEquals(List.of("EMBED", "AUTOMATION", "BUILD"), report.channels().stream().map(AiCostService.CostLine::key).toList());
        assertEquals(1, report.byDay().size());
    }

    @Test
    void runOnlyViewDoesNotLookUpOrExposeEmployeeNamesOrIdentifiers() {
        when(source.tokens(eq("erp"), eq(7), anyLong())).thenReturn(List.of(
                new TokenRow(DAY, "erp", "42", "42", "erp", "EMBED", "flash", 2, 500, 100, 1, "default", null, 1, 1)));
        var report = service.report(UsageWindow.of(7, "erp", null), true, false);
        assertTrue(report.people().isEmpty());
        assertEquals(2, report.total().calls());
        assertEquals("erp", report.systems().get(0).key());
        verify(reader, never()).accounts(any());
    }

    @Test
    void withoutRunPermissionNothingIsRead() {
        AiCostService.CostReport report = service.report(UsageWindow.of(7, "yudao-erp", null), false, false);
        assertFalse(report.available());
        verify(source, never()).tokens(any(), anyInt(), anyLong());
    }

    @Test
    void missingPricesStillShowTokens() {
        when(source.tokens(eq("yudao-erp"), eq(90), anyLong())).thenReturn(List.of(
                new TokenRow(DAY, "yudao-erp", "1", "1", "yudao-erp", "MCP", "flash", 1, 10, 5, 1, "default", null, 1, 1)));
        when(source.prices()).thenThrow(new IllegalStateException("down"));

        AiCostService.CostReport report = service.report(UsageWindow.of(365, " yudao-erp ", null), true, true);

        assertEquals(90, report.days());
        assertNull(report.total().cost());
        assertEquals(15, report.total().inputTokens() + report.total().outputTokens());
        assertTrue(report.notice().contains("价格"));
    }

    @Test
    void attributesApiEntryRunsToApiChannelAndProjectSystem() {
        when(source.tokens(eq("yudao-erp"), eq(30), anyLong())).thenReturn(List.of(
                new TokenRow(DAY, "yudao-erp", null, null, "yudao-erp", "API", "flash", 3, 500_000, 250_000, 2, "default", null, 2, 2)));
        when(source.prices()).thenReturn(List.of(
                new PriceRow("flash", "DeepSeek Flash", "deepseek-v4-flash", "ACTIVE",
                        new BigDecimal("2"), new BigDecimal("4"), "CNY")));

        AiCostService.CostReport report = service.report(UsageWindow.of(30, "yudao-erp", null), true, true);

        assertTrue(report.available());
        assertEquals(0, new BigDecimal("2").compareTo(report.total().cost()));
        assertEquals(List.of("API"), report.channels().stream().map(AiCostService.CostLine::key).toList());
        assertEquals("外部 API 与 SDK 调用", report.channels().get(0).name());
        assertEquals(List.of("yudao-erp"), report.systems().stream().map(AiCostService.CostLine::key).toList());
        assertEquals("外部 API 与 SDK 调用", report.people().get(0).name());
    }

    @Test
    void neverAddsUnlikeCurrenciesAndMarksMissingOutputPrices() {
        when(source.tokens(eq(null), eq(30), anyLong())).thenReturn(List.of(
                new TokenRow(DAY, null, null, null, "erp", "EMBED", "a", 1, 1_000_000, 12, 1, "default", null, 1, 1),
                new TokenRow(DAY, null, null, null, "erp", "EMBED", "b", 1, 1_000_000, 0, 1, "default", null, 1, 1)));
        when(source.prices()).thenReturn(List.of(
                new PriceRow("a", "A", "A", "ACTIVE", BigDecimal.TEN, null, "CNY"),
                new PriceRow("b", "B", "B", "ACTIVE", BigDecimal.ONE, BigDecimal.ZERO, "USD")));
        var report = service.report(UsageWindow.of(30, null, null), true, true);
        assertEquals("MIXED", report.currency());
        assertNull(report.total().cost());
        assertNull(report.channels().get(0).cost());
        assertTrue(report.total().partialCost());
    }

}
