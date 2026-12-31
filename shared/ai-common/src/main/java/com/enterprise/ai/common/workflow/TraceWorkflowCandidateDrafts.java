package com.enterprise.ai.common.workflow;

/** Control and Runtime must sign and verify the exact same draft command path. */
public final class TraceWorkflowCandidateDrafts {
    public static final String PATH = "/internal/runtime/runops/workflow-candidates/drafts";

    private TraceWorkflowCandidateDrafts() {
    }
}
