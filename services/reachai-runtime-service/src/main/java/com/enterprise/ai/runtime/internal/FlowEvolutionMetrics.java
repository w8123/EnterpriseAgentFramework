package com.enterprise.ai.runtime.internal;

import com.enterprise.ai.runtime.internal.RuntimeFlowEvolutionService.DailyTrendPoint;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Comparisons are weighted by receipts of the same agent and pinned workflow. A missing meter is not a zero. */
final class FlowEvolutionMetrics {
    record Observation(String trace, String actor, LocalDateTime at, Long latency, Long tokens, Long calls) {
        static Observation from(Map<String, Object> run) {
            return new Observation(text(run, "traceId"), text(run, "actorId"), timestamp(value(run, "startedAt")),
                    measurement(run, "latencyMs"), measurement(run, "tokenCost"), measurement(run, "modelCalls"));
        }
    }

    static final class Meter {
        long sum;
        int count;

        void add(Long value) {
            if (value == null) return;
            sum += value;
            count++;
        }

        Long average() {
            return count == 0 ? null : Math.round((double) sum / count);
        }
    }

    static final class Samples {
        private final Set<String> traces = new LinkedHashSet<>();
        private final Set<String> users = new HashSet<>();
        final Meter latency = new Meter();
        final Meter tokens = new Meter();
        final Meter calls = new Meter();

        void add(Observation sample) {
            if (!traces.add(sample.trace())) return;
            if (sample.actor() != null) users.add(sample.actor());
            latency.add(sample.latency());
            tokens.add(sample.tokens());
            calls.add(sample.calls());
        }

        int size() { return traces.size(); }
        int actors() { return users.size(); }
        List<String> examples() { return traces.stream().limit(5).toList(); }
    }

    private static final class Day {
        int total;
        int direct;
        int reasoning;
        int failed;
        final Meter latency = new Meter();
    }

    private final Map<LocalDate, Day> days = new TreeMap<>();
    final Samples direct = new Samples();
    final Samples reasoning = new Samples();
    int failed;

    void observe(Observation sample, boolean failure, boolean completed, boolean business, boolean delivered) {
        var day = sample.at() == null ? new Day() : days.computeIfAbsent(sample.at().toLocalDate(), key -> new Day());
        day.total++;
        if (failure) {
            failed++;
            day.failed++;
        }
        if (!completed && !failure) return;
        day.latency.add(sample.latency());
        if (completed && delivered) {
            direct.add(sample);
            day.direct++;
        } else if (completed && business) {
            reasoning.add(sample);
            day.reasoning++;
        }
    }

    Integer coverage() {
        int denominator = direct.size() + reasoning.size();
        return denominator == 0 ? null : (int) Math.round(direct.size() * 100.0 / denominator);
    }

    List<DailyTrendPoint> trend() {
        return days.entrySet().stream().map(entry -> {
            var day = entry.getValue();
            return new DailyTrendPoint(entry.getKey().toString(), day.total, day.direct, day.reasoning,
                    day.failed, day.latency.average());
        }).toList();
    }

    /** Both groups must have full observations for that meter. Keep negative deltas and slowdowns. */
    private static final class Comparison {
        int observations;
        double expected;
        long observed;

        void pair(Meter baseline, int baselineRuns, Meter actual, int actualRuns) {
            if (baselineRuns == 0 || actualRuns == 0 || baseline.count != baselineRuns || actual.count != actualRuns) return;
            expected += (double) baseline.sum * actualRuns / baselineRuns;
            observed += actual.sum;
            observations += actualRuns;
        }

        Long saved() { return observations == 0 ? null : Math.round(expected - observed); }
    }

    private final Comparison latency = new Comparison();
    private final Comparison tokens = new Comparison();
    private final Comparison calls = new Comparison();

    void pair(Samples baseline, Samples actual) {
        latency.pair(baseline.latency, baseline.size(), actual.latency, actual.size());
        tokens.pair(baseline.tokens, baseline.size(), actual.tokens, actual.size());
        calls.pair(baseline.calls, baseline.size(), actual.calls, actual.size());
    }

    Long savedTokens() { return tokens.saved(); }
    Long savedCalls() { return calls.saved(); }
    int pairedRuns() { return latency.observations; }
    Double speedup() { return latency.observed == 0 ? null : latency.expected / latency.observed; }

    static Object value(Map<String, Object> row, String key) {
        if (row == null) return null;
        Object v = row.get(key);
        if (v == null) v = row.get(key.toUpperCase(java.util.Locale.ROOT));
        return v != null ? v : row.get(key.toLowerCase(java.util.Locale.ROOT));
    }

    static String text(Map<String, Object> row, String key) {
        return value(row, key) instanceof String s && !s.isBlank() ? s.trim() : null;
    }

    static Long measurement(Map<String, Object> row, String key) {
        return value(row, key) instanceof Number n && n.longValue() >= 0 ? n.longValue() : null;
    }

    private static LocalDateTime timestamp(Object value) {
        if (value instanceof LocalDateTime ts) return ts;
        if (value instanceof java.sql.Timestamp ts) return ts.toLocalDateTime();
        if (value instanceof String s) {
            try {
                return LocalDateTime.parse(s.trim().replace(' ', 'T'));
            } catch (java.time.format.DateTimeParseException ignored) {
                return null;
            }
        }
        return null;
    }
}
