package com.enterprise.ai.runtime.supervisor;

import com.enterprise.ai.common.analytics.MetricAnalysis;
import com.enterprise.ai.common.analytics.MetricAnalysis.Point;
import com.enterprise.ai.common.analytics.MetricAnalysis.Series;
import com.enterprise.ai.runtime.planner.PlannerSettings;
import com.enterprise.ai.runtime.planner.ReadPlanner;
import com.enterprise.ai.runtime.planner.ReadPlannerProtocol;

import com.enterprise.ai.runtime.execution.RuntimeAgentExecutionCancellation;
import com.enterprise.ai.runtime.interaction.a2ui.AgentUiTurn;
import com.enterprise.ai.runtime.runops.RuntimeRunLifecycleService;
import com.enterprise.ai.runtime.trace.WorkflowTraceSanitizer;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ReadPlannerRunTest {
    private static final ReadPlanner.Context CONTEXT = new ReadPlanner.Context("trace", "finance", "model");
    private static final Map<String,Object> STEP = Map.of("question","unique-question","tools",List.of("read-contract"),
            "allowedActions", List.of("answer"), "_uiPaths", List.of());
    private static final ReadPlanner.Reply ANSWER = new ReadPlanner.Reply(
            "{\"action\":\"answer\",\"arguments\":\"{}\",\"answer\":\"ok\"}", 51, 12, 40);
    private static final PlannerSettings.Limits LIMITS = new PlannerSettings.Limits(3, 180, 50, 3000, 1, 2, 100);
    private static final RuntimeAgentExecutionCancellation NONE = RuntimeAgentExecutionCancellation.NOOP;

    private ReadPlannerRun run(PlannerGate gate, ReadPlanner provider) {
        return new ReadPlannerRun(new ConfiguredReadAdapter(null, "EXAMPLE", "pinned", "test", provider, gate));
    }

    @Test void oneSessionPerPhaseWithOnlyChangedKeysAndCumulativeBudgetOnResume() {
        var gate = new PlannerGate(LIMITS);
        var opened = new AtomicInteger();
        var closed = new AtomicInteger();
        var queries = new AtomicInteger();
        ReadPlanner factory = ctx -> {
            assertEquals(CONTEXT, ctx);
            opened.incrementAndGet();
            return new ReadPlanner.Session() {
                int calls;
                public boolean incremental() { return true; }
                public int processStarts() { return 1; }
                public void close() { closed.incrementAndGet(); }
                public ReadPlanner.Reply decide(String prompt, Duration timeout, RuntimeAgentExecutionCancellation cancellation) {
                    assertEquals(3000, timeout.toMillis());
                    if (++calls == 1) {
                        assertTrue(prompt.contains("unique-question"));
                    } else {
                        assertFalse(prompt.contains("unique-question") || prompt.contains("read-contract"));
                        assertTrue(prompt.contains("allowedActions"));
                    }
                    queries.incrementAndGet();
                    return ANSWER;
                }
            };
        };
        var pending = new AgentUiTurn(null, null, null, null, null, false);
        try (var phase = run(gate, factory)) {
            phase.begin(CONTEXT);
            phase.decide(STEP, Duration.ofMinutes(1), NONE);
            phase.decide(STEP, Duration.ofMinutes(1), NONE);
            phase.checkpoint(pending);
            assertEquals(1, opened.get());
            assertEquals(0, closed.get());
        }
        assertEquals(1, closed.get());
        for (String field : java.util.List.of("recoveries", "corrections", "unreported")) {
            var incomplete = new java.util.LinkedHashMap<>(pending.plannerUsage());
            incomplete.remove(field);
            var saved = new AgentUiTurn(null, null, new AgentUiTurn.Query(null, Map.of(), 1, null), null, null, false)
                    .savePlanner("pinned", incomplete);
            try (var phase = run(gate, factory)) {
                assertThrows(IllegalStateException.class, () -> phase.restore(saved));
            }
        }
        var ui = new AgentUiTurn(null, null, new AgentUiTurn.Query(null, Map.of(), 1, null), null, null, false)
                .savePlanner("pinned", pending.plannerUsage());
        try (var phase = run(gate, factory)) {
            phase.restore(ui);
            phase.begin(CONTEXT);
            phase.decide(STEP, Duration.ofMinutes(1), NONE);
            var stop = assertThrows(ReadPlannerRun.Stopped.class, () -> phase.decide(STEP, Duration.ofMinutes(1), NONE));
            assertEquals(ReadPlannerRun.Stop.BUDGET, stop.stop);
            assertThrows(ReadPlannerRun.Stopped.class, () -> phase.checkpoint(ui));
            assertEquals(3, queries.get());
            assertEquals(2, opened.get());
            var metadata = Map.<String,Object>of("model", phase.metadata(1, "EXAMPLE"));
            assertEquals(189, RuntimeRunLifecycleService.resolveTokenCost(metadata));
            var safe = WorkflowTraceSanitizer.sanitizeFinishMetadata(metadata);
            assertEquals(safe, WorkflowTraceSanitizer.sanitizeRunMetadata(safe));
            assertEquals(phase.usage(), safe.get("plannerUsage"));
            assertEquals(2L, phase.usage().get("processStarts"));
            assertEquals(120L, phase.usage().get("cachedInputTokens"));
            assertEquals(3L, phase.usage().get("discoveryRequests"));
            assertEquals(phase.usage().get("inputTokens"), phase.usage().get("discoveryInputTokens"));
            assertEquals(2L, phase.usage().get("phases"));
        }
        assertEquals(2, closed.get());
    }

    @Test void bothEncodingsAreStrictAndAnUnusedAnswerIsNeverForwarded() {
        for (String args : List.of("{\"name\":\"find\",\"arguments\":{}}",
                "\"{\\\"name\\\":\\\"find\\\",\\\"arguments\\\":{}}\"")) {
            var step = ReadPlannerProtocol.parse(new ReadPlanner.Reply(
                    "{\"action\":\"read\",\"arguments\":" + args + ",\"answer\":\"ignored\"}", 1, 1));
            assertTrue(step.args().path("arguments").isObject());
            assertEquals("", step.answer());
        }
        for (String args : List.of("null", "[]", "\"[]\"", "\"{}{}\"", "{\"name\":\"x\"}",
                "{\"name\":\"x\",\"name\":\"y\",\"arguments\":{}}", "{\"name\":\"x\",\"arguments\":{},\"raw\":1}")) {
            assertThrows(ReadPlannerProtocol.InvalidDecision.class, () -> ReadPlannerProtocol.parse(new ReadPlanner.Reply(
                    "{\"action\":\"read\",\"arguments\":" + args + ",\"answer\":\"\"}", 1, 1)));
        }
    }

    @Test void analyzeAllowsOnlySupportedOperationsWithNamedColumnsAndMatchingOptions() {
        var protocol = new ReadPlannerProtocol();
        assertFalse(protocol.prompt(STEP, true).contains("_metricFields"));
        String prompt = protocol.prompt(Map.of("allowedActions", List.of("analyze"),
                "_metricFields",List.of("stats[].volume")), true);
        assertTrue(prompt.contains("stats[].volume") && prompt.contains("analyze:"));
        String current = "\"current\":{\"path\":\"stats[].volume\"}";
        var decision = analysisStep("{\"operation\":\"TREND\"," + current + "}");
        assertEquals("", decision.answer());
        assertEquals("stats[].volume", decision.args().at("/current/path").asText());
        for (String op : List.of("PROJECT","MOM","YOY"))
            assertDoesNotThrow(() -> analysisStep("{\"operation\":\"" + op + "\"," + current + "}"));
        for (String args : List.of(
                "{\"operation\":\"SUM\",\"current\":{\"path\":\"x\",\"resultRef\":\"injected\"}}",
                "{\"operation\":\"SUM\",\"current\":{\"path\":\"x\",\"value\":123}}",
                "{\"operation\":\"AVG\"," + current + "}",
                "{\"operation\":\"CHANGE\"," + current + "}",
                "{\"operation\":\"MOM\"," + current + ",\"baseline\":{\"path\":\"stats[].volume\"}}",
                "{\"operation\":\"PROGRESS\"," + current + ",\"baseline\":{\"path\":\"y\",\"value\":12}}",
                "{\"operation\":\"RANK\"," + current + ",\"options\":{\"threshold\":0}}",
                "{\"operation\":\"STREAK\"," + current + ",\"options\":{\"condition\":\"GE\",\"threshold\":\"7\"}}",
                "{\"operation\":\"PROJECT\"," + current + ",\"options\":{\"periodsRemaining\":0}}",
                "{\"operation\":\"PROJECT\"," + current + ",\"options\":{\"periodsRemaining\":1,\"goal\":23}}"))
            assertThrows(ReadPlannerProtocol.InvalidDecision.class, () -> analysisStep(args));
    }

    @Test void baselineActionRequiresOneTypedCounterpartAndRejectsSourceOrValueInjection() {
        String valid = """
                {"action":"readBaseline","arguments":{"operation":"MOM","current":{"path":"value"},
                "baseline":{"name":"visits","path":"value","arguments":{"month":"2026-01"}}},"answer":"ignored"}
                """;
        var parsed = ReadPlannerProtocol.parse(new ReadPlanner.Reply(valid,1,1));
        assertEquals("readBaseline",parsed.action());
        assertEquals("",parsed.answer());
        for (String invalid : List.of(valid.replace("MOM","TREND"), valid.replace("readBaseline","analyze"),
                valid.replace("\"name\":\"visits\",",""), valid.replace("\"visits\"","\"\""),
                valid.replace("\"name\":","\"resultRef\":\"metrics-1\",\"name\":"),
                valid.replace("\"name\":","\"value\":42,\"name\":"),
                valid.replace("{\"month\":\"2026-01\"}","[]"),
                valid.replace("\"baseline\":","\"options\":{\"formula\":\"x\"},\"baseline\":")))
            assertThrows(ReadPlannerProtocol.InvalidDecision.class, () -> ReadPlannerProtocol.parse(new ReadPlanner.Reply(invalid,1,1)));
    }

    @Test void counterpartScopeOnlyAllowsDeclaredDatesToChangeAndDoesNotGrantDuplicateFields() {
        var date = new ReadMetricProjection.Column("volume","body.date");
        var year = new ReadMetricProjection.Column("plan","year");
        var left = Map.<String,Object>of("body",Map.of("date","2026-01","area","A"));
        assertTrue(ReadMetricProjection.sameScope(left,date,Map.of("year","2026","body",Map.of("area","A")),year));
        assertFalse(ReadMetricProjection.sameScope(left,date,Map.of("year","2026","body",Map.of("area","B")),year));
        assertFalse(ReadMetricProjection.sameScope(left,date,Map.of("year","2026"),year));
        assertFalse(ReadMetricProjection.sameScope(left,date,Map.of("body",Map.of("area","A")),year));
        var field = Map.of("termKey","volume","path","value");
        assertTrue(ReadMetricProjection.columns(Map.of("fieldSemantics",List.of(field,field))).isEmpty());
    }

    @Test void aDateOrGoalByItselfCannotAuthorizeAnotherRead() {
        for (String single : List.of("上个月","上月销量是多少","上月发货占比多少","上月合格比例","查上一季度","今年目标是多少","只看年度目标",
                "去年同期收入","不要比较基期，只看明细","last month sales","show my annual target"))
            assertTrue(ReadMetricProjection.comparisons(single).isEmpty(),single);
        assertTrue(ReadMetricProjection.comparisons("本月和上月差多少").contains("MOM"));
        assertTrue(ReadMetricProjection.comparisons("比去年同期增长了多少").contains("YOY"));
        assertTrue(ReadMetricProjection.comparisons("今年目标还差多少").contains("PROGRESS"));
        assertTrue(ReadMetricProjection.comparisons("能达标吗").contains("PROJECT"));
        assertTrue(ReadMetricProjection.comparisons("目标完成率").contains("PROGRESS"));
    }

    private ReadPlannerProtocol.Decision analysisStep(String args) {
        return ReadPlannerProtocol.parse(new ReadPlanner.Reply(
                "{\"action\":\"analyze\",\"arguments\":" + args + ",\"answer\":\"untrusted\"}", 1, 1));
    }

    @Test void analysisBindsTheLocalHandleAndChecksComparisonsAgainstTheQuestion() {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var read = ReadMetricProjection.from(Map.of("success",true,"_factType","OBSERVED","_resultRef","only-local",
                "_metricFields",List.of("rows[].value","goal","credentials.token","hidden\ncolumn")));
        assertNotNull(read);
        assertEquals(List.of("rows[].value","goal"), read.fields());
        var project = analysisStep("""
               {"operation":"PROJECT","current":{"path":"rows[].value"},"baseline":{"path":"goal"},
                "options":{"periodsRemaining":10,"window":2,"assumptionPercent":-5}}
               """);
        String query = "用近2期均值，按-5%测算";
        var call = read.bind(mapper, project.args(), query, read);
        assertEquals(Map.of("resultRef","only-local","path","rows[].value"),call.get("current"));
        assertEquals(Map.of("resultRef","only-local","path","goal"),call.get("baseline"));
        assertNull(read.bind(mapper, project.args(), "按近2期均值测算", read));
        assertNull(read.bind(mapper, project.args(), "用近2期均值，按5%测算", read));
        var streak = analysisStep("""
               {"operation":"STREAK","current":{"path":"rows[].value"},"options":{"condition":"GE","threshold":14.5}}
               """);
        assertNull(read.bind(mapper, streak.args(), "连续多少个月达到114.5？", read));
        assertNotNull(read.bind(mapper, streak.args(), "连续多少个月达到14.50？", read));
        assertNull(ReadMetricProjection.from(Map.of("success",true,"truncated",true,"_factType","OBSERVED",
                "_resultRef","only-local","_metricFields",List.of("goal"))));
        assertNull(ReadMetricProjection.from(Map.of("success",true,"approvalPending",true,"_factType","OBSERVED",
                "_resultRef","only-local","_metricFields",List.of("goal"))));
    }

    @Test void localAnswersDistinguishConditionsFromGoalsAndActuals() throws Exception {
        var first = new Point(BigDecimal.TEN, "2026-01", null, "area");
        var second = new Point(new BigDecimal("20"), "2026-02", null, "area");
        var series = visits("MONTH", first, second);
        var now = visits("MONTH", second);
        var prior = visits("MONTH", first);
        var lastYear = visits("MONTH", new Point(BigDecimal.TEN, "2025-02", null, "area"));
        var target = visits("YEAR", new Point(new BigDecimal("200"), "2026", null, "area"));
        assertTrue(render("CHANGE", now, prior, Map.of()).contains("净变化 10人次"));
        assertTrue(render("MOM", now, prior, Map.of()).contains("环比变化 100%"));
        assertTrue(render("YOY", now, lastYear, Map.of()).contains("同比变化 100%"));
        assertTrue(render("SUM", series, null, Map.of()).contains("合计 30人次"));
        assertTrue(render("PROGRESS", series, target, Map.of()).contains("实际占目标 15%"));
        String estimate = render("PROJECT", series, target, Map.of("assumptionPercent",BigDecimal.TEN));
        assertTrue(estimate.contains("假设") && estimate.contains("预计合计 195人次")
                && estimate.contains("年度目标 200人次") && estimate.contains("大于等于 17人次"), estimate);
        assertTrue(estimate.contains("时间进度") && estimate.contains("个百分点") && estimate.contains("未核实截止期"), estimate);
        assertTrue(render("MOM", series, null, Map.of()).contains("环比变化 100%"));
        String streak = render("STREAK", series, null, Map.of("condition","GE","threshold",BigDecimal.TEN,"minPeriods",3));
        assertTrue(streak.contains("比较条件") && streak.contains("至少连续 2 期") && streak.contains("尚不能确认"), streak);
        var rank = visits("MONTH", new Point(BigDecimal.TEN,"2026-02","[tag](link)","area"),
                new Point(new BigDecimal("20"),"2026-02","南区","south"));
        String rows = render("RANK", rank, null, Map.of());
        assertTrue(rows.contains("第 1 名，南区") && !rows.contains("[tag](link)"), rows);
    }

    private Series visits(String grain, Point... points) {
        return new Series("客流量","人次","FLOW","RELATIVE_PERCENT","HIGHER_BETTER",grain,"PERIOD",List.of(points));
    }

    private String render(String op, Series current, Series baseline, Map<String,Object> options) throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var result = MetricAnalysis.analyze(op, current, baseline, options);
        var payload = mapper.writeValueAsString(Map.of("success",true,"result",result,
                "factType","PROJECT".equals(op) ? "PROJECTION_WITH_ASSUMPTION" : "COMPUTED"));
        return ReadMetricProjection.answer(mapper, payload, op);
    }

    @Test void singleCorrectionUsesOnlyStaticFeedbackAndChargesBothCalls() {
        var attempts = new AtomicInteger();
        try (var phase = run(new PlannerGate(LIMITS), ctx -> (prompt, timeout, token) -> {
            if (attempts.incrementAndGet() == 1) return new ReadPlanner.Reply("PRIVATE", 8, 5);
            assertFalse(prompt.contains("PRIVATE"));
            assertTrue(prompt.contains("formatCorrection"));
            return ANSWER;
        })) {
            phase.begin(CONTEXT);
            assertEquals("answer", phase.next(STEP, new SupervisorDeadline(4000), NONE, 3).action());
            assertEquals(59L, phase.usage().get("inputTokens"));
            assertEquals(17L, phase.usage().get("outputTokens"));
            assertEquals(1L, phase.usage().get("corrections"));
            assertEquals(0L, phase.usage().get("unreported"));
        }
        try (var phase = run(new PlannerGate(LIMITS), ctx -> (prompt, d, c) -> new ReadPlanner.Reply("{}", 1, 1))) {
            phase.begin(CONTEXT);
            assertEquals(ReadPlannerRun.Stop.DECISION, assertThrows(ReadPlannerRun.Stopped.class,
                    () -> phase.next(STEP, new SupervisorDeadline(4000), NONE, 3)).stop);
            assertEquals(2, phase.phaseRequests());
        }
    }

    @Test void interruptedDeltaReopensOnceWithFullCurrentStepAndSameBudget() {
        var openings = new AtomicInteger();
        var closes = new AtomicInteger();
        try (var phase = run(new PlannerGate(LIMITS), ctx -> new ReadPlanner.Session() {
            final int n = openings.incrementAndGet();
            int calls;
            public int processStarts() { return 1; }
            public boolean incremental() { return true; }
            public void close() { closes.incrementAndGet(); }
            public ReadPlanner.Reply decide(String prompt, Duration timeout, RuntimeAgentExecutionCancellation c) {
                if (++calls == 2) {
                    assertFalse(prompt.contains("unique-question"));
                    throw new ReadPlanner.InterruptedTransport("private");
                }
                assertTrue(prompt.contains("unique-question"));
                if (n == 2) {
                    assertEquals(1, closes.get());
                    assertTrue(prompt.contains("latestPaths"));
                    assertTrue(prompt.contains("read-contract"));
                }
                return ANSWER;
            }
        })) {
            phase.begin(CONTEXT);
            phase.next(STEP, new SupervisorDeadline(4000), NONE, 3);
            var current = new java.util.HashMap<>(STEP);
            current.put("_uiPaths", List.of("latestPaths"));
            phase.next(current, new SupervisorDeadline(4000), NONE, 3);
            assertEquals(3L, phase.usage().get("requests"));
            assertEquals(2L, phase.usage().get("processStarts"));
            assertEquals(1L, phase.usage().get("recoveries"));
            assertEquals(1L, phase.usage().get("unreported"));
            assertEquals(102L, phase.usage().get("inputTokens"));
        }
        assertEquals(2, closes.get());
    }

    @Test void safetyRejectionAndExhaustedStepsCannotReopenSession() {
        try (var phase = run(new PlannerGate(LIMITS), ctx -> (p, d, c) -> {
            throw new ReadPlanner.RejectedResponse("no", new ReadPlanner.Reply(null, 6, 2));
        })) {
            phase.begin(CONTEXT);
            assertEquals(ReadPlannerRun.Stop.RESPONSE, assertThrows(ReadPlannerRun.Stopped.class,
                    () -> phase.next(STEP, new SupervisorDeadline(4000), NONE, 3)).stop);
            assertEquals(1, phase.phaseRequests());
            assertEquals(6L, phase.usage().get("inputTokens"));
        }
        try (var phase = run(new PlannerGate(LIMITS), ctx -> (p, d, c) -> {
            throw new ReadPlanner.InterruptedTransport("gone");
        })) {
            phase.begin(CONTEXT);
            assertEquals(ReadPlannerRun.Stop.TRANSPORT, assertThrows(ReadPlannerRun.Stopped.class,
                    () -> phase.next(STEP, new SupervisorDeadline(4000), NONE, 1)).stop);
            assertEquals(1, phase.phaseRequests());
        }
    }

    @Test void singleProbeAfterCooldownIgnoresLateSuccessAndBusyOrCancellation() {
        var clock = new AtomicLong();
        var gate = new PlannerGate(new PlannerSettings.Limits(2, 50, 40, 3000, 2, 1, 100), clock::get);
        long older = gate.enter();
        long other = gate.enter();
        assertEquals(ReadPlannerRun.Stop.BUSY, assertThrows(ReadPlannerRun.Stopped.class, gate::enter).stop);
        gate.leave(older, PlannerGate.Outcome.FAILURE);
        gate.leave(other, PlannerGate.Outcome.SUCCESS);
        assertEquals(ReadPlannerRun.Stop.CIRCUIT, assertThrows(ReadPlannerRun.Stopped.class, gate::enter).stop);
        clock.set(Duration.ofMillis(100).toNanos());
        long probe = gate.enter();
        assertThrows(ReadPlannerRun.Stopped.class, gate::enter);
        gate.leave(probe, PlannerGate.Outcome.NEUTRAL);
        gate.leave(gate.enter(), PlannerGate.Outcome.SUCCESS);
        long first = gate.enter(), second = gate.enter();
        gate.leave(first, PlannerGate.Outcome.SUCCESS);
        gate.leave(second, PlannerGate.Outcome.SUCCESS);
    }

    @Test void overBudgetReplyIsCountedButNeverReturnedAndNoCrossAgentCircuitOnLocalInputError() {
        var gate = new PlannerGate(new PlannerSettings.Limits(2, 50, 40, 3000, 1, 1, 100));
        ReadPlanner factory = ctx -> (prompt, timeout, token) -> ANSWER;
        try (var phase = run(gate, factory)) {
            phase.begin(CONTEXT);
            assertThrows(IllegalArgumentException.class, () -> phase.decide(Map.of("question", "测".repeat(100000)),
                    Duration.ofSeconds(1), NONE));
            assertEquals(0L, phase.usage().get("requests"));
        }
        try (var phase = run(gate, factory)) {
            phase.begin(CONTEXT);
            assertEquals(ReadPlannerRun.Stop.BUDGET, assertThrows(ReadPlannerRun.Stopped.class,
                    () -> phase.decide(STEP, Duration.ofSeconds(1), NONE)).stop);
            assertEquals(51L, phase.usage().get("inputTokens"));
        }
        gate.leave(gate.enter(), PlannerGate.Outcome.SUCCESS);
    }

    @Test void transportFailureAndInvalidReplyTripCircuitWithoutRepeatingRequest() {
        var gate = new PlannerGate(LIMITS);
        var calls = new AtomicInteger();
        ReadPlanner factory = ctx -> (prompt, timeout, token) -> {
            if (calls.incrementAndGet() == 1) throw new ReadPlanner.Timeout("deadline");
            return new ReadPlanner.Reply("{}", 11, 1);
        };
        try (var phase = run(gate, factory)) {
            phase.begin(CONTEXT);
            assertEquals(ReadPlannerRun.Stop.TIMEOUT, assertThrows(ReadPlannerRun.Stopped.class,
                    () -> phase.decide(STEP, Duration.ofSeconds(1), NONE)).stop);
        }
        try (var phase = run(gate, factory)) {
            phase.begin(CONTEXT);
            assertThrows(IllegalArgumentException.class, () -> phase.decide(STEP, Duration.ofSeconds(1), NONE));
        }
        assertEquals(2, calls.get());
        assertEquals(ReadPlannerRun.Stop.CIRCUIT, assertThrows(ReadPlannerRun.Stopped.class, gate::enter).stop);
        assertEquals(Map.of("plannerUsage", Map.of("requests", 2)),
                WorkflowTraceSanitizer.sanitizeFinishMetadata(Map.of("plannerUsage",
                        Map.of("requests", 2, "home", "secret", "phases", "raw", "outputTokens", -1))));
    }
}
