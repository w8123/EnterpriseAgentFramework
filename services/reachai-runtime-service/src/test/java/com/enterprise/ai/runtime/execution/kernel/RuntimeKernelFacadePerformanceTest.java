package com.enterprise.ai.runtime.execution.kernel;

import com.enterprise.ai.runtime.client.capability.RuntimeCapabilityCatalogClient;
import com.enterprise.ai.runtime.client.control.RuntimeControlCatalogClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatData;
import com.enterprise.ai.runtime.client.model.RuntimeModelServiceClient.ModelChatResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutionResult;
import com.enterprise.ai.runtime.execution.RuntimeGraphSpecExecutor;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * Compare graph execution with and without the facade and trace projection.
 * Both paths use the same engine. The simulated 20 ms
 * model boundary keeps this benchmark representative of production I/O instead of a parser microbench.
 */
class RuntimeKernelFacadePerformanceTest {

    private static final int WARMUP_ROUNDS = 20;
    // Keep 15 samples above P95 so a few delayed wake-ups have less influence on the comparison.
    private static final int SAMPLE_COUNT = 300;
    private static final long MODEL_LATENCY_NANOS = 20_000_000L;
    private static final long CLOCK_TOLERANCE_NANOS = 250_000L;
    private static final String GRAPH = """
            {
              "schemaVersion":2,
              "entryNodeId":"llm",
              "exitNodeIds":["llm"],
              "nodes":[{"id":"llm","type":"LLM","config":{
                "modelInstanceId":"benchmark-model","messages":[{"role":"user","content":"{{ input }}"}]
              }}],
              "edges":[]
            }
            """;
    private static final Map<String, Object> INPUT = Map.of("message", "benchmark");

    @Test
    void facadeP95AddsNoMoreThanFivePercentToRepresentativeExecution() {
        var modelWait = new java.util.concurrent.atomic.AtomicLong();
        RuntimeModelServiceClient model = request -> {
            long waitStarted = System.nanoTime();
            long remaining = MODEL_LATENCY_NANOS;
            do {
                // parkNanos may return early; every sample must include the declared model latency.
                LockSupport.parkNanos(remaining);
                if (Thread.currentThread().isInterrupted()) {
                    throw new IllegalStateException("Performance sample interrupted during model wait");
                }
                remaining = MODEL_LATENCY_NANOS - (System.nanoTime() - waitStarted);
            } while (remaining > 0);
            modelWait.set(System.nanoTime() - waitStarted);
            return new ModelChatResult(200, "ok",
                    new ModelChatData("answer", "benchmark-model", "test", null, null, null, "stop"));
        };
        ObjectMapper mapper = new ObjectMapper();
        RuntimeCapabilityCatalogClient capability = mock(RuntimeCapabilityCatalogClient.class);
        RuntimeControlCatalogClient control = mock(RuntimeControlCatalogClient.class);
        RuntimeGraphSpecExecutionEngine baseline =
                new RuntimeGraphSpecExecutionEngine(mapper, model, capability, control);
        RuntimeGraphSpecExecutor candidate =
                new RuntimeGraphSpecExecutor(mapper, model, capability, control, null, null, null);

        for (int i = 0; i < WARMUP_ROUNDS; i++) {
            assertTrue(baseline.execute(GRAPH, INPUT).success());
            assertTrue(candidate.execute(GRAPH, INPUT).success());
        }

        long[] baselineSamples = new long[SAMPLE_COUNT];
        long[] candidateSamples = new long[SAMPLE_COUNT];
        long[] baselineWaits = new long[SAMPLE_COUNT];
        long[] candidateWaits = new long[SAMPLE_COUNT];
        for (int i = 0; i < SAMPLE_COUNT; i++) {
            if ((i & 1) == 0) {
                baselineSamples[i] = measure(() -> baseline.execute(GRAPH, INPUT));
                baselineWaits[i] = modelWait.get();
                candidateSamples[i] = measure(() -> candidate.execute(GRAPH, INPUT));
                candidateWaits[i] = modelWait.get();
            } else {
                candidateSamples[i] = measure(() -> candidate.execute(GRAPH, INPUT));
                candidateWaits[i] = modelWait.get();
                baselineSamples[i] = measure(() -> baseline.execute(GRAPH, INPUT));
                baselineWaits[i] = modelWait.get();
            }
        }

        long baselineP95 = percentile95(baselineSamples);
        long candidateP95 = percentile95(candidateSamples);
        long minimumModelWait = Math.min(Arrays.stream(baselineWaits).min().orElseThrow(),
                Arrays.stream(candidateWaits).min().orElseThrow());
        assertTrue(minimumModelWait >= MODEL_LATENCY_NANOS,
                "Each timing sample must include the declared minimum model latency");
        double overheadPercent = ((double) candidateP95 / baselineP95 - 1.0d) * 100.0d;
        long[] baselineNormalized = new long[SAMPLE_COUNT];
        long[] candidateNormalized = new long[SAMPLE_COUNT];
        Arrays.setAll(baselineNormalized, i -> baselineSamples[i] - baselineWaits[i] + MODEL_LATENCY_NANOS);
        Arrays.setAll(candidateNormalized, i -> candidateSamples[i] - candidateWaits[i] + MODEL_LATENCY_NANOS);
        System.out.printf("Runtime Kernel wait diagnostics: baselineWaitP95=%.3fms candidateWaitP95=%.3fms normalizedBaselineP95=%.3fms normalizedCandidateP95=%.3fms minimumModelWait=%.3fms%n",
                percentile95(baselineWaits) / 1_000_000.0d, percentile95(candidateWaits) / 1_000_000.0d,
                percentile95(baselineNormalized) / 1_000_000.0d, percentile95(candidateNormalized) / 1_000_000.0d,
                minimumModelWait / 1_000_000.0d);
        System.out.printf(
                "Runtime Kernel V2 representative P95: baseline=%.3fms candidate=%.3fms overhead=%.2f%%%n",
                baselineP95 / 1_000_000.0d, candidateP95 / 1_000_000.0d, overheadPercent);
        assertTrue(candidateP95 <= Math.round(baselineP95 * 1.05d) + CLOCK_TOLERANCE_NANOS,
                () -> "Runtime Kernel V2 P95 overhead exceeded 5%: baseline=" + baselineP95
                        + "ns candidate=" + candidateP95 + "ns overhead=" + overheadPercent + "%");
    }

    private static long measure(java.util.function.Supplier<RuntimeGraphSpecExecutionResult> execution) {
        long started = System.nanoTime();
        RuntimeGraphSpecExecutionResult result = execution.get();
        long elapsed = System.nanoTime() - started;
        assertTrue(result.success());
        return elapsed;
    }

    private static long percentile95(long[] samples) {
        long[] sorted = Arrays.copyOf(samples, samples.length);
        Arrays.sort(sorted);
        return sorted[(int) Math.ceil(sorted.length * 0.95d) - 1];
    }
}
