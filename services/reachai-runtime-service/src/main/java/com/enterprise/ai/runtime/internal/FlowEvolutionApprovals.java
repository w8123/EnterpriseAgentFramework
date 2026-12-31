package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.agent.RuntimeAgentConfigService.WorkflowToolAttachmentState;
import com.enterprise.ai.runtime.agent.RuntimeAgentService.EvolutionAgentSummary;
import com.enterprise.ai.runtime.execution.RuntimeFlowConfirmationQuery;
import com.enterprise.ai.runtime.execution.RuntimeFlowConfirmationQuery.Confirmation;
import com.enterprise.ai.runtime.internal.FlowEvolutionDiscovery.Owner;
import com.enterprise.ai.runtime.internal.FlowEvolutionDiscovery.Workflow;
import com.enterprise.ai.runtime.internal.RuntimeFlowEvolutionService.ApprovalObservation;
import com.enterprise.ai.runtime.trace.RuntimeFlowEvolutionQuery;
import com.enterprise.ai.runtime.trace.RuntimeFlowEvolutionQuery.ApprovalNode;

import java.util.*;

import static com.enterprise.ai.runtime.internal.FlowEvolutionMetrics.measurement;
import static com.enterprise.ai.runtime.internal.FlowEvolutionMetrics.text;

/** Cross-check the execution and trace owners against the current assistant configuration. */
final class FlowEvolutionApprovals {
    private FlowEvolutionApprovals() {}
    private record Pin(Owner owner, Long configId, String workflow) {}
    private record Match(Workflow workflow, Confirmation confirmation) {}

    static Map<Workflow, ApprovalObservation> observe(Map<String, Map<String,Object>> runs,
            List<Map<String,Object>> spans, List<EvolutionAgentSummary> agents,
            List<WorkflowToolAttachmentState> bindings, RuntimeFlowEvolutionQuery traces,
            RuntimeFlowConfirmationQuery confirmations) {
        if (confirmations == null || runs.isEmpty() || bindings.isEmpty()) return Map.of();
        var current = new HashMap<String,EvolutionAgentSummary>();
        for (var agent : agents) if (agent.activeConfigVersionId() != null) current.put(agent.id(), agent);
        var pins = new HashSet<Pin>();
        var versions = new HashMap<Pin, Long>();
        for (var binding : bindings) {
            var agent = current.get(binding.agentId());
            if (agent == null || !binding.enabled() || binding.workflowVersionId() == null
                    || !agent.activeConfigVersionId().equals(binding.configVersionId())) continue;
            Pin pin = new Pin(new Owner(agent.projectCode(), agent.id()), binding.configVersionId(), binding.workflowId());
            if (pins.add(pin)) versions.put(pin, binding.workflowVersionId());
            else versions.remove(pin); // ambiguous binding
        }
        if (versions.isEmpty()) return Map.of();
        var candidates = new HashMap<String,Set<Workflow>>();
        var mixed = new HashSet<String>();
        for (var span : spans) {
            String trace = text(span, "traceId");
            var run = runs.get(trace);
            if (run == null) continue;
            var owner = new Owner(text(run, "projectCode"), text(run, "agentId"));
            String type = text(span, "spanType");
            if ("MANAGED_EXECUTOR".equals(type) || "A2A_DELEGATION".equals(type)
                    || !Objects.equals(owner.agent(), text(span, "agentId"))
                    || !Objects.equals(owner.project(), text(span, "projectCode"))) {
                mixed.add(trace);
                continue;
            }
            if (!"WORKFLOW_TOOL".equals(type) || text(run, "tenantId") == null) continue;
            String workflow = text(span, "nodeId");
            Long version = versions.get(new Pin(owner, measurement(run, "agentConfigVersionId"), workflow));
            if (version != null) candidates.computeIfAbsent(trace, key -> new HashSet<>())
                    .add(new Workflow(owner, workflow, version));
        }
        candidates.keySet().removeAll(mixed);
        if (candidates.isEmpty()) return Map.of();
        var matches = new LinkedHashMap<ApprovalNode, Match>();
        for (var row : confirmations.byTraces(candidates.keySet())) {
            var run = runs.get(row.traceId());
            if (run == null || row.id() == null || row.nodeId() == null || row.tenantId() == null
                    || !row.tenantId().equals(text(run, "tenantId"))) continue;
            String agent = text(run, "agentId");
            // Workflow waits carry their agent via the authenticated run, not the Agent-input session column.
            if (row.agentId() != null && !row.agentId().equals(agent)) continue;
            var key = new Workflow(new Owner(row.projectCode(), agent), row.workflowId(), row.workflowVersionId());
            if (!candidates.getOrDefault(row.traceId(), Set.of()).contains(key)) continue;
            matches.put(new ApprovalNode(row.id(), row.traceId(), row.projectCode(), row.tenantId(), agent,
                    row.workflowId(), row.workflowVersionId(), row.nodeId()), new Match(key, row));
        }
        if (matches.isEmpty()) return Map.of();
        var verified = traces.verifiedApprovalIds(matches.keySet());
        var totals = new HashMap<Workflow, Counts>();
        matches.forEach((key, match) -> {
            if (verified.contains(key.interactionId())) {
                totals.computeIfAbsent(match.workflow(), ignored -> new Counts()).add(match.confirmation());
            }
        });
        var result = new HashMap<Workflow, ApprovalObservation>();
        totals.forEach((key, count) -> result.put(key, count.snapshot()));
        return Map.copyOf(result);
    }

    private static final class Counts {
        private final Set<String> traces = new LinkedHashSet<>();
        private int total, waiting, resuming, approved, rejected, cancelled, expired, completed, failed, unknown;

        void add(Confirmation row) {
            total++;
            traces.add(row.traceId());
            switch (row.status()) {
                case "WAITING_USER" -> waiting++;
                case "RESUMING" -> resuming++;
                case "CANCELLED" -> cancelled++;
                case "EXPIRED" -> expired++;
                case "COMPLETED", "FAILED" -> {
                    switch (row.decision()) {
                        case "REJECTED" -> rejected++;
                        case "TIMEOUT" -> expired++;
                        case "APPROVED" -> {
                            approved++;
                            if ("FAILED".equals(row.status())) failed++;
                            else if ("TERMINAL".equals(row.completion())) completed++;
                            // A NEXT receipt only means another confirmation was created.
                            else if (!"NEXT".equals(row.completion())) unknown++;
                        }
                        default -> unknown++;
                    }
                }
                default -> unknown++;
            }
        }

        ApprovalObservation snapshot() {
            return new ApprovalObservation(traces.size(), total, waiting, resuming, approved, rejected, cancelled,
                    expired, completed, failed, unknown, traces.stream().sorted().limit(5).toList());
        }
    }
}
