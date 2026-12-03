package com.enterprise.ai.reach.sdk.workflow;

import com.enterprise.ai.reach.sdk.capability.ReachBusinessRefusal;

/** A synchronous result. An approval id identifies a submitted request still waiting to execute. */
public final class ReachWorkflowResult<O> {
    private final O output;
    private final String errorCode;
    private final String runId;
    private final String traceId;
    private final String approvalId;
    private final Exception cause;

    private ReachWorkflowResult(O output, String errorCode, String runId, String traceId, String approvalId,
                                Exception cause) {
        this.output = output;
        this.errorCode = errorCode;
        this.runId = runId;
        this.traceId = traceId;
        this.approvalId = approvalId;
        this.cause = cause;
    }

    public static <O> ReachWorkflowResult<O> success(O output, String runId, String traceId) {
        return new ReachWorkflowResult<O>(output, null, runId, traceId, null, null);
    }

    public static <O> ReachWorkflowResult<O> failure(String code, String runId, String traceId, Exception cause) {
        return new ReachWorkflowResult<O>(null, java.util.Objects.requireNonNull(code, "code"), runId, traceId, null, cause);
    }

    public static <O> ReachWorkflowResult<O> pending(String approvalId, String runId, String traceId) {
        return new ReachWorkflowResult<O>(null, null, runId, traceId,
                java.util.Objects.requireNonNull(approvalId, "approvalId"), null);
    }

    public static <O> ReachWorkflowResult<O> refused(ReachBusinessRefusal refusal, String runId, String traceId) {
        return failure(ReachBusinessRefusal.CODE, runId, traceId, java.util.Objects.requireNonNull(refusal, "refusal"));
    }

    public boolean isSuccess() { return errorCode == null && approvalId == null; }
    public boolean isPending() { return approvalId != null; }
    public O getOutput() { return output; }
    public String getErrorCode() { return errorCode; }
    /** The explicitly public reason for a refused read, when the caller may display it. */
    public String getPublicMessage() {
        return ReachBusinessRefusal.CODE.equals(errorCode) && cause instanceof ReachBusinessRefusal
                ? cause.getMessage() : null;
    }
    public String getRunId() { return runId; }
    public String getTraceId() { return traceId; }
    public String getApprovalId() { return approvalId; }
    @com.fasterxml.jackson.annotation.JsonIgnore
    public Exception getCause() { return cause; }
}
