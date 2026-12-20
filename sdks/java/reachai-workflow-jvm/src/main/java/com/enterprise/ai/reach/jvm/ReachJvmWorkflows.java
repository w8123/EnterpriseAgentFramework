package com.enterprise.ai.reach.jvm;

import com.enterprise.ai.reach.sdk.annotation.ReachCapability;
import com.enterprise.ai.reach.sdk.annotation.ReachSideEffectLevel;
import com.enterprise.ai.reach.sdk.capability.ReachBusinessRefusal;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflow;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflowCall;
import com.enterprise.ai.reach.sdk.workflow.ReachWorkflowResult;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Executes direct, read-only Java steps synchronously in the caller's authenticated host context.
 * The host owns authorization and the event sink. Arguments and results stay in process.
 */
public final class ReachJvmWorkflows {
    public interface Host {
        /** Enforce the caller's current project, employee and role policies before invoking a method. */
        void authorize(String workflowCode, ReachWorkflow.MethodStep step);
        /** Persist run metadata or forward it to the host's tracing system. */
        void record(Event event);
    }

    public enum State { STARTED, COMPLETED, FAILED }
    public record Event(UUID runId, String workflowCode, Long sourceRevision,
                        String stepId, State state, Instant time) { }
    public record Result<O>(UUID runId, O output) { }

    private final Host host;

    public ReachJvmWorkflows(Host host) {
        this.host = Objects.requireNonNull(host, "host");
    }

    public <I, O> Result<O> run(ReachWorkflow<I, O> workflow, I input) throws Exception {
        var steps = authorize(workflow);
        return execute(workflow, input, steps, UUID.randomUUID());
    }

    public <I, O> ReachWorkflowCall<I, O> bind(ReachWorkflow<I, O> workflow) {
        Objects.requireNonNull(workflow, "workflow");
        return input -> {
            List<ReachWorkflow.MethodStep> steps;
            try {
                steps = authorize(workflow);
            } catch (SecurityException denied) {
                return ReachWorkflowResult.failure("JVM_WORKFLOW_ACCESS_DENIED", null, null, denied);
            } catch (RuntimeException rejected) {
                return ReachWorkflowResult.failure("JVM_WORKFLOW_PLAN_REJECTED", null, null, rejected);
            }
            UUID runId = UUID.randomUUID();
            try {
                Result<O> result = execute(workflow, input, steps, runId);
                return ReachWorkflowResult.success(result.output(), runId.toString(), null);
            } catch (Exception failure) {
                if (steps.size() == 1 && failure instanceof ReachBusinessRefusal refused && failure.getSuppressed().length == 0) {
                    return ReachWorkflowResult.refused(refused, runId.toString(), null);
                }
                return ReachWorkflowResult.failure("JVM_WORKFLOW_EXECUTION_FAILED", runId.toString(), null, failure);
            }
        };
    }

    private List<ReachWorkflow.MethodStep> authorize(ReachWorkflow<?, ?> workflow) {
        Objects.requireNonNull(workflow, "workflow");
        List<ReachWorkflow.MethodStep> steps = workflow.getMethodSteps();
        for (var step : steps) {
            ReachCapability capability = step.getMethod().getAnnotation(ReachCapability.class);
            if (capability.sideEffect() != ReachSideEffectLevel.READ) {
                throw new IllegalArgumentException("Step '" + step.getId() + "' requires platform write governance");
            }
            host.authorize(workflow.getCode(), step);
        }

        return steps;
    }

    private <I, O> Result<O> execute(ReachWorkflow<I, O> workflow, I input, List<ReachWorkflow.MethodStep> steps,
                                     UUID runId) throws Exception {
        Object value = input;
        record(workflow, runId, null, State.STARTED);
        String currentStep = null;
        try {
            for (var step : steps) {
                currentStep = step.getId();
                record(workflow, runId, currentStep, State.STARTED);
                value = step.invoke(value);
                record(workflow, runId, currentStep, State.COMPLETED);
                currentStep = null;
            }
            // Java generics box primitive Class literals; the builder validates every edge.
            @SuppressWarnings("unchecked") O output = (O) value;
            record(workflow, runId, null, State.COMPLETED);
            return new Result<>(runId, output);
        } catch (Exception | Error failure) {
            try {
                if (currentStep != null) record(workflow, runId, currentStep, State.FAILED);
                record(workflow, runId, null, State.FAILED);
            } catch (RuntimeException reportingFailure) {
                failure.addSuppressed(reportingFailure);
            }
            throw failure;
        }
    }

    private void record(ReachWorkflow<?, ?> workflow, UUID runId, String stepId, State state) {
        try {
            host.record(new Event(runId, workflow.getCode(), workflow.getSourceRevision(), stepId, state, Instant.now()));
        } catch (ReachBusinessRefusal invalidAuditFailure) {
            throw new IllegalStateException("Workflow audit failed", invalidAuditFailure);
        }
    }
}
