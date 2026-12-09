package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService;
import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService.WorkflowToolAttachmentState;
import com.enterprise.ai.runtime.agent.RuntimeAgentService;
import com.enterprise.ai.runtime.agent.RuntimeAgentService.EvolutionAgentSummary;
import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.eval.RuntimeProjectEvalSettingLookup;
import com.enterprise.ai.runtime.internal.RuntimeLearnedFlowService.ChainFlowRequest;
import com.enterprise.ai.runtime.internal.RuntimeLearnedFlowService.FlowView;
import com.enterprise.ai.runtime.trace.RuntimeFlowEvolutionQuery;
import com.enterprise.ai.runtime.workflow.RuntimeWorkflowDefinitionService.WorkflowSummary;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Flow Evolution overview & crystallization orchestrator.
 * Turns live EMBED conversation traces (single-step, multi-step capability chains, active workflows,
 * and frequent failures) into a structured thermal heatmap model + one-click GraphSpec crystallization.
 *
 * <p>Uses indexed batch queries (no unindexed span JOIN/filesort, no per-agent/per-cluster N+1) plus a
 * short-TTL in-memory cache that invalidates immediately on crystallization or auto-enable mutations.</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RuntimeFlowEvolutionService {

    private static final int RUN_LIMIT = 3000;
    private static final int MAX_HOTSPOTS = 24;
    private static final int MATRIX_BUCKETS = 12;
    private static final long OVERVIEW_CACHE_TTL_MS = 45_000L;
    private static final long TOOL_DEF_CACHE_TTL_MS = 120_000L;
    private static final int MAX_OVERVIEW_CACHE_ENTRIES = 64;
    private static final int MAX_TOOL_DEF_CACHE_ENTRIES = 256;
    private static final long TOOL_LOOKUP_TIMEOUT_MS = 4_000L;

    private static final ExecutorService TOOL_LOOKUP_POOL = Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "reachai-evolution-tool-lookup");
        t.setDaemon(true);
        return t;
    });

    private final RuntimeFlowEvolutionQuery evolutionQuery;
    private final RuntimeAgentService agentService;
    private final RuntimeAgentConfigService agentConfigService;
    private final RuntimeCapabilityCatalogClient capabilityCatalog;
    private final RuntimeLearnedFlowService learnedFlowService;
    private final RuntimeProjectEvalSettingLookup evalSettingLookup;
    private final ObjectMapper objectMapper;

    private final ConcurrentHashMap<String, CachedOverview> overviewCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CachedToolDef> toolDefCache = new ConcurrentHashMap<>();

    public EvolutionOverview overview(String projectCode, Integer requestedDays) {
        return overview(projectCode, requestedDays, false);
    }

    public EvolutionOverview overview(String projectCode, Integer requestedDays, boolean forceRefresh) {
        int days = Math.max(1, Math.min(90, requestedDays == null ? 30 : requestedDays));
        String normalizedProject = StringUtils.hasText(projectCode) ? projectCode.trim() : null;
        String cacheKey = (normalizedProject == null ? "*" : normalizedProject) + "|" + days;
        long startNanos = System.nanoTime();
        long nowMs = System.currentTimeMillis();

        if (forceRefresh) {
            overviewCache.remove(cacheKey);
            toolDefCache.clear();
        } else {
            CachedOverview cached = overviewCache.get(cacheKey);
            if (cached != null && nowMs < cached.expiresAtMs()) {
                log.debug("Flow evolution overview cache hit ({}ms, key={})",
                        elapsedMs(startNanos), cacheKey);
                return cached.value();
            }
        }

        EvolutionOverview computed = computeOverview(normalizedProject, days, startNanos);
        if (overviewCache.size() >= MAX_OVERVIEW_CACHE_ENTRIES) {
            long cutoff = System.currentTimeMillis();
            overviewCache.entrySet().removeIf(e -> e.getValue().expiresAtMs() <= cutoff);
            if (overviewCache.size() >= MAX_OVERVIEW_CACHE_ENTRIES) {
                overviewCache.clear();
            }
        }
        overviewCache.put(cacheKey, new CachedOverview(computed, System.currentTimeMillis() + OVERVIEW_CACHE_TTL_MS));
        return computed;
    }

    public void invalidateCache() {
        overviewCache.clear();
    }

    private EvolutionOverview computeOverview(String normalizedProject, int days, long startNanos) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime since = now.minusDays(days);

        // Query 1: Indexed EMBED runs (truncated text fields, zero filesort).
        List<Map<String, Object>> embedRuns = safeList(
                evolutionQuery.findEvolutionEmbedRuns(normalizedProject, since, RUN_LIMIT));

        // Index runs by traceId so span rows need zero JOIN back to runtime_run.
        Map<String, Map<String, Object>> runByTraceId = new LinkedHashMap<>(embedRuns.size() * 2);
        for (Map<String, Object> run : embedRuns) {
            String traceId = text(value(run, "traceId"));
            if (StringUtils.hasText(traceId)) {
                runByTraceId.putIfAbsent(traceId, run);
            }
        }

        // Query 2: Single batched indexed lookup for both PROJECT_CAPABILITY and WORKFLOW_TOOL spans.
        List<Map<String, Object>> allSpans = runByTraceId.isEmpty()
                ? List.of()
                : safeList(evolutionQuery.findEvolutionSpansByTraceIds(runByTraceId.keySet()));

        // Query 3: Lightweight agent identity projection (1 SQL, zero per-agent config/freshness N+1).
        Map<String, EvolutionAgentSummary> agentsById = new LinkedHashMap<>();
        Map<String, Integer> projectAgentCounts = new LinkedHashMap<>();
        for (EvolutionAgentSummary agent : safeList(agentService.listEvolutionAgents(normalizedProject))) {
            if (agent == null || !StringUtils.hasText(agent.id())) continue;
            agentsById.put(agent.id(), agent);
            if (StringUtils.hasText(agent.projectCode())) {
                projectAgentCounts.merge(agent.projectCode().trim(), 1, Integer::sum);
            }
        }

        // Split spans by type in memory.
        Map<String, List<Map<String, Object>>> capSpansByTrace = new LinkedHashMap<>();
        List<Map<String, Object>> wfSpans = new ArrayList<>();
        Set<String> reasoningTraces = new LinkedHashSet<>();
        Set<String> workflowTraces = new LinkedHashSet<>();
        for (Map<String, Object> span : allSpans) {
            String traceId = text(value(span, "traceId"));
            if (!StringUtils.hasText(traceId)) continue;
            String spanType = upper(text(value(span, "spanType")));
            String spanStatus = upper(text(value(span, "spanStatus")));
            if ("PROJECT_CAPABILITY".equals(spanType)) {
                capSpansByTrace.computeIfAbsent(traceId, ignored -> new ArrayList<>()).add(span);
                if ("SUCCESS".equals(spanStatus)) {
                    reasoningTraces.add(traceId);
                }
            } else if ("WORKFLOW_TOOL".equals(spanType) && "SUCCESS".equals(spanStatus)) {
                Map<String, Object> run = runByTraceId.get(traceId);
                if (run == null || "COMPLETED".equalsIgnoreCase(text(value(run, "status")))) {
                    wfSpans.add(span);
                    workflowTraces.add(traceId);
                }
            }
        }
        capSpansByTrace.values().forEach(list -> list.sort(
                Comparator.comparingLong(row -> longVal(value(row, "spanRowId")))));

        // Daily trend + global telemetry counters from real EMBED runs.
        Map<LocalDate, DailyAccumulator> dailyMap = new TreeMap<>();
        Map<String, Integer> projectRunCounts = new LinkedHashMap<>();
        int totalConversations = 0;
        int directRuns = 0;
        int reasoningRuns = 0;
        int failedRuns = 0;
        long directLatencySum = 0;
        long reasoningLatencySum = 0;
        long directTokenSum = 0;
        long reasoningTokenSum = 0;

        Map<String, ErrorCluster> errorClusters = new LinkedHashMap<>();
        Set<String> failedCapTraces = new LinkedHashSet<>();

        for (Map<String, Object> run : embedRuns) {
            totalConversations++;
            String traceId = text(value(run, "traceId"));
            String pCode = text(value(run, "projectCode"));
            if (StringUtils.hasText(pCode)) {
                projectRunCounts.merge(pCode.trim(), 1, Integer::sum);
            }
            String status = upper(text(value(run, "status")));
            long latency = Math.max(0L, longVal(value(run, "latencyMs")));
            long tokens = Math.max(0L, longVal(value(run, "tokenCost")));
            int wfCalls = (int) longVal(value(run, "workflowCallCount"));
            LocalDateTime startedAt = parseDateTime(value(run, "startedAt"));
            LocalDate day = startedAt == null ? now.toLocalDate() : startedAt.toLocalDate();
            DailyAccumulator acc = dailyMap.computeIfAbsent(day, ignored -> new DailyAccumulator());
            acc.totalRuns++;
            if (latency > 0) {
                acc.latencySum += latency;
                acc.latencySamples++;
            }

            boolean isFailed = "FAILED".equals(status) || "TIMED_OUT".equals(status);
            boolean isReasoning = StringUtils.hasText(traceId) && reasoningTraces.contains(traceId);
            boolean isDirect = !isReasoning && (wfCalls > 0 || (StringUtils.hasText(traceId) && workflowTraces.contains(traceId)));

            if (isFailed) {
                failedRuns++;
                acc.failedRuns++;
            } else if (isReasoning) {
                reasoningRuns++;
                reasoningLatencySum += latency;
                reasoningTokenSum += tokens;
                acc.reasoningRuns++;
            } else if (isDirect) {
                directRuns++;
                directLatencySum += latency;
                directTokenSum += tokens;
                acc.directRuns++;
            }
        }

        // 1. Cluster capability chains (1..4 steps) & capability failures.
        Map<String, ChainCluster> chainClusters = new LinkedHashMap<>();
        for (Map.Entry<String, List<Map<String, Object>>> entry : capSpansByTrace.entrySet()) {
            String traceId = entry.getKey();
            List<Map<String, Object>> spans = entry.getValue();
            if (spans.isEmpty()) continue;
            Map<String, Object> first = spans.get(0);
            Map<String, Object> run = runByTraceId.get(traceId);
            String agentId = firstText(text(value(first, "agentId")), run == null ? null : text(value(run, "agentId")));
            EvolutionAgentSummary agentSummary = agentId == null ? null : agentsById.get(agentId);
            String agentName = firstText(
                    run == null ? null : text(value(run, "agentName")),
                    text(value(first, "agentName")),
                    agentSummary == null ? null : agentSummary.name(),
                    agentId);
            String pCode = firstText(
                    run == null ? null : text(value(run, "projectCode")),
                    text(value(first, "projectCode")),
                    agentSummary == null ? null : agentSummary.projectCode());
            String runStatus = upper(run == null ? text(value(first, "runStatus")) : text(value(run, "status")));
            long runLatency = Math.max(0L, run == null ? longVal(value(first, "runLatencyMs")) : longVal(value(run, "latencyMs")));
            long runTokens = Math.max(0L, run == null ? longVal(value(first, "runTokenCost")) : longVal(value(run, "tokenCost")));
            String question = cleanQuestion(run == null ? text(value(first, "inputSummary")) : text(value(run, "inputSummary")));
            String actor = run == null ? text(value(first, "actorId")) : text(value(run, "actorId"));
            Object rawStarted = value(first, "startedAt");
            LocalDateTime startedAt = parseDateTime(rawStarted != null ? rawStarted : (run == null ? null : value(run, "startedAt")));

            Map<String, Object> failedSpan = null;
            for (Map<String, Object> span : spans) {
                String st = upper(text(value(span, "spanStatus")));
                if ("FAILED".equals(st) || "ERROR".equals(st) || "TIMEOUT".equals(st)) {
                    failedSpan = span;
                    break;
                }
            }
            if (failedSpan != null || "FAILED".equals(runStatus) || "TIMED_OUT".equals(runStatus)) {
                failedCapTraces.add(traceId);
                String errTool = firstText(text(value(failedSpan == null ? first : failedSpan, "toolName")), "能力调用");
                String errCode = firstText(
                        text(value(failedSpan == null ? first : failedSpan, "spanErrorCode")),
                        run == null ? text(value(first, "runErrorCode")) : text(value(run, "errorCode")),
                        "EXECUTION_FAILED");
                String errMsg = firstText(
                        text(value(failedSpan == null ? first : failedSpan, "spanErrorMessage")),
                        run == null ? text(value(first, "runErrorMessage")) : text(value(run, "errorMessage")),
                        "调用执行失败");
                String errKey = pCode + "|" + agentId + "|" + errTool + "|" + errCode;
                ErrorCluster ec = errorClusters.computeIfAbsent(errKey,
                        k -> new ErrorCluster(pCode, agentId, agentName, errTool, errCode));
                ec.record(traceId, actor, runLatency, runTokens, question, errMsg, bucketIndex(startedAt, since, now));
                continue;
            }

            if (!"COMPLETED".equals(runStatus)) continue;

            List<String> refs = new ArrayList<>();
            boolean allReadOnly = true;
            boolean validChain = true;
            for (Map<String, Object> span : spans) {
                if (!"SUCCESS".equalsIgnoreCase(text(value(span, "spanStatus")))) continue;
                JsonNode outcome = json(text(value(span, "outputSummary")));
                String sourceKind = outcome.path("sourceKind").asText("");
                String sourceRef = outcome.path("sourceRef").asText("").trim();
                if (!"CAPABILITY".equalsIgnoreCase(sourceKind) || !StringUtils.hasText(sourceRef)) {
                    validChain = false;
                    break;
                }
                if (!outcome.path("readOnly").asBoolean(false) || outcome.path("approvalPending").asBoolean(false)) {
                    allReadOnly = false;
                }
                if (refs.isEmpty() || !refs.get(refs.size() - 1).equals(sourceRef)) {
                    if (refs.size() < 4) refs.add(sourceRef);
                }
            }
            if (!validChain || refs.isEmpty() || !StringUtils.hasText(agentId)) continue;

            String chainKey = agentId + "|" + String.join("->", refs);
            final boolean initialReadOnly = allReadOnly;
            ChainCluster cc = chainClusters.computeIfAbsent(chainKey,
                    k -> new ChainCluster(pCode, agentId, agentName, List.copyOf(refs), initialReadOnly));
            if (!initialReadOnly) cc.allReadOnly = false;
            cc.record(traceId, actor, runLatency, runTokens, question, bucketIndex(startedAt, since, now));
        }

        // Also cluster failed EMBED runs that failed before reaching a capability span.
        for (Map<String, Object> run : embedRuns) {
            String status = upper(text(value(run, "status")));
            if (!"FAILED".equals(status) && !"TIMED_OUT".equals(status)) continue;
            String traceId = text(value(run, "traceId"));
            if (StringUtils.hasText(traceId) && failedCapTraces.contains(traceId)) continue;
            String pCode = text(value(run, "projectCode"));
            String agentId = text(value(run, "agentId"));
            String agentName = firstText(text(value(run, "agentName")), agentId, "助手");
            String errCode = firstText(text(value(run, "errorCode")), status);
            String errMsg = firstText(text(value(run, "errorMessage")), "运行异常中断");
            String question = cleanQuestion(text(value(run, "inputSummary")));
            String actor = text(value(run, "actorId"));
            long latency = Math.max(0L, longVal(value(run, "latencyMs")));
            long tokens = Math.max(0L, longVal(value(run, "tokenCost")));
            LocalDateTime startedAt = parseDateTime(value(run, "startedAt"));

            String errKey = pCode + "|" + agentId + "|RUN|" + errCode;
            ErrorCluster ec = errorClusters.computeIfAbsent(errKey,
                    k -> new ErrorCluster(pCode, agentId, agentName, null, errCode));
            ec.record(traceId, actor, latency, tokens, question, errMsg, bucketIndex(startedAt, since, now));
        }

        // 2. Cluster active WORKFLOW_TOOL spans (uses nodeId directly as workflowId, no metadata_json blob).
        Map<String, WorkflowCluster> wfClusters = new LinkedHashMap<>();
        Set<String> referencedWfIds = new LinkedHashSet<>();
        for (Map<String, Object> span : wfSpans) {
            String traceId = text(value(span, "traceId"));
            Map<String, Object> run = runByTraceId.get(traceId);
            String agentId = firstText(text(value(span, "agentId")), run == null ? null : text(value(run, "agentId")));
            EvolutionAgentSummary agentSummary = agentId == null ? null : agentsById.get(agentId);
            String agentName = firstText(
                    run == null ? null : text(value(run, "agentName")),
                    text(value(span, "agentName")),
                    agentSummary == null ? null : agentSummary.name(),
                    agentId);
            String pCode = firstText(
                    run == null ? null : text(value(run, "projectCode")),
                    text(value(span, "projectCode")),
                    agentSummary == null ? null : agentSummary.projectCode());
            String toolName = firstText(text(value(span, "toolName")), "固定流程");
            String actor = run == null ? text(value(span, "actorId")) : text(value(run, "actorId"));
            long latency = Math.max(0L, run == null ? longVal(value(span, "runLatencyMs")) : longVal(value(run, "latencyMs")));
            if (latency == 0L) latency = Math.max(0L, longVal(value(span, "spanLatencyMs")));
            long tokens = Math.max(0L, run == null ? longVal(value(span, "runTokenCost")) : longVal(value(run, "tokenCost")));
            String question = cleanQuestion(run == null ? text(value(span, "inputSummary")) : text(value(run, "inputSummary")));
            Object rawStarted = value(span, "startedAt");
            LocalDateTime startedAt = parseDateTime(rawStarted != null ? rawStarted : (run == null ? null : value(run, "startedAt")));
            String workflowId = firstText(text(value(span, "nodeId")), null);
            if (StringUtils.hasText(workflowId)) referencedWfIds.add(workflowId);

            String key = pCode + "|" + agentId + "|" + toolName;
            WorkflowCluster wc = wfClusters.computeIfAbsent(key,
                    k -> new WorkflowCluster(pCode, agentId, agentName, toolName, workflowId, null));
            if (wc.workflowId == null && workflowId != null) wc.workflowId = workflowId;
            wc.record(traceId, actor, latency, tokens, question, bucketIndex(startedAt, since, now));
        }

        // Query 4: Batched active/disabled workflow tools ONLY for agents appearing in chainClusters (1 SQL total).
        Map<String, Set<String>> attachedByAgent = new HashMap<>();
        Map<String, Set<String>> disabledByAgent = new HashMap<>();
        if (!chainClusters.isEmpty()) {
            Set<Long> configVersionIds = new LinkedHashSet<>();
            for (ChainCluster cc : chainClusters.values()) {
                EvolutionAgentSummary agent = agentsById.get(cc.agentId);
                if (agent != null && agent.activeConfigVersionId() != null) {
                    configVersionIds.add(agent.activeConfigVersionId());
                }
            }
            for (WorkflowToolAttachmentState state : safeList(
                    agentConfigService.listWorkflowToolStatesByConfigVersions(configVersionIds))) {
                if (state.enabled()) {
                    attachedByAgent.computeIfAbsent(state.agentId(), ignored -> new HashSet<>()).add(state.workflowId());
                } else {
                    disabledByAgent.computeIfAbsent(state.agentId(), ignored -> new HashSet<>()).add(state.workflowId());
                }
            }
        }

        // Query 5: Batched lightweight workflow summaries by candidate keySlugs (1 SQL, no LONGTEXT graph/canvas).
        Map<String, WorkflowSummary> workflowsBySlug = new HashMap<>();
        if (!chainClusters.isEmpty()) {
            Set<String> allCandidateSlugs = new LinkedHashSet<>();
            for (ChainCluster cc : chainClusters.values()) {
                EvolutionAgentSummary agent = agentsById.get(cc.agentId);
                String pCode = agent != null && StringUtils.hasText(agent.projectCode()) ? agent.projectCode() : cc.projectCode;
                allCandidateSlugs.addAll(RuntimeLearnedFlowService.candidateKeySlugs(pCode, cc.sourceRefs));
            }
            for (WorkflowSummary summary : safeList(learnedFlowService.findWorkflowSummariesByKeySlugs(allCandidateSlugs))) {
                if (summary != null && StringUtils.hasText(summary.keySlug())) {
                    workflowsBySlug.putIfAbsent(summary.keySlug(), summary);
                }
            }
        }

        // Query 6 (optional): Batched workflow display names for WORKFLOW_TOOL hotspots (1 tiny SQL).
        Map<String, WorkflowSummary> workflowsById = new HashMap<>();
        if (!referencedWfIds.isEmpty()) {
            for (WorkflowSummary summary : safeList(learnedFlowService.findWorkflowSummariesByIds(referencedWfIds))) {
                if (summary != null && StringUtils.hasText(summary.id())) {
                    workflowsById.put(summary.id(), summary);
                }
            }
        }

        // Pre-rank chain clusters BEFORE fetching capability definitions from capability-service.
        List<RankedChain> rankedChains = new ArrayList<>();
        Set<String> coveredWorkflowIds = new LinkedHashSet<>();
        for (ChainCluster cc : chainClusters.values()) {
            EvolutionAgentSummary agent = agentsById.get(cc.agentId);
            Set<String> attached = attachedByAgent.getOrDefault(cc.agentId, Set.of());
            Set<String> disabled = disabledByAgent.getOrDefault(cc.agentId, Set.of());
            WorkflowSummary existingFlow = resolveWorkflowSummary(agent, cc, workflowsBySlug);
            if (existingFlow != null && disabled.contains(existingFlow.id())) {
                continue;
            }
            boolean isAttached = existingFlow != null && attached.contains(existingFlow.id());
            if (isAttached) {
                coveredWorkflowIds.add(existingFlow.id());
            }
            String category = isAttached ? "DIRECT_COOL" : (cc.allReadOnly ? "REASONING_HOT" : "WRITE_CHAIN");
            long avgLatency = cc.avgLatencyMs();
            int heatScore = isAttached ? Math.min(40, 18 + cc.runs) : computeHeatScore(cc.runs, avgLatency, false);
            rankedChains.add(new RankedChain(cc, existingFlow, isAttached, category, heatScore));
        }

        // Keep top MAX_HOTSPOTS candidate chains before calling capability-service (eliminates unnecessary HTTP).
        rankedChains.sort(Comparator
                .comparingInt((RankedChain r) -> categoryOrder(r.category()))
                .thenComparing(Comparator.comparingInt(RankedChain::heatScore).reversed())
                .thenComparing(Comparator.comparingInt((RankedChain r) -> r.cluster().runs).reversed()));
        if (rankedChains.size() > MAX_HOTSPOTS) {
            rankedChains = new ArrayList<>(rankedChains.subList(0, MAX_HOTSPOTS));
        }

        // Fetch unique capability definitions across Top-24 chains concurrently (with 120s TTL cache).
        Set<String> neededRefs = new LinkedHashSet<>();
        for (RankedChain rc : rankedChains) {
            neededRefs.addAll(rc.cluster().sourceRefs);
        }
        Map<String, Map<String, Object>> defCache = fetchToolDefinitionsBatch(neededRefs);

        List<HotspotView> hotspots = new ArrayList<>();
        for (RankedChain rc : rankedChains) {
            ChainCluster cc = rc.cluster();
            WorkflowSummary existingFlow = rc.existingFlow();
            boolean isAttached = rc.attached();

            List<String> stepTitles = new ArrayList<>();
            boolean lossless = true;
            for (String ref : cc.sourceRefs) {
                Map<String, Object> def = defCache.getOrDefault(ref, Map.of());
                if (!def.isEmpty() && !learnedFlowService.supportsLosslessMapping(def)) {
                    lossless = false;
                }
                stepTitles.add(firstText(text(def.get("title")), text(def.get("name")), shortRefName(ref)));
            }

            String title = buildChainTitle(stepTitles);
            String shortTitle = truncate(title, 12);
            long avgLatency = cc.avgLatencyMs();
            long avgTokens = cc.avgTokens();
            long estDirectMs = Math.max(350L, Math.min(avgLatency > 0 ? avgLatency / 4 : 900L, 650L * cc.sourceRefs.size()));
            if (avgLatency > 0 && estDirectMs >= avgLatency) {
                estDirectMs = Math.max(300L, avgLatency / 2);
            }

            List<FlowNodePreview> nodes = buildChainNodes(stepTitles, cc.sourceRefs, cc.allReadOnly, isAttached, estDirectMs);
            hotspots.add(new HotspotView(
                    "chain-" + shortHash(cc.agentId + "|" + String.join("|", cc.sourceRefs)),
                    cc.projectCode,
                    cc.agentId,
                    cc.agentName,
                    title,
                    shortTitle,
                    rc.category(),
                    cc.sourceRefs.size() == 1 ? "CHAT_SINGLE" : "CHAT_MULTI",
                    cc.sourceRefs,
                    existingFlow == null ? null : existingFlow.id(),
                    existingFlow == null ? null : existingFlow.status(),
                    isAttached,
                    cc.allReadOnly,
                    cc.allReadOnly && lossless && !isAttached,
                    lossless || !cc.allReadOnly,
                    cc.runs,
                    cc.actors.size(),
                    isAttached ? estDirectMs : avgLatency,
                    estDirectMs,
                    avgTokens,
                    rc.heatScore(),
                    normalizeBuckets(cc.buckets),
                    List.copyOf(cc.sampleQuestions),
                    nodes,
                    null,
                    List.copyOf(cc.sampleTraceIds)));
        }

        // Convert active WORKFLOW_TOOL spans into COOL superconducting hotspots.
        for (WorkflowCluster wc : wfClusters.values()) {
            if (wc.workflowId != null && coveredWorkflowIds.contains(wc.workflowId)) continue;
            WorkflowSummary summary = wc.workflowId == null ? null : workflowsById.get(wc.workflowId);
            String title = firstText(summary == null ? null : summary.name(), wc.workflowName, wc.toolName);
            long avgLatency = wc.avgLatencyMs();
            List<FlowNodePreview> nodes = List.of(
                    new FlowNodePreview("已固化路由", "brand", "匹配意图与参数槽位", "直达固定工作流", null),
                    new FlowNodePreview("固定流程", "info", title, wc.agentName + " · 已直达 " + wc.runs + " 次", wc.toolName),
                    new FlowNodePreview("直达回复", "success", "平均 " + formatSec(avgLatency) + " 返回结果", "跳过多轮规划", null));
            hotspots.add(new HotspotView(
                    "wf-" + shortHash(wc.projectCode + "|" + wc.agentId + "|" + wc.toolName),
                    wc.projectCode,
                    wc.agentId,
                    wc.agentName,
                    title,
                    truncate(title, 12),
                    "DIRECT_COOL",
                    "WORKFLOW_ACTIVE",
                    List.of(),
                    wc.workflowId,
                    summary == null ? "ACTIVE" : firstText(summary.status(), "ACTIVE"),
                    true,
                    true,
                    false,
                    false,
                    wc.runs,
                    wc.actors.size(),
                    avgLatency,
                    avgLatency,
                    wc.avgTokens(),
                    Math.min(38, 16 + Math.min(22, wc.runs)),
                    normalizeBuckets(wc.buckets),
                    List.copyOf(wc.sampleQuestions),
                    nodes,
                    null,
                    List.copyOf(wc.sampleTraceIds)));
        }

        // Convert error clusters into WARN error hotspots.
        for (ErrorCluster ec : errorClusters.values()) {
            String target = StringUtils.hasText(ec.toolName) ? shortRefName(ec.toolName) : ec.agentName;
            String title = target + " · " + friendlyErrorTitle(ec.errorCode, ec.latestError);
            long avgLatency = ec.avgLatencyMs();
            List<FlowNodePreview> nodes = List.of(
                    new FlowNodePreview("报错热点", "warning", "近 " + days + " 天异常 " + ec.runs + " 次", ec.errorCode, null),
                    new FlowNodePreview("故障节点", "danger", target, truncate(ec.latestError, 44), ec.toolName),
                    new FlowNodePreview("排查建议", "info", "检查参数说明或前置查询节点", "可点下方链接查看真实运行轨迹", null));
            hotspots.add(new HotspotView(
                    "err-" + shortHash(ec.projectCode + "|" + ec.agentId + "|" + ec.toolName + "|" + ec.errorCode),
                    ec.projectCode,
                    ec.agentId,
                    ec.agentName,
                    title,
                    truncate(target + "报错", 12),
                    "ERROR_HOT",
                    "ERROR_CLUSTER",
                    List.of(),
                    null,
                    null,
                    false,
                    true,
                    false,
                    false,
                    ec.runs,
                    ec.actors.size(),
                    Math.max(avgLatency, 2500L),
                    600L,
                    ec.avgTokens(),
                    computeHeatScore(ec.runs, Math.max(avgLatency, 4000L), true),
                    normalizeBuckets(ec.buckets),
                    List.copyOf(ec.sampleQuestions),
                    nodes,
                    truncate(ec.latestError, 160),
                    List.copyOf(ec.sampleTraceIds)));
        }

        hotspots.sort(Comparator
                .comparingInt((HotspotView h) -> categoryOrder(h.category()))
                .thenComparing(Comparator.comparingInt(HotspotView::heatScore).reversed())
                .thenComparing(Comparator.comparingInt(HotspotView::runCount).reversed()));
        if (hotspots.size() > MAX_HOTSPOTS) {
            hotspots = new ArrayList<>(hotspots.subList(0, MAX_HOTSPOTS));
        }

        // Assemble daily trend list.
        List<DailyTrendPoint> dailyTrend = new ArrayList<>();
        DateTimeFormatter fmt = DateTimeFormatter.ISO_LOCAL_DATE;
        dailyMap.forEach((date, acc) -> dailyTrend.add(new DailyTrendPoint(
                date.format(fmt),
                acc.totalRuns,
                acc.directRuns,
                acc.reasoningRuns,
                acc.failedRuns,
                acc.latencySamples == 0 ? 0L : acc.latencySum / acc.latencySamples)));

        // Query 7: Single batched read of all auto-enabled projects (replaces N per-project queries).
        Set<String> autoEnabledProjects = safeAutoEnabledProjects();
        Set<String> allProjectCodes = new LinkedHashSet<>();
        allProjectCodes.addAll(projectAgentCounts.keySet());
        allProjectCodes.addAll(projectRunCounts.keySet());
        if (normalizedProject != null) allProjectCodes.add(normalizedProject);
        List<ProjectSettingView> projects = new ArrayList<>();
        for (String code : allProjectCodes) {
            projects.add(new ProjectSettingView(
                    code,
                    code,
                    autoEnabledProjects.contains(code),
                    projectRunCounts.getOrDefault(code, 0),
                    projectAgentCounts.getOrDefault(code, 0)));
        }
        projects.sort(Comparator.comparingInt(ProjectSettingView::runCount).reversed()
                .thenComparing(ProjectSettingView::projectCode));

        long directAvgMs = directRuns == 0 ? 0L : directLatencySum / directRuns;
        long reasoningAvgMs = reasoningRuns == 0 ? 0L : reasoningLatencySum / reasoningRuns;
        int handledBusinessRuns = directRuns + reasoningRuns;
        int coverageRate = handledBusinessRuns == 0 ? 0
                : (int) Math.round(directRuns * 100.0 / handledBusinessRuns);
        double speedupFactor = (directAvgMs > 0 && reasoningAvgMs > directAvgMs)
                ? Math.round((reasoningAvgMs * 10.0) / directAvgMs) / 10.0
                : 0.0;
        long avgSavedTokensPerDirect = (reasoningRuns > 0 && directRuns > 0)
                ? Math.max(0L, (reasoningTokenSum / reasoningRuns) - (directTokenSum / directRuns))
                : 0L;
        long estimatedSavedTokens = avgSavedTokensPerDirect > 0 ? directRuns * avgSavedTokensPerDirect : 0L;

        int activeDirectCount = (int) hotspots.stream().filter(h -> "DIRECT_COOL".equals(h.category())).count();
        int pendingCount = (int) hotspots.stream()
                .filter(h -> "REASONING_HOT".equals(h.category()) || "WRITE_CHAIN".equals(h.category())).count();
        int errorCount = (int) hotspots.stream().filter(h -> "ERROR_HOT".equals(h.category())).count();

        log.info("Flow evolution overview computed in {}ms (project={}, days={}, runs={}, spans={}, hotspots={}, toolDefs={})",
                elapsedMs(startNanos), normalizedProject == null ? "ALL" : normalizedProject, days,
                embedRuns.size(), allSpans.size(), hotspots.size(), neededRefs.size());

        return new EvolutionOverview(
                days,
                totalConversations,
                directRuns,
                reasoningRuns,
                failedRuns,
                activeDirectCount,
                pendingCount,
                errorCount,
                coverageRate,
                directAvgMs,
                reasoningAvgMs,
                speedupFactor,
                directRuns * 2L,
                estimatedSavedTokens,
                dailyTrend,
                projects,
                hotspots);
    }

    public CrystallizeResult crystallize(CrystallizeRequest request) {
        if (request == null || !StringUtils.hasText(request.agentId())) {
            throw new IllegalArgumentException("agentId is required");
        }
        List<String> refs = RuntimeLearnedFlowService.normalizeRefs(request.sourceRefs());
        if (refs.isEmpty()) {
            throw new IllegalArgumentException("至少需要一个业务能力引用");
        }
        ChainFlowRequest chainReq = new ChainFlowRequest(refs, request.title(), request.modelInstanceId(), request.publishedBy());
        boolean autoEnable = Boolean.TRUE.equals(request.autoEnable());
        FlowView view = autoEnable
                ? learnedFlowService.enableChain(request.agentId().trim(), chainReq)
                : learnedFlowService.draftChain(request.agentId().trim(), chainReq);
        overviewCache.clear();
        return new CrystallizeResult(
                view.workflowId(),
                view.workflowKeySlug(),
                view.workflowName(),
                view.workflowStatus(),
                view.created(),
                view.attached(),
                !view.attached(),
                view.toolName(),
                view.agentConfigVersion(),
                view.title());
    }

    public Map<String, Object> updateAutoEnable(String projectCode, boolean enabled, String actor) {
        boolean saved = evalSettingLookup.updateAutoEnableReadonlyFlows(projectCode, enabled, actor);
        overviewCache.clear();
        return Map.of("projectCode", projectCode.trim(), "autoEnableReadonlyFlows", saved);
    }

    // ------------------------------------------------------------------ helpers

    private Set<String> safeAutoEnabledProjects() {
        try {
            Set<String> enabled = new HashSet<>();
            for (String code : safeList(evalSettingLookup.autoEnableProjects())) {
                if (StringUtils.hasText(code)) enabled.add(code.trim());
            }
            return enabled;
        } catch (RuntimeException unavailable) {
            log.debug("autoEnableProjects lookup unavailable: {}", unavailable.getMessage());
            return Set.of();
        }
    }

    private WorkflowSummary resolveWorkflowSummary(EvolutionAgentSummary agent,
                                                   ChainCluster cc,
                                                   Map<String, WorkflowSummary> workflowsBySlug) {
        if (agent == null || workflowsBySlug.isEmpty()) return null;
        String pCode = StringUtils.hasText(agent.projectCode()) ? agent.projectCode() : cc.projectCode;
        for (String slug : RuntimeLearnedFlowService.candidateKeySlugs(pCode, cc.sourceRefs)) {
            WorkflowSummary candidate = workflowsBySlug.get(slug);
            if (candidate != null && Objects.equals(agent.projectId(), candidate.projectId())) {
                return candidate;
            }
        }
        return null;
    }

    private Map<String, Map<String, Object>> fetchToolDefinitionsBatch(Collection<String> refs) {
        if (refs == null || refs.isEmpty()) return Map.of();
        long nowMs = System.currentTimeMillis();
        Map<String, Map<String, Object>> result = new HashMap<>();
        List<String> misses = new ArrayList<>();
        for (String ref : refs) {
            CachedToolDef cached = toolDefCache.get(ref);
            if (cached != null && nowMs < cached.expiresAtMs()) {
                result.put(ref, cached.definition());
            } else {
                misses.add(ref);
            }
        }
        if (misses.isEmpty()) return result;

        if (misses.size() == 1) {
            String ref = misses.get(0);
            Map<String, Object> def = safeToolDef(ref);
            cacheToolDef(ref, def);
            result.put(ref, def);
            return result;
        }

        Map<String, CompletableFuture<Map<String, Object>>> futures = new LinkedHashMap<>();
        for (String ref : misses) {
            futures.put(ref, CompletableFuture.supplyAsync(() -> safeToolDef(ref), TOOL_LOOKUP_POOL));
        }
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TOOL_LOOKUP_TIMEOUT_MS);
        for (Map.Entry<String, CompletableFuture<Map<String, Object>>> entry : futures.entrySet()) {
            long remainingMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime()));
            try {
                Map<String, Object> def = entry.getValue().get(remainingMs, TimeUnit.MILLISECONDS);
                cacheToolDef(entry.getKey(), def);
                result.put(entry.getKey(), def);
            } catch (Exception timedOut) {
                result.put(entry.getKey(), Map.of());
            }
        }
        return result;
    }

    private void cacheToolDef(String ref, Map<String, Object> def) {
        if (toolDefCache.size() >= MAX_TOOL_DEF_CACHE_ENTRIES) {
            long cutoff = System.currentTimeMillis();
            toolDefCache.entrySet().removeIf(e -> e.getValue().expiresAtMs() <= cutoff);
            if (toolDefCache.size() >= MAX_TOOL_DEF_CACHE_ENTRIES) {
                toolDefCache.clear();
            }
        }
        toolDefCache.put(ref, new CachedToolDef(def == null ? Map.of() : def, System.currentTimeMillis() + TOOL_DEF_CACHE_TTL_MS));
    }

    private List<FlowNodePreview> buildChainNodes(List<String> stepTitles, List<String> refs,
                                                  boolean allReadOnly, boolean attached, long estDirectMs) {
        List<FlowNodePreview> nodes = new ArrayList<>();
        nodes.add(new FlowNodePreview(
                attached ? "已固化路由" : "意图槽位",
                "brand",
                "识别员工提问与业务参数",
                stepTitles.size() > 1 ? stepTitles.size() + " 步联动参数自动透传" : "高频只读请求快速路由",
                null));
        if (stepTitles.size() == 1) {
            nodes.add(new FlowNodePreview(
                    allReadOnly ? "只读能力" : "写入能力",
                    allReadOnly ? "info" : "warning",
                    stepTitles.get(0),
                    allReadOnly ? "沿用员工本人业务权限执行" : "写操作需人工审批门禁",
                    refs.get(0)));
        } else {
            String joined = String.join(" → ", stepTitles);
            nodes.add(new FlowNodePreview(
                    allReadOnly ? stepTitles.size() + " 步串联" : "多步含写入",
                    allReadOnly ? "info" : "warning",
                    truncate(joined, 36),
                    allReadOnly ? "固定顺序执行，跳过中间规划轮" : "写入步骤前自动串联审批门禁",
                    refs.get(0)));
        }
        if (!allReadOnly) {
            nodes.add(new FlowNodePreview("审批门禁", "warning", "写操作人工确认后执行", "草稿请在 Studio 审阅发布", null));
        } else {
            nodes.add(new FlowNodePreview(
                    "直达回复",
                    "success",
                    "预计 " + formatSec(estDirectMs) + " 直出回答",
                    "directAnswer = true · 省去规划与改写",
                    null));
        }
        return nodes;
    }

    private Map<String, Object> safeToolDef(String ref) {
        try {
            Map<String, Object> def = capabilityCatalog.getToolDefinition(ref);
            return def == null ? Map.of() : def;
        } catch (RuntimeException unavailable) {
            return Map.of();
        }
    }

    private static long elapsedMs(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private static int categoryOrder(String category) {
        return switch (category) {
            case "REASONING_HOT" -> 0;
            case "WRITE_CHAIN" -> 1;
            case "ERROR_HOT" -> 2;
            default -> 3;
        };
    }

    private static int computeHeatScore(int runs, long avgLatencyMs, boolean isError) {
        double freqPart = Math.min(55.0, Math.log1p(runs) * 18.0);
        double latencyPart = Math.min(35.0, (avgLatencyMs / 1000.0) * 4.5);
        double bonus = isError ? 12.0 : 0.0;
        return Math.max(25, Math.min(99, (int) Math.round(freqPart + latencyPart + bonus)));
    }

    private static int bucketIndex(LocalDateTime ts, LocalDateTime since, LocalDateTime now) {
        if (ts == null) return MATRIX_BUCKETS - 1;
        long totalSec = Math.max(1L, Duration.between(since, now).getSeconds());
        long offsetSec = Math.max(0L, Duration.between(since, ts).getSeconds());
        int idx = (int) ((offsetSec * MATRIX_BUCKETS) / totalSec);
        return Math.max(0, Math.min(MATRIX_BUCKETS - 1, idx));
    }

    private static List<Integer> normalizeBuckets(int[] raw) {
        int max = 0;
        for (int v : raw) if (v > max) max = v;
        List<Integer> out = new ArrayList<>(raw.length);
        for (int v : raw) {
            if (v <= 0 || max == 0) out.add(0);
            else out.add(Math.max(1, (int) Math.round((v * 10.0) / max)));
        }
        return out;
    }

    private static String buildChainTitle(List<String> stepTitles) {
        if (stepTitles.isEmpty()) return "高频业务流程";
        if (stepTitles.size() == 1) return stepTitles.get(0);
        if (stepTitles.size() == 2) return stepTitles.get(0) + " → " + stepTitles.get(1);
        return stepTitles.get(0) + " → " + stepTitles.get(1) + " 等 " + stepTitles.size() + " 步";
    }

    private static String friendlyErrorTitle(String code, String msg) {
        if (StringUtils.hasText(msg) && msg.length() <= 24) return msg;
        if (StringUtils.hasText(code)) return code;
        return "执行失败";
    }

    private static String shortRefName(String ref) {
        if (!StringUtils.hasText(ref)) return "未知能力";
        int colon = ref.lastIndexOf(':');
        String tail = colon >= 0 ? ref.substring(colon + 1) : ref;
        int dot = tail.lastIndexOf('.');
        return dot >= 0 ? tail.substring(dot + 1) : tail;
    }

    private static String cleanQuestion(String raw) {
        if (!StringUtils.hasText(raw)) return null;
        String cleaned = raw.replaceAll("\\s+", " ").trim();
        return cleaned.length() > 64 ? cleaned.substring(0, 63) + "…" : cleaned;
    }

    private static String formatSec(long ms) {
        if (ms <= 0) return "0.6s";
        if (ms < 1000) return ms + "ms";
        return String.format(Locale.ROOT, "%.1fs", ms / 1000.0);
    }

    private static String truncate(String s, int max) {
        if (!StringUtils.hasText(s)) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max - 1) + "…";
    }

    private static String shortHash(String input) {
        try {
            byte[] bytes = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(12);
            for (int i = 0; i < 6; i++) sb.append(String.format("%02x", bytes[i]));
            return sb.toString();
        } catch (Exception ex) {
            return Integer.toHexString(input.hashCode());
        }
    }

    private JsonNode json(String raw) {
        if (!StringUtils.hasText(raw)) return objectMapper.createObjectNode();
        try {
            return objectMapper.readTree(raw);
        } catch (Exception ignored) {
            return objectMapper.createObjectNode();
        }
    }

    private static <T> List<T> safeList(List<T> list) {
        return list == null ? List.of() : list;
    }

    private static Object value(Map<String, Object> row, String key) {
        if (row == null) return null;
        Object v = row.get(key);
        return v != null ? v : row.get(key.toUpperCase(Locale.ROOT));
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

    private static LocalDateTime parseDateTime(Object val) {
        if (val instanceof LocalDateTime dt) return dt;
        if (val instanceof java.sql.Timestamp ts) return ts.toLocalDateTime();
        if (val instanceof String s && StringUtils.hasText(s)) {
            try {
                return LocalDateTime.parse(s.trim().replace(' ', 'T'));
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    private static String firstText(String... values) {
        for (String v : values) {
            if (StringUtils.hasText(v)) return v.trim();
        }
        return null;
    }

    private record CachedOverview(EvolutionOverview value, long expiresAtMs) { }

    private record CachedToolDef(Map<String, Object> definition, long expiresAtMs) { }

    private record RankedChain(ChainCluster cluster, WorkflowSummary existingFlow,
                               boolean attached, String category, int heatScore) { }

    private static final class DailyAccumulator {
        int totalRuns;
        int directRuns;
        int reasoningRuns;
        int failedRuns;
        long latencySum;
        int latencySamples;
    }

    private static final class ChainCluster {
        final String projectCode;
        final String agentId;
        final String agentName;
        final List<String> sourceRefs;
        boolean allReadOnly;
        int runs;
        long latencyTotal;
        long tokenTotal;
        final Set<String> actors = new LinkedHashSet<>();
        final Set<String> sampleQuestions = new LinkedHashSet<>();
        final Set<String> sampleTraceIds = new LinkedHashSet<>();
        final int[] buckets = new int[MATRIX_BUCKETS];

        ChainCluster(String projectCode, String agentId, String agentName, List<String> sourceRefs, boolean allReadOnly) {
            this.projectCode = projectCode;
            this.agentId = agentId;
            this.agentName = agentName;
            this.sourceRefs = sourceRefs;
            this.allReadOnly = allReadOnly;
        }

        void record(String traceId, String actor, long latency, long tokens, String question, int bucket) {
            runs++;
            latencyTotal += latency;
            tokenTotal += tokens;
            if (StringUtils.hasText(actor)) actors.add(actor);
            if (StringUtils.hasText(question) && sampleQuestions.size() < 4) sampleQuestions.add(question);
            if (StringUtils.hasText(traceId) && sampleTraceIds.size() < 3) sampleTraceIds.add(traceId);
            buckets[bucket]++;
        }

        long avgLatencyMs() {
            return runs == 0 ? 0L : latencyTotal / runs;
        }

        long avgTokens() {
            return runs == 0 ? 0L : tokenTotal / runs;
        }
    }

    private static final class WorkflowCluster {
        final String projectCode;
        final String agentId;
        final String agentName;
        final String toolName;
        String workflowId;
        String workflowName;
        int runs;
        long latencyTotal;
        long tokenTotal;
        final Set<String> actors = new LinkedHashSet<>();
        final Set<String> sampleQuestions = new LinkedHashSet<>();
        final Set<String> sampleTraceIds = new LinkedHashSet<>();
        final int[] buckets = new int[MATRIX_BUCKETS];

        WorkflowCluster(String projectCode, String agentId, String agentName, String toolName,
                        String workflowId, String workflowName) {
            this.projectCode = projectCode;
            this.agentId = agentId;
            this.agentName = agentName;
            this.toolName = toolName;
            this.workflowId = workflowId;
            this.workflowName = workflowName;
        }

        void record(String traceId, String actor, long latency, long tokens, String question, int bucket) {
            runs++;
            latencyTotal += latency;
            tokenTotal += tokens;
            if (StringUtils.hasText(actor)) actors.add(actor);
            if (StringUtils.hasText(question) && sampleQuestions.size() < 4) sampleQuestions.add(question);
            if (StringUtils.hasText(traceId) && sampleTraceIds.size() < 3) sampleTraceIds.add(traceId);
            buckets[bucket]++;
        }

        long avgLatencyMs() {
            return runs == 0 ? 0L : latencyTotal / runs;
        }

        long avgTokens() {
            return runs == 0 ? 0L : tokenTotal / runs;
        }
    }

    private static final class ErrorCluster {
        final String projectCode;
        final String agentId;
        final String agentName;
        final String toolName;
        final String errorCode;
        String latestError = "";
        int runs;
        long latencyTotal;
        long tokenTotal;
        final Set<String> actors = new LinkedHashSet<>();
        final Set<String> sampleQuestions = new LinkedHashSet<>();
        final Set<String> sampleTraceIds = new LinkedHashSet<>();
        final int[] buckets = new int[MATRIX_BUCKETS];

        ErrorCluster(String projectCode, String agentId, String agentName, String toolName, String errorCode) {
            this.projectCode = projectCode;
            this.agentId = agentId;
            this.agentName = agentName;
            this.toolName = toolName;
            this.errorCode = errorCode;
        }

        void record(String traceId, String actor, long latency, long tokens, String question, String errMsg, int bucket) {
            runs++;
            latencyTotal += latency;
            tokenTotal += tokens;
            if (!StringUtils.hasText(latestError) && StringUtils.hasText(errMsg)) latestError = errMsg;
            if (StringUtils.hasText(actor)) actors.add(actor);
            if (StringUtils.hasText(question) && sampleQuestions.size() < 4) sampleQuestions.add(question);
            if (StringUtils.hasText(traceId) && sampleTraceIds.size() < 3) sampleTraceIds.add(traceId);
            buckets[bucket]++;
        }

        long avgLatencyMs() {
            return runs == 0 ? 0L : latencyTotal / runs;
        }

        long avgTokens() {
            return runs == 0 ? 0L : tokenTotal / runs;
        }
    }

    // ------------------------------------------------------------------ DTOs

    public record EvolutionOverview(
            int days,
            int totalConversations,
            int directRuns,
            int reasoningRuns,
            int failedRuns,
            int activeDirectFlowCount,
            int pendingHotspotCount,
            int errorHotspotCount,
            int coverageRate,
            long directAvgLatencyMs,
            long reasoningAvgLatencyMs,
            double speedupFactor,
            long estimatedSavedRounds,
            long estimatedSavedTokens,
            List<DailyTrendPoint> dailyTrend,
            List<ProjectSettingView> projects,
            List<HotspotView> hotspots) {
    }

    public record DailyTrendPoint(
            String day,
            int totalRuns,
            int directRuns,
            int reasoningRuns,
            int failedRuns,
            long avgLatencyMs) {
    }

    public record ProjectSettingView(
            String projectCode,
            String name,
            boolean autoEnableReadonlyFlows,
            int runCount,
            int agentCount) {
    }

    public record HotspotView(
            String id,
            String projectCode,
            String agentId,
            String agentName,
            String title,
            String shortTitle,
            String category,
            String sourceKind,
            List<String> sourceRefs,
            String workflowId,
            String workflowStatus,
            boolean attached,
            boolean readOnly,
            boolean canAutoCrystallize,
            boolean canDraft,
            int runCount,
            int uniqueUsers,
            long avgLatencyMs,
            long estimatedDirectLatencyMs,
            long avgTokens,
            int heatScore,
            List<Integer> timeBuckets,
            List<String> sampleQuestions,
            List<FlowNodePreview> nodes,
            String errorSummary,
            List<String> sampleTraceIds) {
    }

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
            String title,
            Boolean autoEnable,
            String modelInstanceId,
            String publishedBy) {
    }

    public record CrystallizeResult(
            String workflowId,
            String workflowKeySlug,
            String workflowName,
            String workflowStatus,
            boolean created,
            boolean attached,
            boolean requiresStudioReview,
            String toolName,
            Integer agentConfigVersion,
            String title) {
    }
}
