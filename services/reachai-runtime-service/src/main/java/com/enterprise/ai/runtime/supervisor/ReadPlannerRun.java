package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.runtime.planner.PlannerSettings;
import com.enterprise.ai.runtime.planner.ReadPlanner;
import com.enterprise.ai.runtime.planner.ReadPlannerProtocol;

import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.interaction.a2ui.AgentUiTurn;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** One active phase. Only the server's counters survive a wait, never provider session identifiers. */
final class ReadPlannerRun implements AutoCloseable {
    enum Stop {
        BUSY("只读规划并发已满，请稍后重新发起查询。"),
        CIRCUIT("只读规划服务暂不可用，请稍后重新发起查询。"),
        TIMEOUT("本次只读规划已超时。"),
        DECISION("规划结果格式不符合约定，无法继续本次查询。"),
        RESPONSE("规划服务未返回可验证的结果或用量。"),
        TRANSPORT("规划服务连接中断，请稍后重新发起查询。"),
        BUDGET("已达到本次查询的规划预算，请缩小查询范围。");
        final String reason;
        Stop(String reason) { this.reason = reason; }
        Stopped error() { return new Stopped(this); }
    }
    static final class Stopped extends RuntimeException {
        final Stop stop;
        Stopped(Stop stop) { super("INTERACTIVE_PLANNER_" + stop); this.stop = stop; }
    }

    private final ConfiguredReadAdapter route;
    private final PlannerSettings.Limits limits;
    private final ReadPlannerProtocol protocol = new ReadPlannerProtocol();
    private ReadPlanner.Context binding;
    private long recoveries, corrections, unreported;
    private int phaseRequests;
    private long reasoning, reasoningReceipts, cacheReceipts;
    private ReadPlanner.Issue issue;
    private ReadPlanner.Session session;
    private long permit;
    private boolean admitted;
    private PlannerGate.Outcome outcome = PlannerGate.Outcome.NEUTRAL;
    private long requests, input, output, cached, priorStarts, elapsedMs, phases;
    private final Map<String,Long> steps = new java.util.LinkedHashMap<>();

    ReadPlannerRun(ConfiguredReadAdapter route) {
        this.route = route;
        this.limits = route.gate().limits;
    }

    void restore(AgentUiTurn ui) {
        if (ui != null && ui.query() != null) {
            var saved = ui.plannerUsage();
            requests = counter(saved, "requests");
            input = counter(saved, "inputTokens");
            output = counter(saved, "outputTokens");
            cached = counter(saved, "cachedInputTokens");
            priorStarts = counter(saved, "processStarts");
            elapsedMs = counter(saved, "latencyMs");
            phases = counter(saved, "phases");
            reasoning = optional(saved, "reasoningTokens");
            reasoningReceipts = optional(saved, "reasoningReceipts");
            cacheReceipts = optional(saved, "cacheReceipts");
            for (var step : ReadPlanner.Step.values()) {
                for (var name : java.util.List.of("Requests", "InputTokens", "OutputTokens", "LatencyMs")) {
                    String key = step.name().toLowerCase(java.util.Locale.ROOT) + name;
                    if (saved.containsKey(key)) steps.put(key, counter(saved, key));
                }
            }
            // Older outstanding forms predate retry telemetry.
            recoveries = counter(saved, "recoveries");
            corrections = counter(saved, "corrections");
            unreported = counter(saved, "unreported");
        }
    }

    void begin(ReadPlanner.Context context) {
        checkRemaining();
        permit = route.gate().enter();
        admitted = true;
        phases++;
        binding = context;
        try {
            session = route.planner().open(context);
        } catch (IllegalArgumentException local) {
            throw local;
        } catch (RuntimeException failure) {
            outcome = PlannerGate.Outcome.FAILURE;
            throw failure;
        }
    }

    private long optional(Map<?,?> saved, String key) {
        return saved.containsKey(key) ? counter(saved, key) : 0L;
    }

    private long counter(Map<?,?> saved, String key) {
        if (saved.get(key) instanceof Number n) {
            try {
                long count = new java.math.BigDecimal(n.toString()).longValueExact();
                if (count >= 0) return count;
            } catch (ArithmeticException | NumberFormatException invalid) {
                throw new IllegalStateException("Invalid planner accounting", invalid);
            }
        }
        throw new IllegalStateException("Missing planner accounting");
    }

    void checkRemaining() {
        if (requests >= limits.maxRequests() || input >= limits.maxInputTokens()
                || output >= limits.maxOutputTokens()) throw Stop.BUDGET.error();
    }

    int phaseRequests() { return phaseRequests; }

    void correction() { corrections++; }

    // Retry only the undecided step. No tool executor, lease acquisition or input dispatch lives here.
    ReadPlannerProtocol.Decision next(Map<String,Object> step, SupervisorDeadline deadline,
                                     RuntimeAgentExecutionCancellation cancellation, int stepLimit) {
        boolean repaired = false;
        while (true) {
            try {
                return decide(step, deadline.remaining(), cancellation);
            } catch (ReadPlannerProtocol.InvalidDecision bad) {
                issue = ReadPlanner.Issue.DECISION;
                if (repaired || phaseRequests >= stepLimit) throw Stop.DECISION.error();
                checkRemaining();
                repaired = true;
                correction();
                step = new java.util.LinkedHashMap<>(step);
                step.put("formatCorrection", "Return only action, arguments and answer. Use a permitted action. "
                        + "For read use {name, arguments:{...}} inside arguments. No extra keys or non-answer text.");
            } catch (ReadPlanner.InterruptedTransport lost) {
                issue = ReadPlanner.Issue.TRANSPORT;
                if (recoveries > 0 || phaseRequests >= stepLimit) throw Stop.TRANSPORT.error();
                checkRemaining();
                cancellation.throwIfCancelled();
                deadline.remaining();
                priorStarts += session.processStarts();
                var previous = session;
                session = null;
                previous.close();
                recoveries++;
                protocol.reset();
                try {
                    session = route.planner().open(binding);
                } catch (ReadPlanner.InterruptedTransport unavailable) {
                    throw Stop.TRANSPORT.error();
                }
            } catch (ReadPlanner.RejectedResponse rejected) {
                throw Stop.RESPONSE.error();
            }
        }
    }

    private void record(ReadPlanner.Reply reply) {
        if (reply == null || reply.inputTokens() == 0 || reply.outputTokens() == 0)
            throw new ReadPlanner.RejectedResponse("MISSING_PLANNER_USAGE", null, ReadPlanner.Issue.USAGE_MISSING);
        input = Math.addExact(input, reply.inputTokens());
        output = Math.addExact(output, reply.outputTokens());
        cached = Math.addExact(cached, reply.cachedInputTokens());
        if (reply.cacheReported()) cacheReceipts++;
        if (reply.reasoningTokens() != null) {
            reasoning = Math.addExact(reasoning, reply.reasoningTokens());
            reasoningReceipts++;
        }
        unreported--;
    }

    ReadPlannerProtocol.Decision decide(Map<String,Object> context, Duration remaining,
                                       RuntimeAgentExecutionCancellation cancellation) {
        checkRemaining();
        cancellation.throwIfCancelled();
        Duration cap = Duration.ofMillis(limits.timeoutMs());
        var timeout = cap.compareTo(remaining) < 0 ? cap : remaining;
        var prompt = protocol.prompt(context, session.incremental());
        if (prompt.length() > 256 * 1024 || prompt.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 256 * 1024)
            throw new IllegalArgumentException("Invalid planner input size");
        var current = step(context);
        long previousInput = input;
        long previousOutput = output;
        long start = System.nanoTime();
        requests++;
        phaseRequests++;
        unreported++;
        outcome = PlannerGate.Outcome.FAILURE;
        try {
            var budget = new ReadPlanner.Budget(current, limits.maxOutputTokens() - output);
            var reply = session.decide(prompt, timeout, cancellation, budget);
            record(reply);
            if (System.nanoTime() - start >= timeout.toNanos()) throw new ReadPlanner.Timeout("PLANNER_DEADLINE");
            if (input > limits.maxInputTokens() || output > limits.maxOutputTokens()) {
                outcome = PlannerGate.Outcome.SUCCESS;
                throw Stop.BUDGET.error();
            }
            var decision = ReadPlannerProtocol.parse(reply);
            outcome = PlannerGate.Outcome.SUCCESS;
            return decision;
        } catch (RuntimeAgentExecutionCancellation.CancellationSignal cancelled) {
            issue = ReadPlanner.Issue.CANCELLED;
            outcome = PlannerGate.Outcome.NEUTRAL;
            throw cancelled;
        } catch (IllegalStateException transport) {
            if (transport instanceof ReadPlanner.RejectedResponse rejected) {
                issue = rejected.issue();
                if (rejected.receipt() != null) record(rejected.receipt());
            }
            if (transport instanceof ReadPlanner.Busy) {
                issue = ReadPlanner.Issue.BUSY;
                route.gate().allocation.rejected();
                outcome = PlannerGate.Outcome.NEUTRAL;
                throw Stop.BUSY.error();
            }
            if (transport instanceof ReadPlanner.Timeout) {
                issue = ReadPlanner.Issue.TIMEOUT;
                route.gate().allocation.timedOut();
                throw Stop.TIMEOUT.error();
            }
            throw transport;
        } finally {
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            elapsedMs += elapsed;
            String prefix = current.name().toLowerCase(java.util.Locale.ROOT);
            steps.merge(prefix + "Requests", 1L, Long::sum);
            steps.merge(prefix + "InputTokens", input - previousInput, Long::sum);
            steps.merge(prefix + "OutputTokens", output - previousOutput, Long::sum);
            steps.merge(prefix + "LatencyMs", elapsed, Long::sum);
        }
    }

    private static ReadPlanner.Step step(Map<String,Object> context) {
        if (context.containsKey("formatCorrection") || context.containsKey("correction"))
            return ReadPlanner.Step.CORRECTION;
        if (Boolean.TRUE.equals(context.get("resumed")) || java.util.List.of("present").equals(context.get("allowedActions"))) return ReadPlanner.Step.PRESENTATION;
        if (context.containsKey("_metricFields") || context.get("_uiPaths") instanceof java.util.List<?> paths && !paths.isEmpty())
            return ReadPlanner.Step.SELECTION;
        return ReadPlanner.Step.DISCOVERY;
    }

    void checkpoint(AgentUiTurn ui) {
        checkRemaining(); // Do not issue a card that cannot be resumed with this budget.
        ui.savePlanner(route.interactiveBinding(), usage());
    }

    Map<String,Object> metadata(int rounds, String engine) {
        var metadata = new java.util.LinkedHashMap<String,Object>();
        metadata.put("modelRoundCount", rounds);
        metadata.put("usage", usage());
        metadata.put("contentStreamed", false);
        metadata.put("engine", engine);
        metadata.put("plannerProfile", route.profile());
        if (issue != null) metadata.put("plannerIssue", issue.name());
        return metadata;
    }

    Map<String,Object> usage() {
        var result = new java.util.LinkedHashMap<String,Object>(Map.of("requests", requests, "inputTokens", input, "outputTokens", output,
                "cachedInputTokens", cached, "processStarts", priorStarts + (session == null ? 0 : session.processStarts()),
                "latencyMs", elapsedMs, "phases", phases,
                "recoveries", recoveries, "corrections", corrections, "unreported", unreported));
        result.putAll(steps);
        result.put("cacheReceipts", cacheReceipts);
        result.put("reasoningReceipts", reasoningReceipts);
        if (reasoningReceipts > 0) result.put("reasoningTokens", reasoning);
        return Map.copyOf(result);
    }

    @Override public void close() {
        try {
            if (session != null) session.close();
        } finally {
            if (admitted) route.gate().leave(permit, outcome);
            admitted = false;
        }
    }
}
