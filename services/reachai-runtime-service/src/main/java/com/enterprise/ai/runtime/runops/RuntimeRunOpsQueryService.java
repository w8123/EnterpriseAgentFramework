package com.enterprise.ai.runtime.runops;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsTotals;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsComparisonView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsDetailView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsDiagnosticsView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsDiffItemView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsExecutionPathItemView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsGuardDecisionView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsGuardDiffView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsOverviewAgentView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsOverviewProjectView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsOverviewTrendBucketView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsOverviewView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsSnapshotView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsSpanDiffView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsSpanView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsSummaryView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsToolCallView;
import com.enterprise.ai.runtime.runops.RuntimeRunOpsViews.RuntimeRunOpsToolDiffView;
import com.enterprise.ai.runtime.trace.RuntimeTraceRecordQuery;
import com.enterprise.ai.runtime.trace.RuntimeTraceRecords;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

import static com.enterprise.ai.runtime.runops.RuntimeRunOpsFailurePolicy.isRunFailureStatus;
import static com.enterprise.ai.runtime.runops.RuntimeRunOpsFailurePolicy.isSpanFailureStatus;

@Service
@RequiredArgsConstructor
public class RuntimeRunOpsQueryService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final RuntimeRunMapper runMapper;
    private final RuntimeTraceRecordQuery traceRecordQuery;
    private final RuntimeGuardDecisionLogMapper guardDecisionMapper;
    private final ObjectMapper objectMapper;
    private final RuntimeRunOpsDiagnosticsCalculator diagnosticsCalculator = new RuntimeRunOpsDiagnosticsCalculator();

    public RuntimeRunOpsDetailView detail(String traceId) {
        return detail(traceId, new LambdaQueryWrapper<>());
    }

    public RuntimeRunOpsDetailView workflowDetail(String workflowId, Long projectId, String projectCode, String traceId) {
        var scope = new LambdaQueryWrapper<RuntimeRunEntity>();
        scopeWorkflow(scope, workflowId, projectId, projectCode);
        return detail(traceId, scope);
    }

    public List<RuntimeRunOpsSummaryView> recentWorkflow(String workflowId, Long projectId, String projectCode,
                                                        int limit, int days) {
        return findRecentRuns(query -> {
            scopeWorkflow(query, workflowId, projectId, projectCode);
            query.isNotNull(RuntimeRunEntity::getTraceId)
                    .ge(RuntimeRunEntity::getStartedAt, LocalDateTime.now().minusDays(safeDays(days)));
        }, safeLimit(limit), false).stream().map(this::toSummary).toList();
    }

    private void scopeWorkflow(LambdaQueryWrapper<RuntimeRunEntity> query, String workflowId,
                               Long projectId, String projectCode) {
        query.eq(RuntimeRunEntity::getRunType, "WORKFLOW")
                .eq(RuntimeRunEntity::getWorkflowId, requiredText(workflowId, "workflowId 不能为空"));
        if (projectId == null && projectCode == null) {
            query.isNull(RuntimeRunEntity::getProjectId).isNull(RuntimeRunEntity::getProjectCode);
        } else {
            if (projectId == null || projectId <= 0) throw new IllegalArgumentException("Workflow projectId is required");
            query.eq(RuntimeRunEntity::getProjectId, projectId)
                    .eq(RuntimeRunEntity::getProjectCode, requiredText(projectCode, "Workflow projectCode is required"));
        }
    }

    private RuntimeRunOpsDetailView detail(String traceId, LambdaQueryWrapper<RuntimeRunEntity> query) {
        String normalizedTraceId = requiredText(traceId, "traceId 不能为空");
        RuntimeRunEntity run = runMapper.selectOne(query.eq(RuntimeRunEntity::getTraceId, normalizedTraceId)
                .last("limit 1"));
        if (run == null) {
            throw new IllegalArgumentException("RunOps 运行记录不存在: " + normalizedTraceId);
        }

        RuntimeTraceRecords records = traceRecordQuery.findRecords(normalizedTraceId);
        List<RuntimeGuardDecisionLogEntity> guardDecisions = findGuardDecisions(normalizedTraceId);
        return detailView(run, records, guardDecisions);
    }

    private RuntimeRunOpsDetailView detailView(RuntimeRunEntity run, RuntimeTraceRecords records,
                                               List<RuntimeGuardDecisionLogEntity> guardDecisions) {
        RuntimeRunOpsSummaryView summary = toSummary(run);
        List<RuntimeRunOpsSpanView> spanViews = records.spans().stream().map(this::toSpanView).toList();
        var outcomes = new RuntimeRunOpsToolOutcomeResolver(objectMapper, records.spans());
        List<RuntimeRunOpsToolCallView> toolViews = records.toolCalls().stream()
                .map(tool -> toToolCallView(tool, outcomes.resolve(tool))).toList();
        List<RuntimeRunOpsGuardDecisionView> guardViews = guardDecisions.stream()
                .map(this::toGuardDecisionView)
                .toList();
        return new RuntimeRunOpsDetailView(
                summary,
                spanViews,
                toolViews,
                guardViews,
                snapshot(run),
                executionPath(spanViews),
                repairHints(summary, spanViews, toolViews, guardViews));
    }

    /** sessionId 精确匹配，供运行中心按对话查看每一轮运行。 */
    public List<RuntimeRunOpsSummaryView> recent(String projectCode,
                                                 String status,
                                                 String runType,
                                                 String entryType,
                                                 String agentId,
                                                 String userId,
                                                 String sessionId,
                                                 String keyword,
                                                 int limit,
                                                 int days) {
        var filter = recentFilter(projectCode, status, runType, entryType, agentId, userId, sessionId, keyword, days);
        return findRecentRuns(filter, safeLimit(limit), false).stream().map(this::toSummary).toList();
    }

    /**
     * 每个会话的运行统计（轮次、失败轮次、最近状态），供运行中心对话列表标出出错的对话。
     * 只统计 Agent 根运行；会话 ID 最多 100 个。
     */
    public List<RuntimeSessionRunStatsView> sessionStats(List<String> sessionIds, int days) {
        List<String> ids = sessionIds == null ? List.of() : sessionIds.stream()
                .filter(StringUtils::hasText)
                .map(String::trim)
                .distinct()
                .limit(100)
                .toList();
        if (ids.isEmpty()) return List.of();
        return safeList(runMapper.selectSessionRunStats(ids, LocalDateTime.now().minusDays(safeDays(days))));
    }

    /** 嵌入式对话按人汇总（最近 days 天，最多 90 天）；projectCode 为空时统计全部业务系统。 */
    public List<RuntimeEmbedUserUsageView> embedUserUsage(String projectCode, int days) {
        String project = StringUtils.hasText(projectCode) ? projectCode.trim() : null;
        return safeList(runMapper.selectEmbedUserUsage(LocalDateTime.now().minusDays(safeDays(days)), project));
    }

    /**
     * 运营概览全量聚合统计（不受列表 100 条上限截断）。
     * {@code projectCodes == null} 表示全局授权（含未归属项目）；非 null 仅统计指定项目列表。
     */
    public RuntimeRunOpsOverviewView overview(List<String> projectCodes, int days) {
        return overview(projectCodes, days, LocalDateTime.now());
    }

    public RuntimeRunOpsOverviewView overview(List<String> projectCodes, int days, LocalDateTime asOf) {
        LocalDateTime effectiveNow = asOf == null ? LocalDateTime.now() : asOf;
        int normalizedDays = Math.max(1, Math.min(days <= 0 ? 1 : days, 90));
        boolean hourly = normalizedDays == 1;
        LocalDateTime windowStart = hourly
                ? effectiveNow.truncatedTo(java.time.temporal.ChronoUnit.HOURS).minusHours(23)
                : effectiveNow.toLocalDate().minusDays(normalizedDays - 1L).atStartOfDay();
        int bucketCount = hourly ? 24 : normalizedDays;

        record BucketCoord(int year, int month, int day, int hour) {}
        List<LocalDateTime> bucketTimes = new ArrayList<>(bucketCount);
        Map<BucketCoord, Integer> bucketIndexByCoord = new HashMap<>(bucketCount * 2);
        for (int i = 0; i < bucketCount; i++) {
            LocalDateTime bucketTime = hourly ? windowStart.plusHours(i) : windowStart.plusDays(i);
            bucketTimes.add(bucketTime);
            bucketIndexByCoord.put(new BucketCoord(
                    bucketTime.getYear(),
                    bucketTime.getMonthValue(),
                    bucketTime.getDayOfMonth(),
                    hourly ? bucketTime.getHour() : 0), i);
        }

        List<String> filterProjects = null;
        if (projectCodes != null) {
            filterProjects = projectCodes.stream()
                    .filter(StringUtils::hasText)
                    .map(String::trim)
                    .distinct()
                    .toList();
            if (filterProjects.isEmpty()) {
                List<RuntimeRunOpsOverviewTrendBucketView> emptyBuckets = new ArrayList<>(bucketCount);
                for (LocalDateTime bucketTime : bucketTimes) {
                    emptyBuckets.add(new RuntimeRunOpsOverviewTrendBucketView(
                            formatOverviewBucketKey(bucketTime, hourly),
                            formatOverviewBucketLabel(bucketTime, hourly),
                            0L, 0L, 0L, 0L, 0L));
                }
                return new RuntimeRunOpsOverviewView(
                        normalizedDays, windowStart, effectiveNow,
                        0L, 0L, 0L, 0L,
                        0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L,
                        0L, 0L, 0L, 0L,
                        emptyBuckets, List.of(), List.of());
            }
        }

        RuntimeRunMapper.OverviewTotalsRow totals = runMapper.selectOverviewTotals(
                windowStart, effectiveNow, filterProjects);
        if (totals == null) {
            totals = new RuntimeRunMapper.OverviewTotalsRow(
                    0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L);
        }
        Long activeSuspendedRaw = runMapper.selectActiveSuspendedCount(filterProjects);
        long activeSuspendedRuns = activeSuspendedRaw == null ? 0L : Math.max(0L, activeSuspendedRaw);

        long[] bucketRuns = new long[bucketCount];
        long[] bucketTokens = new long[bucketCount];
        long[] bucketUsers = new long[bucketCount];
        long[] bucketCompleted = new long[bucketCount];
        long[] bucketTerminal = new long[bucketCount];
        for (RuntimeRunMapper.OverviewBucketRow row : safeList(
                runMapper.selectOverviewTrendBuckets(windowStart, effectiveNow, filterProjects, hourly))) {
            Integer idx = bucketIndexByCoord.get(new BucketCoord(
                    row.bucketYear(), row.bucketMonth(), row.bucketDay(), hourly ? row.bucketHour() : 0));
            if (idx != null) {
                bucketRuns[idx] = Math.max(0L, row.runs());
                bucketTokens[idx] = Math.max(0L, row.tokens());
                bucketUsers[idx] = Math.max(0L, row.users());
                bucketCompleted[idx] = Math.max(0L, row.completed());
                bucketTerminal[idx] = Math.max(0L, row.terminal());
            }
        }
        List<RuntimeRunOpsOverviewTrendBucketView> trendBuckets = new ArrayList<>(bucketCount);
        for (int i = 0; i < bucketCount; i++) {
            LocalDateTime bucketTime = bucketTimes.get(i);
            trendBuckets.add(new RuntimeRunOpsOverviewTrendBucketView(
                    formatOverviewBucketKey(bucketTime, hourly),
                    formatOverviewBucketLabel(bucketTime, hourly),
                    bucketRuns[i], bucketTokens[i], bucketUsers[i],
                    bucketCompleted[i], bucketTerminal[i]));
        }

        List<RuntimeRunOpsOverviewAgentView> topAgents = safeList(
                runMapper.selectOverviewTopAgents(windowStart, effectiveNow, filterProjects, 20))
                .stream()
                .map(row -> new RuntimeRunOpsOverviewAgentView(
                        row.agentKey(),
                        row.agentId(),
                        row.agentKeySlug(),
                        row.agentName(),
                        row.projectCode(),
                        Math.max(0L, row.runs()),
                        Math.max(0L, row.completed()),
                        Math.max(0L, row.terminal())))
                .toList();

        List<RuntimeRunMapper.OverviewProjectRow> projectRows = safeList(
                runMapper.selectOverviewProjects(windowStart, effectiveNow, filterProjects));
        Map<String, long[]> projectSeriesMap = new HashMap<>();
        if (!projectRows.isEmpty()) {
            for (RuntimeRunMapper.OverviewProjectBucketRow row : safeList(
                    runMapper.selectOverviewProjectBuckets(windowStart, effectiveNow, filterProjects, hourly))) {
                if (!StringUtils.hasText(row.projectCode())) continue;
                Integer idx = bucketIndexByCoord.get(new BucketCoord(
                        row.bucketYear(), row.bucketMonth(), row.bucketDay(), hourly ? row.bucketHour() : 0));
                if (idx != null) {
                    projectSeriesMap.computeIfAbsent(row.projectCode().trim(), ignored -> new long[bucketCount])[idx]
                            = Math.max(0L, row.runs());
                }
            }
        }
        List<RuntimeRunOpsOverviewProjectView> projects = projectRows.stream()
                .filter(row -> StringUtils.hasText(row.projectCode()))
                .map(row -> {
                    String code = row.projectCode().trim();
                    long[] rawSeries = projectSeriesMap.get(code);
                    List<Long> series = new ArrayList<>(bucketCount);
                    for (int i = 0; i < bucketCount; i++) {
                        series.add(rawSeries == null ? 0L : rawSeries[i]);
                    }
                    return new RuntimeRunOpsOverviewProjectView(
                            code,
                            Math.max(0L, row.runs()),
                            Math.max(0L, row.users()),
                            Math.max(0L, row.tokens()),
                            Math.max(0L, row.recordedTokenRuns()),
                            Math.max(0L, row.completed()),
                            Math.max(0L, row.terminal()),
                            series);
                })
                .toList();

        long totalRuns = Math.max(0L, totals.totalRuns());
        long agentRuns = Math.max(0L, totals.agentRuns());
        long workflowRuns = Math.max(0L, totals.workflowRuns());
        long otherRuns = Math.max(0L, totalRuns - agentRuns - workflowRuns);

        return new RuntimeRunOpsOverviewView(
                normalizedDays,
                windowStart,
                effectiveNow,
                totalRuns,
                agentRuns,
                workflowRuns,
                otherRuns,
                Math.max(0L, totals.completedRuns()),
                Math.max(0L, totals.failedRuns()),
                Math.max(0L, totals.timedOutRuns()),
                Math.max(0L, totals.cancelledRuns()),
                Math.max(0L, totals.runningRuns()),
                Math.max(0L, totals.windowSuspendedRuns()),
                activeSuspendedRuns,
                Math.max(0L, totals.guardDeniedCount()),
                Math.max(0L, totals.distinctUsers()),
                Math.max(0L, totals.identifiedRuns()),
                Math.max(0L, totals.recordedTokens()),
                Math.max(0L, totals.recordedTokenRuns()),
                trendBuckets,
                topAgents,
                projects);
    }

    private static String formatOverviewBucketKey(LocalDateTime bucketTime, boolean hourly) {
        return hourly
                ? String.format("%04d-%02d-%02dT%02d:00",
                        bucketTime.getYear(), bucketTime.getMonthValue(), bucketTime.getDayOfMonth(), bucketTime.getHour())
                : bucketTime.toLocalDate().toString();
    }

    private static String formatOverviewBucketLabel(LocalDateTime bucketTime, boolean hourly) {
        return hourly
                ? String.format("%02d:00", bucketTime.getHour())
                : String.format("%02d-%02d", bucketTime.getMonthValue(), bucketTime.getDayOfMonth());
    }

    private Consumer<LambdaQueryWrapper<RuntimeRunEntity>> recentFilter(
            String projectCode, String status, String runType, String entryType,
            String agentId, String userId, String sessionId, String keyword, int days) {
        LocalDateTime since = LocalDateTime.now().minusDays(safeDays(days));
        String canonicalStatus = StringUtils.hasText(status) ? RuntimeRunStatus.parse(status).name() : null;
        return wrapper -> wrapper.isNotNull(RuntimeRunEntity::getTraceId)
                .ge(RuntimeRunEntity::getStartedAt, since)
                .eq(StringUtils.hasText(projectCode), RuntimeRunEntity::getProjectCode, trim(projectCode))
                .eq(StringUtils.hasText(canonicalStatus), RuntimeRunEntity::getStatus, canonicalStatus)
                .eq(StringUtils.hasText(runType), RuntimeRunEntity::getRunType, upper(runType))
                .eq(StringUtils.hasText(entryType), RuntimeRunEntity::getEntryType, upper(entryType))
                .eq(StringUtils.hasText(agentId), RuntimeRunEntity::getAgentId, trim(agentId))
                .eq(StringUtils.hasText(userId), RuntimeRunEntity::getUserId, trim(userId))
                .eq(StringUtils.hasText(sessionId), RuntimeRunEntity::getSessionId, trim(sessionId))
                .and(StringUtils.hasText(keyword), search -> search
                        .like(RuntimeRunEntity::getTraceId, trim(keyword))
                        .or().like(RuntimeRunEntity::getAgentId, trim(keyword))
                        .or().like(RuntimeRunEntity::getAgentKeySlug, trim(keyword))
                        .or().like(RuntimeRunEntity::getAgentName, trim(keyword))
                        .or().like(RuntimeRunEntity::getWorkflowId, trim(keyword))
                        .or().like(RuntimeRunEntity::getWorkflowKeySlug, trim(keyword))
                        .or().like(RuntimeRunEntity::getWorkflowName, trim(keyword))
                        .or().like(RuntimeRunEntity::getErrorCode, trim(keyword))
                        .or().like(RuntimeRunEntity::getErrorMessage, trim(keyword))
                        .or().like(RuntimeRunEntity::getUserId, trim(keyword))
                        .or().like(RuntimeRunEntity::getExternalUserId, trim(keyword))
                        .or().eq(RuntimeRunEntity::getSessionId, trim(keyword)));
    }

    private List<RuntimeRunEntity> findRecentRuns(Consumer<LambdaQueryWrapper<RuntimeRunEntity>> filter,
                                                 int limit, boolean includeSnapshot) {
        LambdaQueryWrapper<RuntimeRunEntity> wrapper = includeSnapshot ? new LambdaQueryWrapper<>() : withoutSnapshot();
        filter.accept(wrapper);
        wrapper.orderByDesc(RuntimeRunEntity::getStartedAt)
                .orderByDesc(RuntimeRunEntity::getId)
                .last("limit " + limit);
        return safeList(runMapper.selectList(wrapper));
    }

    private RuntimeRunOpsTotals completeTotals(List<RuntimeRunEntity> runs) {
        long failed = runs.stream().filter(row -> "FAILED".equals(row.getStatus())
                || "TIMED_OUT".equals(row.getStatus())).count();
        long approvals = runs.stream().filter(row -> "SUSPENDED".equals(row.getStatus())
                && "APPROVAL".equals(row.getSuspensionReason())).count();
        var latency = runs.stream().map(RuntimeRunEntity::getLatencyMs)
                .filter(Objects::nonNull).mapToInt(Integer::intValue).average();
        return new RuntimeRunOpsTotals(runs.size(), failed, approvals,
                latency.isPresent() ? Math.round(latency.getAsDouble()) : null);
    }

    private RuntimeRunOpsTotals matchingTotals(Consumer<LambdaQueryWrapper<RuntimeRunEntity>> filter) {
        var aggregate = new QueryWrapper<RuntimeRunEntity>().select(
                "COUNT(*) AS runs",
                "COUNT(CASE WHEN status IN ('FAILED', 'TIMED_OUT') THEN 1 END) AS failed",
                "COUNT(CASE WHEN status = 'SUSPENDED' AND suspension_reason = 'APPROVAL' THEN 1 END) AS waitingApproval",
                "AVG(latency_ms) AS averageLatencyMs").lambda();
        filter.accept(aggregate);
        var rows = runMapper.selectMaps(aggregate);
        if (rows.isEmpty()) return null;
        var totals = new java.util.TreeMap<String, Object>(String.CASE_INSENSITIVE_ORDER);
        totals.putAll(rows.get(0));
        return new RuntimeRunOpsTotals(((Number) totals.get("runs")).longValue(),
                ((Number) totals.get("failed")).longValue(), ((Number) totals.get("waitingApproval")).longValue(),
                totals.get("averageLatencyMs") instanceof Number ms ? Math.round(ms.doubleValue()) : null);
    }

    /** 列表只做摘要，不读每行几十 KB 的 snapshot_json；详情与诊断仍读完整行。 */
    private static LambdaQueryWrapper<RuntimeRunEntity> withoutSnapshot() {
        return new LambdaQueryWrapper<RuntimeRunEntity>()
                .select(RuntimeRunEntity.class, field -> !"snapshot_json".equals(field.getColumn()));
    }

    public RuntimeRunOpsComparisonView compare(String baselineTraceId, String candidateTraceId) {
        RuntimeRunOpsDetailView baseline = detail(baselineTraceId);
        RuntimeRunOpsDetailView candidate = detail(candidateTraceId);
        return new RuntimeRunOpsComparisonView(
                baseline.summary(),
                candidate.summary(),
                summaryDiffs(baseline.summary(), candidate.summary()),
                spanDiffs(baseline.spans(), candidate.spans()),
                toolDiffs(baseline.toolCalls(), candidate.toolCalls()),
                guardDiffs(baseline.guardDecisions(), candidate.guardDecisions()));
    }

    public RuntimeRunOpsDiagnosticsView diagnostics(String projectCode,
                                                     String status,
                                                     String runType,
                                                     String entryType,
                                                     String agentId,
                                                     String userId,
                                                     String keyword,
                                                     int limit,
                                                     int days) {
        var filter = recentFilter(projectCode, status, runType, entryType, agentId, userId, null, keyword, days);
        int sampleLimit = safeLimit(limit);
        // One look-ahead row distinguishes a complete result from a truncated sample.
        // Only the latter needs a separate aggregate. Never load child evidence past the sample.
        List<RuntimeRunEntity> matched = findRecentRuns(filter, sampleLimit + 1, true);
        if (matched.isEmpty()) return new RuntimeRunOpsDiagnosticsView(
                List.of(), List.of(), new RuntimeRunOpsTotals(0, 0, 0, null));
        boolean truncated = matched.size() > sampleLimit;
        List<RuntimeRunEntity> runs = truncated ? matched.subList(0, sampleLimit) : matched;
        RuntimeRunOpsTotals totals = truncated ? matchingTotals(filter) : completeTotals(runs);
        List<String> traceIds = runs.stream().map(RuntimeRunEntity::getTraceId).distinct().toList();
        Map<String, RuntimeTraceRecords> records = traceRecordQuery.findRecordsByTraceIds(traceIds);
        Map<String, List<RuntimeGuardDecisionLogEntity>> guards = new HashMap<>();
        for (RuntimeGuardDecisionLogEntity guard : guardDecisionMapper.selectForTraceIds(traceIds)) {
            guards.computeIfAbsent(guard.getTraceId(), ignored -> new ArrayList<>()).add(guard);
        }
        List<RuntimeRunOpsDetailView> details = runs.stream()
                .map(run -> detailView(run, records.get(run.getTraceId()),
                        guards.getOrDefault(run.getTraceId(), List.of())))
                .toList();
        var diagnostics = diagnosticsCalculator.calculate(details);
        return new RuntimeRunOpsDiagnosticsView(diagnostics.failureClusters(), diagnostics.versionComparisons(), totals);
    }

    private List<RuntimeGuardDecisionLogEntity> findGuardDecisions(String traceId) {
        return safeList(guardDecisionMapper.selectList(new LambdaQueryWrapper<RuntimeGuardDecisionLogEntity>()
                .eq(RuntimeGuardDecisionLogEntity::getTraceId, traceId)
                .orderByAsc(RuntimeGuardDecisionLogEntity::getCreatedAt)
                .orderByAsc(RuntimeGuardDecisionLogEntity::getId)
                .last("limit 500")));
    }

    private RuntimeRunOpsSummaryView toSummary(RuntimeRunEntity run) {
        return new RuntimeRunOpsSummaryView(
                run.getTraceId(),
                run.getRunType(),
                run.getEntryType(),
                RuntimeRunStatus.parse(run.getStatus()).name(),
                resolvedSuspensionReason(run),
                run.getProjectCode(),
                run.getTenantId(),
                run.getSessionId(),
                run.getUserId(),
                run.getAgentId(),
                run.getAgentKeySlug(),
                run.getAgentName(),
                run.getAgentConfigVersionId(),
                run.getAgentConfigVersion(),
                run.getWorkflowId(),
                run.getWorkflowKeySlug(),
                run.getWorkflowName(),
                run.getWorkflowVersionId(),
                run.getWorkflowVersion(),
                run.getRuntimeType(),
                run.getInputSummary(),
                run.getOutputSummary(),
                run.getErrorCode(),
                run.getErrorMessage(),
                run.getStartedAt(),
                run.getEndedAt(),
                safeInt(run.getLatencyMs()),
                safeInt(run.getTokenCost()),
                safeInt(run.getPlanCount()),
                safeInt(run.getReplanCount()),
                safeInt(run.getWorkflowCallCount()),
                safeInt(run.getToolCallCount()),
                safeInt(run.getGuardDenyCount()),
                safeInt(run.getApprovalCount()),
                run.getReplayOfTraceId(),
                parseMap(run.getMetadataJson()));
    }

    private String resolvedSuspensionReason(RuntimeRunEntity run) {
        if (StringUtils.hasText(run.getSuspensionReason())) {
            return run.getSuspensionReason().trim().toUpperCase();
        }
        return null;
    }

    private RuntimeRunOpsSpanView toSpanView(RuntimeTraceRecords.Span span) {
        return new RuntimeRunOpsSpanView(
                span.id(),
                span.spanId(),
                span.parentSpanId(),
                span.spanType(),
                span.runtimeType(),
                span.nodeId(),
                span.toolName(),
                span.status(),
                span.inputSummary(),
                span.outputSummary(),
                parseMap(span.metadataJson()),
                span.errorCode(),
                span.errorMessage(),
                safeInt(span.latencyMs()),
                safeInt(span.tokenCost()),
                span.startedAt(),
                span.endedAt());
    }

    private RuntimeRunOpsToolCallView toToolCallView(RuntimeTraceRecords.ToolCall tool,
                                                    RuntimeRunOpsToolOutcomeResolver.Outcome outcome) {
        return new RuntimeRunOpsToolCallView(
                tool.id(),
                tool.toolName(),
                tool.agentName(),
                tool.sessionId(),
                tool.userId(),
                tool.intentType(),
                tool.projectCode(),
                Boolean.TRUE.equals(tool.success()),
                tool.argsJson(),
                tool.resultSummary(),
                tool.errorCode(),
                safeInt(tool.elapsedMs()),
                safeInt(tool.tokenCost()),
                tool.createTime(), outcome.status(), outcome.sourceSpanId());
    }

    private RuntimeRunOpsGuardDecisionView toGuardDecisionView(RuntimeGuardDecisionLogEntity guard) {
        return new RuntimeRunOpsGuardDecisionView(
                guard.getId(),
                guard.getDecisionType(),
                guard.getTargetKind(),
                guard.getTargetName(),
                guard.getDecision(),
                guard.getReason(),
                parseMap(guard.getMetadataJson()),
                guard.getCreatedAt());
    }

    private RuntimeRunOpsSnapshotView snapshot(RuntimeRunEntity run) {
        if (!StringUtils.hasText(run.getSnapshotJson())) {
            return null;
        }
        return new RuntimeRunOpsSnapshotView(
                run.getRunType(),
                run.getAgentId(),
                run.getAgentKeySlug(),
                run.getAgentName(),
                run.getAgentConfigVersionId(),
                run.getAgentConfigVersion(),
                run.getWorkflowId(),
                run.getWorkflowKeySlug(),
                run.getWorkflowName(),
                run.getWorkflowVersionId(),
                run.getWorkflowVersion(),
                run.getRuntimeType(),
                parseMap(run.getSnapshotJson()));
    }

    private List<RuntimeRunOpsExecutionPathItemView> executionPath(List<RuntimeRunOpsSpanView> spans) {
        Map<String, RuntimeRunOpsSpanView> bySpanId = new HashMap<>();
        for (RuntimeRunOpsSpanView span : spans) {
            if (StringUtils.hasText(span.spanId())) {
                bySpanId.put(span.spanId(), span);
            }
        }
        Map<String, Integer> depthCache = new HashMap<>();
        List<RuntimeRunOpsExecutionPathItemView> path = new ArrayList<>();
        for (RuntimeRunOpsSpanView span : spans) {
            Map<String, Object> metadata = span.metadata() == null ? Map.of() : span.metadata();
            RuntimeRunOpsSpanView parent = StringUtils.hasText(span.parentSpanId())
                    ? bySpanId.get(span.parentSpanId())
                    : null;
            path.add(new RuntimeRunOpsExecutionPathItemView(
                    span.spanId(),
                    span.parentSpanId(),
                    spanDepth(span, bySpanId, depthCache, new HashSet<>()),
                    span.spanType(),
                    spanLabel(span),
                    span.status(),
                    span.nodeId(),
                    span.toolName(),
                    span.runtimeType(),
                    firstText(text(metadata.get("fromNodeId")), parent == null ? null : parent.nodeId()),
                    firstText(text(metadata.get("toNodeId")), span.nodeId()),
                    text(metadata.get("condition")),
                    text(metadata.get("route")),
                    firstText(text(metadata.get("workflowStatus")), span.status()),
                    text(metadata.get("interactionId")),
                    span.startedAt(),
                    span.endedAt()));
        }
        return path;
    }

    private int spanDepth(RuntimeRunOpsSpanView span,
                          Map<String, RuntimeRunOpsSpanView> bySpanId,
                          Map<String, Integer> cache,
                          Set<String> visiting) {
        if (span == null || !StringUtils.hasText(span.spanId())) {
            return 0;
        }
        Integer cached = cache.get(span.spanId());
        if (cached != null) {
            return cached;
        }
        if (!visiting.add(span.spanId())) {
            return 0;
        }
        RuntimeRunOpsSpanView parent = StringUtils.hasText(span.parentSpanId())
                ? bySpanId.get(span.parentSpanId())
                : null;
        int depth = parent == null ? 0 : 1 + spanDepth(parent, bySpanId, cache, visiting);
        visiting.remove(span.spanId());
        cache.put(span.spanId(), depth);
        return depth;
    }

    private String spanLabel(RuntimeRunOpsSpanView span) {
        Map<String, Object> metadata = span.metadata() == null ? Map.of() : span.metadata();
        String type = upper(span.spanType());
        if ("SUPERVISOR".equals(type)) {
            return firstText(text(metadata.get("agentName")), "Supervisor");
        }
        if ("PLAN".equals(type)) {
            return "Plan";
        }
        if ("REPLAN".equals(type)) {
            return "Replan";
        }
        if ("WORKFLOW_TOOL".equals(type)) {
            return firstText(text(metadata.get("workflowName")), text(metadata.get("workflowKeySlug")),
                    span.toolName(), "Workflow Tool");
        }
        if (type != null && type.startsWith("WORKFLOW")) {
            return firstText(span.nodeId(), span.toolName(), text(metadata.get("workflowName")), span.spanType());
        }
        return firstText(span.nodeId(), span.toolName(), span.spanType(), span.spanId());
    }

    private List<String> repairHints(RuntimeRunOpsSummaryView summary,
                                     List<RuntimeRunOpsSpanView> spans,
                                     List<RuntimeRunOpsToolCallView> tools,
                                     List<RuntimeRunOpsGuardDecisionView> guards) {
        boolean failed = isRunFailureStatus(summary.status())
                || spans.stream().anyMatch(span -> isSpanFailureStatus(span.status()))
                || tools.stream().anyMatch(RuntimeRunOpsFailurePolicy::isToolFailure)
                || guards.stream().anyMatch(RuntimeRunOpsFailurePolicy::isDenied);
        if (!failed) {
            if (tools.stream().anyMatch(tool -> "UNKNOWN".equals(tool.status())
                    || "COMPLETED".equals(summary.status()) && "WAITING_USER".equals(tool.status()))) {
                return List.of("部分调用的最终状态尚未确认，请核对关联追踪。");
            }
            return List.of();
        }
        List<String> hints = new ArrayList<>();
        if (StringUtils.hasText(summary.errorCode())) {
            hints.add("先按根运行错误码 " + summary.errorCode() + " 定位失败阶段。");
        }
        if (spans.stream().anyMatch(span -> isSpanFailureStatus(span.status()))) {
            hints.add("检查 executionPath 中失败的 Supervisor、Workflow Tool 或 Workflow Node span。");
        }
        if (tools.stream().anyMatch(RuntimeRunOpsFailurePolicy::isToolFailure)) {
            hints.add("检查失败 Tool 调用的参数、ACL、目标服务和错误码。");
        }
        if (guards.stream().anyMatch(RuntimeRunOpsFailurePolicy::isDenied)) {
            hints.add("检查 Guard 拒绝原因以及调用身份和策略配置。");
        }
        return hints;
    }

    private List<RuntimeRunOpsDiffItemView> summaryDiffs(RuntimeRunOpsSummaryView baseline,
                                                         RuntimeRunOpsSummaryView candidate) {
        List<RuntimeRunOpsDiffItemView> diffs = new ArrayList<>();
        addDiff(diffs, "runType", baseline.runType(), candidate.runType());
        addDiff(diffs, "entryType", baseline.entryType(), candidate.entryType());
        addDiff(diffs, "status", baseline.status(), candidate.status());
        addDiff(diffs, "suspensionReason", baseline.suspensionReason(), candidate.suspensionReason());
        addDiff(diffs, "agentId", baseline.agentId(), candidate.agentId());
        addDiff(diffs, "agentConfigVersionId", baseline.agentConfigVersionId(), candidate.agentConfigVersionId());
        addDiff(diffs, "workflowId", baseline.workflowId(), candidate.workflowId());
        addDiff(diffs, "workflowVersionId", baseline.workflowVersionId(), candidate.workflowVersionId());
        addDiff(diffs, "runtimeType", baseline.runtimeType(), candidate.runtimeType());
        addDiff(diffs, "latencyMs", baseline.latencyMs(), candidate.latencyMs());
        addDiff(diffs, "tokenCost", baseline.tokenCost(), candidate.tokenCost());
        addDiff(diffs, "planCount", baseline.planCount(), candidate.planCount());
        addDiff(diffs, "replanCount", baseline.replanCount(), candidate.replanCount());
        addDiff(diffs, "workflowCallCount", baseline.workflowCallCount(), candidate.workflowCallCount());
        addDiff(diffs, "toolCallCount", baseline.toolCallCount(), candidate.toolCallCount());
        addDiff(diffs, "guardDenyCount", baseline.guardDenyCount(), candidate.guardDenyCount());
        addDiff(diffs, "approvalCount", baseline.approvalCount(), candidate.approvalCount());
        addDiff(diffs, "errorCode", baseline.errorCode(), candidate.errorCode());
        return diffs;
    }

    private List<RuntimeRunOpsSpanDiffView> spanDiffs(List<RuntimeRunOpsSpanView> baseline,
                                                      List<RuntimeRunOpsSpanView> candidate) {
        Map<String, RuntimeRunOpsSpanView> left = indexSpans(baseline);
        Map<String, RuntimeRunOpsSpanView> right = indexSpans(candidate);
        LinkedHashSet<String> keys = unionKeys(left, right);
        List<RuntimeRunOpsSpanDiffView> result = new ArrayList<>();
        for (String key : keys) {
            RuntimeRunOpsSpanView baselineSpan = left.get(key);
            RuntimeRunOpsSpanView candidateSpan = right.get(key);
            List<RuntimeRunOpsDiffItemView> diffs = new ArrayList<>();
            if (baselineSpan == null || candidateSpan == null) {
                diffs.add(new RuntimeRunOpsDiffItemView("presence", baselineSpan != null, candidateSpan != null, true));
            } else {
                addDiff(diffs, "status", baselineSpan.status(), candidateSpan.status());
                addDiff(diffs, "latencyMs", baselineSpan.latencyMs(), candidateSpan.latencyMs());
                addDiff(diffs, "tokenCost", baselineSpan.tokenCost(), candidateSpan.tokenCost());
                addDiff(diffs, "errorCode", baselineSpan.errorCode(), candidateSpan.errorCode());
                addDiff(diffs, "outputSummary", baselineSpan.outputSummary(), candidateSpan.outputSummary());
            }
            result.add(new RuntimeRunOpsSpanDiffView(
                    key, baselineSpan, candidateSpan, diffs, hasChanged(diffs)));
        }
        return result;
    }

    private List<RuntimeRunOpsToolDiffView> toolDiffs(List<RuntimeRunOpsToolCallView> baseline,
                                                      List<RuntimeRunOpsToolCallView> candidate) {
        Map<String, RuntimeRunOpsToolCallView> left = indexTools(baseline);
        Map<String, RuntimeRunOpsToolCallView> right = indexTools(candidate);
        LinkedHashSet<String> keys = unionKeys(left, right);
        List<RuntimeRunOpsToolDiffView> result = new ArrayList<>();
        for (String key : keys) {
            RuntimeRunOpsToolCallView baselineTool = left.get(key);
            RuntimeRunOpsToolCallView candidateTool = right.get(key);
            List<RuntimeRunOpsDiffItemView> diffs = new ArrayList<>();
            if (baselineTool == null || candidateTool == null) {
                diffs.add(new RuntimeRunOpsDiffItemView("presence", baselineTool != null, candidateTool != null, true));
            } else {
                addDiff(diffs, "success", baselineTool.success(), candidateTool.success());
                addDiff(diffs, "status", baselineTool.status(), candidateTool.status());
                addDiff(diffs, "errorCode", baselineTool.errorCode(), candidateTool.errorCode());
                addDiff(diffs, "elapsedMs", baselineTool.elapsedMs(), candidateTool.elapsedMs());
                addDiff(diffs, "resultSummary", baselineTool.resultSummary(), candidateTool.resultSummary());
            }
            result.add(new RuntimeRunOpsToolDiffView(
                    key, baselineTool, candidateTool, diffs, hasChanged(diffs)));
        }
        return result;
    }

    private List<RuntimeRunOpsGuardDiffView> guardDiffs(List<RuntimeRunOpsGuardDecisionView> baseline,
                                                        List<RuntimeRunOpsGuardDecisionView> candidate) {
        Map<String, RuntimeRunOpsGuardDecisionView> left = indexGuards(baseline);
        Map<String, RuntimeRunOpsGuardDecisionView> right = indexGuards(candidate);
        LinkedHashSet<String> keys = unionKeys(left, right);
        List<RuntimeRunOpsGuardDiffView> result = new ArrayList<>();
        for (String key : keys) {
            RuntimeRunOpsGuardDecisionView baselineGuard = left.get(key);
            RuntimeRunOpsGuardDecisionView candidateGuard = right.get(key);
            List<RuntimeRunOpsDiffItemView> diffs = new ArrayList<>();
            if (baselineGuard == null || candidateGuard == null) {
                diffs.add(new RuntimeRunOpsDiffItemView("presence", baselineGuard != null, candidateGuard != null, true));
            } else {
                addDiff(diffs, "decision", baselineGuard.decision(), candidateGuard.decision());
                addDiff(diffs, "reason", baselineGuard.reason(), candidateGuard.reason());
            }
            result.add(new RuntimeRunOpsGuardDiffView(
                    key, baselineGuard, candidateGuard, diffs, hasChanged(diffs)));
        }
        return result;
    }

    private Map<String, RuntimeRunOpsSpanView> indexSpans(List<RuntimeRunOpsSpanView> spans) {
        LinkedHashMap<String, RuntimeRunOpsSpanView> indexed = new LinkedHashMap<>();
        Map<String, Integer> counts = new HashMap<>();
        for (RuntimeRunOpsSpanView span : safeList(spans)) {
            String base = String.join("|",
                    nullSafe(span.spanType()), nullSafe(span.nodeId()), nullSafe(span.toolName()));
            int ordinal = counts.merge(base, 1, Integer::sum);
            indexed.put(base + "#" + ordinal, span);
        }
        return indexed;
    }

    private Map<String, RuntimeRunOpsToolCallView> indexTools(List<RuntimeRunOpsToolCallView> tools) {
        LinkedHashMap<String, RuntimeRunOpsToolCallView> indexed = new LinkedHashMap<>();
        Map<String, Integer> counts = new HashMap<>();
        for (RuntimeRunOpsToolCallView tool : safeList(tools)) {
            String base = nullSafe(tool.toolName());
            int ordinal = counts.merge(base, 1, Integer::sum);
            indexed.put(base + "#" + ordinal, tool);
        }
        return indexed;
    }

    private Map<String, RuntimeRunOpsGuardDecisionView> indexGuards(List<RuntimeRunOpsGuardDecisionView> guards) {
        LinkedHashMap<String, RuntimeRunOpsGuardDecisionView> indexed = new LinkedHashMap<>();
        Map<String, Integer> counts = new HashMap<>();
        for (RuntimeRunOpsGuardDecisionView guard : safeList(guards)) {
            String base = String.join("|", nullSafe(guard.decisionType()),
                    nullSafe(guard.targetKind()), nullSafe(guard.targetName()));
            int ordinal = counts.merge(base, 1, Integer::sum);
            indexed.put(base + "#" + ordinal, guard);
        }
        return indexed;
    }

    private <T> LinkedHashSet<String> unionKeys(Map<String, T> baseline, Map<String, T> candidate) {
        LinkedHashSet<String> keys = new LinkedHashSet<>(baseline.keySet());
        keys.addAll(candidate.keySet());
        return keys;
    }

    private void addDiff(List<RuntimeRunOpsDiffItemView> diffs,
                         String field,
                         Object baseline,
                         Object candidate) {
        diffs.add(new RuntimeRunOpsDiffItemView(field, baseline, candidate,
                !Objects.equals(baseline, candidate)));
    }

    private boolean hasChanged(List<RuntimeRunOpsDiffItemView> diffs) {
        return diffs.stream().anyMatch(RuntimeRunOpsDiffItemView::changed);
    }

    private Map<String, Object> parseMap(String json) {
        if (!StringUtils.hasText(json)) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = objectMapper.readValue(json, MAP_TYPE);
            return parsed == null ? Map.of() : parsed;
        } catch (Exception ignored) {
            return Map.of();
        }
    }

    private int safeLimit(int limit) {
        return Math.max(1, Math.min(limit <= 0 ? 50 : limit, 100));
    }

    private int safeDays(int days) {
        return Math.max(1, Math.min(days <= 0 ? 7 : days, 90));
    }

    private int safeInt(Integer value) {
        return value == null ? 0 : value;
    }

    private String requiredText(String value, String error) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(error);
        }
        return value.trim();
    }

    private String trim(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }

    private String upper(String value) {
        String normalized = trim(value);
        return normalized == null ? null : normalized.toUpperCase();
    }

    private String text(Object value) {
        return value == null ? null : trim(String.valueOf(value));
    }

    private String firstText(String... values) {
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private String nullSafe(String value) {
        return value == null ? "" : value;
    }

    private <T> List<T> safeList(List<T> values) {
        return values == null ? List.of() : values;
    }


}
