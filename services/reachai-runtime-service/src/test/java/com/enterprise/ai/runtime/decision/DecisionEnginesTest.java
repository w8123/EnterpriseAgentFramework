package com.enterprise.ai.runtime.decision;

import com.enterprise.ai.runtime.planner.DecisionProvider;

import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.planner.PlannerSettings;
import com.enterprise.ai.runtime.planner.ReadPlanner;
import com.enterprise.ai.runtime.planner.ReadPlannerProtocol;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class DecisionEnginesTest {
    private static final RuntimeAgentExecutionCancellation TOKEN = RuntimeAgentExecutionCancellation.NOOP;
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final String WORKFLOW = """
            {"action":"workflow","arguments":{"steps":[{"name":"daily","values":{"term":"季度"}}]},"answer":""}
            """;
    private static final ReadPlanner.Reply RECEIPT = new ReadPlanner.Reply(WORKFLOW, 20, 7, 8, 2L, true);

    private DecisionProvider provider(ReadPlanner planner) {
        return new DecisionProvider() {
            public String type() { return "example"; }
            public String engine() { return "EXAMPLE"; }
            public ReadPlanner createDecision(Map<String,String> options) { return planner; }
        };
    }

    private DecisionSettings settings(PlannerSettings.Limits limits, String revision) {
        return new DecisionSettings(Map.of("one", new DecisionSettings.Profile("example", "外部模型",
                List.of("finance/assistant"), Map.of("config", revision), limits)));
    }

    private DecisionEngines.Session open(DecisionEngines engines) {
        return engines.open("one", "finance", "assistant", "published", "trace");
    }

    @Test void sharesCapacityWithReadOnlyTurnsAndMetersEachReplyExactlyOnce() {
        var planning = new PlannerSettings(Map.of(), 2, Map.of("example", 1));
        var read = planning.sharedCapacity().register("example", 1, "one", 1);
        var limits = new PlannerSettings.Limits(1, 100, 100, 2000, 2, 3, 3000);
        var provider = provider(ctx -> (prompt, timeout, token) -> {
            assertEquals(new ReadPlanner.Context("trace", "finance", "published"), ctx);
            assertTrue(prompt.contains("季度") && prompt.contains("allowedActions"));
            assertFalse(prompt.contains("private"));
            assertTrue(timeout.compareTo(Duration.ofSeconds(2)) <= 0);
            return RECEIPT;
        });
        var registry = new DecisionEngines(List.of(provider), settings(limits, "private"), planning);
        var metrics = new SimpleMeterRegistry();
        try {
            registry.bindMetrics(metrics);
            try (var session = open(registry)) {
                assertFalse(read.acquire());
                assertEquals("AGENT_ENGINE_BUSY", assertThrows(DecisionEngines.Failure.class, () -> open(registry)).code());
                assertEquals("workflow", session.decide(Map.of("question","季度"), List.of("workflow"), TIMEOUT, TOKEN).action());
                assertEquals("AGENT_ENGINE_BUDGET", assertThrows(DecisionEngines.Failure.class, () ->
                        session.decide(Map.of(), List.of("workflow"), TIMEOUT, TOKEN)).code());
                var usage = session.usage();
                assertEquals(1L, usage.get("requests"));
                assertEquals(0L, usage.get("unreported"));
                assertEquals(20L, usage.get("inputTokens"));
                assertEquals(8L, usage.get("cachedInputTokens"));
                assertEquals(2L, usage.get("reasoningTokens"));
                assertEquals(7L, usage.get("outputTokens"));
                assertEquals(1.0, metrics.get("reachai.planner.active").tag("name","decision:one").gauge().value());
            }
            assertTrue(read.acquire());
            read.release();
        } finally {
            metrics.close();
        }
    }

    @Test void rejectionAndTimeoutTripCircuitWithoutReplayingOrExposingProviderDiagnostics() {
        for (var rejection : List.of(new ReadPlanner.RejectedResponse("private", RECEIPT, ReadPlanner.Issue.FORBIDDEN_EVENT),
                new ReadPlanner.Timeout("private"), new IllegalStateException("private"))) {
            var calls = new AtomicInteger();
            var provider = provider(ctx -> (prompt, d, c) -> { calls.incrementAndGet(); throw rejection; });
            var registry = new DecisionEngines(List.of(provider), settings(
                    new PlannerSettings.Limits(4, 100, 100, 2000, 1, 1, 3000), "a"), new PlannerSettings(Map.of()));
            try (var session = open(registry)) {
                var failed = assertThrows(DecisionEngines.Failure.class, () ->
                        session.decide(Map.of(), List.of("answer"), TIMEOUT, TOKEN));
                assertFalse(failed.getMessage().contains("private"));
                assertNull(failed.getCause());
                assertEquals(rejection instanceof ReadPlanner.RejectedResponse ? 20L : 0L, session.usage().get("inputTokens"));
            }
            assertEquals("AGENT_ENGINE_CIRCUIT", assertThrows(DecisionEngines.Failure.class, () -> open(registry)).code());
            assertEquals(1, calls.get());
        }
    }

    @Test void serverBindingPreservesExactGrantsAndKeepsOptionsPrivate() {
        var provider = provider(context -> (p,d,c) -> RECEIPT);
        var runner = new ApplicationContextRunner().withBean(DecisionProvider.class, () -> provider)
                .withUserConfiguration(DecisionEngines.class);
        runner.run(ctx -> {
            var registry = ctx.getBean(DecisionEngines.class);
            assertTrue(registry.choices("finance", "assistant").isEmpty());
            assertThrows(IllegalArgumentException.class, () -> open(registry));
        });
        String prefix = "eaf.agent.decision.profiles.one.";
        runner.withPropertyValues(prefix + "provider=example", prefix + "agents[0]=finance/assistant",
                prefix + "options.config=private", prefix + "label=外部模型", prefix + "limits.max-requests=4",
                "eaf.a2ui.planning.instance-concurrency=2").run(ctx -> {
            var registry = ctx.getBean(DecisionEngines.class);
            var option = registry.require("one", "finance", "assistant");
            assertEquals(4, option.maxRequests());
            assertEquals("EXAMPLE", option.engine());
            assertEquals(List.of(option), registry.choices("finance", "assistant"));
            assertFalse(new ObjectMapper().writeValueAsString(option).contains("private"));
            assertTrue(registry.choices("other", "assistant").isEmpty());
            assertTrue(registry.choices("finance", null).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> registry.require("one", "finance", "Assistant"));
            assertThrows(IllegalArgumentException.class, () -> registry.require("missing", "finance", "assistant"));
            assertThrows(IllegalArgumentException.class, () -> registry.openPlatform("finance", "assistant", "m", "t"));
        });
        runner.withPropertyValues(prefix + "provider=example", prefix + "agents[0]=*/assistant", prefix + "label=外部模型")
                .run(ctx -> assertNotNull(ctx.getStartupFailure()));
        var defaults = PlannerSettings.Limits.defaults();
        var pools = new PlannerSettings(Map.of());
        var a = new DecisionEngines(List.of(provider), settings(defaults, "a"), pools);
        var b = new DecisionEngines(List.of(provider), settings(defaults, "b"), pools);
        assertNotEquals(a.require("one", "finance", "assistant").binding(),
                b.require("one", "finance", "assistant").binding());
        assertThrows(IllegalArgumentException.class, () -> new DecisionEngines(List.of(), settings(defaults, "a"), pools));
        assertThrows(IllegalArgumentException.class, () -> new DecisionEngines(List.of(provider, provider), settings(defaults, "a"), pools));
    }

    @Test void allowsCurrentActionsOnlyAndLeavesReadOnlyEnvelopeUnchanged() {
        assertThrows(ReadPlannerProtocol.InvalidDecision.class, () -> ReadPlannerProtocol.parse(RECEIPT));
        assertEquals(List.of(Map.of("name","daily","values", Map.of("term","季度"))),
                DecisionProtocol.parse(WORKFLOW, List.of("workflow")).arguments().get("steps"));
        assertEquals(Map.of("targetNodeId","r1"), DecisionProtocol.parse("""
                {"action":"RETRY","arguments":"{\\"targetNodeId\\":\\"r1\\"}","answer":""}
                """, List.of("RETRY")).arguments());
        for (var bad : List.of(WORKFLOW, "not json", "{}", """
                {"action":"answer","action":"answer","arguments":{},"answer":"no"}
                """, """
                {"action":"answer","arguments":"{\\"a\\":1,\\"a\\":2}","answer":"no"}
                """, """
                {"action":"answer","arguments":{},"answer":"no","shell":"bad"}
                """, """
                {"action":"answer","arguments":"{} {}","answer":"no"}
                """, """
                {"action":"answer","arguments":[],"answer":"no"}
                """, """
                {"action":"answer","arguments":{},"answer":"no"}{}
                """)) {
            assertEquals("AGENT_ENGINE_DECISION", assertThrows(DecisionEngines.Failure.class,
                    () -> DecisionProtocol.parse(bad, List.of("answer"))).code());
        }
    }

    @Test void neverDispatchesCredentialFieldsOrOversizedPromptsAndHonorsCancellation() {
        var calls = new AtomicInteger();
        var provider = provider(ctx -> (p,d,c) -> { calls.incrementAndGet(); return RECEIPT; });
        var registry = new DecisionEngines(List.of(provider), settings(PlannerSettings.Limits.defaults(), "a"),
                new PlannerSettings(Map.of()));
        try (var session = open(registry)) {
            for (Object bad : List.of(Map.of("apiKey", "value"), List.of(Map.of("Authorization","sensitive")),
                    "Authorization: Bearer abcdefghijkl", "{\"password\":\"do-not-pass\"}", "界".repeat(90_000))) {
                assertEquals("AGENT_ENGINE_CONTEXT", assertThrows(DecisionEngines.Failure.class, () ->
                        session.decide(Map.of("nested", bad), List.of("workflow"), TIMEOUT, TOKEN)).code());
            }
            var cancelled = new RuntimeAgentExecutionCancellation();
            cancelled.cancel();
            assertThrows(RuntimeAgentExecutionCancellation.CancellationSignal.class, () ->
                    session.decide(Map.of(), List.of("workflow"), TIMEOUT, cancelled));
            assertEquals(0, calls.get());
        }
    }
}
