package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.trace.SopEvidence;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.enterprise.ai.runtime.supervisor.SupervisorPromptSupport.resolveTrustedIdentity;

/** Only server-owned, verified continuations may carry counters across a wait. No provider session is persisted. */
final class WorkflowTurnEvidence {
    private WorkflowTurnEvidence() {}

    private static final List<String> COUNTERS = List.of("requests", "inputTokens", "outputTokens", "cachedInputTokens",
            "processStarts", "latencyMs", "unreported", "reasoningTokens", "reasoningReceipts", "cacheReceipts");

    static void save(SupervisorRunState state, Map<String,Object> checkpoint) {
        checkpoint.remove(SopPlan.KEY);
        if (state.sopPlan != null) state.sopPlan.save(state, checkpoint);
        checkpoint.put("engine", state.runtimeType);
        checkpoint.remove("engineBinding");
        if (state.policies.binding() != null) checkpoint.put("engineBinding", state.policies.binding());
        checkpoint.put("extraReads", state.extraReads.get());
        checkpoint.remove("sop");
        checkpoint.remove("sopRuns");
        if (!resolveTrustedIdentity(state.request).isPersonal()) {
            var reviews = sanitize(state.sopRuns);
            if (!reviews.isEmpty()) checkpoint.put("sopRuns", reviews);
        }
        var totals = usage(state);
        if (totals.isEmpty()) checkpoint.remove("plannerUsage");
        else checkpoint.put("plannerUsage", totals);
    }

    static void restore(SupervisorRunState state, Map<?,?> saved) {
        if (saved.containsKey(SopPlan.KEY)) state.sopPlan = SopPlan.restore(state, saved.get(SopPlan.KEY));
        Object reads = saved.containsKey("extraReads") ? saved.get("extraReads") : 0;
        Integer maximum = state.request.config().getMaxWorkflowCalls();
        if (!(reads instanceof Integer || reads instanceof Long) || ((Number) reads).longValue() < 0
                || ((Number) reads).longValue() > (maximum == null ? 0 : maximum))
            throw new IllegalArgumentException("Invalid saved supplementary read count");
        state.extraReads.set(((Number) reads).intValue());
        state.priorUsage = counters(saved.get("plannerUsage"));
        state.sopRuns.clear();
        if (!resolveTrustedIdentity(state.request).isPersonal()) state.sopRuns.addAll(runs(saved));
    }

    static List<Map<String,Object>> runs(Map<?,?> saved) {
        return saved != null && saved.get("sopRuns") instanceof List<?> rows ? sanitize(rows) : List.of();
    }

    private static List<Map<String,Object>> sanitize(List<?> rows) {
        if (rows == null || rows.isEmpty()) return List.of();
        return rows.stream().limit(48).map(SopEvidence::sanitize).filter(row -> !row.isEmpty()).toList();
    }

    private static Map<String,Object> counters(Object raw) {
        if (!(raw instanceof Map<?,?> values)) return Map.of();
        var counts = new LinkedHashMap<String,Object>();
        for (String key : COUNTERS) {
            Object value = values.get(key);
            if ((value instanceof Long || value instanceof Integer) && ((Number) value).longValue() >= 0)
                counts.put(key, ((Number) value).longValue());
        }
        return Map.copyOf(counts);
    }

    /** Read-only snapshot. Taking one for an approval and another at finish cannot bill a phase twice. */
    static Map<String,Object> usage(SupervisorRunState state) {
        return combined(state.priorUsage, state.decisionSession);
    }

    static Map<String,Object> combined(Object previousUsage,
            com.enterprise.ai.runtime.decision.DecisionEngines.Session current) {
        var totals = new LinkedHashMap<>(counters(previousUsage));
        if (current != null) counters(current.usage()).forEach((key, count) -> totals.merge(key, count,
                (previous, delta) -> add((long) previous, (long) delta)));
        return Map.copyOf(totals);
    }

    static void attach(Map<String,Object> meta, List<Map<String,Object>> runs, Object planner, boolean personal) {
        // Compute usage before attaching the sanitized reviews to avoid counting them twice.
        meta.remove("sop");
        meta.remove("sopRuns");
        var reviews = sanitize(runs);
        var primary = counters(planner);
        if (!primary.isEmpty()) meta.put("plannerUsage", primary);
        if (!meta.containsKey("tokenCost")) {
            // AgentScope's trace-wide model ledger, when present, already includes independent platform calls.
            var measured = counters(meta.get("plannerUsage"));
            if (hasTokens(measured)) {
                meta.put("tokenCost", capped(tokens(measured)));
            } else {
                // The native model's tokenCost covers every round. Its _chat_usage describes
                // only the last reply and can be smaller after tool calls or memory lookups.
                Object nativeTotal = meta.get("model") instanceof Map<?,?> model ? model.get("tokenCost") : null;
                boolean measuredRounds = (nativeTotal instanceof Integer || nativeTotal instanceof Long)
                        && ((Number) nativeTotal).longValue() >= 0;
                long total = measuredRounds ? ((Number) nativeTotal).longValue()
                        : RuntimeRunLifecycleService.resolveTokenCost(meta);
                boolean reported = measuredRounds;
                // Without a trace-wide ledger, independent SOP receipts are disjoint from the native model.
                for (var review : reviews) {
                    var counts = counters(review.get("usage"));
                    if (!hasTokens(counts)) continue;
                    total = add(total, tokens(counts));
                    reported = true;
                }
                if (reported) meta.put("tokenCost", capped(total));
            }
        }
        if (!personal && !reviews.isEmpty()) {
            meta.put("sopRuns", reviews);
        }
    }

    private static boolean hasTokens(Map<String,Object> usage) {
        return usage.containsKey("inputTokens") || usage.containsKey("outputTokens");
    }

    private static long tokens(Map<String,Object> usage) {
        return add((long) usage.getOrDefault("inputTokens", 0L), (long) usage.getOrDefault("outputTokens", 0L));
    }

    private static long add(long left, long right) {
        return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
    }

    private static int capped(long total) { return (int) Math.min(Integer.MAX_VALUE, total); }
}
