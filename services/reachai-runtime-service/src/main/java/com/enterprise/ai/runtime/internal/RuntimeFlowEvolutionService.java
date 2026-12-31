package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService;
import com.enterprise.ai.runtime.agent.RuntimeAgentService;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.eval.RuntimeProjectEvalSettingLookup;
import com.enterprise.ai.runtime.execution.RuntimeFlowConfirmationQuery;
import com.enterprise.ai.runtime.internal.RuntimeLearnedFlowService.ChainFlowRequest;
import com.enterprise.ai.runtime.trace.RuntimeFlowEvolutionQuery;
import com.enterprise.ai.runtime.trace.SopEvidence;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static com.enterprise.ai.runtime.internal.FlowEvolutionMetrics.value;

/** Scoped evidence for the review workspace. No publication or automatic Agent binding. */
@Service
@RequiredArgsConstructor
public class RuntimeFlowEvolutionService {

    private static final int RUN_LIMIT = 3000;
    private static final long OVERVIEW_CACHE_TTL_MS = 45_000L;
    private static final int MAX_OVERVIEW_CACHE_ENTRIES = 16;
    private final RuntimeFlowEvolutionQuery evolutionQuery;
    private final RuntimeAgentService agentService;
    private final RuntimeAgentConfigService agentConfigService;
    private final RuntimeCapabilityCatalogClient capabilityCatalog;
    private final RuntimeLearnedFlowService learnedFlowService;
    private final RuntimeProjectEvalSettingLookup evalSettingLookup;
    private final ObjectMapper objectMapper;
    @org.springframework.beans.factory.annotation.Autowired
    private RuntimeFlowConfirmationQuery confirmations;

    private record OverviewScope(List<String> projects, int days) {}
    private record CachedOverview(EvolutionOverview value, long expiresAtMs) {}
    private record Projection(EvolutionOverview overview, Map<String,Map<String,String>> contracts) {}
    private final ConcurrentHashMap<OverviewScope, CachedOverview> overviewCache = new ConcurrentHashMap<>();

    public EvolutionOverview overviewForProjects(List<String> projectCodes, Integer requestedDays, boolean forceRefresh) {
        int days = Math.max(1, Math.min(90, requestedDays == null ? 30 : requestedDays));
        if (projectCodes != null && (projectCodes.isEmpty() || projectCodes.stream().anyMatch(code -> !StringUtils.hasText(code)))) {
            throw new IllegalArgumentException("请选择有效的项目范围");
        }
        List<String> scope = projectCodes == null ? null
                : projectCodes.stream().map(String::trim).distinct().sorted().toList();
        var key = new OverviewScope(scope, days);
        var cached = overviewCache.get(key);
        if (!forceRefresh && cached != null && System.currentTimeMillis() < cached.expiresAtMs()) return cached.value();
        var result = computeOverview(scope, days).overview();
        if (overviewCache.size() >= MAX_OVERVIEW_CACHE_ENTRIES) overviewCache.clear();
        overviewCache.put(key, new CachedOverview(result, System.currentTimeMillis() + OVERVIEW_CACHE_TTL_MS));
        return result;
    }

    public void invalidateCache() {
        overviewCache.clear();
    }

    private Projection computeOverview(List<String> scope, int days) {
        var now = LocalDateTime.now();
        var since = now.minusDays(days);
        var sampled = safeList(evolutionQuery.findEvolutionEmbedRuns(scope, since, RUN_LIMIT + 1));
        var runs = new LinkedHashMap<String,Map<String,Object>>();
        for (var run : sampled) {
            if (runs.size() == RUN_LIMIT) break;
            String id = text(value(run, "traceId"));
            String project = text(value(run, "projectCode"));
            if (StringUtils.hasText(id) && StringUtils.hasText(project)
                    && (scope == null || scope.contains(project))) runs.putIfAbsent(id, run);
        }
        List<Map<String,Object>> spans = runs.isEmpty() ? List.of()
                : safeList(evolutionQuery.findEvolutionSpansByTraceIds(runs.keySet()));
        var agents = safeList(agentService.listEvolutionAgents(scope)).stream()
                .filter(agent -> StringUtils.hasText(agent.id()) && StringUtils.hasText(agent.projectCode())
                        && (scope == null || scope.contains(agent.projectCode()))).toList();
        var configIds = new HashSet<Long>();
        for (var agent : agents) {
            if (agent.activeConfigVersionId() != null) configIds.add(agent.activeConfigVersionId());
        }
        for (var run : runs.values()) {
            if (!Boolean.TRUE.equals(value(run, "directFlowDelivered"))) continue;
            Long id = FlowEvolutionMetrics.measurement(run, "agentConfigVersionId");
            if (id != null && id > 0) configIds.add(id);
        }
        var bindings = agentConfigService.listWorkflowToolStatesByConfigVersions(configIds);
        var approvals = FlowEvolutionApprovals.observe(runs, spans, agents, bindings, evolutionQuery, confirmations);
        var discovery = new FlowEvolutionDiscovery(objectMapper, runs, spans, bindings, approvals);
        var review = new FlowEvolutionReview(discovery, learnedFlowService, bindings,
                capabilityCatalog, agents).result();
        discovery.finishDeliveryMetrics();
        var sop = new LinkedHashMap<SopKey,Set<String>>();
        for (var span : spans) {
            if ("SOP_REVIEW".equals(value(span, "spanType")) && "SUCCESS".equals(value(span, "spanStatus"))) {
                collectSop(scope, runs.get(text(value(span, "traceId"))), span, sop);
            }
        }

        var auto = new HashSet<>(evalSettingLookup.autoDraftProjects());
        var agentCounts = new HashMap<String,Integer>();
        agents.forEach(agent -> agentCounts.merge(agent.projectCode(), 1, Integer::sum));
        var projects = new LinkedHashSet<>(agentCounts.keySet());
        projects.addAll(discovery.projectCounts.keySet());
        if (scope != null) projects.addAll(scope);
        var settings = projects.stream().map(code -> new ProjectSettingView(code, code, auto.contains(code),
                discovery.projectCounts.getOrDefault(code, 0), agentCounts.getOrDefault(code, 0)))
                .sorted(Comparator.comparingInt(ProjectSettingView::runCount).reversed()
                        .thenComparing(ProjectSettingView::projectCode)).toList();
        var items = review.items();
        int reads = count(items, "REASONING_HOT");
        int writes = count(items, "WRITE_CHAIN");
        int errors = count(items, "ERROR_HOT");
        int active = (int) items.stream().filter(item -> "DELIVERED".equals(item.routeStatus())).count();
        int bound = (int) items.stream().filter(HotspotView::attached).count();
        var metrics = discovery.metrics;
        return new Projection(new EvolutionOverview(days, runs.size(), metrics.direct.size(),
                metrics.reasoning.size(), metrics.failed, active, reads + writes, errors, metrics.coverage(),
                metrics.direct.latency.average(), metrics.reasoning.latency.average(), metrics.speedup(),
                metrics.savedCalls(), metrics.savedTokens(), metrics.trend(), settings,
                items, sopSuggestions(sop, runs.keySet()), RUN_LIMIT, sampled.size() > RUN_LIMIT,
                reads, writes, bound, metrics.pairedRuns()), review.contracts());
    }

    private static int count(List<HotspotView> items, String category) {
        return (int) items.stream().filter(item -> category.equals(item.category())).count();
    }

    private record SopKey(String projectCode, String agentId, String workflowId, long versionId,
                          String toolName, String nodeId, String action) {}

    private JsonNode checkedReview(List<String> scope, Map<String,Object> run, Map<String,Object> span) {
        if (run == null) return null;
        String project = text(value(run, "projectCode"));
        String agent = text(value(run, "agentId"));
        if (!StringUtils.hasText(project) || !StringUtils.hasText(agent) || scope != null && !scope.contains(project)
                || !project.equals(value(span, "projectCode")) || !agent.equals(value(span, "agentId"))
                || !Set.of("COMPLETED", "FAILED").contains(upper(text(value(run, "status"))))) return null;
        String raw = text(value(span, "outputSummary"));
        if (!StringUtils.hasText(raw) || raw.length() > 12_288) return null;
        JsonNode review;
        try {
            review = objectMapper.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(raw);
        } catch (java.io.IOException invalid) {
            return null;
        }
        String workflow = review.path("workflowId").textValue();
        String tool = review.path("toolName").textValue();
        var version = review.path("workflowVersionId");
        var decisions = review.path("decisions");
        if (!SopEvidence.identifier(workflow) || !SopEvidence.identifier(tool) || !workflow.equals(value(span, "nodeId"))
                || !tool.equals(value(span, "toolName")) || !version.isIntegralNumber() || !version.canConvertToLong()
                || version.longValue() < 1 || !decisions.isArray() || decisions.size() > 48) return null;
        return review;
    }

    /** An accepted adjustment counts once per eligible EMBED trace even if a retry was observed twice. */
    private void collectSop(List<String> scope, Map<String,Object> run, Map<String,Object> span,
                            Map<SopKey,Set<String>> groups) {
        JsonNode review = checkedReview(scope, run, span);
        if (review == null) return;
        for (var decision : review.path("decisions")) {
            String action = decision.path("action").textValue();
            String node = decision.path("nodeId").textValue();
            if (!decision.path("accepted").isBoolean() || !decision.path("accepted").booleanValue()
                    || !SopEvidence.identifier(node) || SopEvidence.suggestion(action) == null) continue;
            var key = new SopKey(text(value(run, "projectCode")), text(value(run, "agentId")),
                    review.path("workflowId").textValue(), review.path("workflowVersionId").longValue(),
                    review.path("toolName").textValue(), node, action);
            groups.computeIfAbsent(key, ignored -> new HashSet<>()).add(text(value(run, "traceId")));
        }
    }

    public record SopSelection(String agentId, String workflowId, String toolName, String nodeId,
                               String action, long baselineVersion, long currentVersion, int days) {}

    public record SopSample(String traceId, long workflowVersionId, String status, long latencyMs, long tokens,
                            boolean changed, Integer listLimit) {}

    /** Same bounded window and attribution as the overview, including cases without this adjustment.
     * Do not expose employee text, workflow inputs, answers or a raw span outside the trace owner. */
    public List<SopSample> sopSamples(String project, SopSelection query) {
        if (!StringUtils.hasText(project) || project.contains(",") || "*".equals(project)
                || query == null || !SopEvidence.identifier(query.agentId()) || !SopEvidence.identifier(query.workflowId())
                || !SopEvidence.identifier(query.toolName()) || !SopEvidence.identifier(query.nodeId())
                || SopEvidence.suggestion(query.action()) == null || query.days() < 1 || query.days() > 90
                || query.baselineVersion() < 1 || query.currentVersion() < 1) {
            throw new IllegalArgumentException("请选择有效的流程改进记录");
        }
        var scope = List.of(project);
        var runs = new LinkedHashMap<String,Map<String,Object>>();
        for (var run : safeList(evolutionQuery.findEvolutionEmbedRuns(scope,
                LocalDateTime.now().minusDays(query.days()), RUN_LIMIT))) {
            String id = text(value(run, "traceId"));
            if (SopEvidence.identifier(id) && project.equals(value(run, "projectCode"))
                    && query.agentId().equals(value(run, "agentId"))) runs.putIfAbsent(id, run);
        }
        if (runs.isEmpty()) return List.of();
        var observations = new HashMap<String,Map<Long,List<JsonNode>>>();
        for (var span : safeList(evolutionQuery.findEvolutionSpansByTraceIds(runs.keySet()))) {
            if (!"SOP_REVIEW".equals(upper(text(value(span, "spanType"))))
                    || !"SUCCESS".equals(upper(text(value(span, "spanStatus"))))) continue;
            String id = text(value(span, "traceId"));
            var review = checkedReview(scope, runs.get(id), span);
            if (review == null || !query.workflowId().equals(review.path("workflowId").textValue())
                    || !query.toolName().equals(review.path("toolName").textValue())) continue;
            long version = review.path("workflowVersionId").longValue();
            if (version != query.baselineVersion() && version != query.currentVersion()) continue;
            var matches = observations.computeIfAbsent(id, k -> new LinkedHashMap<>())
                    .computeIfAbsent(version, k -> new ArrayList<>());
            for (var decision : review.path("decisions")) {
                if (decision.path("accepted").isBoolean() && decision.path("accepted").booleanValue()
                        && query.action().equals(decision.path("action").textValue())
                        && query.nodeId().equals(decision.path("nodeId").textValue())) matches.add(decision);
            }
        }
        var samples = new ArrayList<SopSample>();
        runs.forEach((id, run) -> observations.getOrDefault(id, Map.of()).forEach((version, matches) -> {
            // Only an unambiguous, recorded count can train a default.
            var limits = matches.stream().map(d -> d.path("listLimit")).distinct().toList();
            Integer limit = null;
            if ("ADJUST".equals(query.action()) && limits.size() == 1 && limits.get(0).isIntegralNumber()
                    && limits.get(0).canConvertToInt() && limits.get(0).intValue() >= 1
                    && limits.get(0).intValue() <= 200) limit = limits.get(0).intValue();
            samples.add(new SopSample(id, version, upper(text(value(run, "status"))),
                    Math.max(0, longVal(value(run, "latencyMs"))), Math.max(0, longVal(value(run, "tokenCost"))),
                    !matches.isEmpty(), limit));
        }));
        return List.copyOf(samples);
    }

    private static List<SopSuggestion> sopSuggestions(Map<SopKey,Set<String>> groups, Set<String> newestFirst) {
        if (groups.isEmpty()) return List.of();
        var order = new HashMap<String,Integer>();
        newestFirst.forEach(id -> order.put(id, order.size()));
        return groups.entrySet().stream().map(entry -> {
            var key = entry.getKey();
            var traces = entry.getValue();
            String latest = traces.stream().min(Comparator.comparingInt(order::get)).orElseThrow();
            return new SopSuggestion(key.projectCode(), key.agentId(), key.workflowId(), key.versionId(),
                    key.toolName(), key.nodeId(), key.action(), traces.size(), SopEvidence.suggestion(key.action()), latest);
        }).sorted(Comparator.comparingInt(SopSuggestion::count).reversed()
                .thenComparingInt(item -> order.get(item.traceId())).thenComparing(SopSuggestion::workflowId)
                .thenComparingLong(SopSuggestion::workflowVersionId).thenComparing(SopSuggestion::toolName)
                .thenComparing(SopSuggestion::nodeId).thenComparing(SopSuggestion::action))
                .toList();
    }

    private record Verified(HotspotView item, Map<String,String> contracts) {}

    /** Resolve against fresh project-scoped samples, even if a cached cross-project overview was displayed. */
    private Verified verify(String projectCode, String agentId, Integer days, String evidenceId) {
        if (!StringUtils.hasText(projectCode) || projectCode.contains(",") || "*".equals(projectCode)
                || !StringUtils.hasText(agentId) || days == null || days < 1 || days > 90
                || evidenceId == null || !evidenceId.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("请重新选择项目、智能体、统计周期和来源记录");
        }
        var fresh = computeOverview(List.of(projectCode), days);
        for (var item : fresh.overview().hotspots()) {
            if (projectCode.equals(item.projectCode()) && agentId.equals(item.agentId())
                    && evidenceId.equals(item.evidenceId())) {
                return new Verified(item, fresh.contracts().get(evidenceId));
            }
        }
        throw new IllegalArgumentException("样本、智能体版本或业务契约已变化，请刷新并重新核对");
    }

    public CrystallizeResult crystallize(CrystallizeRequest request) {
        if (request == null) throw new IllegalArgumentException("请选择要生成草稿的业务链路");
        var verified = verify(request.projectCode(), request.agentId(), request.days(), request.evidenceId());
        var item = verified.item();
        if (!item.canDraft() || verified.contracts() == null || !item.sourceRefs().equals(request.sourceRefs())) {
            throw new IllegalArgumentException("当前链路不能直接生成草稿，请核对原始步骤和当前状态");
        }
        var view = learnedFlowService.draftChain(item.agentId(), new ChainFlowRequest(
                item.sourceRefs(), item.title(),
                item.agentConfigVersionId(), verified.contracts()));
        invalidateCache();
        var workflow = view.workflow();
        return new CrystallizeResult(workflow.getId(), workflow.getName(), workflow.getStatus(), view.created(),
                workflow.getUpdatedAt().toString(), item.agentConfigVersionId(), item.evidenceId());
    }

    public Map<String, Object> updateAutoDraft(String projectCode, boolean enabled, String actor) {
        boolean saved = evalSettingLookup.updateAutoDraftReadonlyFlows(projectCode, enabled, actor);
        invalidateCache();
        return Map.of("projectCode", projectCode.trim(), "autoDraftReadonlyFlows", saved);
    }

    private static <T> List<T> safeList(List<T> list) {
        return list == null ? List.of() : list;
    }

    private static String text(Object val) {
        return val == null ? null : String.valueOf(val);
    }

    private static String upper(String val) {
        return val == null ? "" : val.trim().toUpperCase(Locale.ROOT);
    }

    private static long longVal(Object val) {
        if (val instanceof Number n) return n.longValue();
        if (val == null) return 0L;
        try {
            return Long.parseLong(String.valueOf(val).trim());
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }

    public record EvolutionOverview(
            int days,
            int totalConversations,
            int directRuns,
            int reasoningRuns,
            int failedRuns,
            int activeDirectFlowCount,
            int pendingHotspotCount,
            int errorHotspotCount,
            Integer coverageRate,
            Long directAvgLatencyMs,
            Long reasoningAvgLatencyMs,
            Double speedupFactor,
            Long estimatedSavedRounds,
            Long estimatedSavedTokens,
            List<DailyTrendPoint> dailyTrend,
            List<ProjectSettingView> projects,
            List<HotspotView> hotspots,
            List<SopSuggestion> sopSuggestions,
            int sampleLimit,
            boolean truncated,
            int readOnlyCount,
            int writeCount,
            int boundCount,
            int pairedRuns) {
    }

    public record SopSuggestion(String projectCode, String agentId, String workflowId, long workflowVersionId,
                                String toolName, String nodeId, String action, int count, String suggestion,
                                String traceId) {
        @JsonProperty("id") public String id() {
            return FlowEvolutionReview.digest("sop", projectCode, agentId, workflowId, workflowVersionId,
                    toolName, nodeId, action);
        }
        @JsonProperty("evidenceId") public String evidenceId() { return id(); }
    }

    public record DailyTrendPoint(
            String day,
            int totalRuns,
            int directRuns,
            int reasoningRuns,
            int failedRuns,
            Long avgLatencyMs) {
    }

    public record ProjectSettingView(
            String projectCode,
            String name,
            boolean autoDraftReadonlyFlows,
            int runCount,
            int agentCount) {
    }

    public record HotspotView(
            String id,
            String projectCode,
            String agentId,
            String agentName,
            String title,
            String category,
            String sourceKind,
            List<String> sourceRefs,
            String workflowId,
            String workflowStatus,
            boolean attached,
            boolean readOnly,
            boolean canDraft,
            int runCount,
            int uniqueUsers,
            Long avgLatencyMs,
            Long avgTokens,
            List<FlowNodePreview> nodes,
            String errorSummary,
            List<String> sampleTraceIds,
            String evidenceId,
            String blockedReason,
            String routeStatus,
            int directRunCount,
            Long directAvgLatencyMs,
            Long directAvgTokens,
            Long latencySavedMs,
            List<String> directSampleTraceIds,
            Long workflowVersionId,
            Long agentConfigVersionId,
            String revision,
            ApprovalObservation approvalObservation) {
    }

    /** Counts describe confirmations and Workflow resumes, never writes committed by a business system. */
    public record ApprovalObservation(int runCount, int confirmationCount, int waiting, int resuming,
                                      int approved, int rejected, int cancelled, int expired,
                                      int completedAfterApproval, int failedAfterApproval, int unknown,
                                      List<String> sampleTraceIds) {}

    public record FlowNodePreview(
            String badge,
            String tone,
            String title,
            String subtitle,
            String capabilityRef) {
    }

    public record CrystallizeRequest(
            String agentId,
            List<String> sourceRefs,
            String evidenceId,
            Integer days,
            String projectCode) {
    }

    public record CrystallizeResult(String workflowId, String workflowName, String workflowStatus,
                                    boolean created, String revision, Long agentConfigVersionId,
                                    String evidenceId) {}
}
