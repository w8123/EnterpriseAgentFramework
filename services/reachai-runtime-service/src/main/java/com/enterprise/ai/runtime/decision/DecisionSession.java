package com.enterprise.ai.runtime.decision;

import com.enterprise.ai.runtime.decision.DecisionEngines.Decision;
import com.enterprise.ai.runtime.decision.DecisionEngines.Failure;
import com.enterprise.ai.runtime.decision.DecisionEngines.Option;
import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.planner.PlannerCircuit;
import com.enterprise.ai.runtime.planner.PlannerCircuit.Outcome;
import com.enterprise.ai.runtime.planner.ReadPlanner;

import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** One proposal per request. A rejected response is still accounted for, and never replayed. */
final class DecisionSession implements DecisionEngines.Session {
    private final Option option;
    private final PlannerCircuit circuit;
    private final long permit;
    private final ReadPlanner.Session transport;
    private long requests, input, output, cached, reasoning, cacheReceipts, reasoningReceipts, unreported, latency;
    private Outcome outcome = Outcome.NEUTRAL;
    private boolean closed;

    DecisionSession(Option option, PlannerCircuit circuit, long permit, ReadPlanner.Session transport) {
        this.option = option;
        this.circuit = circuit;
        this.permit = permit;
        this.transport = Objects.requireNonNull(transport);
    }

    @Override public Option option() { return option; }

    @Override public synchronized Decision decide(Map<String,Object> context, Collection<String> allowedActions,
                                                  Duration remaining, RuntimeAgentExecutionCancellation cancellation) {
        if (closed || outcome == Outcome.FAILURE) throw new Failure("CLOSED");
        cancellation.throwIfCancelled();
        if (requests >= option.maxRequests() || input >= option.maxInputTokens() || output >= option.maxOutputTokens())
            throw new Failure("BUDGET");
        if (remaining == null || remaining.isZero() || remaining.isNegative()) throw new Failure("TIMEOUT");
        var timeout = Duration.ofMillis(option.timeoutMs());
        if (remaining.compareTo(timeout) < 0) timeout = remaining;
        var actions = List.copyOf(allowedActions);
        long start = System.nanoTime();
        String prompt = DecisionProtocol.prompt(context, actions);
        var budget = new ReadPlanner.Budget(ReadPlanner.Step.SELECTION, option.maxOutputTokens() - output);
        requests++;
        unreported++;
        outcome = Outcome.FAILURE;
        try {
            var reply = transport.decide(prompt, timeout, cancellation, budget);
            record(reply);
            cancellation.throwIfCancelled();
            if (System.nanoTime() - start >= timeout.toNanos()) throw new ReadPlanner.Timeout("DEADLINE");
            if (input > option.maxInputTokens() || output > option.maxOutputTokens()) {
                outcome = Outcome.SUCCESS;
                throw new Failure("BUDGET");
            }
            Decision decision = DecisionProtocol.parse(reply.message(), actions);
            outcome = Outcome.SUCCESS;
            return decision;
        } catch (RuntimeAgentExecutionCancellation.CancellationSignal cancelled) {
            outcome = Outcome.NEUTRAL;
            throw cancelled;
        } catch (ReadPlanner.RejectedResponse rejected) {
            if (rejected.receipt() != null) record(rejected.receipt());
            throw new Failure(rejected.issue().name());
        } catch (ReadPlanner.Busy busy) {
            circuit.allocation.rejected();
            outcome = Outcome.NEUTRAL;
            throw new Failure("BUSY");
        } catch (ReadPlanner.Timeout timeoutFailure) {
            circuit.allocation.timedOut();
            throw new Failure("TIMEOUT");
        } catch (ReadPlanner.InterruptedTransport interrupted) {
            throw new Failure("TRANSPORT");
        } catch (Failure failure) {
            throw failure;
        } catch (RuntimeException provider) {
            throw new Failure("PROVIDER");
        } finally {
            latency += TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        }
    }

    private void record(ReadPlanner.Reply reply) {
        if (reply == null || reply.inputTokens() <= 0 || reply.outputTokens() <= 0) throw new Failure("USAGE_MISSING");
        try {
            long nextInput = Math.addExact(input, reply.inputTokens());
            long nextOutput = Math.addExact(output, reply.outputTokens());
            input = nextInput;
            output = nextOutput;
        } catch (ArithmeticException overflow) {
            throw new Failure("USAGE_CONFLICT");
        }
        cached += reply.cachedInputTokens();
        if (reply.cacheReported()) cacheReceipts++;
        if (reply.reasoningTokens() != null) {
            reasoningReceipts++;
            reasoning += reply.reasoningTokens();
        }
        unreported--;
    }

    @Override public synchronized Map<String,Object> usage() {
        var usage = new LinkedHashMap<String,Object>(Map.of("requests", requests, "inputTokens", input,
                "outputTokens", output, "cachedInputTokens", cached, "processStarts", (long) transport.processStarts(),
                "latencyMs", latency, "unreported", unreported, "cacheReceipts", cacheReceipts,
                "reasoningReceipts", reasoningReceipts));
        if (reasoningReceipts > 0) usage.put("reasoningTokens", reasoning);
        return Map.copyOf(usage);
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        try {
            transport.close();
        } catch (RuntimeException failure) {
            outcome = Outcome.FAILURE;
            throw new Failure("PROVIDER");
        } finally {
            circuit.leave(permit, outcome);
        }
    }
}
