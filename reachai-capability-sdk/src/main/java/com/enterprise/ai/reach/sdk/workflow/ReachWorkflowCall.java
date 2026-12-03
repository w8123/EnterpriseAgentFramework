package com.enterprise.ai.reach.sdk.workflow;

/** A Workflow bound to an authorized execution environment. */
@FunctionalInterface
public interface ReachWorkflowCall<I, O> {
    ReachWorkflowResult<O> run(I input);
}
