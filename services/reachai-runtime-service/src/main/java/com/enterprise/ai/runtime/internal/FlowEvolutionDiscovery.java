package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService.WorkflowToolAttachmentState;
import com.enterprise.ai.runtime.internal.FlowEvolutionMetrics.Observation;
import com.enterprise.ai.runtime.internal.FlowEvolutionMetrics.Samples;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.enterprise.ai.runtime.internal.FlowEvolutionMetrics.*;

/** Mine complete observed sequences. Repeats, order and the suffix after step four are meaningful. */
final class FlowEvolutionDiscovery {
    record Owner(String project, String agent) {}
    record Path(Owner owner, List<String> refs) {}
    record Workflow(Owner owner, String id, Long version) {}
    record Failure(Owner owner, String tool, String code) {}

    static final class Chain {
        final Samples samples = new Samples();
        final List<Boolean> reads;
        boolean inconsistent;

        Chain(List<Boolean> reads) { this.reads = List.copyOf(reads); }
        boolean readOnly() { return !inconsistent && reads.stream().allMatch(Boolean::booleanValue); }
    }

    final Map<Path, Chain> chains = new LinkedHashMap<>();
    final Map<Workflow, Samples> delivered = new LinkedHashMap<>();
    final Map<Workflow, RuntimeFlowEvolutionService.ApprovalObservation> approvals;
    final Map<Failure, Samples> failures = new LinkedHashMap<>();
    final Map<Owner, String> names = new HashMap<>();
    final Map<String, Integer> projectCounts = new HashMap<>();
    final FlowEvolutionMetrics metrics = new FlowEvolutionMetrics();
    private record Delivery(Workflow workflow, Observation sample) {}
    private final List<Delivery> pending = new ArrayList<>();
    private record Pin(String agent, Long config, String workflow) {}
    private final Map<Pin, Long> versions = new HashMap<>();
    private final ObjectReader reader;

    FlowEvolutionDiscovery(ObjectMapper json, Map<String, Map<String,Object>> runs,
                           List<Map<String,Object>> spans,
                           List<WorkflowToolAttachmentState> bindings,
                           Map<Workflow, RuntimeFlowEvolutionService.ApprovalObservation> approvals) {
        this.approvals = approvals;
        for (var state : bindings) {
            if (state.configVersionId() != null && state.workflowVersionId() != null) {
                versions.put(new Pin(state.agentId(), state.configVersionId(), state.workflowId()), state.workflowVersionId());
            }
        }
        reader = json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        var groups = new HashMap<String, List<Map<String,Object>>>();
        var mixed = new HashSet<String>();
        for (var span : spans) {
            String trace = text(span, "traceId");
            var run = runs.get(trace);
            if (run == null || "SOP_REVIEW".equals(text(span, "spanType"))) continue;
            if (!Objects.equals(text(run, "projectCode"), text(span, "projectCode"))
                    || !Objects.equals(text(run, "agentId"), text(span, "agentId"))) {
                mixed.add(trace);
                continue;
            }
            groups.computeIfAbsent(trace, key -> new ArrayList<>()).add(span);
        }
        groups.values().forEach(group -> group.sort(Comparator.comparingLong(row ->
                Objects.requireNonNullElse(measurement(row, "spanRowId"), 0L))));
        runs.forEach((trace, run) -> classify(run, groups.getOrDefault(trace, List.of()), mixed.contains(trace),
                Observation.from(run)));
    }

    /** The catalog review can disqualify stale direct markers for a write workflow, even without a retained wait. */
    void finishDeliveryMetrics() {
        for (var delivery : pending) {
            metrics.observe(delivery.sample(), false, true, true, delivered.containsKey(delivery.workflow()));
        }
        pending.clear();
    }

    private void classify(Map<String,Object> run, List<Map<String,Object>> spans, boolean mixed, Observation sample) {
        var owner = new Owner(text(run, "projectCode"), text(run, "agentId"));
        if (owner.project() != null) projectCounts.merge(owner.project(), 1, Integer::sum);
        if (text(run, "agentName") != null) names.putIfAbsent(owner, text(run, "agentName"));
        String status = text(run, "status");
        boolean failed = "FAILED".equals(status) || "TIMED_OUT".equals(status);
        boolean completed = "COMPLETED".equals(status);
        var workflows = spans.stream().filter(row -> "WORKFLOW_TOOL".equals(text(row, "spanType"))).toList();
        var capabilities = spans.stream().filter(row -> "PROJECT_CAPABILITY".equals(text(row, "spanType"))).toList();
        boolean hasWorkflow = !workflows.isEmpty() || Objects.requireNonNullElse(measurement(run, "workflowCallCount"), 0L) > 0;
        Workflow deliveredVersion = null;
        if (completed && !mixed && workflows.size() == 1 && spans.size() == 1
                && "SUCCESS".equals(text(workflows.get(0), "spanStatus"))
                && Boolean.TRUE.equals(value(run, "directFlowDelivered"))) {
            String id = text(workflows.get(0), "nodeId");
            Long version = versions.get(new Pin(owner.agent(), measurement(run, "agentConfigVersionId"), id));
            if (id != null && version != null) {
                var key = new Workflow(owner, id, version);
                if (!approvals.containsKey(key)) deliveredVersion = key;
            }
        }
        if (deliveredVersion != null) pending.add(new Delivery(deliveredVersion, sample));
        else metrics.observe(sample, failed, completed, hasWorkflow || !capabilities.isEmpty(), false);
        if (owner.project() == null || (!completed && !failed)) return;
        var failedSpan = spans.stream().filter(row -> {
            String state = text(row, "spanStatus");
            return "FAILED".equals(state) || "ERROR".equals(state) || "TIMEOUT".equals(state);
        }).findFirst().orElse(null);
        if (failed || failedSpan != null) {
            String code = Objects.requireNonNullElse(text(failedSpan, "spanErrorCode"),
                    Objects.requireNonNullElse(text(run, "errorCode"), "EXECUTION_FAILED"));
            var key = new Failure(owner, text(failedSpan, "toolName"), code);
            failures.computeIfAbsent(key, ignored -> new Samples()).add(sample);
            return;
        }
        if (owner.agent() == null || mixed) return;
        if (deliveredVersion != null) {
            delivered.computeIfAbsent(deliveredVersion, ignored -> new Samples()).add(sample);
            return;
        }
        if (hasWorkflow || capabilities.isEmpty() || spans.size() != capabilities.size()) return;
        readChain(owner, capabilities, sample);
    }

    record CapabilityCall(String ref, boolean readOnly) {}

    static CapabilityCall capabilityCall(com.fasterxml.jackson.databind.JsonNode outcome) {
        if (outcome == null || !"CAPABILITY".equals(outcome.path("sourceKind").textValue())
                || !outcome.path("readOnly").isBoolean() || !outcome.path("approvalPending").isBoolean()) return null;
        String ref = outcome.path("sourceRef").textValue();
        if (ref == null || ref.isBlank() || !ref.equals(ref.trim()) || ref.length() > 512) return null;
        return new CapabilityCall(ref, outcome.path("readOnly").booleanValue() && !outcome.path("approvalPending").booleanValue());
    }

    private void readChain(Owner owner, List<Map<String,Object>> steps, Observation sample) {
        var refs = new ArrayList<String>();
        var reads = new ArrayList<Boolean>();
        for (var span : steps) {
            if (!"SUCCESS".equals(text(span, "spanStatus"))) return;
            String raw = text(span, "outputSummary");
            if (raw == null || raw.length() > 4000) return;
            try {
                var call = capabilityCall(reader.readTree(raw));
                if (call == null) return;
                refs.add(call.ref());
                reads.add(call.readOnly());
            } catch (java.io.IOException invalid) {
                // A malformed middle step invalidates the entire candidate. Never promote its prefix.
                return;
            }
        }
        var chain = chains.computeIfAbsent(new Path(owner, List.copyOf(refs)), ignored -> new Chain(reads));
        if (!chain.reads.equals(reads)) chain.inconsistent = true;
        chain.samples.add(sample);
    }
}
