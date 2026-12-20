package com.enterprise.ai.reach.sdk.eval;

import com.enterprise.ai.reach.sdk.client.ReachAiClient;
import com.enterprise.ai.reach.sdk.client.ReachWorkflowClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Lightweight Java 8 CI evaluation harness for ReachAI Workflows and Agents.
 *
 * <p>Supports deterministic assertions ({@link #exactMatch}, {@link #containsAll},
 * {@link #jsonFieldEquals}), execution trajectory assertions ({@link #visitedNodes},
 * {@link #didNotVisit}, {@link #stepCountAtMost}), custom scorers (including LLM-as-Judge),
 * pass-rate gating ({@link SuiteReport#assertPassRateAtLeast(double)}), and optional
 * feedback reporting via {@link ReachWorkflowClient#submitFeedback}.</p>
 */
public final class ReachEvalRunner {

    private static final ObjectMapper JSON = new ObjectMapper();

    private ReachEvalRunner() {
    }

    public static <O> SuiteReport<O> evaluate(List<EvalCase<O>> cases,
                                              Evaluator<O> executor,
                                              List<CaseAssertion<O>> assertions) {
        return evaluateAndReport(cases, executor, assertions, null, null);
    }

    public static <O> SuiteReport<O> evaluateAndReport(List<EvalCase<O>> cases,
                                                       Evaluator<O> executor,
                                                       List<CaseAssertion<O>> assertions,
                                                       ReachAiClient client,
                                                       String evalKey) {
        Objects.requireNonNull(executor, "executor");
        List<EvalCase<O>> safeCases = cases == null ? Collections.<EvalCase<O>>emptyList() : cases;
        List<CaseAssertion<O>> safeAssertions = assertions == null ? Collections.<CaseAssertion<O>>emptyList() : assertions;
        List<CaseResult<O>> results = new ArrayList<CaseResult<O>>(safeCases.size());
        int passedCount = 0;

        for (EvalCase<O> c : safeCases) {
            long started = System.currentTimeMillis();
            EvalOutcome<O> outcome;
            List<String> failures = new ArrayList<String>();
            try {
                outcome = executor.run(c);
                if (outcome == null) {
                    failures.add("Evaluator returned null outcome");
                } else {
                    for (CaseAssertion<O> assertion : safeAssertions) {
                        String error = assertion.verify(c, outcome);
                        if (error != null && !error.trim().isEmpty()) {
                            failures.add(error.trim());
                        }
                    }
                }
            } catch (Exception ex) {
                outcome = new EvalOutcome<O>(null, Collections.<String>emptyList(), null, null);
                failures.add("Exception: " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
            }
            long durationMs = Math.max(0L, System.currentTimeMillis() - started);
            boolean passed = failures.isEmpty();
            if (passed) {
                passedCount++;
            }
            results.add(new CaseResult<O>(c.getId(), passed, outcome, failures, durationMs));

            if (client != null && outcome != null && outcome.getExecutionId() != null
                    && !outcome.getExecutionId().trim().isEmpty()) {
                String key = (evalKey == null || evalKey.trim().isEmpty()) ? "ci_eval" : evalKey.trim();
                client.workflows().submitFeedback(
                        outcome.getExecutionId(),
                        ReachWorkflowClient.FeedbackSubmission.of(key)
                                .score(passed ? 1.0 : 0.0)
                                .value(passed ? "PASS" : "FAIL")
                                .source("CI_EVAL")
                                .comment(passed ? "CI evaluation passed" : String.join("; ", failures)));
            }
        }
        return new SuiteReport<O>(safeCases.size(), passedCount, results);
    }

    public static <O> CaseAssertion<O> exactMatch() {
        return new CaseAssertion<O>() {
            @Override
            public String verify(EvalCase<O> testCase, EvalOutcome<O> outcome) {
                O expected = testCase.getExpectedOutput();
                O actual = outcome.getOutput();
                if (Objects.equals(expected, actual)) {
                    return null;
                }
                return "Expected exact output [" + expected + "] but got [" + actual + "]";
            }
        };
    }

    public static <O> CaseAssertion<O> containsAll(final String... substrings) {
        return new CaseAssertion<O>() {
            @Override
            public String verify(EvalCase<O> testCase, EvalOutcome<O> outcome) {
                String actual = outcome.getOutput() == null ? "" : String.valueOf(outcome.getOutput());
                if (substrings != null) {
                    for (String sub : substrings) {
                        if (sub != null && !actual.contains(sub)) {
                            return "Output did not contain required text: " + sub;
                        }
                    }
                }
                return null;
            }
        };
    }

    public static <O> CaseAssertion<O> jsonFieldEquals(final String field, final Object expectedValue) {
        return new CaseAssertion<O>() {
            @Override
            public String verify(EvalCase<O> testCase, EvalOutcome<O> outcome) {
                try {
                    JsonNode tree = outcome.getOutput() instanceof JsonNode
                            ? (JsonNode) outcome.getOutput()
                            : (outcome.getOutput() instanceof String
                            ? JSON.readTree((String) outcome.getOutput())
                            : JSON.valueToTree(outcome.getOutput()));
                    JsonNode node = tree.path(field);
                    if (node.isMissingNode() || node.isNull()) {
                        return "JSON output missing field '" + field + "'";
                    }
                    Object actual = JSON.treeToValue(node, Object.class);
                    return Objects.equals(expectedValue, actual)
                            ? null
                            : "Field '" + field + "' expected [" + expectedValue + "] but got [" + actual + "]";
                } catch (Exception ex) {
                    return "Invalid JSON output for field check '" + field + "': " + ex.getMessage();
                }
            }
        };
    }

    public static <O> CaseAssertion<O> visitedNodes(final String... requiredNodeIds) {
        return new CaseAssertion<O>() {
            @Override
            public String verify(EvalCase<O> testCase, EvalOutcome<O> outcome) {
                List<String> visited = outcome.getVisitedNodes();
                if (requiredNodeIds != null) {
                    for (String req : requiredNodeIds) {
                        if (req != null && !visited.contains(req)) {
                            return "Expected trajectory to visit node '" + req + "', visited=" + visited;
                        }
                    }
                }
                return null;
            }
        };
    }

    public static <O> CaseAssertion<O> didNotVisit(final String... forbiddenNodeIds) {
        return new CaseAssertion<O>() {
            @Override
            public String verify(EvalCase<O> testCase, EvalOutcome<O> outcome) {
                List<String> visited = outcome.getVisitedNodes();
                if (forbiddenNodeIds != null) {
                    for (String bad : forbiddenNodeIds) {
                        if (bad != null && visited.contains(bad)) {
                            return "Trajectory unexpectedly visited forbidden node '" + bad + "'";
                        }
                    }
                }
                return null;
            }
        };
    }

    public static <O> CaseAssertion<O> stepCountAtMost(final int maxSteps) {
        return new CaseAssertion<O>() {
            @Override
            public String verify(EvalCase<O> testCase, EvalOutcome<O> outcome) {
                int count = outcome.getVisitedNodes().size();
                return count <= maxSteps
                        ? null
                        : "Trajectory step count " + count + " exceeded limit " + maxSteps;
            }
        };
    }

    @FunctionalInterface
    public interface Evaluator<O> {
        EvalOutcome<O> run(EvalCase<O> testCase) throws Exception;
    }

    @FunctionalInterface
    public interface CaseAssertion<O> {
        String verify(EvalCase<O> testCase, EvalOutcome<O> outcome);
    }

    public static final class EvalCase<O> {
        private final String id;
        private final Map<String, Object> input;
        private final O expectedOutput;
        private final Map<String, Object> metadata;

        public EvalCase(String id, Map<String, Object> input, O expectedOutput, Map<String, Object> metadata) {
            this.id = id;
            this.input = input == null ? Collections.<String, Object>emptyMap() : new LinkedHashMap<String, Object>(input);
            this.expectedOutput = expectedOutput;
            this.metadata = metadata == null ? Collections.<String, Object>emptyMap() : new LinkedHashMap<String, Object>(metadata);
        }

        public static <O> EvalCase<O> of(String id, Map<String, Object> input, O expectedOutput) {
            return new EvalCase<O>(id, input, expectedOutput, null);
        }

        public String getId() { return id; }
        public Map<String, Object> getInput() { return input; }
        public O getExpectedOutput() { return expectedOutput; }
        public Map<String, Object> getMetadata() { return metadata; }
    }

    public static final class EvalOutcome<O> {
        private final O output;
        private final List<String> visitedNodes;
        private final String executionId;
        private final Map<String, Object> metrics;

        public EvalOutcome(O output, Collection<String> visitedNodes, String executionId, Map<String, Object> metrics) {
            this.output = output;
            this.visitedNodes = visitedNodes == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(visitedNodes));
            this.executionId = executionId;
            this.metrics = metrics == null ? Collections.<String, Object>emptyMap() : new LinkedHashMap<String, Object>(metrics);
        }

        public static <O> EvalOutcome<O> of(O output, Collection<String> visitedNodes) {
            return new EvalOutcome<O>(output, visitedNodes, null, null);
        }

        public static <O> EvalOutcome<O> fromWorkflowResult(O output,
                                                             Collection<String> visitedNodes,
                                                             ReachWorkflowClient.WorkflowExecutionResult res) {
            return new EvalOutcome<O>(output, visitedNodes, res == null ? null : res.getExecutionId(), null);
        }

        public O getOutput() { return output; }
        public List<String> getVisitedNodes() { return visitedNodes; }
        public String getExecutionId() { return executionId; }
        public Map<String, Object> getMetrics() { return metrics; }
    }

    public static final class CaseResult<O> {
        private final String caseId;
        private final boolean passed;
        private final EvalOutcome<O> outcome;
        private final List<String> failures;
        private final long durationMs;

        CaseResult(String caseId, boolean passed, EvalOutcome<O> outcome, List<String> failures, long durationMs) {
            this.caseId = caseId;
            this.passed = passed;
            this.outcome = outcome;
            this.failures = Collections.unmodifiableList(new ArrayList<String>(failures));
            this.durationMs = durationMs;
        }

        public String getCaseId() { return caseId; }
        public boolean isPassed() { return passed; }
        public EvalOutcome<O> getOutcome() { return outcome; }
        public List<String> getFailures() { return failures; }
        public long getDurationMs() { return durationMs; }
    }

    public static final class SuiteReport<O> {
        private final int total;
        private final int passed;
        private final List<CaseResult<O>> results;

        SuiteReport(int total, int passed, List<CaseResult<O>> results) {
            this.total = total;
            this.passed = passed;
            this.results = Collections.unmodifiableList(new ArrayList<CaseResult<O>>(results));
        }

        public int getTotal() { return total; }
        public int getPassed() { return passed; }
        public double getPassRate() { return total == 0 ? 1.0 : ((double) passed) / total; }
        public List<CaseResult<O>> getResults() { return results; }

        public void assertPassRateAtLeast(double minPassRate) {
            double actual = getPassRate();
            if (actual + 1e-9 < minPassRate) {
                StringBuilder sb = new StringBuilder();
                sb.append("CI eval pass rate ").append(actual).append(" < required ").append(minPassRate).append(": ");
                for (CaseResult<O> r : results) {
                    if (!r.isPassed()) {
                        sb.append('[').append(r.getCaseId()).append(": ").append(r.getFailures()).append("] ");
                    }
                }
                throw new AssertionError(sb.toString().trim());
            }
        }
    }
}
