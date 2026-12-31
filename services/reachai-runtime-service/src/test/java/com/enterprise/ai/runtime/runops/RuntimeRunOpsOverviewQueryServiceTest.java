package com.enterprise.ai.runtime.runops;

import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsOverviewView;
import com.enterprise.ai.runtime.trace.RuntimeTraceRecordQuery;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RuntimeRunOpsOverviewQueryServiceTest {

    @Test
    void aggregatesFullWindowBeyondHundredSampleLimitAndPreservesActiveSuspended() {
        RuntimeRunMapper runMapper = mock(RuntimeRunMapper.class);
        RuntimeRunOpsQueryService service = new RuntimeRunOpsQueryService(
                runMapper,
                mock(RuntimeTraceRecordQuery.class),
                mock(RuntimeGuardDecisionLogMapper.class),
                new ObjectMapper());

        LocalDateTime asOf = LocalDateTime.of(2026, 12, 23, 17, 35, 12);
        LocalDateTime expectedStart = LocalDateTime.of(2026, 12, 22, 18, 0, 0);

        when(runMapper.selectOverviewTotals(expectedStart, asOf, null))
                .thenReturn(new RuntimeRunMapper.OverviewTotalsRow(
                        1280L, 900L, 260L,
                        1150L, 65L, 25L, 10L, 18L, 12L,
                        9L, 42L, 1200L, 5_640_000L, 1180L));
        // Active SUSPENDED includes older pending runs beyond the 24h window.
        when(runMapper.selectActiveSuspendedCount(null)).thenReturn(19L);
        when(runMapper.selectOverviewTrendBuckets(expectedStart, asOf, null, true))
                .thenReturn(List.of(
                        new RuntimeRunMapper.OverviewBucketRow(2026, 12, 22, 18, 300L, 1_200_000L, 15L, 280L, 295L),
                        new RuntimeRunMapper.OverviewBucketRow(2026, 12, 23, 17, 980L, 4_440_000L, 38L, 870L, 955L)));
        when(runMapper.selectOverviewTopAgents(expectedStart, asOf, null, 20))
                .thenReturn(List.of(
                        new RuntimeRunMapper.OverviewAgentRow("erp-flow", "erp-flow", "erp-flow-slug", "芋道 ERP 流程助手", "yudao-erp", 620L, 590L, 610L),
                        new RuntimeRunMapper.OverviewAgentRow("erp-biz", "erp-biz", "erp-biz-slug", "芋道 ERP 业务助手", "yudao-erp", 280L, 260L, 275L)));
        when(runMapper.selectOverviewProjects(expectedStart, asOf, null))
                .thenReturn(List.of(
                        new RuntimeRunMapper.OverviewProjectRow("yudao-erp", 1100L, 35L, 5_000_000L, 1040L, 1000L, 1080L)));
        when(runMapper.selectOverviewProjectBuckets(expectedStart, asOf, null, true))
                .thenReturn(List.of(
                        new RuntimeRunMapper.OverviewProjectBucketRow("yudao-erp", 2026, 12, 22, 18, 250L),
                        new RuntimeRunMapper.OverviewProjectBucketRow("yudao-erp", 2026, 12, 23, 17, 850L)));

        RuntimeRunOpsOverviewView overview = service.overview(null, 1, asOf);

        assertEquals(1, overview.days());
        assertEquals(expectedStart, overview.windowStart());
        assertEquals(1280L, overview.totalRuns());
        assertEquals(900L, overview.agentRuns());
        assertEquals(260L, overview.workflowRuns());
        assertEquals(120L, overview.otherRuns());
        assertEquals(19L, overview.activeSuspendedRuns());
        assertEquals(42L, overview.distinctUsers());
        assertEquals(5_640_000L, overview.recordedTokens());
        assertEquals(24, overview.trendBuckets().size());
        assertEquals("18:00", overview.trendBuckets().get(0).label());
        assertEquals(300L, overview.trendBuckets().get(0).runs());
        assertEquals("17:00", overview.trendBuckets().get(23).label());
        assertEquals(980L, overview.trendBuckets().get(23).runs());
        assertEquals(2, overview.topAgents().size());
        assertEquals(1, overview.projects().size());
        assertEquals(250L, overview.projects().get(0).runSeries().get(0));
        assertEquals(850L, overview.projects().get(0).runSeries().get(23));
    }

    @Test
    void supportsThirtyDayDailyBucketsAndProjectFiltering() {
        RuntimeRunMapper runMapper = mock(RuntimeRunMapper.class);
        RuntimeRunOpsQueryService service = new RuntimeRunOpsQueryService(
                runMapper,
                mock(RuntimeTraceRecordQuery.class),
                mock(RuntimeGuardDecisionLogMapper.class),
                new ObjectMapper());

        LocalDateTime asOf = LocalDateTime.of(2026, 12, 23, 20, 0, 0);
        LocalDateTime expectedStart = LocalDateTime.of(2026, 11, 24, 0, 0, 0);
        List<String> expectedProjects = List.of("ERP", "CRM");

        when(runMapper.selectOverviewTotals(expectedStart, asOf, expectedProjects))
                .thenReturn(new RuntimeRunMapper.OverviewTotalsRow(
                        50L, 40L, 10L, 48L, 2L, 0L, 0L, 0L, 0L, 0L, 6L, 50L, 80_000L, 50L));
        when(runMapper.selectActiveSuspendedCount(expectedProjects)).thenReturn(3L);
        when(runMapper.selectOverviewTrendBuckets(expectedStart, asOf, expectedProjects, false))
                .thenReturn(List.of(
                        new RuntimeRunMapper.OverviewBucketRow(2026, 11, 24, 0, 20L, 30_000L, 3L, 19L, 20L),
                        new RuntimeRunMapper.OverviewBucketRow(2026, 12, 23, 0, 30L, 50_000L, 5L, 29L, 30L)));
        when(runMapper.selectOverviewTopAgents(expectedStart, asOf, expectedProjects, 20)).thenReturn(List.of());
        when(runMapper.selectOverviewProjects(expectedStart, asOf, expectedProjects)).thenReturn(List.of());

        RuntimeRunOpsOverviewView overview = service.overview(List.of(" ERP ", "CRM", "ERP"), 30, asOf);

        assertEquals(30, overview.days());
        assertEquals(30, overview.trendBuckets().size());
        assertEquals("11-24", overview.trendBuckets().get(0).label());
        assertEquals(20L, overview.trendBuckets().get(0).runs());
        assertEquals("12-23", overview.trendBuckets().get(29).label());
        assertEquals(30L, overview.trendBuckets().get(29).runs());
        assertEquals(3L, overview.activeSuspendedRuns());
    }

    @Test
    void shortCircuitsWhenProjectScopeListIsEmpty() {
        RuntimeRunMapper runMapper = mock(RuntimeRunMapper.class);
        RuntimeRunOpsQueryService service = new RuntimeRunOpsQueryService(
                runMapper,
                mock(RuntimeTraceRecordQuery.class),
                mock(RuntimeGuardDecisionLogMapper.class),
                new ObjectMapper());

        RuntimeRunOpsOverviewView overview = service.overview(List.of("  "), 7, LocalDateTime.of(2026, 12, 23, 12, 0));

        assertEquals(0L, overview.totalRuns());
        assertEquals(7, overview.trendBuckets().size());
        verify(runMapper, never()).selectOverviewTotals(any(), any(), any());
        verify(runMapper, never()).selectOverviewTrendBuckets(any(), any(), any(), anyBoolean());
        verify(runMapper, never()).selectOverviewTopAgents(any(), any(), any(), eq(20));
    }
}
