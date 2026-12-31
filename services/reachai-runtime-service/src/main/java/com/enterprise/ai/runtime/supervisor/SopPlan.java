package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.capability.HttpApiJsonBinding;
import com.enterprise.ai.runtime.agent.AgentExecutionPolicies;
import com.enterprise.ai.runtime.agent.RuntimeResolvedWorkflowTarget;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.enterprise.ai.runtime.supervisor.SupervisorPromptSupport.*;

/** Per-turn, server-owned arguments and typed dependencies. The ordinary execution plan still
 * owns reservations, approvals, budgets and completed positions. Indexes in the contract start at 1. */
final class SopPlan {
    static final String KEY = "sopSequence";
    static final String CONTRACT = """
            For cooperating SMART workflows use steps [{name,values,bindings?,reviewAfter?}].
            When a later workflow needs an earlier field, use bindings:{inputName:{step:1,path:"items[].capacity"}}
            with a listed export path and a 1-based earlier step. Never copy, guess or also put that field in values.
            Only read-only SMART workflows exchange fields. Set reviewAfter:true on a read only if later
            read-only steps depend on counts or field availability. Never drop a required step or repeat a write.
            """;
    private static final ObjectMapper JSON = new ObjectMapper();
    private final List<Step> steps;
    private final Map<String,Map<String,Object>> results;
    private final int revisions;
    private final int resumed;
    private record Ref(int step, String path) {}
    private record Step(String name, Map<String,Object> values, Map<String,Ref> bindings, boolean reviewAfter) {}

    private SopPlan(List<Step> steps, Map<String,Map<String,Object>> results, int revisions, int resumed) {
        this.steps = List.copyOf(steps);
        this.results = new LinkedHashMap<>(results);
        this.revisions = revisions;
        this.resumed = resumed;
    }

    static boolean smart(SupervisorRunState state, RuntimeResolvedWorkflowTarget target) {
        var policy = state.policies.workflows().get(target.tool().getWorkflowId());
        return policy != null && policy.mode() == AgentExecutionPolicies.Mode.SMART;
    }

    static boolean offered(SupervisorRunState state, java.util.Collection<RuntimeResolvedWorkflowTarget> targets) {
        return !state.requiredRoute() && !resolveTrustedIdentity(state.request).isPersonal()
                && targets.stream().filter(t -> smart(state, t)).limit(2).count() == 2;
    }

    private static RuntimeResolvedWorkflowTarget target(SupervisorRunState state, String name) {
        return state.targets.stream().filter(t -> name.equals(t.tool().getToolName()) && smart(state, t))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown SMART step"));
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException("Invalid SOP plan");
    }

    static SopPlan propose(SupervisorRunState state, List<?> proposed, boolean replace) {
        require(!resolveTrustedIdentity(state.request).isPersonal() && !state.requiredRoute()
                && !proposed.isEmpty() && proposed.size() <= state.request.config().getMaxPlanSteps());
        var next = new ArrayList<Step>();
        var prior = state.sopPlan;
        int cursor = state.executionPlan.snapshot().cursor();
        if (replace) {
            require(prior != null && prior.canReview(state));
            next.addAll(prior.steps.subList(0, cursor));
        } else require(prior == null && state.executionPlan.planCount() == 0);
        for (var item : proposed) {
            require(item instanceof Map<?,?>);
            var raw = schemaFromObject(item);
            require(raw.get("name") instanceof String && raw.get("values") instanceof Map<?,?>
                    && (!raw.containsKey("bindings") || raw.get("bindings") instanceof Map<?,?>)
                    && (!raw.containsKey("reviewAfter") || raw.get("reviewAfter") instanceof Boolean));
            String name = (String) raw.get("name");
            var values = schemaFromObject(raw.get("values"));
            require(sanitizeModelArgs(values).equals(values));
            var refs = new LinkedHashMap<String,Ref>();
            for (var entry : schemaFromObject(raw.get("bindings")).entrySet()) {
                var ref = schemaFromObject(entry.getValue());
                require(ref.get("step") instanceof Integer && ref.get("path") instanceof String
                        && !values.containsKey(entry.getKey()) && refs.size() < 16);
                refs.put(SopOutputs.field(entry.getKey()), new Ref((int) ref.get("step"), (String) ref.get("path")));
            }
            next.add(new Step(name, values, Map.copyOf(refs), Boolean.TRUE.equals(raw.get("reviewAfter"))));
        }
        var plan = new SopPlan(next, replace ? prior.results : Map.of(), replace ? prior.revisions + 1 : 0,
                replace ? prior.resumed : 0);
        plan.validate(state, replace ? cursor : 0, replace);
        return plan;
    }

    private void validate(SupervisorRunState state, int start, boolean replacement) {
        require(steps.size() >= 2 && steps.size() <= state.request.config().getMaxPlanSteps());
        boolean readsOnly = replacement;
        for (int i = 0; i < steps.size(); i++) {
            Step step = steps.get(i);
            var to = target(state, step.name());
            if (i >= start && (readsOnly || step.reviewAfter() || !step.bindings().isEmpty()))
                require(SopOutputs.simpleRead(state, to));
            if (step.reviewAfter() && i >= start) {
                require(i + 1 < steps.size());
                readsOnly = true;
            }
            for (var entry : step.bindings().entrySet()) {
                var ref = entry.getValue();
                require(ref.step() >= 1 && ref.step() <= i && !step.values().containsKey(SopOutputs.field(entry.getKey())));
                var from = target(state, steps.get(ref.step() - 1).name());
                require(SopOutputs.simpleRead(state, from) && SopOutputs.fields(from).containsKey(ref.path()));
            }
        }
    }

    List<String> names() { return steps.stream().map(Step::name).toList(); }

    boolean canReview(SupervisorRunState state) {
        var plan = state.executionPlan.snapshot();
        int cursor = plan.cursor();
        return cursor > 0 && cursor < steps.size() && steps.get(cursor - 1).reviewAfter()
                && state.unconfirmedOutcomeCode == null && !state.confirmationPending()
                && !state.executionPlan.failed() && plan.planCount() <= state.request.config().getMaxReplans()
                && steps.subList(cursor - 1, steps.size()).stream()
                .allMatch(s -> SopOutputs.simpleRead(state, target(state, s.name())));
    }

    Map<String,Object> arguments(SupervisorRunState state, String name) {
        int cursor = state.executionPlan.snapshot().cursor();
        require(cursor < steps.size() && name.equals(steps.get(cursor).name()));
        var step = steps.get(cursor);
        var values = new LinkedHashMap<>(step.values());
        if (!step.bindings().isEmpty()) {
            var to = target(state, name);
            require(SopOutputs.simpleRead(state, to));
            step.bindings().forEach((key, ref) -> {
                var from = target(state, steps.get(ref.step() - 1).name());
                // After a wait, a saved projection still requires current grants on its source.
                require(state.allowedTool.test(from.tool().getToolName())
                        && state.adapter.policyService.canDiscoverWorkflow(state.request.agent(), state.request.config(),
                                from.tool(), state.request.input(), resolveTrustedIdentity(state.request))
                        && SopOutputs.simpleRead(state, from));
                Object value = results.getOrDefault(Integer.toString(ref.step()), Map.of()).get(ref.path());
                require(value != null);
                values.put(key, value);
            });
            SopOutputs.validateInput(to, values, step.bindings().keySet());
        }
        return values;
    }

    void completed(SupervisorRunState state, RuntimeResolvedWorkflowTarget target, String answer) {
        int done = state.executionPlan.snapshot().cursor();
        if (done < 1 || done >= steps.size()) return;
        Set<String> wanted = referenced(done, done);
        if (steps.get(done - 1).reviewAfter()) wanted.addAll(SopOutputs.fields(target).keySet());
        if (wanted.isEmpty() || !SopOutputs.simpleRead(state, target)) return;
        var projected = SopOutputs.project(target, answer, wanted);
        results.put(Integer.toString(done), projected);
    }

    private Set<String> referenced(int step, int cursor) {
        var paths = new LinkedHashSet<String>();
        for (int index = cursor; index < steps.size(); index++) {
            for (var ref : steps.get(index).bindings().values()) if (ref.step() == step) paths.add(ref.path());
        }
        return paths;
    }

    /** Let a downstream decision see which branch was selected and the cardinality behind it.
     * Counts are derived from validated bindings, never supplied by the planner. */
    Map<String,Object> decisionContext(int cursor, String workflow) {
        if (cursor < 0 || cursor >= steps.size() || !steps.get(cursor).name().equals(workflow)) return Map.of();
        var counts = new LinkedHashMap<String,Integer>();
        steps.get(cursor).bindings().forEach((field, ref) -> {
            Object projected = results.getOrDefault(Integer.toString(ref.step()), Map.of()).get(ref.path());
            if (projected instanceof List<?> list) counts.put(field, list.size());
        });
        return Map.of("selectedWorkflow", workflow, "step", cursor + 1, "planRevisions", revisions,
                "boundArrayCounts", counts);
    }

    Map<String,Object> progress(int cursor) {
        var sizes = new LinkedHashMap<String,Integer>();
        results.getOrDefault(Integer.toString(cursor), Map.of()).forEach((name, value) ->
                sizes.put(name, value instanceof List<?> rows ? rows.size() : 1));
        return Map.of("completed", cursor, "remaining", names().subList(cursor, steps.size()), "fieldCounts", sizes);
    }

    Map<String,Object> summary(int cursor, String status) {
        return Map.of("completed", cursor, "planned", steps.size(), "revisions", revisions, "resumes", resumed,
                "bindings", steps.stream().mapToInt(s -> s.bindings().size()).sum(), "status", status);
    }

    /** Session-internal only. Keep future literals and exactly those projections still needed after the wait. */
    void save(SupervisorRunState state, Map<String,Object> checkpoint) {
        int cursor = state.executionPlan.snapshot().cursor();
        var pending = new ArrayList<Step>();
        var projected = new LinkedHashMap<String,Object>();
        for (int i = 0; i < steps.size(); i++) {
            var step = steps.get(i);
            pending.add(i < cursor ? new Step(step.name(), Map.of(), step.bindings(), step.reviewAfter()) : step);
            if (i >= cursor) continue;
            var selected = new LinkedHashMap<>(results.getOrDefault(Integer.toString(i + 1), Map.of()));
            selected.keySet().retainAll(referenced(i + 1, cursor));
            if (!selected.isEmpty()) projected.put(Integer.toString(i + 1), selected);
        }
        var record = Map.of("steps", pending, "results", projected, "revisions", revisions, "resumes", resumed,
                "versions", pins(state));
        var saved = JSON.convertValue(record, Map.class);
        checkpoint.put(KEY, HttpApiJsonBinding.copyWire(saved, JSON));
    }

    private List<Long> pins(SupervisorRunState state) {
        return names().stream().map(name -> target(state, name).version().getId()).toList();
    }

    static SopPlan restore(SupervisorRunState state, Object raw) {
        var saved = JSON.valueToTree(raw);
        var snapshot = state.executionPlan.snapshot();
        require(!resolveTrustedIdentity(state.request).isPersonal() && saved.path("steps").isArray()
                && saved.path("steps").size() == snapshot.plannedToolNames().size());
        var steps = JSON.convertValue(saved.get("steps"), Step[].class);
        var data = new LinkedHashMap<String,Map<String,Object>>();
        saved.path("results").fields().forEachRemaining(item ->
                data.put(item.getKey(), schemaFromObject(JSON.convertValue(item.getValue(), Map.class))));
        var plan = new SopPlan(List.of(steps), data, saved.path("revisions").asInt(), saved.path("resumes").asInt() + 1);
        require(plan.names().equals(snapshot.plannedToolNames())
                && plan.pins(state).equals(List.of(JSON.convertValue(saved.get("versions"), Long[].class))));
        plan.validate(state, snapshot.cursor(), false);
        return plan;
    }
}
