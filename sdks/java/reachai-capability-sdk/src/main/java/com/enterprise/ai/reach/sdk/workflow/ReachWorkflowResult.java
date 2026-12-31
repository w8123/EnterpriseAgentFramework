package com.enterprise.ai.reach.sdk.workflow;

import com.enterprise.ai.reach.sdk.capability.ReachBusinessRefusal;

/** A synchronous result. Waiting identifiers are specific to the protocol that issued them. */
public final class ReachWorkflowResult<O> {
    private final O output;
    private final String errorCode;
    private final String runId;
    private final String traceId;
    public enum WaitingKind { APPROVAL, INTERACTION, BREAKPOINT }
    private final WaitingKind waitingKind;
    private final String waitingId;
    private final Exception cause;

    private ReachWorkflowResult(O output, String errorCode, String runId, String traceId, WaitingKind waitingKind, String waitingId,
                                Exception cause) {
        this.output = output;
        this.errorCode = errorCode;
        this.runId = runId;
        this.traceId = traceId;
        this.waitingKind = waitingKind;
        this.waitingId = waitingId;
        this.cause = cause;
    }

    public static <O> ReachWorkflowResult<O> success(O output, String runId, String traceId) {
        return new ReachWorkflowResult<O>(output, null, runId, traceId, null, null, null);
    }

    public static <O> ReachWorkflowResult<O> failure(String code, String runId, String traceId, Exception cause) {
        return new ReachWorkflowResult<O>(null, java.util.Objects.requireNonNull(code, "code"), runId, traceId, null, null, cause);
    }

    public static <O> ReachWorkflowResult<O> pending(String approvalId, String runId, String traceId) {
        return new ReachWorkflowResult<O>(null, null, runId, traceId, WaitingKind.APPROVAL,
                java.util.Objects.requireNonNull(approvalId, "approvalId"), null);
    }

    public static <O> ReachWorkflowResult<O> interaction(String interactionId, String runId, String traceId) {
        return new ReachWorkflowResult<O>(null, null, runId, traceId, WaitingKind.INTERACTION,
                java.util.Objects.requireNonNull(interactionId, "interactionId"), null);
    }

    public static <O> ReachWorkflowResult<O> breakpoint(String runId, String traceId) {
        return new ReachWorkflowResult<O>(null, null, java.util.Objects.requireNonNull(runId, "runId"),
                traceId, WaitingKind.BREAKPOINT, null, null);
    }

    public static <O> ReachWorkflowResult<O> refused(ReachBusinessRefusal refusal, String runId, String traceId) {
        return failure(ReachBusinessRefusal.CODE, runId, traceId, java.util.Objects.requireNonNull(refusal, "refusal"));
    }

    public boolean isSuccess() { return errorCode == null && waitingKind == null; }
    public boolean isPending() { return waitingKind != null; }
    public O getOutput() { return output; }
    public String getErrorCode() { return errorCode; }
    /** The explicitly public reason for a refused read, when the caller may display it. */
    public String getPublicMessage() {
        return ReachBusinessRefusal.CODE.equals(errorCode) && cause instanceof ReachBusinessRefusal
                ? cause.getMessage() : null;
    }
    public String getRunId() { return runId; }
    public String getTraceId() { return traceId; }
    public WaitingKind getWaitingKind() { return waitingKind; }
    public String getApprovalId() { return waitingKind == WaitingKind.APPROVAL ? waitingId : null; }
    public String getInteractionId() { return waitingKind == WaitingKind.INTERACTION ? waitingId : null; }
    @com.fasterxml.jackson.annotation.JsonIgnore
    public Exception getCause() { return cause; }
}
