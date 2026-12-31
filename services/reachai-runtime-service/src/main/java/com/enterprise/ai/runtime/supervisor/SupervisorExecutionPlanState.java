package com.enterprise.ai.runtime.supervisor;

import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Per-run plan admission, ordered reservations and continuation state. No execution or audit I/O. */
final class SupervisorExecutionPlanState {
    private final Set<String> permittedToolNames;
    private final Set<String> repeatableToolNames;
    private final int maxReplans;
    private final int maxPlanSteps;
    private final int maxToolCalls;
    private final Set<String> completed = new LinkedHashSet<>();
    private final Set<String> blocked = new LinkedHashSet<>();
    private final Map<String, Integer> inFlight = new LinkedHashMap<>();
    private final Set<Integer> completedPositions = new LinkedHashSet<>();
    private int planCount;
    private int failureAtPlanNo = -1;
    private int cursor;
    private List<String> planned = List.of();
    private Map<String, Object> recordedPlan;

    SupervisorExecutionPlanState(Set<String> permittedToolNames, int maxReplans, int maxPlanSteps, int maxToolCalls) {
        this(permittedToolNames, Set.of(), maxReplans, maxPlanSteps, maxToolCalls);
    }

    SupervisorExecutionPlanState(Set<String> permittedToolNames, Set<String> repeatableToolNames,
                                 int maxReplans, int maxPlanSteps, int maxToolCalls) {
        this.permittedToolNames = new LinkedHashSet<>(permittedToolNames);
        this.repeatableToolNames = Set.copyOf(repeatableToolNames);
        if (!this.permittedToolNames.containsAll(this.repeatableToolNames)) {
            throw new IllegalArgumentException("Repeatable tools must belong to the permitted allowlist");
        }
        this.maxReplans = maxReplans;
        this.maxPlanSteps = maxPlanSteps;
        this.maxToolCalls = maxToolCalls;
    }

    /** Narrow the configured plan allowlist after role and before-model filters have run. */
    synchronized void restrictToRegistered(Set<String> registered) {
        permittedToolNames.retainAll(registered);
    }

    synchronized PlanDecision record(Map<String, Object> plan, int usedToolCalls) {
        return record(plan, usedToolCalls, false);
    }

    /** A reviewed SMART suffix is admitted atomically. No earlier reservation may be reopened. */
    synchronized PlanDecision record(Map<String, Object> plan, int usedToolCalls, boolean replaceRemaining) {
        if (!inFlight.isEmpty()) {
            return PlanDecision.rejected("Cannot replace the structured plan while a Workflow tool is running");
        }
        if (replaceRemaining && (cursor < 1 || !hasUnfinished() || failed()
                || !completedPrefix() || completedPositions.size() != cursor)) {
            return PlanDecision.rejected("A reviewed prefix must be complete before revising the remaining steps");
        }
        if (!replaceRemaining && hasUnfinished() && !failed()) {
            return PlanDecision.rejected("Continue the saved structured plan; replan is allowed only after a Workflow failure");
        }
        Object rawNames = plan == null ? null : plan.get("workflowToolNames");
        List<String> names = toolNames(rawNames);
        int rawCount = rawNames instanceof List<?> list ? list.size() : 0;
        boolean abandoned = names.isEmpty() && rawCount == 0 && planCount > 0 && failed();
        if (names.size() != rawCount || names.isEmpty() && !abandoned) {
            return PlanDecision.rejected("workflowToolNames must contain exact non-empty execution tool names; "
                    + "an empty list is allowed only when revising a failed plan");
        }
        if (hasNonRepeatableDuplicates(names)) {
            return PlanDecision.rejected("Only verified read-only Workflow tools may occur more than once in a plan");
        }
        if (!permittedToolNames.containsAll(names)) {
            return PlanDecision.rejected("workflowToolNames contains a tool outside the permitted published execution-tool allowlist");
        }
        int preserved = replaceRemaining ? cursor : 0;
        if (replaceRemaining && (names.size() <= preserved
                || !names.subList(0, preserved).equals(planned.subList(0, preserved)))) {
            return PlanDecision.rejected("The completed Workflow prefix must remain unchanged");
        }
        if (names.subList(preserved, names.size()).stream().anyMatch(name -> blocked.contains(name)
                || completed.contains(name) && !repeatableToolNames.contains(name))) {
            return PlanDecision.rejected("A revised plan must not include a Workflow tool already completed or marked non-retryable in this run");
        }
        if ((long) usedToolCalls + names.size() - preserved > maxToolCalls) {
            return PlanDecision.rejected("Structured plan exceeds the remaining execution-tool call limit");
        }
        if ((long) planCount + 1 > (long) maxReplans + 1) {
            return PlanDecision.rejected("Supervisor replan limit exceeded");
        }
        Object rawSteps = plan == null ? null : plan.get("steps");
        int stepCount = rawSteps instanceof List<?> list ? list.size() : 0;
        if (stepCount == 0 || stepCount > maxPlanSteps) {
            return PlanDecision.rejected("Plan must contain 1 to " + maxPlanSteps + " steps");
        }
        int nextPlanNo = planCount + 1;
        Map<String, Object> normalized = new LinkedHashMap<>(plan);
        normalized.put("workflowToolNames", List.copyOf(names));
        normalized.put("planNo", nextPlanNo);
        normalized.put("kind", nextPlanNo == 1 ? "PLAN" : "REPLAN");
        Map<String, Object> immutable;
        try {
            // Stage the complete immutable value before changing any admission counters or cursor.
            immutable = immutableMap(Map.copyOf(normalized));
        } catch (NullPointerException invalid) {
            return PlanDecision.rejected("Plan fields must not be null");
        }
        planCount = nextPlanNo;
        recordedPlan = immutable;
        planned = List.copyOf(names);
        cursor = preserved;
        if (!replaceRemaining) completedPositions.clear();
        failureAtPlanNo = -1;
        return new PlanDecision(null, immutable, nextPlanNo, abandoned);
    }

    synchronized String reserve(String toolName) {
        if (failed()) return "The previous execution tool failed; record a revised plan before continuing";
        if (completed.contains(toolName) && !repeatableToolNames.contains(toolName)) return "Execution tool already completed in this run; do not re-execute: " + toolName;
        if (blocked.contains(toolName)) return "Execution tool is non-retryable after failure in this run: " + toolName;
        if (planned.isEmpty() || cursor >= planned.size()) {
            return "No remaining structured execution-tool plan step permits: " + toolName;
        }
        if (inFlight.containsKey(toolName)) return "Execution tool is already running: " + toolName;
        int index = -1;
        for (int i = cursor; i < planned.size(); i++) {
            if (planned.get(i).equals(toolName) && !completedPositions.contains(i)) { index = i; break; }
        }
        if (index < 0) return "Execution tool is not present in the structured plan: " + toolName;
        for (int predecessor = cursor; predecessor < index; predecessor++) {
            if (!completedPositions.contains(predecessor) && !inFlight.containsValue(predecessor)) {
                return "Execution tool is out of order; next required tool is: " + planned.get(predecessor);
            }
        }
        inFlight.put(toolName, index);
        return null;
    }

    synchronized void release(String toolName) {
        if (StringUtils.hasText(toolName)) inFlight.remove(toolName);
    }

    synchronized void complete(String toolName) {
        Integer index = inFlight.get(toolName);
        if (index == null || index < cursor || completedPositions.contains(index)) {
            throw new IllegalStateException("Workflow completion does not match the structured plan cursor");
        }
        completedPositions.add(index);
        completed.add(toolName);
        if (!repeatableToolNames.contains(toolName)) blocked.add(toolName);
        while (cursor < planned.size() && completedPositions.contains(cursor)) cursor++;
    }

    synchronized void fail(String nonRetryableToolName) {
        failureAtPlanNo = planCount;
        if (StringUtils.hasText(nonRetryableToolName)) blocked.add(nonRetryableToolName);
    }

    synchronized boolean failed() { return failureAtPlanNo == planCount; }
    synchronized boolean isCompleted(String toolName) { return completed.contains(toolName); }
    synchronized boolean isBlocked(String toolName) { return blocked.contains(toolName); }
    synchronized int planCount() { return planCount; }
    synchronized boolean hasUnfinished() { return !planned.isEmpty() && cursor < planned.size(); }

    /** An input continuation can carry one pinned read, never a remaining sequence or a retry. */
    synchronized boolean canSuspendFinalRead(String toolName) {
        return StringUtils.hasText(toolName) && cursor == planned.size() - 1
                && blocked.isEmpty() && repeatableToolNames.contains(toolName)
                && approvedStepError(toolName) == null;
    }

    synchronized String finalAnswerBlockReason() {
        return hasUnfinished()
                ? "Complete the remaining structured execution-tool plan first; next required tool: " + planned.get(cursor)
                : null;
    }

    synchronized Snapshot snapshot() {
        return new Snapshot(planCount, cursor, planned, List.copyOf(completed),
                List.copyOf(completedPositions), List.copyOf(blocked), recordedPlan);
    }

    /** Replace incoming continuity markers with the execution owner's current plan. */
    synchronized Map<String, Object> approvalInput(Map<String, Object> input, Map<String, Integer> callCounts) {
        Map<String, Object> saved = new LinkedHashMap<>(input == null ? Map.of() : input);
        Map<String, Object> continuation = new LinkedHashMap<>();
        snapshot().writeTo(continuation);
        continuation.put("executionCallCounts", Map.copyOf(callCounts));
        saved.put("__supervisorContinuation", immutableMap(continuation));
        saved.put("__blockedWorkflowTools", List.copyOf(blocked));
        return saved;
    }

    synchronized String approvedStepError(String toolName) {
        if (planCount <= 0 || recordedPlan == null || planned.isEmpty()
                || cursor < 0 || cursor >= planned.size()
                || !planned.equals(toolNames(recordedPlan.get("workflowToolNames")))
                || !permittedToolNames.containsAll(planned)
                || hasNonRepeatableDuplicates(planned)) {
            return "Approval requires a valid saved execution plan";
        }
        if (!planned.get(cursor).equals(toolName) || completed.contains(toolName) && !repeatableToolNames.contains(toolName)
                || blocked.contains(toolName) || failed() || !inFlight.isEmpty()
                || !completedPrefix()) {
            return "Approved tool must be the next unfinished saved plan step";
        }
        return null;
    }

    /** Restore the existing owner-validated continuation contract before the run is published to other threads. */
    synchronized void restore(Map<String, Object> input) {
        if (input == null || input.isEmpty()) return;
        if (!input.containsKey("__supervisorContinuation")) {
            blocked.addAll(toolNames(input.get("__blockedWorkflowTools")));
            return;
        }
        if (!(input.get("__supervisorContinuation") instanceof Map<?, ?> continuation)) {
            throw new IllegalArgumentException("Invalid saved execution plan");
        }
        // An approval precedes dispatch. A completed Workflow has already advanced its saved cursor.
        var saved = Snapshot.read(continuation, permittedToolNames, repeatableToolNames);
        saved.validateLimits(maxReplans, maxPlanSteps, maxToolCalls);
        var counts = SupervisorExecutionCallCounts.parse(continuation.get("executionCallCounts"));
        counts.validateBudget(maxToolCalls);
        if (counts.total() < saved.completedCalls()
                || !saved.blockedToolNames().equals(Snapshot.names(input.get("__blockedWorkflowTools")))) {
            throw new IllegalArgumentException("Inconsistent saved execution plan");
        }
        planCount = saved.planCount();
        recordedPlan = saved.recordedPlan();
        planned = saved.plannedToolNames();
        cursor = saved.cursor();
        completed.addAll(saved.completedToolNames());
        completedPositions.addAll(saved.completedPlanPositions());
        blocked.addAll(saved.blockedToolNames());
    }

    private boolean hasNonRepeatableDuplicates(List<String> names) {
        Set<String> seen = new LinkedHashSet<>();
        for (String name : names) {
            if (!seen.add(name) && !repeatableToolNames.contains(name)) return true;
        }
        return false;
    }

    private boolean completedPrefix() {
        for (int i = 0; i < cursor; i++) if (!completedPositions.contains(i)) return false;
        return true;
    }

    static List<String> toolNames(Object value) {
        if (!(value instanceof List<?> list)) return List.of();
        List<String> names = new ArrayList<>();
        for (Object item : list) {
            String name = item == null ? null : String.valueOf(item).trim();
            if (StringUtils.hasText(name) && !"null".equalsIgnoreCase(name)) names.add(name);
        }
        return names;
    }

    private static Map<String, Object> immutableMap(Map<?, ?> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        source.forEach((key, value) -> copy.put((String) key, immutableValue(value)));
        return Collections.unmodifiableMap(copy);
    }

    private static Object immutableValue(Object value) {
        if (value instanceof Map<?, ?> map) return immutableMap(map);
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            list.forEach(item -> copy.add(immutableValue(item)));
            return Collections.unmodifiableList(copy);
        }
        return value;
    }

    record PlanDecision(String error, Map<String, Object> plan, int planNo, boolean abandonedFailedPath) {
        static PlanDecision rejected(String error) { return new PlanDecision(error, null, 0, false); }
    }

    record Snapshot(int planCount, int cursor, List<String> plannedToolNames,
                    List<String> completedToolNames, List<Integer> completedPlanPositions,
                    List<String> blockedToolNames, Map<String, Object> recordedPlan) {
        void writeTo(Map<String, Object> continuation) {
            continuation.put("continuationSchemaVersion", SupervisorWorkflowContinuation.SCHEMA_VERSION);
            continuation.put("planNo", planCount);
            continuation.put("recordedPlan", recordedPlan);
            continuation.put("plannedWorkflowToolNames", plannedToolNames);
            continuation.put("plannedWorkflowCursor", cursor);
            continuation.put("completedWorkflowToolNames", completedToolNames);
            continuation.put("completedPlanPositions", completedPlanPositions);
            continuation.put("blockedWorkflowToolNames", blockedToolNames);
        }

        static void requireCurrentSchema(Map<?, ?> saved) {
            if (integer(saved.get("continuationSchemaVersion")) != SupervisorWorkflowContinuation.SCHEMA_VERSION) {
                throw new IllegalArgumentException("Unsupported continuation schema version");
            }
        }

        static Snapshot read(Map<?, ?> saved, Set<String> allowed, Set<String> repeatable) {
            requireCurrentSchema(saved);
            int number = integer(saved.get("planNo"));
            var planned = names(saved.get("plannedWorkflowToolNames"));
            int cursor = integer(saved.get("plannedWorkflowCursor"));
            if (number < 1 || cursor < 0 || cursor >= planned.size()
                    || !(saved.get("recordedPlan") instanceof Map<?, ?> recorded)
                    || number != integer(recorded.get("planNo"))
                    || !(number == 1 ? "PLAN" : "REPLAN").equals(recorded.get("kind"))
                    || !planned.equals(recorded.get("workflowToolNames"))
                    || !(recorded.get("steps") instanceof List<?> steps) || steps.isEmpty()) {
                throw new IllegalArgumentException("Invalid saved plan identity, order or cursor");
            }
            var completed = names(saved.get("completedWorkflowToolNames"));
            var blocked = names(saved.get("blockedWorkflowToolNames"));
            var done = new LinkedHashSet<>(completed);
            var denied = new LinkedHashSet<>(blocked);
            if (!allowed.containsAll(planned) || !allowed.containsAll(done) || !allowed.containsAll(denied)
                    || done.size() != completed.size() || denied.size() != blocked.size()
                    || done.stream().anyMatch(name -> !repeatable.contains(name) && !denied.contains(name))) {
                throw new IllegalArgumentException("Invalid saved execution tools or retry restrictions");
            }
            if (!(saved.get("completedPlanPositions") instanceof List<?> positions)) {
                throw new IllegalArgumentException("Completed plan positions are required");
            }
            Set<Integer> indices = new LinkedHashSet<>();
            Set<String> positioned = new LinkedHashSet<>();
            for (Object raw : positions) {
                int index = integer(raw);
                if (index < 0 || index >= planned.size() || !indices.add(index) || !done.contains(planned.get(index))) {
                    throw new IllegalArgumentException("Invalid completed plan position");
                }
                positioned.add(planned.get(index));
            }
            var seen = new LinkedHashSet<String>();
            for (int i = 0; i < planned.size(); i++) {
                String name = planned.get(i);
                boolean finished = indices.contains(i);
                if ((!seen.add(name) && !repeatable.contains(name))
                        || (i < cursor && !finished) || (i == cursor && finished)
                        || (!finished && denied.contains(name))) {
                    throw new IllegalArgumentException("Invalid saved plan prefix, repetition or blocked step");
                }
            }
            // Replans retain turn-wide names even when their positions belong to an earlier plan.
            if (number == 1 && !positioned.equals(done)) {
                throw new IllegalArgumentException("Completed tools do not match their plan positions");
            }
            return new Snapshot(number, cursor, planned, completed, List.copyOf(indices), blocked, immutableMap(recorded));
        }

        int completedCalls() {
            var earlier = new LinkedHashSet<>(completedToolNames);
            completedPlanPositions.forEach(index -> earlier.remove(plannedToolNames.get(index)));
            return completedPlanPositions.size() + earlier.size();
        }

        void validateLimits(int maxReplans, int maxSteps, int maxCalls) {
            if (planCount > (long) maxReplans + 1 || ((List<?>) recordedPlan.get("steps")).size() > maxSteps
                    || plannedToolNames.size() > maxCalls) {
                throw new IllegalArgumentException("Saved plan exceeds the published limits");
            }
        }

        private static List<String> names(Object raw) {
            if (!(raw instanceof List<?> list) || !list.stream().allMatch(item -> item instanceof String name
                    && StringUtils.hasText(name) && name.equals(name.trim()) && !"null".equalsIgnoreCase(name))) {
                throw new IllegalArgumentException("Invalid saved execution tool names");
            }
            return list.stream().map(String.class::cast).toList();
        }

        private static int integer(Object value) {
            if (!(value instanceof Number)) throw new IllegalArgumentException("Saved plan requires an integer");
            try {
                return new java.math.BigDecimal(value.toString()).intValueExact();
            } catch (ArithmeticException | NumberFormatException invalid) {
                throw new IllegalArgumentException("Saved plan requires an exact integer", invalid);
            }
        }
    }
}
